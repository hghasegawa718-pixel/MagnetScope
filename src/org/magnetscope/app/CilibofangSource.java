package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Cilipa network's public DHT API; the search response already carries the BTIH. */
public final class CilibofangSource implements SearchCore.Source {
    private static final String API = "https://www.cilibofang.shop/api/ssbc";
    private static final String APEX_API = "https://cilibofang.shop/api/ssbc";
    private static final String ORIGIN = "https://www.cilibofang.shop";
    private static final String LABEL = "Cilipa 磁力播";
    private static final String NOTE = "公开 DHT 索引直接提供 infohash 与字节大小 · 站点报告索引日期 · 未测做种状态";
    private static final Pattern HASH = Pattern.compile("(?i)[a-f0-9]{40}");

    interface Poster { byte[] post(String url, String body) throws IOException; }
    private final Poster poster;

    public CilibofangSource() { this(SearchCore::post); }
    CilibofangSource(Poster poster) { this.poster = poster; }

    /** The public DHT endpoint expects form encoding; falls back to direct POST if the bridge is offline or rejects the request. */
    public static CilibofangSource withBridge(String bridge) {
        if (bridge == null || bridge.trim().isEmpty()) return new CilibofangSource();
        java.util.Map<String, String> headers = new java.util.LinkedHashMap<>();
        headers.put("Content-Type", "application/x-www-form-urlencoded");
        return new CilibofangSource((url, body) -> {
            try {
                return SolverBridge.post(bridge, url, body, headers);
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
                return SearchCore.post(url, body);
            }
        });
    }

    static java.util.Map<String, String> bridgeHeaders() {
        java.util.Map<String, String> headers = new java.util.LinkedHashMap<>();
        headers.put("Content-Type", "application/x-www-form-urlencoded");
        return headers;
    }

    @Override public String id() { return "cilibofang"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String body = "key=" + SearchCore.enc(query.trim()) + "&type=all&from=" + page;
        String text;
        try { text = new String(poster.post(API, body), StandardCharsets.UTF_8); }
        catch (IOException firstFailure) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            try { text = new String(poster.post(APEX_API, body), StandardCharsets.UTF_8); }
            catch (IOException secondFailure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                secondFailure.addSuppressed(firstFailure);
                throw secondFailure;
            }
        }
        return parse(text, page);
    }

    static List<SearchCore.Result> parse(String body, int requestedPage) throws IOException {
        try {
            JSONObject root = new JSONObject(body);
            JSONObject info = root.getJSONObject("data").getJSONObject("infos");
            JSONArray rows = info.getJSONArray("torrent");
            List<SearchCore.Result> results = new ArrayList<>();
            LinkedHashMap<String, SearchCore.Result> unique = new LinkedHashMap<>();
            for (int i = 0; i < rows.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                JSONObject item = rows.getJSONObject(i);
                String hash = text(item, "infohash");
                if (!HASH.matcher(hash).matches()) continue;
                String title = text(item, "name_simple");
                if (title.isEmpty()) title = text(item, "name_IK").replaceAll("<[^>]+>", "");
                if (title.isEmpty()) continue;
                String id = text(item, "id_IK");
                String pageUrl = id.isEmpty() ? ORIGIN : ORIGIN + "/info/" + id + ".html";
                SearchCore.Result result = new SearchCore.Result(title,
                    "magnet:?xt=urn:btih:" + hash.toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
                    pageUrl, LABEL, NOTE);
                String size = text(item, "size");
                if (!size.isEmpty()) {
                    try { result.sizeBytes = Long.parseLong(size); } catch (NumberFormatException ignored) { }
                }
                result.dateMs = parseDate(text(item, "createdate"));
                String previousKey = "urn:btih:" + hash.toLowerCase(Locale.ROOT);
                SearchCore.Result previous = unique.putIfAbsent(previousKey, result);
                if (previous != null) previous.merge(result);
                else results.add(result);
            }
            return results;
        } catch (JSONException failure) { throw new IOException("Cilipa 返回格式无法识别", failure); }
    }

    private static String text(JSONObject item, String key) {
        Object value = item.opt(key);
        return value instanceof String ? (String) value : "";
    }

    private static long parseDate(String value) {
        if (!value.matches("\\d{4}-\\d{2}-\\d{2}")) return -1;
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        format.setLenient(false);
        ParsePosition position = new ParsePosition(0);
        Date parsed = format.parse(value, position);
        return parsed != null && position.getIndex() == value.length() ? parsed.getTime() : -1;
    }
}
