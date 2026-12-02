package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentNavigableMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Torrents-CSV's public search API returns record IDs as pagination cursors. */
public final class TorrentsCsvSource implements SearchCore.Source {
    private static final String BASE_URL = "https://torrents-csv.com";
    private static final String LABEL = "Torrents-CSV";
    private static final long END = -1;
    private static final Pattern BTIH = Pattern.compile("[a-fA-F0-9]{40}");

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;
    private String activeQuery;
    private ConcurrentNavigableMap<Integer, Long> cursors;

    public TorrentsCsvSource() { this(SearchCore::get); }

    TorrentsCsvSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "torrentscsv"; }

    @Override public String label() { return LABEL; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String encoded = SearchCore.enc(query.trim());
        ConcurrentNavigableMap<Integer, Long> pageCursors = cursorMap(encoded);
        Map.Entry<Integer, Long> start = pageCursors.floorEntry(page);
        long after = start.getValue();
        String endpoint = BASE_URL + "/service/search?size=25&q=" + encoded;
        String sourceUrl = BASE_URL + "/search?q=" + encoded;

        for (int current = start.getKey(); ; current++) {
            if (after == END) return Collections.emptyList();
            String url = after == 0 ? endpoint : endpoint + "&after=" + after;
            Page response = parse(new String(fetcher.get(url), StandardCharsets.UTF_8), sourceUrl, after);
            if (current < Integer.MAX_VALUE) pageCursors.put(current + 1, response.next);
            if (current == page) return response.rows;
            after = response.next;
        }
    }

    private synchronized ConcurrentNavigableMap<Integer, Long> cursorMap(String query) {
        if (!query.equals(activeQuery)) {
            activeQuery = query;
            cursors = new ConcurrentSkipListMap<>();
            cursors.put(1, 0L);
        }
        return cursors;
    }

    private static Page parse(String json, String sourceUrl, long after) throws IOException {
        try {
            JSONObject response = new JSONObject(json);
            JSONArray items = response.getJSONArray("torrents");
            boolean exhausted = response.get("next") == JSONObject.NULL;
            long next = exhausted ? END : number(response, "next");
            if (!exhausted && (next <= after || items.length() == 0)) {
                throw new IOException("Torrents-CSV 分页游标无效");
            }

            Map<String, SearchCore.Result> rows = new LinkedHashMap<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String hash = item.optString("infohash", "");
                String title = item.optString("name", "").trim();
                if (!BTIH.matcher(hash).matches() || title.isEmpty()) continue;
                String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title);
                SearchCore.Result row = new SearchCore.Result(title, magnet, sourceUrl, LABEL,
                        "做种数来自站点最近一次抓取");
                row.sizeBytes = number(item, "size_bytes");
                long seeds = number(item, "seeders");
                if (seeds >= 0 && seeds <= Integer.MAX_VALUE) row.seeders = (int) seeds;
                long created = number(item, "created_unix");
                if (created > 0 && created <= Long.MAX_VALUE / 1000) row.dateMs = created * 1000;
                rows.putIfAbsent(row.key, row);
            }
            if (items.length() != 0 && rows.isEmpty()) throw new IOException("Torrents-CSV 条目格式无法识别");
            return new Page(new ArrayList<>(rows.values()), next);
        } catch (JSONException e) {
            throw new IOException("Torrents-CSV 响应格式无法识别", e);
        }
    }

    private static long number(JSONObject object, String key) {
        Object value = object.opt(key);
        if (!(value instanceof Integer) && !(value instanceof Long)) return -1;
        return Math.max(-1, ((Number) value).longValue());
    }

    private static final class Page {
        final List<SearchCore.Result> rows;
        final long next;

        Page(List<SearchCore.Result> rows, long next) {
            this.rows = rows;
            this.next = next;
        }
    }
}
