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
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Aniraws public JSON feed: after_id cursor pagination, top-level BTIH only. */
public final class AnirawsSource implements SearchCore.Source {
    private static final String ORIGIN = "https://aniraws.org";
    private static final String LABEL = "Aniraws";
    private static final int LIMIT = 20;
    private static final long END = -1;

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    private String activeQuery;
    private ConcurrentNavigableMap<Integer, Long> cursors;

    public AnirawsSource() { this(SearchCore::get); }
    AnirawsSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "aniraws"; }
    @Override public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String encoded = SearchCore.enc(query.trim());
        ConcurrentNavigableMap<Integer, Long> pageCursors = cursorMap(encoded);
        Map.Entry<Integer, Long> start = pageCursors.floorEntry(page);
        long after = start.getValue();
        String base = ORIGIN + "/api/v1/feed?q=" + encoded + "&limit=" + LIMIT;

        for (int current = start.getKey(); ; current++) {
            if (after == END) return Collections.emptyList();
            String url = after == 0 ? base : base + "&after_id=" + after;
            Page response = parse(new String(fetcher.get(url), StandardCharsets.UTF_8));
            if (current < Integer.MAX_VALUE) pageCursors.put(current + 1, response.next);
            if (current == page) return response.rows;
            if (response.next == END) return Collections.emptyList();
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

    static Page parse(String body) throws IOException {
        try {
            JSONArray items = new JSONArray(body);
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            long lastId = END;
            for (int i = 0; i < items.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                long id = number(item, "id");
                if (id > 0) lastId = id;
                String hash = item.optString("info_hash", "");
                String magnet = item.optString("magnet_uri", "");
                if (!magnet.contains("xt=urn:btih:") && !hash.matches("(?i)[a-f0-9]{40}|[a-z2-7]{32}")) continue;
                if (!magnet.contains("xt=urn:btih:")) magnet = "magnet:?xt=urn:btih:" + hash;
                String title = item.optString("title", "").trim();
                if (title.isEmpty()) continue;
                String pageUrl = item.optString("link", ORIGIN + "/");
                if (pageUrl.isEmpty()) pageUrl = ORIGIN + "/";
                SearchCore.Result result;
                try {
                    result = new SearchCore.Result(title, magnet, pageUrl, LABEL,
                        "信息哈希与做种数来自 Aniraws · 未测做种状态");
                } catch (IllegalArgumentException bad) {
                    if (!hash.matches("(?i)[a-f0-9]{40}|[a-z2-7]{32}")) continue;
                    result = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash, pageUrl, LABEL,
                        "信息哈希与做种数来自 Aniraws · 未测做种状态");
                }
                long size = number(item, "total_size");
                if (size > 0) result.sizeBytes = size;
                long seeds = number(item, "seeders");
                if (seeds >= 0 && seeds <= Integer.MAX_VALUE) result.seeders = (int) seeds;
                long timestamp = number(item, "timestamp");
                if (timestamp > 0) result.dateMs = timestamp * 1000L;
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
            long next = items.length() < LIMIT ? END : lastId;
            return new Page(new ArrayList<>(rows.values()), next);
        } catch (JSONException e) {
            throw new IOException("Aniraws JSON 格式无法识别", e);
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

    static final class Page {
        final List<SearchCore.Result> rows;
        final long next;
        Page(List<SearchCore.Result> rows, long next) { this.rows = rows; this.next = next; }
    }
}
