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

/** Shared contract for the two public /api/search.json endpoints documented by their sites. */
public final class JsonSearchApiSource implements SearchCore.Source {
    private static final Pattern BTIH = Pattern.compile("[a-fA-F0-9]{40}");
    private static final Pattern ISO_TIME = Pattern.compile(
        "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{3})?(?:Z|[+-][0-9]{2}:[0-9]{2})");

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final String id, label, origin, note;
    private final Fetcher fetcher;

    JsonSearchApiSource(String id, String label, String origin, String note, Fetcher fetcher) {
        this.id = id; this.label = label; this.origin = origin; this.note = note; this.fetcher = fetcher;
    }

    public static JsonSearchApiSource yourBittorrent() { return yourBittorrent(SearchCore::get); }
    public static JsonSearchApiSource yourBittorrent(Fetcher fetcher) {
        return new JsonSearchApiSource("yourbittorrent", "YourBittorrent", "https://yourbittorrent.com",
            "信息哈希、大小、做种数与索引时间来自 YourBittorrent · 未测做种状态", fetcher);
    }

    public static JsonSearchApiSource torrentFunk() { return torrentFunk(SearchCore::get); }
    public static JsonSearchApiSource torrentFunk(Fetcher fetcher) {
        return new JsonSearchApiSource("torrentfunk", "TorrentFunk", "https://www.torrentfunk.com",
            "信息哈希、大小、做种数与索引时间来自 TorrentFunk · 未测做种状态", fetcher);
    }


    @Override public String id() { return id; }
    @Override public String label() { return label; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String encoded = SearchCore.enc(query.trim());
        String url = origin + "/api/search.json?q=" + encoded + "&limit=20&page=" + page;
        // 0.1.950: same single-attempt hazard that made clmm stop at page 2 (ADDENDUM 78). This
        // source has exactly one origin and no page-level retry, so one transient 429/timeout on
        // any page made the caller mark the whole source END. Measured on yourbittorrent: 2 pages
        // in one run, 51 in the next, with identical code. One short retry removes that coin flip.
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
                return parse(body, page, origin + "/search?q=" + encoded, label, note);
            } catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                last = failure;
                if (attempt == 0) {
                    try {
                        Thread.sleep(1200L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new java.io.InterruptedIOException("已取消");
                    }
                }
            }
        }
        throw last != null ? last : new IOException(label + " 未返回可用结果");
    }

    /** A solved browser page renders raw JSON inside a <pre> element; keep both forms parseable without corrupting raw JSON entities. */
    static String unwrapJson(String body) {
        String text = body == null ? "" : body.trim();
        if (text.startsWith("{") || text.startsWith("[")) return text;
        int open = text.indexOf("<pre");
        if (open >= 0) {
            int start = text.indexOf('>', open);
            int end = text.indexOf("</pre>", start < 0 ? open : start);
            if (start >= 0 && end > start) text = text.substring(start + 1, end);
        }
        return text.replace("&quot;", "\"").replace("&#39;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").trim();
    }

    static List<SearchCore.Result> parse(String body, int requestedPage, String sourceUrl,
                                         String label, String note) throws IOException {
        try {
            JSONObject response = new JSONObject(unwrapJson(body));
            if (!"ok".equals(response.optString("status"))) throw new IOException(label + " 搜索未成功");
            if (number(response, "page") != requestedPage || !(response.opt("results") instanceof JSONArray)) {
                throw new IOException(label + " 分页格式无法识别");
            }
            JSONArray items = response.getJSONArray("results");
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String hash = text(item, "infohash"), title = text(item, "name").trim();
                if (!BTIH.matcher(hash).matches() || title.isEmpty()) continue;
                String magnet = "magnet:?xt=urn:btih:" + hash.toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title);
                SearchCore.Result row = new SearchCore.Result(title, magnet, sourceUrl, label, note);
                String torrentFile = text(item, "torrent_file");
                if (torrentFile.startsWith("https://")
                        && torrentFile.toLowerCase(Locale.ROOT).contains(".torrent")) {
                    row.torrentUrl = torrentFile;
                }
                row.sizeBytes = number(item, "size_bytes");
                long seeds = number(item, "seeds");
                if (seeds >= 0 && seeds <= Integer.MAX_VALUE) row.seeders = (int) seeds;
                long added = number(item, "added");
                if (added > 0 && added <= Long.MAX_VALUE / 1000) row.dateMs = added * 1000;
                long iso = parseCreatedAt(text(item, "added_iso"));
                if (iso >= 0) row.dateMs = iso;
                SearchCore.Result previous = rows.putIfAbsent(row.key, row);
                if (previous != null) previous.merge(row);
            }
            if (rows.isEmpty() && items.length() != 0) throw new IOException(label + " 返回条目但无有效信息哈希");
            return new ArrayList<>(rows.values());
        } catch (JSONException e) {
            throw new IOException(label + " JSON 格式无法识别", e);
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

    private static long parseCreatedAt(String text) {
        if (!ISO_TIME.matcher(text).matches()) return -1;
        String pattern = text.contains(".") ? "yyyy-MM-dd'T'HH:mm:ss.SSSXXX" : "yyyy-MM-dd'T'HH:mm:ssXXX";
        SimpleDateFormat formatter = new SimpleDateFormat(pattern, Locale.US);
        formatter.setLenient(false);
        ParsePosition position = new ParsePosition(0);
        Date parsed = formatter.parse(text, position);
        return parsed != null && position.getIndex() == text.length() ? parsed.getTime() : -1;
    }
}