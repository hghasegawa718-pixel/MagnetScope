package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** therarbg.com documented public search API: one JSON request per page, no browser challenge. */
public final class TheRarbgSource implements SearchCore.Source {
    private static final String ORIGIN = "https://therarbg.to";
    private static final String LABEL = "TheraBG";
    private static final Pattern BTIH = Pattern.compile("[a-fA-F0-9]{40}");

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;
    /** Last page count observed for each encoded query; used only to avoid futile requests. */
    private final Map<String, Integer> pageCounts = new ConcurrentHashMap<>();

    public TheRarbgSource() { this(SearchCore::get); }
    TheRarbgSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "therarbg"; }
    @Override public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String encoded = SearchCore.enc(query.trim());
        Integer known = pageCounts.get(encoded);
        if (page > 1 && known != null && known >= 0 && page > known) return Collections.emptyList();
        String url = ORIGIN + "/api/v1/search/?q=" + encoded + "&limit=50&page=" + page;
        Page response = parse(new String(fetcher.get(url), StandardCharsets.UTF_8), page, encoded);
        pageCounts.put(encoded, response.pages);
        return response.rows;
    }

    private static Page parse(String body, int requestedPage, String encodedQuery) throws IOException {
        if (body == null) throw new IOException("TheraBG 响应为空");
        try {
            JSONObject response = new JSONObject(body.trim());
            int page = number(response, "page");
            int pages = number(response, "pages");
            if (page != requestedPage || pages < 0) throw new IOException("TheraBG 分页格式无法识别");
            JSONArray items = response.getJSONArray("results");
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            String searchPage = ORIGIN + "/search/?q=" + encodedQuery;
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String hash = text(item, "infoHash");
                String title = text(item, "name").trim();
                if (!BTIH.matcher(hash).matches() || title.isEmpty()) continue;
                String siteMagnet = text(item, "magnet");
                String fallbackMagnet = "magnet:?xt=urn:btih:" + hash.toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title);
                String magnet = siteMagnet.regionMatches(true, 0, "magnet:?", 0, 8)
                    && siteMagnet.toLowerCase(Locale.ROOT).contains(hash.toLowerCase(Locale.ROOT))
                    ? siteMagnet : fallbackMagnet;
                String itemPage = text(item, "url").startsWith("https://therarbg.to/") ? text(item, "url") : searchPage;
                String itemNote = "信息哈希、大小与做种数来自 TheraBG · 未测做种状态";
                SearchCore.Result row;
                try {
                    row = new SearchCore.Result(title, magnet, itemPage, LABEL, itemNote);
                } catch (IllegalArgumentException bad) {
                    row = new SearchCore.Result(title, fallbackMagnet, itemPage, LABEL, itemNote);
                }
                row.sizeBytes = longValue(item, "size");
                long seeds = number(item, "seeders");
                if (seeds >= 0 && seeds <= Integer.MAX_VALUE) row.seeders = (int) seeds;
                long added = longValue(item, "added");
                row.dateMs = added > 0 && added < 4102444800L ? added * 1000L : -1;
                SearchCore.Result previous = rows.putIfAbsent(row.key, row);
                if (previous != null) previous.merge(row);
            }
            if (rows.isEmpty() && (items.length() != 0 || page < pages)) {
                throw new IOException("TheraBG 返回非空或可续页结果，但未找到有效条目");
            }
            return new Page(new ArrayList<>(rows.values()), pages);
        } catch (JSONException e) {
            throw new IOException("TheraBG JSON 格式无法识别", e);
        }
    }

    private static String text(JSONObject object, String key) {
        Object value = object.opt(key);
        return value instanceof String ? (String) value : "";
    }

    private static long longValue(JSONObject object, String key) {
        Object value = object.opt(key);
        if (!(value instanceof Integer) && !(value instanceof Long)) return -1;
        return Math.max(-1, ((Number) value).longValue());
    }
    private static int number(JSONObject object, String key) {
        Object value = object.opt(key);
        if (!(value instanceof Integer) && !(value instanceof Long)) return -1;
        long n = ((Number) value).longValue();
        return n < Integer.MAX_VALUE ? (int) Math.max(-1, n) : Integer.MAX_VALUE;
    }

    private static final class Page {
        final List<SearchCore.Result> rows;
        final int pages;
        Page(List<SearchCore.Result> rows, int pages) { this.rows = rows; this.pages = pages; }
    }
}
