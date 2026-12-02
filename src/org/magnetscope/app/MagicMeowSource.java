package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * MagnetMeow / 磁力喵 public search API. The Vue bundle publishes POST /api/search
 * with queryArg/sort/lengthRange/page/pageSize/mode and returns BTIH in magnetId.
 */
public final class MagicMeowSource implements SearchCore.Source {
    private static final String ORIGIN = "https://magic.fizzmusic.net/";
    private static final String ENDPOINT = ORIGIN + "api/search";
    private static final String LABEL = "磁力喵 MagnetMeow";
    private static final String ID = "magicmeow";
    private static final Pattern BTIH = Pattern.compile("[a-fA-F0-9]{40}");
    private static final Pattern TAG = Pattern.compile("<[^>]*>");
    private static final long MIN_SIZE = 100L * 1024L * 1024L;
    private static final long MAX_SIZE = 4L * 1024L * 1024L * 1024L * 1024L;

    interface Poster {
        byte[] post(String url, String body, Map<String, String> headers) throws IOException;
    }

    private final Poster poster;

    public MagicMeowSource() { this(SearchCore::postJson); }

    MagicMeowSource(Poster poster) {
        if (poster == null) throw new IllegalArgumentException("poster");
        this.poster = poster;
    }

    @Override public String id() { return ID; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }
    @Override public int timeoutMs() { return 9000; }

    private static byte[] defaultPost(String url, String body, Map<String, String> headers) throws IOException {
        return SearchCore.postJson(url, body, headers);
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String keyword = query.trim();
        JSONObject payload = new JSONObject();
        payload.put("queryArg", keyword);
        payload.put("sort", new JSONArray());
        JSONArray range = new JSONArray();
        range.put(MIN_SIZE);
        range.put(MAX_SIZE);
        payload.put("lengthRange", range);
        payload.put("page", page);
        payload.put("pageSize", 10);
        payload.put("mode", 1);
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("Origin", "https://magic.fizzmusic.net");
        headers.put("Referer", ORIGIN);
        byte[] response = poster.post(ENDPOINT, payload.toString(), headers);
        if (response == null || response.length == 0) throw new IOException("磁力喵空响应");
        if (response.length > SearchCore.MAX_BYTES) throw new IOException("磁力喵响应超过 4 MiB");
        return parse(new String(response, StandardCharsets.UTF_8));
    }

    static List<SearchCore.Result> parse(String body) throws IOException {
        try {
            JSONObject root = new JSONObject(body);
            int code = root.optInt("code", -1);
            if (code != 200) throw new IOException("磁力喵返回码 " + code);
            JSONObject data = root.optJSONObject("data");
            if (data == null) throw new IOException("磁力喵响应缺少 data");
            JSONArray hits = data.optJSONArray("hits");
            if (hits == null) throw new IOException("磁力喵响应缺少 hits");
            Set<String> seen = new LinkedHashSet<String>();
            List<SearchCore.Result> rows = new ArrayList<SearchCore.Result>();
            for (int i = 0; i < hits.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                JSONObject hit = hits.optJSONObject(i);
                if (hit == null) continue;
                String magnet = hit.optString("magnetId", "");
                if (magnet.trim().isEmpty()) magnet = hit.optString("magnet", "");
                Matcher hash = BTIH.matcher(magnet);
                if (!magnet.startsWith("magnet:?xt=urn:btih:") || !hash.find()) continue;
                String title = hit.optString("name", "").trim();
                if (title.isEmpty()) title = TAG.matcher(hit.optString("highlight", "")).replaceAll("").trim();
                String note = "磁力喵公开 /api/search；未测做种状态";
                long hot = hit.optLong("hotValue", -1L);
                if (hot >= 0) note += "；热度 " + hot;
                SearchCore.Result row;
                try {
                    row = new SearchCore.Result(title, magnet, ORIGIN, LABEL, note);
                } catch (IllegalArgumentException bad) {
                    row = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash.group(0).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title), ORIGIN, LABEL, note);
                }
                long length = hit.optLong("length", -1L);
                if (length > 0) row.sizeBytes = length;
                long updated = hit.optLong("updateTs", 0L);
                if (updated > 0) row.dateMs = updated * 1000L;
                if (seen.add(row.key)) rows.add(row);
            }
            if (hits.length() != 0 && rows.isEmpty()) throw new IOException("磁力喵条目缺少有效 BTIH");
            return rows;
        } catch (org.json.JSONException e) {
            throw new IOException("磁力喵 JSON 格式无法识别", e);
        }
    }
}
