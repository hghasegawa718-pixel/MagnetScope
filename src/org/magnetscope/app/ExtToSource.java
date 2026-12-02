package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * EXT.to public search via the site's own Meilisearch JSON endpoint.
 * One request per page; no browser challenge, session token, or per-row magnet POST.
 */
public final class ExtToSource implements SearchCore.Source {
    private static final String ORIGIN = "https://extto.org";
    private static final String LABEL = "EXT.to";
    private static final Pattern BTIH = Pattern.compile("[a-fA-F0-9]{40}");
    private static final Pattern DETAIL_ID = Pattern.compile("[A-Za-z0-9]{1,24}");

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;

    public ExtToSource() { this(SearchCore::get); }

    /** Kept so the existing MainActivity wiring remains valid; the JSON route needs no solver. */
    public ExtToSource(SolverBridge unused) { this(SearchCore::get); }

    ExtToSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "extto"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String encoded = SearchCore.enc(query.trim());
        String url = ORIGIN + "/get-posts/order:-a:keywords:" + encoded + "/?format=json&page=" + page;
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            try {
                String body = jsonBody(new String(fetcher.get(url), StandardCharsets.UTF_8));
                return parse(body, encoded);
            } catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                last = failure;
                if (attempt == 0) {
                    try { Thread.sleep(500L); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new java.io.InterruptedIOException("已取消");
                    }
                }
            }
        }
        throw last;
    }

    /** A body relay can wrap raw JSON in an HTML pre element; keep only the object. */
    static String jsonBody(String raw) throws IOException {
        if (raw == null) throw new IOException("EXT.to 响应为空");
        String text = raw.trim();
        if (text.startsWith("{")) return text;
        int start = text.indexOf(123), end = text.lastIndexOf(125);
        if (start < 0 || end <= start) throw new IOException("EXT.to JSON 格式无法识别");
        return text.substring(start, end + 1);
    }

    private static List<SearchCore.Result> parse(String body, String encodedQuery) throws IOException {
        try {
            JSONObject response = new JSONObject(body);
            JSONObject links = response.optJSONObject("links");
            JSONArray items = response.optJSONArray("results");
            if (links == null || items == null) throw new IOException("EXT.to JSON 分页格式无法识别");
            Object next = links.opt("next");
            boolean hasNext = next instanceof String && !((String) next).trim().isEmpty();
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            String sourceUrl = ORIGIN + "/get-posts/order:-a:keywords:" + encodedQuery + "/?format=json";
            for (int i = 0; i < items.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String hash = text(item, "h"), name = text(item, "n").trim();
                if (!BTIH.matcher(hash).matches() || name.isEmpty()) continue;
                String id = text(item, "pk");
                String pageUrl = DETAIL_ID.matcher(id).matches()
                    ? ORIGIN + "/post-detail/" + id + "/trb/" : sourceUrl;
                String magnet = "magnet:?xt=urn:btih:" + hash.toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(name);
                SearchCore.Result row = new SearchCore.Result(name, magnet, pageUrl, LABEL,
                    "信息哈希、大小与做种数来自 EXT.to · 未测做种状态");
                row.sizeBytes = number(item, "s");
                long seeds = number(item, "se");
                if (seeds >= 0 && seeds <= Integer.MAX_VALUE) row.seeders = (int) seeds;
                long epoch = number(item, "a");
                if (epoch > 0) row.dateMs = epoch * 1000L;
                SearchCore.Result previous = rows.putIfAbsent(row.key, row);
                if (previous != null) previous.merge(row);
            }
            if (rows.isEmpty() && (items.length() != 0 || hasNext)) {
                throw new IOException("EXT.to 返回非空结果但未找到有效 BTIH");
            }
            return new ArrayList<>(rows.values());
        } catch (JSONException e) {
            throw new IOException("EXT.to JSON 格式无法识别", e);
        }
    }

    private static String text(JSONObject object, String key) {
        Object value = object.opt(key);
        return value instanceof String ? (String) value : "";
    }

    private static long number(JSONObject object, String key) {
        Object value = object.opt(key);
        if (!(value instanceof Integer) && !(value instanceof Long)) return -1;
        return Math.max(-1, ((Number) value).longValue());
    }
}



