package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** TorrentZone front end reads /q.php through the site's own api.php cURL wrapper. */
public final class TorrentZoneApiSource implements SearchCore.Source {
    private static final String ORIGIN = "https://torrentzone.xyz";
    /** S0873 TorrentSearch.xyz publishes the same TPB-style q.php feed through its own api.php wrapper. */
    private static final String MIRROR = "https://torrentsearch.xyz";
    private static final String LABEL = "TorrentZone";

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final java.util.List<String> origins;
    private final Fetcher fetcher;

    public TorrentZoneApiSource() { this(SearchCore::get); }
    public TorrentZoneApiSource(Fetcher fetcher) { this(java.util.Collections.singletonList(ORIGIN), fetcher); }
    /** The site and its verified mirror share the identical BTIH feed; try both for resilience. */
    public TorrentZoneApiSource(java.util.List<String> origins, Fetcher fetcher) {
        this.origins = origins; this.fetcher = fetcher;
    }
    public static TorrentZoneApiSource withMirror(Fetcher fetcher) {
        return new TorrentZoneApiSource(java.util.Arrays.asList(ORIGIN, MIRROR), fetcher);
    }

    @Override public String id() { return "torrentzone"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String encoded = SearchCore.enc(query.trim());
        java.io.IOException last = null;
        for (String origin : origins) {
            String url = origin + "/api.php?url=/q.php?q=" + encoded + "&cat=0";
            try {
                return parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
            } catch (java.io.IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                last = failure;
            }
        }
        if (last != null) throw last;
        return new ArrayList<>();
    }

    private static boolean isAllSameHex(String h) {
        if (h == null || h.isEmpty()) return true;
        char c0 = h.charAt(0);
        for (int i = 1; i < h.length(); i++) {
            if (h.charAt(i) != c0) return false;
        }
        return true;
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        try {
            JSONArray items = new JSONArray(body);
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            boolean sawZeroSentinel = false;
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String id = item.optString("id", "");
                String name = org.jsoup.parser.Parser.unescapeEntities(item.optString("name", ""), false).trim();
                String hash = item.optString("info_hash", "").toLowerCase(Locale.ROOT);
                if ("0".equals(id) || "No results returned".equalsIgnoreCase(name)
                        || (hash.matches("[a-f0-9]{40}") && isAllSameHex(hash))) {
                    sawZeroSentinel = true;
                    continue;
                }
                if (name.isEmpty() || !hash.matches("[a-f0-9]{40}")) continue;
                SearchCore.Result result = new SearchCore.Result(name,
                    "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(name),
                    ORIGIN + "/description.php?id=" + id, LABEL,
                    "API 报告的大小、做种与收录时间；做种数未在本机实测");
                long size = number(item, "size");
                if (size > 0) result.sizeBytes = size;
                int seeders = number(item, "seeders") <= Integer.MAX_VALUE ? (int) number(item, "seeders") : -1;
                if (seeders >= 0) result.seeders = seeders;
                String files = item.optString("num_files", "");
                if (!files.isEmpty()) result.note += " · 站方文件数 " + files;
                String added = item.optString("added", "");
                if (added.matches("\\d{9,13}")) {
                    long seconds = Long.parseLong(added);
                    result.dateMs = seconds > 100000000000L ? seconds : seconds * 1000;
                }
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
            if (items.length() != 0 && rows.isEmpty() && !sawZeroSentinel) {
                throw new IOException("TorrentZone 响应格式无法识别");
            }
            return new ArrayList<>(rows.values());
        } catch (org.json.JSONException e) {
            throw new IOException("TorrentZone 响应不是有效 JSON", e);
        }
    }

    private static long number(JSONObject item, String key) {
        Object value = item.opt(key);
        if (value instanceof Number) return ((Number) value).longValue();
        if (value instanceof String && value.toString().matches("\\d{1,18}")) {
            try { return Long.parseLong(value.toString()); } catch (NumberFormatException ignored) { }
        }
        return -1;
    }
}
