package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** PeerZone exposes the public TPB-compatible /q.php response through its own api.php proxy. */
public final class PeerZoneSource implements SearchCore.Source {
    private static final String ORIGIN = "https://peerzone.xyz";
    private static final String LABEL = "PeerZone";

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    private final Fetcher fallback;
    public PeerZoneSource() { this(SearchCore::get); }
    public PeerZoneSource(Fetcher fetcher) { this(fetcher, null); }
    PeerZoneSource(Fetcher fetcher, Fetcher fallback) { this.fetcher = fetcher; this.fallback = fallback; }
    public static PeerZoneSource withFallback(Fetcher direct, Fetcher fallback) { return new PeerZoneSource(direct, fallback); }

    @Override public String id() { return "peerzone"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    static String searchUrl(String query) {
        return ORIGIN + "/api.php?url=/q.php?q=" + SearchCore.enc(query.trim()) + "&cat=";
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (page > 1) return new ArrayList<>();
        String url = searchUrl(query);
        try {
            return parse(new String(fetcher.get(url), StandardCharsets.UTF_8));
        } catch (IOException directFailure) {
            if (SearchCore.isCancellation(directFailure)) throw new java.io.InterruptedIOException("已取消");
            if (fallback == null) throw directFailure;
            return parse(new String(fallback.get(url), StandardCharsets.UTF_8));
        }
    }

    private static boolean isAllSameHex(String h) {
        if (h == null || h.isEmpty()) return true;
        char c0 = h.charAt(0);
        for (int i = 1; i < h.length(); i++) {
            if (h.charAt(i) != c0) return false;
        }
        return true;
    }

    static List<SearchCore.Result> parse(String body) throws IOException {
        try {
            JSONArray items = new JSONArray(body);
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            boolean sawZeroSentinel = false;
            for (int i = 0; i < items.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String id = item.optString("id", "");
                String hash = item.optString("info_hash", "").toLowerCase(Locale.ROOT);
                String name = org.jsoup.parser.Parser.unescapeEntities(item.optString("name", ""), false).trim();
                if ("0".equals(id) || "No results returned".equalsIgnoreCase(name)
                        || (hash.matches("[a-f0-9]{40}") && isAllSameHex(hash))) {
                    sawZeroSentinel = true;
                    continue;
                }
                if (!hash.matches("[a-f0-9]{40}") || name.isEmpty()) continue;
                String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(name);
                SearchCore.Result result = new SearchCore.Result(name, magnet,
                    ORIGIN + "/search.php?q=" + SearchCore.enc(name), LABEL,
                    "信息哈希、大小、做种与收录时间来自 PeerZone 公开接口 · 未测做种状态");
                long size = item.optLong("size", -1);
                if (size > 0) result.sizeBytes = size;
                int seeds = item.optInt("seeders", -1);
                if (seeds < 0) seeds = SearchCore.parseInt(item.optString("seeders", ""));
                if (seeds >= 0) result.seeders = seeds;
                long added = item.optLong("added", -1);
                if (added > 0) result.dateMs = added * 1000L;
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
            if (items.length() > 0 && rows.isEmpty() && !sawZeroSentinel) {
                throw new IOException("PeerZone 返回条目但没有有效信息哈希");
            }
            return new ArrayList<>(rows.values());
        } catch (org.json.JSONException e) {
            throw new IOException("PeerZone 响应不是有效 JSON", e);
        }
    }
}
