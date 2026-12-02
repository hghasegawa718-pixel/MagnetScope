package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** nekoBT public JSON search: one request per page, offset based pagination. */
public final class NekoBtSource implements SearchCore.Source {
    private static final String ORIGIN = "https://nekobt.to";
    private static final String LABEL = "nekoBT";
    private static final int LIMIT = 20;

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public NekoBtSource() { this(SearchCore::get); }
    NekoBtSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "nekobt"; }
    @Override public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        int offset = (page - 1) * LIMIT;
        String url = ORIGIN + "/api/v1/torrents/search?query=" + SearchCore.enc(query.trim())
            + "&limit=" + LIMIT + "&offset=" + offset;
        return parse(new String(fetcher.get(url), StandardCharsets.UTF_8));
    }

    static List<SearchCore.Result> parse(String body) throws IOException {
        try {
            JSONObject response = new JSONObject(body);
            Object error = response.opt("error");
            if (error != null && error != JSONObject.NULL && !(error instanceof Boolean)
                && !String.valueOf(error).equals("null") && !String.valueOf(error).isEmpty()) {
                throw new IOException("nekoBT 返回错误：" + error);
            }
            JSONObject data = response.getJSONObject("data");
            JSONArray items = data.getJSONArray("results");
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            for (int i = 0; i < items.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String magnet = item.optString("magnet", "");
                if (!magnet.contains("xt=urn:btih:")) continue;
                String title = item.optString("title", "").trim();
                if (title.isEmpty()) continue;
                String pageUrl = item.has("id") ? ORIGIN + "/torrents/" + item.opt("id") : ORIGIN + "/";
                SearchCore.Result result;
                try {
                    result = new SearchCore.Result(title, magnet, pageUrl, LABEL,
                        "信息哈希与做种数来自 nekoBT · 未测做种状态");
                } catch (IllegalArgumentException bad) {
                    continue;
                }
                long size = number(item, "filesize");
                if (size > 0) result.sizeBytes = size;
                int seeds = number(item, "seeders") > Integer.MAX_VALUE ? -1 : (int) number(item, "seeders");
                if (seeds >= 0) result.seeders = seeds;
                long uploaded = number(item, "uploaded_at");
                if (uploaded > 0) result.dateMs = uploaded;
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
            return new ArrayList<>(rows.values());
        } catch (JSONException e) {
            throw new IOException("nekoBT JSON 格式无法识别", e);
        }
    }

    private static long number(JSONObject object, String key) {
        Object value = object.opt(key);
        if (value instanceof Number) return ((Number) value).longValue();
        if (value instanceof String) {
            try { return Long.parseLong(((String) value).trim()); }
            catch (NumberFormatException ignored) { return -1; }
        }
        return -1;
    }
}
