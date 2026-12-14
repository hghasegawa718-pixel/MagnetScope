package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** SolidTorrents public JSON search: one request per page, no browser challenge. */
public final class SolidTorrentsSource implements SearchCore.Source {
    private static final String ORIGIN = "https://solidtorrents.eu";
    private static final String ORIGIN_TO = "https://solidtorrents.to";
    private static final String LABEL = "SolidTorrents";
    private static final Pattern BTIH = Pattern.compile("[a-fA-F0-9]{40}");
    /** 0.1.943: the JSON API (/api/v1/search) is dead — every attempt ends in SSLError — but the
     * HTML search page still answers 200 with ~199 kB and 20 rows. Each row links
     * `/download/torrent/<40hex>?title=<slug>`, so both the BTIH and a usable title are in the
     * markup. Before this fallback the source burned 17 pages x ~5 s of failures per round and
     * contributed nothing (measured: pages=17, ms=90286, contribution=0). */
    private static final Pattern HTML_ROW = Pattern.compile(
        "/download/torrent/([a-fA-F0-9]{40})\\?title=([^\"&]+)");

    private static final String[] JINA_ENDPOINTS = {
        "https://r.jinaai.cn/", "https://r.jina.ai/"
    };
    private static final Pattern ISO_TIME = Pattern.compile(
        "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{3})?(?:Z|[+-][0-9]{2}:[0-9]{2})");

    interface Fetcher { byte[] get(String url) throws IOException; }
    interface HeaderFetcher { byte[] get(String url, Map<String, String> headers) throws IOException; }

    private final Fetcher fetcher;
    private final HeaderFetcher headerFetcher;
    private final boolean readerFirst;

    public SolidTorrentsSource() { this(SearchCore::get, SearchCore::readerGet, true); }

    SolidTorrentsSource(Fetcher fetcher) { this(fetcher, null, false); }
    SolidTorrentsSource(Fetcher fetcher, HeaderFetcher headerFetcher) { this(fetcher, headerFetcher, false); }
    SolidTorrentsSource(Fetcher fetcher, HeaderFetcher headerFetcher, boolean readerFirst) {
        this.fetcher = fetcher; this.headerFetcher = headerFetcher; this.readerFirst = readerFirst;
    }

    @Override public String id() { return "solidtorrents"; }

    @Override public String label() { return LABEL; }
    @Override public int timeoutMs() { return 180000; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String encoded = SearchCore.enc(query.trim());
        String url = ORIGIN + "/api/v1/search?q=" + encoded + "&page=" + page;
        String body = readerFirst ? tryReader(url) : null;
        IOException directFailure = null;
        // A network failure is not retried here: device DNS failures otherwise consume the whole
        // source deadline before the reader mirror is reached. A malformed body is retried once.
        for (int attempt = 0; attempt < 2 && body == null; attempt++) {
            try {
                body = jsonBody(new String(fetcher.get(url), StandardCharsets.UTF_8));
                break;
            } catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                directFailure = failure;
                if (!(failure instanceof JsonShapeFailure)) break;
            }
        }
        if (body == null) {
            String altUrl = ORIGIN_TO + "/api/v1/search?q=" + encoded + "&page=" + page;
            try {
                body = jsonBody(new String(fetcher.get(altUrl), StandardCharsets.UTF_8));
            } catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
            }
        }
        if (body == null && !readerFirst) {
            IOException proxyFailure = null;
            for (String jina : JINA_ENDPOINTS) {
                if (headerFetcher != null) {
                    Map<String, String> headers = new LinkedHashMap<>();
                    headers.put("X-Respond-With", "text");
                    headers.put("X-Timeout", "30");
                    try {
                        String wrapped = new String(headerFetcher.get(jina + url, headers), StandardCharsets.UTF_8);
                        body = jsonBody(wrapped);
                        break;
                    } catch (IOException failure) {
                        if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                        proxyFailure = failure;
                    }
                }
                try {
                    String wrapped = new String(fetcher.get(jina + url), StandardCharsets.UTF_8);
                    body = jsonBody(wrapped);
                    break;
                } catch (IOException failure) {
                    if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                    proxyFailure = failure;
                }
            }
            if (body == null) throw proxyFailure != null ? proxyFailure : directFailure;
        }
        if (body == null) {
            // 0.1.943: HTML fallback before giving up. The JSON API is unreachable from every
            // route above, but /search?q= renders the same rows server-side.
            List<SearchCore.Result> htmlRows = tryHtml(query.trim(), encoded, page);
            if (!htmlRows.isEmpty()) return htmlRows;
        }
        if (body == null) throw directFailure != null ? directFailure : new IOException("SolidTorrents 不可达");
        Page response = parse(body, page, encoded);
        if (!response.hasNext) return response.rows;
        return response.rows;
    }

    /**
     * HTML fallback: read the server-rendered search page and rebuild magnets from
     * `/download/torrent/&lt;40hex&gt;?title=&lt;slug&gt;`. No detail page is needed — the BTIH is
     * already in the row link, which is why this costs one request instead of twenty.
     */
    private List<SearchCore.Result> tryHtml(String query, String encoded, int page) {
        String[] bases = {ORIGIN, ORIGIN_TO};
        for (String base : bases) {
            String url = base + "/search?q=" + encoded + "&page=" + page;
            String html;
            try {
                html = new String(fetcher.get(url), StandardCharsets.UTF_8);
            } catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) return new ArrayList<SearchCore.Result>();
                continue;
            }
            java.util.regex.Matcher m = HTML_ROW.matcher(html);
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<String, SearchCore.Result>();
            while (m.find() && rows.size() < 40) {
                String hash = m.group(1).toUpperCase(Locale.ROOT);
                String title = m.group(2).replace("-", " ").replace("_", " ").trim();
                if (title.isEmpty()) title = hash;
                String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title);
                SearchCore.Result row = new SearchCore.Result(title, magnet, url, LABEL,
                    "BTIH 来自 SolidTorrents 搜索页的下载直链 · HTML 回退路径");
                rows.putIfAbsent(row.key, row);
            }
            if (!rows.isEmpty()) return new ArrayList<SearchCore.Result>(rows.values());
        }
        return new ArrayList<SearchCore.Result>();
    }

    /**
     * The official reader mirror is reachable on networks where the origin DNS is polluted.
     * Production uses it first so a device never spends the source budget on a dead SYN.
     * A failure here is soft: the origin and domain mirror paths below still run.
     */
    private String tryReader(String url) throws IOException {
        for (String jina : JINA_ENDPOINTS) {
            if (headerFetcher != null) {
                Map<String, String> headers = new LinkedHashMap<>();
                headers.put("X-Respond-With", "text");
                headers.put("X-Timeout", "30");
                try {
                    String candidate = jsonBody(new String(headerFetcher.get(jina + url, headers), StandardCharsets.UTF_8));
                    if (candidate != null) return candidate;
                } catch (IOException failure) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                }
            }
            try {
                String candidate = jsonBody(new String(fetcher.get(jina + url), StandardCharsets.UTF_8));
                if (candidate != null) return candidate;
            } catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            }
        }
        return null;
    }

    /** A solved browser page can wrap raw JSON in a pre element; keep only the object. */
    static String jsonBody(String raw) throws IOException {
        if (raw == null) throw new IOException("SolidTorrents 响应为空");
        String text = raw.trim();
        if (text.startsWith("{")) return text;
        int start = text.indexOf(123), end = text.lastIndexOf(125);
        if (start < 0 || end <= start) throw new JsonShapeFailure();
        return text.substring(start, end + 1);
    }

    static final class JsonShapeFailure extends IOException { }
    private static Page parse(String body, int requestedPage, String query) throws IOException {
        try {
            JSONObject response = new JSONObject(body);
            if (!Boolean.TRUE.equals(response.opt("success"))) throw new IOException("SolidTorrents 搜索未成功");
            JSONObject pagination = response.getJSONObject("pagination");
            Object hasNext = pagination.get("hasNext");
            if (number(pagination, "page") != requestedPage || !(hasNext instanceof Boolean)) {
                throw new IOException("SolidTorrents 分页格式无法识别");
            }
            JSONArray items = response.getJSONArray("results");
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            String sourceUrl = ORIGIN + "/search?q=" + query;
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String hash = text(item, "infohash");
                String title = text(item, "title").trim();
                if (!BTIH.matcher(hash).matches() || title.isEmpty()) continue;
                String magnet = "magnet:?xt=urn:btih:" + hash.toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title);
                SearchCore.Result row = new SearchCore.Result(title, magnet, sourceUrl, LABEL,
                    "信息哈希、大小与做种数来自 SolidTorrents · 未测做种状态");
                row.sizeBytes = number(item, "size");
                long seeds = number(item, "seeders");
                if (seeds >= 0 && seeds <= Integer.MAX_VALUE) row.seeders = (int) seeds;
                row.dateMs = parseCreatedAt(text(item, "createdAt"));
                SearchCore.Result previous = rows.putIfAbsent(row.key, row);
                if (previous != null) previous.merge(row);
            }
            if (rows.isEmpty() && (items.length() != 0 || Boolean.TRUE.equals(hasNext))) {
                throw new IOException("SolidTorrents 返回非空或可续页结果，但未找到有效条目");
            }
            return new Page(new ArrayList<>(rows.values()), (Boolean) hasNext);
        } catch (JSONException e) {
            throw new IOException("SolidTorrents JSON 格式无法识别", e);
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

    private static final class Page {
        final List<SearchCore.Result> rows;
        final boolean hasNext;

        Page(List<SearchCore.Result> rows, boolean hasNext) {
            this.rows = rows;
            this.hasNext = hasNext;
        }
    }
}









