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

/** Public TSP metasearch API. The hosted deployment issues its own public API key. */
public final class TspApiSource implements SearchCore.Source {
    private static final String ORIGIN = "https://api.tspsearch.dev";
    private static final String KEY_URL = ORIGIN + "/api/v1/key";
    private static final String LABEL = "TSP 联合检索";
    private static final int LIMIT = 20;
    private static final Pattern BTIH = Pattern.compile("[a-fA-F0-9]{40}");
    private static final Pattern ISO_TIME = Pattern.compile(
        "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{3})?(?:Z|[+-][0-9]{2}:[0-9]{2})");

    interface Fetcher {
        byte[] get(String url) throws IOException;
        byte[] post(String url, String body) throws IOException;
    }

    private final Fetcher fetcher;
    private final boolean keyViaGet;
    private final TspApiSource directFallback;
    private volatile String apiKey;

    public TspApiSource() {
        this(new Fetcher() {
            public byte[] get(String url) throws IOException { return SearchCore.get(url); }
            public byte[] post(String url, String body) throws IOException { return SearchCore.post(url, body); }
        }, false, null);
    }

    /** Browser-solved bridge: public key and search responses are GET, with automatic direct fallback when bridge fails. */
    public static TspApiSource withBridge(String bridge) {
        if (bridge == null || bridge.trim().isEmpty()) return new TspApiSource();
        return new TspApiSource(new Fetcher() {
            public byte[] get(String url) throws IOException { return SolverBridge.getNoDns(bridge, url, 9000); }
            public byte[] post(String url, String body) throws IOException { return SolverBridge.post(bridge, url, body, null); }
        }, true, new TspApiSource());
    }

    TspApiSource(Fetcher fetcher) { this(fetcher, false, null); }
    TspApiSource(Fetcher fetcher, boolean keyViaGet) { this(fetcher, keyViaGet, null); }
    TspApiSource(Fetcher fetcher, boolean keyViaGet, TspApiSource directFallback) {
        this.fetcher = fetcher;
        this.keyViaGet = keyViaGet;
        this.directFallback = directFallback;
    }

    static String unwrapBody(String body) {
        if (body == null) return "";
        String text = body.trim();
        if (!text.startsWith("<")) return text;
        int start = text.toLowerCase(java.util.Locale.ROOT).indexOf("<pre");
        if (start < 0) return text;
        int open = text.indexOf('>', start);
        int end = text.toLowerCase(java.util.Locale.ROOT).indexOf("</pre>", open < 0 ? start : open);
        if (open < 0 || end < 0) return text;
        return org.jsoup.Jsoup.parse(text.substring(open + 1, end)).text();
    }

    public String id() { return "tsp"; }
    public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        long offsetLong = ((long) page - 1) * LIMIT;
        if (offsetLong > Integer.MAX_VALUE) return java.util.Collections.emptyList();
        String encoded = SearchCore.enc(query.trim());
        String bodyText;
        try {
            try {
                bodyText = new String(fetcher.get(searchUrl(encoded, (int) offsetLong, key())), StandardCharsets.UTF_8);
            } catch (IOException failure) {
                if (!isUnauthorized(failure)) throw failure;
                invalidateKey();
                bodyText = new String(fetcher.get(searchUrl(encoded, (int) offsetLong, key())), StandardCharsets.UTF_8);
            }
            return parse(bodyText);
        } catch (IOException bridgeErr) {
            if (SearchCore.isCancellation(bridgeErr) || directFallback == null) throw bridgeErr;
            return directFallback.search(query, page);
        }
    }

    private String searchUrl(String query, int offset, String key) {
        return ORIGIN + "/api/v1/search?q=" + query + "&limit=" + LIMIT + "&offset=" + offset + "&apikey=" + SearchCore.enc(key);
    }

    private String key() throws IOException {
        String cached = apiKey;
        if (cached != null && !cached.trim().isEmpty()) return cached;
        synchronized (this) {
            if (apiKey == null || apiKey.trim().isEmpty()) {
                try {
                    String keyBody = new String(keyViaGet ? fetcher.get(KEY_URL) : fetcher.post(KEY_URL, ""), StandardCharsets.UTF_8);
                    JSONObject object = new JSONObject(unwrapBody(keyBody));
                    String issued = object.optString("apikey", "");
                    if (issued.trim().isEmpty()) throw new IOException("TSP 未返回 API key");
                    apiKey = issued.trim();
                } catch (JSONException e) {
                    throw new IOException("TSP API key 响应格式无法识别", e);
                }
            }
            return apiKey;
        }
    }

    private void invalidateKey() { synchronized (this) { apiKey = null; } }

    private static boolean isUnauthorized(IOException failure) {
        return failure instanceof SearchCore.HttpStatusFailure
            && ((SearchCore.HttpStatusFailure) failure).status == 401;
    }

    private static List<SearchCore.Result> parse(String body) throws IOException {
        try {
            JSONObject response = new JSONObject(unwrapBody(body));
            JSONArray rows = response.getJSONArray("torrents");
            JSONArray engines = response.optJSONArray("engines");
            JSONObject failures = response.optJSONObject("failures");
            int ok = engines == null ? 0 : engines.length();
            int bad = failures == null ? 0 : failures.length();
            String note = "TSP 联合索引 · " + ok + " 个来源返回 · " + bad
                + " 个来源失败 · 做种数为站点报告，未测做种状态";
            LinkedHashMap<String, SearchCore.Result> rowsByKey = new LinkedHashMap<String, SearchCore.Result>();
            for (int i = 0; i < rows.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                JSONObject row = rows.getJSONObject(i);
                String infohash = row.optString("infohash", "");
                if (!BTIH.matcher(infohash).matches()) continue;
                String magnet = row.optString("magnet", "");
                String fallbackMagnet = "magnet:?xt=urn:btih:" + infohash;
                if (magnet.trim().isEmpty()) magnet = fallbackMagnet;
                SearchCore.Result result;
                try {
                    result = new SearchCore.Result(
                        row.optString("name", infohash), magnet, row.optString("description_url", ""), LABEL, note);
                } catch (IllegalArgumentException badMagnet) {
                    result = new SearchCore.Result(
                        row.optString("name", infohash), fallbackMagnet, row.optString("description_url", ""), LABEL, note);
                }
                long size = number(row, "size_bytes");
                if (size > 0) result.sizeBytes = size;
                long seeds = number(row, "seeders");
                if (seeds >= 0 && seeds <= Integer.MAX_VALUE) result.seeders = (int) seeds;
                result.dateMs = parseIsoTime(row.optString("first_seen", ""));
                JSONArray sources = row.optJSONArray("sources");
                if (sources != null) {
                    for (int j = 0; j < sources.length(); j++) {
                        String source = sources.optString(j, "");
                        if (!source.trim().isEmpty()) result.sources.add("TSP:" + source.trim());
                    }
                }
                SearchCore.Result previous = rowsByKey.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
            if (rows.length() != 0 && rowsByKey.isEmpty()) {
                throw new IOException("TSP 返回条目缺少有效 BTIH");
            }
            return new ArrayList<SearchCore.Result>(rowsByKey.values());
        } catch (JSONException e) {
            throw new IOException("TSP JSON 格式无法识别", e);
        }
    }

    private static long number(JSONObject object, String key) {
        Object value = object.opt(key);
        if (!(value instanceof Integer) && !(value instanceof Long)) return -1;
        return Math.max(-1, ((Number) value).longValue());
    }

    private static long parseIsoTime(String text) {
        if (!ISO_TIME.matcher(text).matches()) return -1;
        String pattern = text.contains(".") ? "yyyy-MM-dd'T'HH:mm:ss.SSSXXX" : "yyyy-MM-dd'T'HH:mm:ssXXX";
        SimpleDateFormat formatter = new SimpleDateFormat(pattern, Locale.US);
        formatter.setLenient(false);
        ParsePosition position = new ParsePosition(0);
        Date parsed = formatter.parse(text, position);
        return parsed != null && position.getIndex() == text.length() ? parsed.getTime() : -1;
    }
}
