package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.jsoup.parser.Parser;

/**
 * BT4G public RSS feed. The site exposes keyword RSS at /search?q=...&page=rss,
 * which returns complete magnet URIs without running the Cloudflare challenge.
 * Several order variants are merged because the feed ignores p= and always
 * returns one bounded page per order.
 */
public final class Bt4gSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("(?is)<pre[^>]*>(.*?)</pre>");
    private static final String ORIGIN = "https://bt4gprx.com";
    private static final String FALLBACK_ORIGIN = "https://bt4g.org";
    private static final String LABEL = "BT4G";
    private static final String[] JINA_ENDPOINTS = {"https://r.jinaai.cn/", "https://r.jina.ai/"};
    private static final String[] ORDERS = {"", "seeders", "size", "relevance"};
    private static final Pattern ITEM = Pattern.compile("<item>(.*?)</item>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TITLE = Pattern.compile("<title>(.*?)</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern LINK = Pattern.compile("<link>(.*?)</link>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern GUID = Pattern.compile("<guid[^>]*>(.*?)</guid>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern DATE = Pattern.compile("<pubDate>(.*?)</pubDate>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern DESC = Pattern.compile("<description>(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?</description>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern BTIH = Pattern.compile("btih:([a-fA-F0-9]{40})");
    private static final Pattern DAY = Pattern.compile("^([A-Za-z]{3}),\\s*(\\d{1,2})\\s", Pattern.DOTALL);

    interface Fetcher { byte[] get(String url) throws IOException; }
    interface HeaderFetcher { byte[] get(String url, Map<String, String> headers) throws IOException; }
    private final Fetcher fetcher;
    private final HeaderFetcher headerFetcher;
    private final boolean readerFirst;
    public Bt4gSource() { this(SearchCore::get, SearchCore::readerGet, true); }
    Bt4gSource(Fetcher fetcher) { this(fetcher, null, false); }
    Bt4gSource(Fetcher fetcher, HeaderFetcher headerFetcher) { this(fetcher, headerFetcher, false); }
    Bt4gSource(Fetcher fetcher, HeaderFetcher headerFetcher, boolean readerFirst) {
        this.fetcher = fetcher;
        this.headerFetcher = headerFetcher;
        this.readerFirst = readerFirst;
    }

    @Override public String id() { return "bt4g"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (page > 1) return new ArrayList<>();
        String queryText = SearchCore.enc(query.trim());
        List<IOException> failures = java.util.Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.atomic.AtomicBoolean sawValidFeed = new java.util.concurrent.atomic.AtomicBoolean(false);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        // A140 verified that the same RSS contract is served by both hosts; try the
        // alternate only after every order on the configured host is unavailable.
        for (String origin : new String[] {ORIGIN, FALLBACK_ORIGIN}) {
            rows = collect(origin, queryText, failures, sawValidFeed);
            if (!rows.isEmpty() || sawValidFeed.get()) break;
        }
        if (rows.isEmpty()) {
            if (sawValidFeed.get()) return new ArrayList<>();
            if (!failures.isEmpty()) throw failures.get(0);
            throw new IOException("BT4G RSS 未返回有效条目");
        }
        return new ArrayList<>(rows.values());
    }

    private LinkedHashMap<String, SearchCore.Result> collect(String origin, String queryText,
            List<IOException> failures, java.util.concurrent.atomic.AtomicBoolean sawValidFeed) throws IOException {
        List<LinkedHashMap<String, SearchCore.Result>> parts = new ArrayList<>();
        for (int i = 0; i < ORDERS.length; i++) parts.add(new LinkedHashMap<>());
        ExecutorService pool = ParallelFetch.scopedPool(ORDERS.length);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < ORDERS.length; i++) {
                final int index = i;
                futures.add(pool.submit(() -> {
                    if (Thread.currentThread().isInterrupted()) return;
                    String url = origin + "/search?q=" + queryText + "&page=rss"
                        + (ORDERS[index].isEmpty() ? "" : "&orderby=" + ORDERS[index]);
                    try {
                        String body = feed(url);
                        sawValidFeed.set(true);
                        parse(body, url, parts.get(index));
                    } catch (IOException error) {
                        if (SearchCore.isCancellation(error)) return;
                        failures.add(error);
                    }
                }));
            }
            for (Future<?> future : futures) {
                try { future.get(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new java.io.InterruptedIOException("已取消"); }
                catch (ExecutionException ignored) { }
            }
        } finally { pool.shutdownNow(); }
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (LinkedHashMap<String, SearchCore.Result> part : parts) {
            for (SearchCore.Result result : part.values()) {
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
        }
        return rows;
    }

    private static boolean isChallenge(String body) {
        String lower = body.toLowerCase(Locale.ROOT);
        return lower.contains("just a moment") || lower.contains("请稍候")
            || lower.contains("cf-chl") || lower.contains("challenge-platform");
    }

    /** Origin RSS is preferred; the official Jina reader mirror returns the same RSS bytes. */
    private String feed(String url) throws IOException {
        if (readerFirst) {
            String viaReader = feedViaReader(url);
            if (viaReader != null) return viaReader;
        }
        IOException directFailure = null;
        try {
            String body = normalizeFeed(new String(fetcher.get(url), StandardCharsets.UTF_8));
            if (isFeed(body)) return body;
            directFailure = new IOException("BT4G returned a challenge or non-RSS body");
        } catch (IOException failure) {
            if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("cancelled");
            directFailure = failure;
        }
        if (!readerFirst && headerFetcher != null) {
            for (String reader : JINA_ENDPOINTS) {
                Map<String, String> headers = new LinkedHashMap<>();
                headers.put("X-Return-Format", "html");
                headers.put("X-Respond-With", "html");
                headers.put("X-Timeout", "30");
                try {
                    String body = normalizeFeed(new String(headerFetcher.get(reader + url, headers), StandardCharsets.UTF_8));
                    if (isFeed(body)) return body;
                } catch (IOException failure) {
                    if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("cancelled");
                }
            }
        }
        throw directFailure;
    }

    /** Return a verified RSS body from any reader mirror, or null when all mirrors fail. */
    private String feedViaReader(String url) throws IOException {
        for (String reader : JINA_ENDPOINTS) {
            if (headerFetcher != null) {
                Map<String, String> headers = new LinkedHashMap<>();
                headers.put("X-Return-Format", "html");
                headers.put("X-Respond-With", "html");
                headers.put("X-Timeout", "30");
                try {
                    String body = normalizeFeed(new String(headerFetcher.get(reader + url, headers), StandardCharsets.UTF_8));
                    if (isFeed(body)) return body;
                } catch (IOException failure) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("cancelled");
                }
            }
            try {
                String body = normalizeFeed(new String(fetcher.get(reader + url), StandardCharsets.UTF_8));
                if (isFeed(body)) return body;
            } catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("cancelled");
            }
        }
        return null;
    }

    /** Bridge readers may wrap RSS in an HTML <pre> with escaped entities; recover the raw feed. */
    static String normalizeFeed(String body) {
        if (body == null) return body;
        String lower = body.toLowerCase(Locale.ROOT);
        if (lower.contains("<rss")) return body;
        if (!lower.contains("&lt;rss")) return body;
        java.util.regex.Matcher pre = PAT_HOISTED_1.matcher(body);
        String raw = pre.find() ? pre.group(1) : body;
        String decoded = Parser.unescapeEntities(raw, false);
        return decoded.toLowerCase(Locale.ROOT).contains("<rss") ? decoded : body;
    }

    private static boolean isFeed(String body) {
        return body != null && body.toLowerCase(Locale.ROOT).contains("<rss");
    }

    private static void parse(String body, String requestUrl, LinkedHashMap<String, SearchCore.Result> rows) {
        Matcher items = ITEM.matcher(body);
        while (items.find()) {
            if (Thread.currentThread().isInterrupted()) throw new java.lang.RuntimeException(new java.io.InterruptedIOException("已取消"));
            String item = items.group(1);
            String link = tag(item, LINK);
            Matcher hash = BTIH.matcher(link);
            if (!hash.find()) continue;
            String title = unescape(tag(item, TITLE)).trim();
            if (title.isEmpty()) continue;
            String magnet = "magnet:?xt=urn:btih:" + hash.group(1).toLowerCase(Locale.ROOT)
                + "&dn=" + SearchCore.enc(title);
            String detail = unescape(tag(item, GUID)).trim();
            if (!detail.startsWith("https://")) detail = requestUrl;
            SearchCore.Result result = new SearchCore.Result(title, magnet, detail, LABEL,
                "BT4G 公开 RSS 提供磁链 · 未测做种状态");
            String description = unescape(tag(item, DESC));
            String[] parts = description.split("<br\\s*/?>", -1);
            if (parts.length > 1) result.sizeBytes = SearchCore.parseSize(parts[1].replaceAll("<[^>]+>", "").trim());
            result.dateMs = parseRfc822(tag(item, DATE));
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
    }

    private static String tag(String item, Pattern pattern) {
        Matcher matcher = pattern.matcher(item);
        return matcher.find() ? matcher.group(1).trim() : "";
    }

    private static String unescape(String value) {
        return value.isEmpty() ? value : Parser.unescapeEntities(value, false);
    }

    private static long parseRfc822(String text) {
        Matcher matcher = DAY.matcher(text);
        String value = matcher.find()
            ? matcher.group(1) + ", "
                + (matcher.group(2).length() == 1 ? "0" : "")
                + matcher.group(2) + text.substring(matcher.end(2))
            : text;
        return SearchCore.parseDateRFC822(value);
    }
}