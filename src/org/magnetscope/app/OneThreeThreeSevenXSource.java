package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** 1337x public search: search page plus a bounded set of detail pages. */
public final class OneThreeThreeSevenXSource implements SearchCore.Source {
    private static final String ORIGIN = "https://1337x.st";
    private static final String LABEL = "1337x";
    // 0.1.928: 1337x rate-limits the detail burst. Dumping three consecutive detail
    // pages produced one real page (26,766 B, 2 magnet anchors) and one
    // "Access denied | 1337x.st used Cloudflare to restrict access" (7,356 B).
    // Eight details yield the same two magnets as two details, at 40 s instead of 0.25 s.
    private static final int MAX_DETAILS = 2;
    private static final long DETAIL_BUDGET_MS = 110_000L;
    private static final Pattern MAGNET_HASH = Pattern.compile("(?i)xt=urn:btih:([a-f0-9]{40})");
    private static final Pattern TORRENT_ID = Pattern.compile("/torrent/(\\d+)/");
    interface Fetcher { byte[] get(String url) throws IOException; }

    /** A solved browser session, so detail pages reuse one Cloudflare clearance. */
    public interface SessionPages {
        SolverBridge.Solved solve(String target) throws IOException;
        byte[] get(String session, String target) throws IOException;
        void close(String session);
    }

    /** Bridge-backed batch of already solved detail pages. */
    public interface DetailBatch {
        List<byte[]> get(List<String> urls) throws IOException;
    }

    private final Fetcher fetcher;
    private final Fetcher detailFetcher;
    private final SessionPages sessionPages;
    private final DetailBatch detailBatch;

    /** One call carrying the cleared search page and its detail pages. */
    public interface CfPages { SolverBridge.Cf1337Page get(String query, int page) throws IOException; }
    private final CfPages cfPages;
    private final String origin;
    private final int maxDetails;
    private final long detailBudgetMs;

    public OneThreeThreeSevenXSource() { this(SearchCore::get); }
    OneThreeThreeSevenXSource(Fetcher fetcher) { this(fetcher, fetcher, MAX_DETAILS, DETAIL_BUDGET_MS); }
    OneThreeThreeSevenXSource(Fetcher fetcher, Fetcher detailFetcher) { this(fetcher, detailFetcher, MAX_DETAILS, DETAIL_BUDGET_MS); }
    OneThreeThreeSevenXSource(Fetcher fetcher, int maxDetails, long detailBudgetMs) { this(fetcher, fetcher, null, null, maxDetails, detailBudgetMs); }
    OneThreeThreeSevenXSource(Fetcher fetcher, int maxDetails, long detailBudgetMs, String origin) {
        this(fetcher, fetcher, null, null, null, origin, maxDetails, detailBudgetMs);
    }
    OneThreeThreeSevenXSource(Fetcher fetcher, Fetcher detailFetcher, int maxDetails, long detailBudgetMs) {
        this(fetcher, detailFetcher, null, null, maxDetails, detailBudgetMs);
    }
    /** Prefer a named solver session for both the search page and its detail pages. */
    public OneThreeThreeSevenXSource(Fetcher fetcher, SessionPages pages) {
        this(fetcher, fetcher, pages, null, MAX_DETAILS, DETAIL_BUDGET_MS);
    }
    public static DetailBatch batchPages(SolverBridge bridge) {
        return bridge::getBatch;
    }
    public static OneThreeThreeSevenXSource withBatch(Fetcher fetcher, DetailBatch detailBatch) {
        return new OneThreeThreeSevenXSource(fetcher, fetcher, null, detailBatch, 8, 12_000L);
    }
    /** Current 1337x mirror served through the bridge's real browser session. */
    public static OneThreeThreeSevenXSource withBridgeFetcher(String bridge) {
        // 1337x.to / 1337x.st time out; the official x1337x.ws mirror serves
        // both search and detail pages with a real BTIH through the main
        // Scrapling session (verified 200 + 40-hex hash on device bridge).
        return new OneThreeThreeSevenXSource(url -> SolverBridge.getNoDns(bridge, url, 25000), 2, 25_000L,
            "https://x1337x.ws");
    }
    public static OneThreeThreeSevenXSource withCfState(String bridge) {
        return new OneThreeThreeSevenXSource(SearchCore::get, SearchCore::get, null, null,
            (query, page) -> SolverBridge.get1337xSolved(bridge, query, page), 8, 12_000L);
    }
    public static SessionPages sessionPages(SolverBridge bridge) {
        return new SessionPages() {
            @Override public SolverBridge.Solved solve(String target) throws IOException { return bridge.solvePage(target); }
            @Override public byte[] get(String session, String target) throws IOException { return bridge.getInSession(session, target); }
            @Override public void close(String session) { bridge.closeSession(session); }
        };
    }
    private OneThreeThreeSevenXSource(Fetcher searchFetcher, Fetcher detailFetcher, SessionPages sessionPages,
                                      DetailBatch detailBatch, int maxDetails, long detailBudgetMs) {
        this(searchFetcher, detailFetcher, sessionPages, detailBatch, null, maxDetails, detailBudgetMs);
    }
    private OneThreeThreeSevenXSource(Fetcher searchFetcher, Fetcher detailFetcher, SessionPages sessionPages,
                                      DetailBatch detailBatch, CfPages cfPages, int maxDetails, long detailBudgetMs) {
        this(searchFetcher, detailFetcher, sessionPages, detailBatch, cfPages, ORIGIN, maxDetails, detailBudgetMs);
    }
    private OneThreeThreeSevenXSource(Fetcher searchFetcher, Fetcher detailFetcher, SessionPages sessionPages,
                                      DetailBatch detailBatch, CfPages cfPages, String origin,
                                      int maxDetails, long detailBudgetMs) {
        this.fetcher = searchFetcher; this.detailFetcher = detailFetcher; this.sessionPages = sessionPages;
        this.detailBatch = detailBatch; this.cfPages = cfPages; this.origin = origin;
        this.maxDetails = maxDetails; this.detailBudgetMs = detailBudgetMs;
    }

    @Override public String id() { return "1337x"; }
    @Override public String label() { return LABEL; }
    @Override public int timeoutMs() { return detailBatch != null ? 12_000 : (sessionPages == null ? 120_000 : 420_000); }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = origin + "/search/" + SearchCore.encPathSegment(query.trim()) + "/" + page + "/";
        if (cfPages != null) {
            try {
                SolverBridge.Cf1337Page solved = cfPages.get(query.trim(), page);
                if (!solved.challenge && solved.status == 200 && solved.search != null && !solved.search.isEmpty()) {
                    Document cleared = Jsoup.parse(solved.search, url);
                    rejectChallenge(cleared);
                    List<String[]> targets = collectTargets(cleared);
                    LinkedHashMap<String, SearchCore.Result> clearedRows = new LinkedHashMap<>();
                    for (int i = 0; i < targets.size() && i < solved.details.size(); i++) {
                        SearchCore.Result result = parseDetail(targets.get(i),
                            new String(solved.details.get(i), StandardCharsets.UTF_8));
                        if (result == null) continue;
                        SearchCore.Result previous = clearedRows.putIfAbsent(result.key, result);
                        if (previous != null) previous.merge(result);
                    }
                    if (!clearedRows.isEmpty()) return new ArrayList<>(clearedRows.values());
                }
            } catch (IOException | RuntimeException failure) {
                if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
            }
        }
        if (detailBatch != null) {
            Document batchSearch = Jsoup.parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
            rejectChallenge(batchSearch);
            List<String[]> batchTargets = collectTargets(batchSearch);
            if (batchTargets.isEmpty()) return new ArrayList<>();
            List<String> detailUrls = new ArrayList<>();
            for (String[] target : batchTargets) detailUrls.add(target[1]);
            List<byte[]> bodies = detailBatch.get(detailUrls);
            LinkedHashMap<String, SearchCore.Result> batchRows = new LinkedHashMap<>();
            for (int i = 0; i < batchTargets.size() && i < bodies.size(); i++) {
                SearchCore.Result result = parseDetail(batchTargets.get(i), new String(bodies.get(i), StandardCharsets.UTF_8));
                if (result == null) continue;
                SearchCore.Result previous = batchRows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
            return new ArrayList<>(batchRows.values());
        }
        Document search;
        if (sessionPages != null) {
            // A solved browser can occasionally return the site's home page instead of the
            // keyword result. Rebuild the session once before falling back to plain HTTP.
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    SolverBridge.Solved solved = sessionPages.solve(url);
                    try {
                        search = Jsoup.parse(solved.body, url);
                        rejectChallenge(search);
                        if (search.select("a[href^=/torrent/]").isEmpty())
                            throw new IOException("1337x 求解结果未包含详情链接");
                        long solvedDeadline = System.currentTimeMillis() + detailBudgetMs;
                        List<SearchCore.Result> solvedRows = readDetails(search, url, solvedDeadline,
                            (target) -> sessionPages.get(solved.session, target));
                        if (!solvedRows.isEmpty()) return solvedRows;
                        // A reused Cloudflare session can serve one generic page for every
                        // detail URL. Solve those URLs in independent sessions before
                        // declaring the challenge route unusable.
                        List<SearchCore.Result> freshRows = readDetailsFresh(search, url, solvedDeadline);
                        if (!freshRows.isEmpty()) return freshRows;
                    } finally { sessionPages.close(solved.session); }
                } catch (IOException failure) {
                    if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                    // A solver outage must not hide a directly reachable mirror.
                }
            }
        }
        search = Jsoup.parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
        rejectChallenge(search);
        long deadline = System.currentTimeMillis() + detailBudgetMs;
        List<SearchCore.Result> plainRows = readDetails(search, url, deadline, detailFetcher::get);
        if (plainRows.isEmpty() && !collectTargets(search).isEmpty()) {
            throw new IOException("1337x 详情页未取得有效磁链");
        }
        return plainRows;
    }

    /** Retry detail pages with one fresh solver session each. */
    private List<SearchCore.Result> readDetailsFresh(Document search, String searchUrl, long deadline) {
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        List<String[]> targets = new ArrayList<>();
        for (Element tr : search.select("tr")) {
            if (targets.size() >= maxDetails || System.currentTimeMillis() >= deadline) break;
            if (Thread.currentThread().isInterrupted()) throw new java.lang.RuntimeException("cancelled");
            Element link = tr.selectFirst("a[href^=/torrent/]");
            if (link == null) continue;
            if (tr.selectFirst("a[href^=/sub/9/]") != null) continue;
            String title = link.text().trim();
            Matcher id = TORRENT_ID.matcher(link.attr("href"));
            if (title.isEmpty() || !id.find()) continue;
            Element seeds = tr.selectFirst(".coll-2");
            Element size = tr.selectFirst(".coll-4");
            targets.add(new String[] { title, origin + "/torrent/" + id.group(1) + "/-/",
                seeds == null ? "" : seeds.text(), size == null ? "" : size.ownText() });
        }
        if (targets.isEmpty()) return new ArrayList<>(rows.values());
        ExecutorService pool = ParallelFetch.scopedPool(Math.min(2, targets.size()));
        List<Future<String[]>> futures = new ArrayList<>();
        for (String[] target : targets) {
            futures.add(pool.submit(() -> {
                SolverBridge.Solved detail = sessionPages.solve(target[1]);
                try { return new String[] { target[0], detail.body, target[2], target[3] }; }
                finally { sessionPages.close(detail.session); }
            }));
        }
        try {
            for (Future<String[]> future : futures) {
                long remaining = Math.max(1L, deadline - System.currentTimeMillis());
                String[] solved;
                try { solved = future.get(remaining, TimeUnit.MILLISECONDS); }
                catch (TimeoutException | java.util.concurrent.ExecutionException ignored) { continue; }
                SearchCore.Result result = parseDetail(solved, solved[1]);
                if (result == null) continue;
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally { pool.shutdownNow(); }
        return new ArrayList<>(rows.values());
    }

    private List<String[]> collectTargets(Document search) {
        LinkedHashMap<String, String[]> unique = new LinkedHashMap<>();
        long deadline = System.currentTimeMillis() + detailBudgetMs;
        for (Element tr : search.select("tr")) {
            if (unique.size() >= maxDetails || System.currentTimeMillis() >= deadline) break;
            if (Thread.currentThread().isInterrupted()) throw new java.lang.RuntimeException("cancelled");
            Element link = tr.selectFirst("a[href^=/torrent/]");
            if (link == null || tr.selectFirst("a[href^=/sub/9/]") != null) continue;
            String title = link.text().trim();
            Matcher id = TORRENT_ID.matcher(link.attr("href"));
            if (title.isEmpty() || !id.find()) continue;
            Element seeds = tr.selectFirst(".coll-2");
            Element size = tr.selectFirst(".coll-4");
            String[] target = new String[] { title, origin + "/torrent/" + id.group(1) + "/-/",
                seeds == null ? "" : seeds.text(), size == null ? "" : size.ownText() };
            unique.putIfAbsent(target[1], target);
        }
        return new ArrayList<>(unique.values());
    }

    private static void rejectChallenge(Document search) throws IOException {
        String pageTitle = search.title().toLowerCase(Locale.ROOT);
        if (pageTitle.contains("just a moment") || pageTitle.contains("请稍候")) {
            throw new IOException("1337x 返回安全验证页");
        }
    }

    /** Search rows carry titles only; every magnet comes from its canonical detail page. */
    private List<SearchCore.Result> readDetails(Document search, String searchUrl, long deadline, Fetcher details) throws IOException {
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        List<String[]> targets = new ArrayList<>();
        for (Element tr : search.select("tr")) {
            if (targets.size() >= maxDetails || System.currentTimeMillis() >= deadline) break;
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element link = tr.selectFirst("a[href^=/torrent/]");
            if (link == null) continue;
            if (tr.selectFirst("a[href^=/sub/9/]") != null) continue;
            String title = link.text().trim();
            Matcher id = TORRENT_ID.matcher(link.attr("href"));
            if (title.isEmpty() || !id.find()) continue;
            Element seeds = tr.selectFirst(".coll-2");
            Element size = tr.selectFirst(".coll-4");
            targets.add(new String[] { title, origin + "/torrent/" + id.group(1) + "/-/",
                seeds == null ? "" : seeds.text(), size == null ? "" : size.ownText() });
        }
        if (targets.isEmpty()) return new ArrayList<SearchCore.Result>(rows.values());
        // The plain fetcher path uses separate ephemeral solves; run them concurrently so
        // one slow detail cannot hold the rest of the aggregation.
        ExecutorService pool = ParallelFetch.scopedPool(Math.min(3, Math.max(1, targets.size())));
        List<Future<String>> pages = new ArrayList<>();
        for (String[] target : targets) {
            String detail = target[1];
            pages.add(pool.submit(new Callable<String>() {
                @Override public String call() throws IOException {
                    return new String(details.get(detail), StandardCharsets.UTF_8);
                }
            }));
        }
        try {
            for (int i = 0; i < pages.size(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                String detailHtml;
                try { detailHtml = pages.get(i).get(Math.max(1L, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS); }
                catch (TimeoutException timeout) { continue; }
                catch (java.util.concurrent.ExecutionException failure) {
                    if (failure.getCause() instanceof IOException) continue;
                    throw new IOException("1337x 详情页读取失败", failure.getCause());
                }
                SearchCore.Result result = parseDetail(targets.get(i), detailHtml);
                if (result == null) continue;
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException("已取消");
        } finally { pool.shutdownNow(); }
        return new ArrayList<SearchCore.Result>(rows.values());
    }

    private static SearchCore.Result parseDetail(String[] target, String detailHtml) {
        Document pageDoc = Jsoup.parse(detailHtml, target[1]);
        Element magnet = pageDoc.selectFirst("a[href^=magnet:]");
        if (magnet == null) return null;
        Matcher m = MAGNET_HASH.matcher(magnet.attr("href"));
        if (!m.find()) return null;
        SearchCore.Result result;
        try {
            result = new SearchCore.Result(target[0], magnet.attr("href"), target[1],
                LABEL, "公开索引详情页 · 未测做种状态");
        } catch (IllegalArgumentException bad) {
            result = new SearchCore.Result(target[0],
                "magnet:?xt=urn:btih:" + m.group(1).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(target[0]),
                target[1], LABEL, "公开索引详情页 · 未测做种状态");
        }
        if (!target[2].isEmpty()) result.seeders = SearchCore.parseInt(target[2]);
        if (!target[3].isEmpty()) result.sizeBytes = SearchCore.parseSize(target[3]);
        return result;
    }
}

