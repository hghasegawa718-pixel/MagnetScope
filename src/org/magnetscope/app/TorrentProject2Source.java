package org.magnetscope.app;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/** TorrentProject2's public HTML search: list rows carry metadata, detail pages carry the BTIH. */
public final class TorrentProject2Source implements SearchCore.Source {
    private static final String ORIGIN = "https://torrentproject.cc";
    private static final String LABEL = "TorrentProject2";
    private static final int PAGE_SIZE = 20;
    private static final int DETAIL_WORKERS = 4;
    private static final int BATCH_DETAIL_LIMIT = 8;
    private static final long BATCH_TIMEOUT_MS = 7000L;
    private static final long DETAIL_TIMEOUT_MS = 8_000L;
    private static final long SEARCH_BUDGET_MS = 80_000L;
    private static final Pattern HASH_TITLE = Pattern.compile("download_magnet[^>]*title=['\"]([a-fA-F0-9]{40})", Pattern.CASE_INSENSITIVE);
    private static final Pattern HASH_IN_MAGNET = Pattern.compile("(?i)xt=urn:btih:([a-fA-F0-9]{40})");
    private static final Pattern HASH_ONLY = Pattern.compile("(?i)[a-f0-9]{40}");
    private static final Pattern RELATIVE_TIME = Pattern.compile("(?i)^(\\d+)\\s+(minute|hour|day|week|month|year)s?\\s+ago$");
    private static final Pattern ABSOLUTE_TIME = Pattern.compile("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}$");

    interface Fetcher { byte[] get(String url) throws IOException; }
    interface HeaderFetcher { byte[] get(String url, Map<String, String> headers) throws IOException; }
    interface BatchFetcher { List<byte[]> get(List<String> urls) throws IOException; }

    private static final String READER = "https://r.jinaai.cn/";
    private final Fetcher fetcher;
    private final HeaderFetcher headerFetcher;
    private final BatchFetcher batch;
    private final long detailTimeoutMs;
    private final long searchBudgetMs;

    public TorrentProject2Source() { this(SearchCore::get, SearchCore::readerGet); }
    TorrentProject2Source(Fetcher fetcher) { this(fetcher, null); }
    TorrentProject2Source(Fetcher fetcher, HeaderFetcher headerFetcher) { this(fetcher, headerFetcher, null, DETAIL_TIMEOUT_MS, SEARCH_BUDGET_MS); }
    TorrentProject2Source(Fetcher fetcher, HeaderFetcher headerFetcher, long detailTimeoutMs, long searchBudgetMs) {
        this(fetcher, headerFetcher, null, detailTimeoutMs, searchBudgetMs);
    }
    TorrentProject2Source(Fetcher fetcher, HeaderFetcher headerFetcher, BatchFetcher batch, long detailTimeoutMs, long searchBudgetMs) {
        this.fetcher = fetcher; this.headerFetcher = headerFetcher; this.batch = batch;
        this.detailTimeoutMs = detailTimeoutMs; this.searchBudgetMs = searchBudgetMs;
    }

    /** One bridge batch can fetch the search page and bounded detail pages before the 10s display budget. */
    public static TorrentProject2Source withBatch(Fetcher fetcher, String bridge) {
        return withBatch(fetcher, SearchCore::readerGet, bridge);
    }

    public static TorrentProject2Source withBatch(Fetcher fetcher, HeaderFetcher headerFetcher, String bridge) {
        if (bridge == null || bridge.trim().isEmpty()) return new TorrentProject2Source(fetcher, headerFetcher);
        SolverBridge solver = new SolverBridge(bridge);
        return new TorrentProject2Source(fetcher, headerFetcher, urls -> solver.getBatch(urls, BATCH_TIMEOUT_MS), DETAIL_TIMEOUT_MS, SEARCH_BUDGET_MS);
    }

    @Override public String id() { return "torrentproject2"; }
    @Override public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        long deadline = System.currentTimeMillis() + searchBudgetMs;
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String encoded = SearchCore.enc(query.trim());
        String url = ORIGIN + "/?t=" + encoded + "&orderby=latest" + (page > 1 ? "&p=" + (page - 1) : "");
        if (batch != null) {
            List<SearchCore.Result> combined = combinedBatchSearch(batch, url);
            if (!combined.isEmpty()) return combined;
        }
        String body = fetchList(url);
        List<Row> listed = parseRows(body, url);
        if (listed.isEmpty()) return new ArrayList<>();

        List<SearchCore.Result> rows = new ArrayList<>();
        int failed = 0;
        boolean budgetExpired = false;
        java.util.function.Consumer<SearchCore.Result> live = ParallelFetch.live();
        ExecutorService pool = ParallelFetch.scopedPool(Math.min(DETAIL_WORKERS, listed.size()));
        List<Future<String>> pending = new ArrayList<>();
        for (Row row : listed) {
            final String detailPage = row.page;
            pending.add(pool.submit((Callable<String>) () -> extractDetailHash(detailPage, deadline)));
        }
        try {
            for (int i = 0; i < listed.size(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                Row row = listed.get(i);
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    budgetExpired = true;
                    failed += listed.size() - i;
                    for (int later = i; later < pending.size(); later++) pending.get(later).cancel(true);
                    break;
                }
                String hash;
                try { hash = pending.get(i).get(Math.min(detailTimeoutMs, remaining), TimeUnit.MILLISECONDS); }
                catch (TimeoutException expired) { pending.get(i).cancel(true); failed++; continue; }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new java.io.InterruptedIOException("已取消");
                } catch (Exception unavailable) { failed++; continue; }
                if (hash == null) {
                    failed++;
                    continue;
                }
                String title = row.title.isEmpty() ? hash : row.title;
                String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title);
                SearchCore.Result result = new SearchCore.Result(title, magnet, row.page, LABEL,
                        "做种数来自站点列表，信息哈希来自详情页 · 未测做种状态");
                result.sizeBytes = row.sizeBytes;
                result.seeders = row.seeders;
                result.dateMs = row.dateMs;
                rows.add(result);
                if (live != null) live.accept(result);
            }
        } finally { pool.shutdownNow(); }
        if (rows.isEmpty()) throw new IOException(budgetExpired
                ? "TorrentProject2 详情页抓取超过内部预算"
                : "TorrentProject2 详情页未找到有效信息哈希");
        if (failed > 0) throw new ArchiveSource.PartialResults(rows,
                failed + " 个详情页未提供信息哈希；其余结果已保留"
                    + (budgetExpired ? "（已到内部预算）" : ""));
        return rows;
    }

    private static boolean challenged(String body) {
        return body.contains("Just a moment...") || body.contains("cf-challenge");
    }

    /** Direct HTML first; the public Jina Reader mirror preserves the same rows as HTML. */
    private String fetchList(String url) throws IOException {
        IOException directFailure = null;
        try {
            String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
            if (!challenged(body)) return body;
        } catch (IOException failure) {
            if (SearchCore.isCancellation(failure)) throw new InterruptedIOException("已取消");
            directFailure = failure;
        }
        if (headerFetcher != null) {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("X-Respond-With", "html");
            headers.put("X-Timeout", "30");
            try {
                String body = new String(headerFetcher.get(READER + url, headers), StandardCharsets.UTF_8);
                if (!challenged(body) && !parseRows(body, url).isEmpty()) return body;
            } catch (IOException ignored) {
                if (SearchCore.isCancellation(ignored)) throw new InterruptedIOException("已取消");
            }
        }
        if (directFailure != null) throw directFailure;
        throw new IOException("TorrentProject2 返回挑战页");
    }

    /** The detail hash sits in a download_magnet title; abort immediately on interrupt or deadline expiry. */
    private String extractDetailHash(String detailPage, long deadline) {
        if (Thread.currentThread().isInterrupted() || System.currentTimeMillis() >= deadline) return null;
        try {
            String hash = extractHash(new String(fetcher.get(detailPage), StandardCharsets.UTF_8));
            if (hash != null) return hash;
        } catch (IOException ignored) {
            if (Thread.currentThread().isInterrupted()) return null;
        }
        if (headerFetcher == null || Thread.currentThread().isInterrupted() || System.currentTimeMillis() >= deadline) return null;
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Respond-With", "html");
        headers.put("X-Target-Selector", ".download_magnet");
        headers.put("X-Timeout", "30");
        String hash = readerHash(READER, detailPage, headers);
        if (hash != null || Thread.currentThread().isInterrupted() || System.currentTimeMillis() >= deadline) return hash;
        Map<String, String> plain = new LinkedHashMap<>();
        plain.put("X-Respond-With", "html");
        plain.put("X-Timeout", "30");
        hash = readerHash(READER, detailPage, plain);
        if (hash != null || Thread.currentThread().isInterrupted() || System.currentTimeMillis() >= deadline) return hash;
        return readerHash("https://r.jina.ai/", detailPage, headers);
    }

    private String readerHash(String reader, String detailPage, Map<String, String> headers) {
        if (Thread.currentThread().isInterrupted()) return null;
        try {
            String body = new String(headerFetcher.get(reader + detailPage, headers), StandardCharsets.UTF_8);
            return extractHash(body);
        } catch (IOException ignored) { return null; }
    }

    /** A full page implies another one; a short page is the last page. */
    static List<SearchCore.Result> combinedBatchSearch(BatchFetcher batch, String url) {
        try {
            List<byte[]> first = batch.get(java.util.Collections.singletonList(url));
            if (first == null || first.isEmpty()) return new ArrayList<>();
            String body = new String(first.get(0), StandardCharsets.UTF_8);
            if (body.isEmpty() || SolverBridge.isChallenge(body)) return new ArrayList<>();
            List<Row> listed = parseRows(body, url);
            if (listed.isEmpty()) return new ArrayList<>();
            List<String> targets = new ArrayList<>();
            for (Row row : listed) {
                if (targets.size() >= BATCH_DETAIL_LIMIT) break;
                targets.add(row.page);
            }
            List<byte[]> bodies = batch.get(targets);
            if (bodies == null) return new ArrayList<>();
            List<SearchCore.Result> rows = new ArrayList<>();
            for (int i = 0; i < targets.size() && i < bodies.size(); i++) {
                String hash = extractHash(new String(bodies.get(i), StandardCharsets.UTF_8));
                if (hash == null) continue;
                Row row = listed.get(i);
                String title = row.title.isEmpty() ? hash : row.title;
                SearchCore.Result result = new SearchCore.Result(title,
                    "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title), row.page, LABEL,
                    "做种数来自站点列表，信息哈希来自详情页 · 未测做种状态");
                result.sizeBytes = row.sizeBytes;
                result.seeders = row.seeders;
                result.dateMs = row.dateMs;
                rows.add(result);
            }
            return rows;
        } catch (IOException failure) {
            return new ArrayList<>();
        }
    }

    static boolean hasNextPage(String body) { return parseRows(body, ORIGIN + "/").size() == PAGE_SIZE; }

    static List<Row> parseRows(String body, String requestUrl) {
        List<Row> rows = new ArrayList<>();
        for (Element container : Jsoup.parse(body, requestUrl).select("#similarfiles div")) {
            List<Element> spans = new ArrayList<>();
            for (Element child : container.children()) {
                if ("span".equals(child.normalName())) spans.add(child);
            }
            if (spans.size() < 5) continue;
            Element link = spans.get(0).selectFirst("a[href^=\"/t3-\"]");
            if (link == null) continue;
            String detail = link.absUrl("href");
            if (detail.isEmpty()) detail = ORIGIN + link.attr("href");
            String title = link.attr("title").trim();
            if (title.isEmpty()) title = link.text().trim();
            if (title.isEmpty() || !detail.startsWith(ORIGIN + "/t3-")) continue;
            Row row = new Row();
            row.title = title;
            row.page = detail;
            row.seeders = SearchCore.parseInt(spans.get(1).text());
            row.dateMs = parseDate(spans.get(3).text());
            row.sizeBytes = SearchCore.parseSize(spans.get(4).text());
            rows.add(row);
        }
        return rows;
    }

    static String extractHash(String detailBody) {
        Matcher title = HASH_TITLE.matcher(detailBody);
        if (title.find()) return title.group(1).toLowerCase(Locale.ROOT);
        org.jsoup.nodes.Document doc = Jsoup.parse(detailBody);
        for (Element link : doc.select("a[href*='mylink']")) {
            String href = link.attr("href");
            int at = href.indexOf("url=");
            if (at < 0) continue;
            try {
                Matcher magnet = HASH_IN_MAGNET.matcher(SearchCore.decode(href.substring(at + 4)));
                if (magnet.find()) return magnet.group(1).toLowerCase(Locale.ROOT);
            } catch (IllegalArgumentException ignored) { }
        }
        Element hash = doc.selectFirst(".torrenthash a");
        if (hash != null && HASH_ONLY.matcher(hash.text().trim()).matches()) {
            return hash.text().trim().toLowerCase(Locale.ROOT);
        }
        return null;
    }

    private static long parseDate(String text) {
        String value = text == null ? "" : text.trim();
        Matcher relative = RELATIVE_TIME.matcher(value);
        if (relative.find()) {
            long amount;
            try { amount = Long.parseLong(relative.group(1)); }
            catch (NumberFormatException ignored) { return -1; }
            String unit = relative.group(2).toLowerCase(Locale.ROOT);
            long step = unit.equals("minute") ? 60_000L : unit.equals("hour") ? 3_600_000L
                : unit.equals("day") ? 86_400_000L : unit.equals("week") ? 604_800_000L
                : unit.equals("month") ? 2_592_000_000L : 31_536_000_000L;
            return System.currentTimeMillis() - amount * step;
        }
        if (!ABSOLUTE_TIME.matcher(value).matches()) return -1;
        try {
            SimpleDateFormat formatter = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
            formatter.setLenient(false);
            formatter.setTimeZone(TimeZone.getTimeZone("UTC"));
            ParsePosition position = new ParsePosition(0);
            Date parsed = formatter.parse(value, position);
            return parsed != null && position.getIndex() == value.length() ? parsed.getTime() : -1;
        } catch (RuntimeException failure) { return -1; }
    }

    static final class Row {
        String title, page;
        long sizeBytes = -1, dateMs = -1;
        int seeders = -1;
    }
}



