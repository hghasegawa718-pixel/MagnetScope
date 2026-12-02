package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Map;
import java.util.LinkedHashMap;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Snowfl public search: the site publishes a rotating key in its homepage bundle. */
public final class SnowflSource implements SearchCore.Source {
    @Override public int timeoutMs() { return 90000; }
    private static final String ORIGIN = "https://snowfl.com";
    private static final String LABEL = "Snowfl";
    private static final String SORT = "DH5kKsJw/0/SEED/NONE/0";
    private static final Pattern BTIH = Pattern.compile("(?i)urn:btih:([a-f0-9]{40}|[a-z2-7]{32})");
    private static final Pattern JS_LINK = Pattern.compile("b\\.min\\.js[^\"'\\s]*");
    private static final Pattern KEY_VAR = Pattern.compile("var\\s+[A-Za-z0-9_$]{4,}=\"([A-Za-z0-9]{24,64})\";\\s*\\$\\(");
    private static final Pattern KEY_NEAR = Pattern.compile("findNextItem[\\s\\S]{0,600}?\"([A-Za-z0-9]{24,64})\"");
    private static final Pattern AGE = Pattern.compile("([0-9]+)\\s*(year|month|week|day|hour|minute)s?\\s*(ago)?");

    interface Fetcher { byte[] get(String url) throws IOException; }
    interface HeaderFetcher { byte[] get(String url, Map<String, String> headers) throws IOException; }
    private static final String[] READERS = {"https://r.jinaai.cn/", "https://r.jina.ai/"};

    private static volatile String cachedKey;
    private final Fetcher fetcher;
    private final HeaderFetcher headerFetcher;
    private final boolean readerFirst;

    public SnowflSource() { this(SearchCore::get, SearchCore::readerGet, true); }
    SnowflSource(Fetcher fetcher) { this(fetcher, null, false); }
    SnowflSource(Fetcher fetcher, HeaderFetcher headerFetcher, boolean readerFirst) {
        this.fetcher = fetcher; this.headerFetcher = headerFetcher; this.readerFirst = readerFirst;
    }

    @Override public String id() { return "snowfl"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (page > 1) return new ArrayList<>();
        String clean = query.trim().replace("/", " ").replace("\\", " ").replace("'", "").replaceAll("\\s+", " ").trim();
        if (clean.isEmpty()) return new ArrayList<>();
        String term = clean;
        String key = key();
        String url = ORIGIN + "/" + key + "/" + SearchCore.encPathSegment(term) + "/" + SORT;
        try {
            return parse(jsonBody(searchBody(url)), term);
        } catch (IOException failure) {
            if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
            // A rotated key can make the previous one return a non-JSON error page.
            synchronized (SnowflSource.class) { cachedKey = null; }
            key = key();
            url = ORIGIN + "/" + key + "/" + SearchCore.encPathSegment(term) + "/" + SORT;
            return parse(jsonBody(searchBody(url)), term);
        }
    }

    /** Public reader mirrors can reach the JSON endpoint when the origin TCP path is filtered. */
    private String searchBody(String url) throws IOException {
        IOException last = null;
        if (readerFirst) {
            for (String reader : READERS) {
                try {
                    String wrapped = readerGet(reader, url);
                    if (wrapped != null) return wrapped;
                } catch (IOException failure) {
                    if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                    last = failure;
                }
            }
        }
        try { return text(fetcher.get(url)); }
        catch (IOException failure) {
            if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
            last = failure;
        }
        if (!readerFirst) {
            for (String reader : READERS) {
                try {
                    String wrapped = readerGet(reader, url);
                    if (wrapped != null) return wrapped;
                } catch (IOException failure) {
                    if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                    last = failure;
                }
            }
        }
        throw last != null ? last : new IOException("Snowfl 响应为空");
    }

    private String readerGet(String reader, String url) throws IOException {
        if (headerFetcher != null) {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("X-Return-Format", "text");
            headers.put("X-Timeout", "30");
            String wrapped = text(headerFetcher.get(reader + url, headers));
            if (jsonShape(wrapped)) return wrapped;
        }
        String wrapped = text(fetcher.get(reader + url));
        return jsonShape(wrapped) ? wrapped : null;
    }

    private static boolean jsonShape(String raw) {
        if (raw == null) return false;
        String value = raw.trim();
        return value.startsWith("[") && value.endsWith("]");
    }

    /** Jina may wrap JSON in prose; return only the array body. */
    static String jsonBody(String raw) throws IOException {
        if (raw == null) throw new IOException("Snowfl 响应为空");
        String value = raw.trim();
        if (jsonShape(value)) return value;
        int start = value.indexOf('['), end = value.lastIndexOf(']');
        if (start < 0 || end <= start) throw new IOException("Snowfl JSON 格式无法识别");
        return value.substring(start, end + 1);
    }

    private static String text(byte[] bytes) throws IOException {
        if (bytes == null) throw new IOException("Snowfl 响应为空");
        return new String(bytes, StandardCharsets.UTF_8).trim();
    }

    /** Read the current public key from the homepage bundle; cache it for this process. */
    private String key() throws IOException {
        String current = cachedKey;
        if (current != null && current.length() >= 24) return current;
        synchronized (SnowflSource.class) {
            current = cachedKey;
            if (current != null && current.length() >= 24) return current;
            String home = text(fetcher.get(ORIGIN + "/"));
            Matcher script = JS_LINK.matcher(home);
            if (!script.find()) throw new IOException("Snowfl 首页缺少公开脚本地址");
            String asset = script.group();
            String scriptUrl = asset.startsWith("http") ? asset
                : asset.startsWith("//") ? "https:" + asset
                : ORIGIN + (asset.startsWith("/") ? "" : "/") + asset;
            String bundle = text(fetcher.get(scriptUrl));
            Matcher named = KEY_VAR.matcher(bundle);
            Matcher near = KEY_NEAR.matcher(bundle);
            String found = named.find() ? named.group(1) : near.find() ? near.group(1) : "";
            if (found.length() < 24 || found.length() > 64 || found.contains("/")) {
                throw new IOException("Snowfl 公开 key 无法识别");
            }
            cachedKey = found;
            return found;
        }
    }

    private static List<SearchCore.Result> parse(String body, String term) throws IOException {
        JSONArray items;
        try { items = new JSONArray(body); }
        catch (JSONException failure) { throw new IOException("Snowfl JSON 格式无法识别", failure); }
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        String page = ORIGIN + "/#q=" + SearchCore.enc(term);
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String magnet = item.optString("magnet", "");
            String title = item.optString("name", "").trim();
            Matcher hash = BTIH.matcher(magnet);
            if (!hash.find() || title.isEmpty()) continue;
            SearchCore.Result row;
            try { row = new SearchCore.Result(title, magnet, page, LABEL,
                "磁链、大小、做种数与相对发布时间来自 Snowfl · 未测做种状态"); }
            catch (IllegalArgumentException invalid) { continue; }
            row.sizeBytes = SearchCore.parseSize(item.optString("size", ""));
            int seeds = item.optInt("seeder", -1);
            if (seeds >= 0) row.seeders = seeds;
            row.dateMs = parseAge(item.optString("age", ""));
            SearchCore.Result previous = rows.putIfAbsent(row.key, row);
            if (previous != null) previous.merge(row);
        }
        if (rows.isEmpty() && items.length() != 0) {
            throw new IOException("Snowfl 返回非空但无有效 BTIH");
        }
        return new ArrayList<>(rows.values());
    }

    static long parseAge(String value) {
        if (value == null) return -1;
        Matcher matcher = AGE.matcher(value.trim().toLowerCase(Locale.ROOT));
        if (!matcher.matches()) return -1;
        long amount;
        try { amount = Long.parseLong(matcher.group(1)); }
        catch (NumberFormatException failure) { return -1; }
        long unit;
        switch (matcher.group(2)) {
            case "year": unit = 31536000000L; break;
            case "month": unit = 2592000000L; break;
            case "week": unit = 604800000L; break;
            case "day": unit = 86400000L; break;
            case "hour": unit = 3600000L; break;
            case "minute": unit = 60000L; break;
            default: return -1;
        }
        return System.currentTimeMillis() - amount * unit;
    }
}