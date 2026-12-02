package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** TorrentInfo.org publishes a public JSON search API with BTIH, sizes, dates and file names. */
public final class TorrentInfoSource implements SearchCore.Source {
    private static final String ORIGIN = "https://www.torrentinfo.org";
    private static final String LABEL = "TorrentInfo";
    private static final int PAGE_SIZE = 40;

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    private final Fetcher fallback;
    public TorrentInfoSource() { this(SearchCore::get); }
    public TorrentInfoSource(Fetcher fetcher) { this(fetcher, null); }
    TorrentInfoSource(Fetcher fetcher, Fetcher fallback) { this.fetcher = fetcher; this.fallback = fallback; }
    public static TorrentInfoSource withFallback(Fetcher direct, Fetcher fallback) {
        return new TorrentInfoSource(direct, fallback);
    }

    @Override public String id() { return "torrentinfo"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    static String searchUrl(String query, int page) {
        return ORIGIN + "/resources/search?q=" + SearchCore.enc(query.trim())
            + "&mode=fts&limit=" + PAGE_SIZE + "&offset=" + ((page - 1) * PAGE_SIZE);
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = searchUrl(query, page);
        try {
            return parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
        } catch (IOException directFailure) {
            if (SearchCore.isCancellation(directFailure)) throw new java.io.InterruptedIOException("已取消");
            if (fallback == null) throw directFailure;
            return parse(new String(fallback.get(url), StandardCharsets.UTF_8), url);
        }
    }

    /** The API publishes "2026-11-11 01:48:46" without a timezone. */
    private static long parseStamp(String value) {
        if (value == null || !value.matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}")) return -1;
        try {
            java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
            format.setLenient(false);
            format.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            return format.parse(value).getTime();
        } catch (java.text.ParseException failure) { return -1; }
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        try {
            JSONObject response = new JSONObject(body);
            long total = response.optLong("total", -1);
            if (!response.has("items") || !(response.get("items") instanceof JSONArray))
                throw new IOException("TorrentInfo 响应缺少 items 列表");
            JSONArray items = response.getJSONArray("items");
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            for (int i = 0; i < items.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String hash = item.optString("info_hash", "").toLowerCase(Locale.ROOT);
                String name = item.optString("name", "").trim();
                if (!hash.matches("[a-f0-9]{40}") || name.isEmpty()) continue;
                String magnet = item.optString("magnet", "");
                String fallbackMagnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(name);
                if (!magnet.contains("xt=urn:btih:")) magnet = fallbackMagnet;
                String itemPage = ORIGIN + "/tools/resources?query=" + SearchCore.enc(name);
                String itemNote = "信息哈希、大小、收录时间来自 TorrentInfo 公开接口 · 未测做种状态";
                SearchCore.Result result;
                try {
                    result = new SearchCore.Result(name, magnet, itemPage, LABEL, itemNote);
                } catch (IllegalArgumentException bad) {
                    result = new SearchCore.Result(name, fallbackMagnet, itemPage, LABEL, itemNote);
                }
                long size = item.optLong("length", -1);
                if (size > 0) result.sizeBytes = size;
                result.dateMs = parseStamp(item.optString("discovered_at", ""));
                JSONArray tags = item.optJSONArray("tags");
                if (tags != null) for (int t = 0; t < tags.length(); t++) {
                    String tag = tags.optString(t, "");
                    if (!tag.isEmpty()) result.addFileName(tag);
                }
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
            if (total == 0 || items.length() == 0) return new ArrayList<>();
            if (rows.isEmpty()) throw new IOException("TorrentInfo 返回条目但没有有效信息哈希");
            return new ArrayList<>(rows.values());
        } catch (org.json.JSONException e) {
            throw new IOException("TorrentInfo 响应不是有效 JSON", e);
        }
    }
}
