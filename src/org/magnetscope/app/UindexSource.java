package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Public uIndex HTML search; the site form uses search= rather than q=. */
public final class UindexSource implements SearchCore.Source {
    private static final java.util.regex.Pattern PAT_HOISTED_1 = java.util.regex.Pattern.compile("(?s)\\[\\]\\((magnet:\\?xt=urn:btih:[^\\s\"]+)[^)]*\\)\\[([^\\]]+)\\]\\((https://uindex\\.org/details\\.php\\?id=\\d+)\\)([^\\n]*)");
    private static final java.util.regex.Pattern PAT_HOISTED_2 = java.util.regex.Pattern.compile("magnet:\\?xt=urn:btih:([a-fA-F0-9]{40})&dn=([^&\\s\"]+)");
    private static final java.util.regex.Pattern PAT_HOISTED_3 = java.util.regex.Pattern.compile("(\\d+(?:\\.\\d+)?)\\s+(second|minute|hour|day|week|month|year)s?\\s+ago");
    private static final String ORIGIN = "https://uindex.org";
    private static final String LABEL = "uIndex";
    private static final Pattern BTIH = Pattern.compile("(?i)[a-f0-9]{40}");
    private static final String[] JINA_ENDPOINTS = {
        "https://r.jinaai.cn/", "https://r.jina.ai/"
    };
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    private final boolean parallelFacets;
    /** Cleared bridge owns the real search page when healthy; falls back to fallbackSource only on bridge/challenge failure. */
    private final boolean skipFallback;
    private final UindexSource fallbackSource;

    // The outer source budget now starts when the task actually runs, so one UI
    // page can inspect every published facet while staying below that budget.
    private static final int MAX_FACETS_PER_PAGE = 24;
    private static final long FACET_BUDGET_MS = 90_000L;
    private SearchState active;
    public UindexSource() { this(SearchCore::get, true, false, null); }
    UindexSource(Fetcher fetcher) { this(fetcher, false, false, null); }
    UindexSource(Fetcher fetcher, boolean parallelFacets) { this(fetcher, parallelFacets, false, null); }
    private UindexSource(Fetcher fetcher, boolean parallelFacets, boolean skipFallback, UindexSource fallbackSource) {
        this.fetcher = fetcher;
        this.parallelFacets = parallelFacets;
        this.skipFallback = skipFallback;
        this.fallbackSource = fallbackSource;
    }


    /** Use the bridge's cleared uIndex browser session for every page, falling back to direct/Reader on bridge failure. */
    public static UindexSource withClearedSearch(String bridge) {
        return withClearedSearch(bridge, SearchCore::get);
    }

    public static UindexSource withClearedSearch(String bridge, Fetcher fallbackFetcher) {
        if (bridge == null || bridge.trim().isEmpty()) {
            return new UindexSource(fallbackFetcher != null ? fallbackFetcher : SearchCore::get, true);
        }
        UindexSource fb = new UindexSource(fallbackFetcher != null ? fallbackFetcher : SearchCore::get, true);
        // The dedicated uIndex command cold-solves in 40s while the ordinary
        // Scrapling request.get route already returns the real search page in
        // milliseconds. Use that verified path and keep the same fallback.
        return new UindexSource(url -> SolverBridge.getNoDns(bridge, url, 15000), false, true, fb);
    }
    @Override public String id() { return "uindex"; }
    @Override public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String base = ORIGIN + "/search.php?search=" + SearchCore.enc(query.trim()) + "&c=0";
        // The site's own pagination links use p=. The old page= parameter is
        // accepted but ignored, producing page one again with a 200 response.
        String url = page > 1 ? base + "&p=" + page : base;
        String legacyUrl = page > 1 ? base + "&page=" + page : null;
        IOException lastFailure = null;
        boolean sawCleanEmptyPage = false;
        for (String candidate : legacyUrl == null ? new String[]{url} : new String[]{url, legacyUrl}) {
            String body;
            try {
                body = new String(fetcher.get(candidate), StandardCharsets.UTF_8);
            } catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                lastFailure = failure;
                continue;
            }
            Document doc = org.jsoup.Jsoup.parse(body, candidate);
            if (!doc.select("table.sr-table tbody tr").isEmpty()) return parse(body, candidate);
            String title = doc.title().toLowerCase(Locale.ROOT);
            boolean challenge = SolverBridge.isChallenge(body) || title.contains("just a moment") || title.contains("\u8bf7\u7a0d\u5019");
            boolean isHomeOrTopFallback = !doc.select("table.hp-table").isEmpty()
                || !doc.select("td.top-col-rank").isEmpty()
                || !doc.select("td.c-rank").isEmpty();
            if (!challenge && !isHomeOrTopFallback && !body.trim().isEmpty() && title.contains("uindex")) {
                sawCleanEmptyPage = true;
            }
            lastFailure = challenge
                ? new IOException("uIndex \u8fd4\u56de\u5b89\u5168\u9a8c\u8bc1\u9875")
                : new IOException("uIndex \u641c\u7d22\u9875\u6ca1\u6709\u516c\u5f00\u7ed3\u679c\u8868");
            if (!challenge) break;
        }
        if (lastFailure == null) lastFailure = new IOException("uIndex \u641c\u7d22\u9875\u6ca1\u6709\u516c\u5f00\u7ed3\u679c\u8868");
        if (skipFallback) {
            if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled()) {
                throw new java.io.InterruptedIOException("\u5df2\u53d6\u6d88");
            }
            if (sawCleanEmptyPage) return new ArrayList<>();
            if (fallbackSource != null) {
                try {
                    return fallbackSource.search(query, page);
                } catch (IOException fbFailure) {
                    String msg = fbFailure.getMessage();
                    if (msg != null && msg.contains("\u516c\u5f00\u699c\u5355\u524d") && msg.contains("\u6ca1\u6709\u5339\u914d")) {
                        return new ArrayList<>();
                    }
                    throw fbFailure;
                }
            }
            throw lastFailure;
        }
        String title = lastFailure.getMessage() == null ? "" : lastFailure.getMessage().toLowerCase(Locale.ROOT);
        if (title.contains("\u5b89\u5168\u9a8c\u8bc1")) return fromPublicList(query.trim(), page, lastFailure);
        return afterSearchRefusal(query.trim(), page, url, lastFailure);
    }

    /** Official Jina Reader mirror first; the legacy host stays as a fallback. */
    private String viaTextProxy(String targetUrl) throws IOException {
        IOException last = null;
        for (String jina : JINA_ENDPOINTS) {
            if (!SearchCore.readerAvailable(jina)) continue;
            try {
                return new String(fetcher.get(jina + targetUrl), StandardCharsets.UTF_8);
            } catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                last = failure;
            }
        }
        throw last != null ? last : new IOException("正文代理不可用");
    }

    /** Use a text proxy that returns the already solved page; no browser session is transported. */
    private List<SearchCore.Result> afterSearchRefusal(String query, int page, String searchUrl, IOException cause) throws IOException {
        try {
            String text = viaTextProxy(searchUrl);
            List<SearchCore.Result> rows = parseTextProxy(text);
            if (!rows.isEmpty()) return rows;
        } catch (IOException proxyFailure) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
        }
        return fromPublicList(query, page, cause);
    }

    static List<SearchCore.Result> parseTextProxy(String text) throws IOException {
        if (text.toLowerCase(Locale.ROOT).contains("just a moment...")
            || text.toLowerCase(Locale.ROOT).contains("please make sure you are authorized")) {
            throw new IOException("正文代理返回验证页");
        }
        java.util.regex.Pattern row = PAT_HOISTED_1;
        java.util.regex.Matcher matcher = row.matcher(text);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        while (matcher.find()) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            String magnet = matcher.group(1);
            java.util.regex.Matcher hash = BTIH.matcher(magnet);
            String title = matcher.group(2).trim();
            if (!hash.find() || title.isEmpty()) continue;
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(title, magnet, matcher.group(3), LABEL,
                    "uIndex 正文代理读取站方已公开的结果页 · 未测做种状态");
            } catch (IllegalArgumentException bad) {
                result = new SearchCore.Result(title,
                    "magnet:?xt=urn:btih:" + hash.group().toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
                    matcher.group(3), LABEL, "uIndex 正文代理读取站方已公开的结果页 · 未测做种状态");
            }
            result.sizeBytes = SearchCore.parseSize(matcher.group(4));
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        {
            // Public top-list rows expose the title only in the magnet's dn parameter.
            java.util.regex.Pattern top = PAT_HOISTED_2;
            java.util.regex.Matcher topRows = top.matcher(text);
            while (topRows.find()) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                String hash = topRows.group(1).toLowerCase(Locale.ROOT);
                String title;
                try {
                    title = SearchCore.decode(topRows.group(2)).replace('_', ' ').trim();
                } catch (IllegalArgumentException badDn) {
                    title = topRows.group(2).replace('_', ' ').trim();
                }
                if (title.isEmpty()) continue;
                SearchCore.Result result = new SearchCore.Result(title,
                    "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title), ORIGIN + "/", LABEL,
                    "uIndex 正文代理读取公开榜单 · 未测做种状态");
                rows.putIfAbsent(result.key, result);
            }
        }
        if (rows.isEmpty()) throw new IOException("正文代理没有返回可验证的 uIndex 结果");
        return new ArrayList<>(rows.values());
    }

    /**
     * uIndex has no public keyword endpoint. The site publishes a top list whose
     * rows carry the magnet inline, so the query is matched locally. The public
     * qBittorrent client uses page= for keyword paging; p= is retained only as a
     * legacy fallback. Time and category facets are the
     * real way to reach distinct rows. Every entry below returned HTTP 200 with
     * real inline BTIH and no challenge in the live 56-combination matrix recorded
     * in a047-uindex-pagination; category 6 is the site's adult-only facet and is
     * excluded, and empty time/category combinations are excluded as well.
     */
    private static final String[] TOP_FACETS = {
        "t=7d&c=0", "t=30d&c=0", "t=all&c=0", "t=24h&c=0",
        "t=all&c=1", "t=all&c=2", "t=all&c=3", "t=all&c=4",
        "t=all&c=5", "t=all&c=7", "t=all&c=8", "t=1y&c=8",
        "t=24h&c=1", "t=24h&c=2", "t=24h&c=3", "t=24h&c=4", "t=24h&c=5", "t=24h&c=7",
        "t=7d&c=1", "t=7d&c=2", "t=7d&c=3", "t=7d&c=4", "t=7d&c=5", "t=7d&c=7",
        "t=30d&c=1", "t=30d&c=2", "t=30d&c=3", "t=30d&c=4", "t=30d&c=5", "t=30d&c=7",
        "t=3m&c=0", "t=3m&c=1", "t=3m&c=2", "t=3m&c=3", "t=3m&c=4", "t=3m&c=5", "t=3m&c=7",
        "t=6m&c=0", "t=6m&c=1", "t=6m&c=2", "t=6m&c=3", "t=6m&c=4", "t=6m&c=5", "t=6m&c=7",
        "t=1y&c=0", "t=1y&c=1", "t=1y&c=2", "t=1y&c=3", "t=1y&c=4", "t=1y&c=5", "t=1y&c=7"
    };

    /**
     * A keyword can be absent from several top-list facets. Keep a per-query facet
     * cursor so one UI page advances until it finds a facet with matching rows,
     * instead of failing on the first facet and making later facets unreachable.
     */
    /**
     * A keyword can be absent from several top-list facets. Keep a per-query facet
     * cursor so one UI page advances until it finds a facet with matching rows,
     * instead of failing on the first facet and making later facets unreachable.
     * The production client fetches a small window of facets concurrently so a
     * late facet stays inside the outer 120s source budget under aggregation.
     */
    private List<SearchCore.Result> fromPublicList(String query, int page, IOException cause) throws IOException {
        String normalized = query.toLowerCase(Locale.ROOT).trim();
        int start;
        synchronized (this) {
            if (page == 1 || active == null || !active.query.equals(normalized)) {
                active = new SearchState(normalized, Math.max(0, page - 1));
            }
            start = active.nextFacet;
        }
        if (start >= TOP_FACETS.length) return new ArrayList<>();
        long deadline = System.currentTimeMillis() + FACET_BUDGET_MS;
        String[] words = normalized.split("\\s+");
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        int tried = 0;
        int validFacets = 0;
        IOException firstFacetFailure = null;
        java.util.concurrent.ExecutorService pool = parallelFacets
            ? ParallelFetch.scopedPool(6) : null;
        List<java.util.concurrent.Future<FacetPage>> pending = new ArrayList<>();
        try {
            int limit = Math.min(TOP_FACETS.length, start + MAX_FACETS_PER_PAGE);
            for (int i = start; i < limit; i++) {
                final int index = i;
                java.util.concurrent.Callable<FacetPage> job = () -> loadFacet(TOP_FACETS[index]);
                if (pool == null) {
                    pending.add(new java.util.concurrent.Future<FacetPage>() {
                        public FacetPage get() { try { return job.call(); } catch (Exception e) { return new FacetPage(new IOException(String.valueOf(e))); } }
                        public FacetPage get(long t, java.util.concurrent.TimeUnit u) { return get(); }
                        public boolean cancel(boolean b) { return false; }
                        public boolean isCancelled() { return false; }
                        public boolean isDone() { return true; }
                    });
                } else pending.add(pool.submit(job));
            }
            for (int i = start; i < limit; i++, tried++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("\u5df2\u53d6\u6d88");
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) break;
                FacetPage facet;
                try {
                    facet = pending.get(i - start).get(remaining, java.util.concurrent.TimeUnit.MILLISECONDS);
                } catch (java.util.concurrent.TimeoutException e) {
                    break;
                } catch (java.util.concurrent.ExecutionException e) {
                    facet = new FacetPage(new IOException(String.valueOf(e.getCause())));
                }
                synchronized (this) { active.nextFacet = i + 1; }
                if (facet.failure != null || facet.candidates == null) {
                    if (firstFacetFailure == null && facet.failure != null) firstFacetFailure = facet.failure;
                    continue;
                }
                validFacets++;
                for (SearchCore.Result candidate : facet.candidates) {
                    String lower = candidate.title.toLowerCase(Locale.ROOT);
                    boolean match = true;
                    for (String word : words) if (!word.isEmpty() && !lower.contains(word)) match = false;
                    if (!match) continue;
                    SearchCore.Result previous = rows.putIfAbsent(candidate.key, candidate);
                    if (previous != null) previous.merge(candidate);
                }
                if (!rows.isEmpty()) return new ArrayList<>(rows.values());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException("\u5df2\u53d6\u6d88");
        } finally {
            if (pool != null) pool.shutdownNow();
        }
        if (validFacets == 0) {
            throw firstFacetFailure != null ? firstFacetFailure : (cause != null ? cause : new IOException("uIndex \u516c\u5f00\u699c\u5355\u4e0d\u53ef\u7528"));
        }
        throw new IOException("uIndex \u516c\u5f00\u699c\u5355\u524d " + tried + " \u4e2a\u5206\u533a\u6ca1\u6709\u5339\u914d\u300c" + query + "\u300d\u7684\u6761\u76ee");
    }

    private FacetPage loadFacet(String facet) {
        String topUrl = ORIGIN + "/top.php?" + facet;
        try {
            String top = new String(fetcher.get(topUrl), StandardCharsets.UTF_8);
            Document doc = org.jsoup.Jsoup.parse(top, topUrl);
            String title = doc.title().toLowerCase(Locale.ROOT);
            if (title.contains("just a moment") || title.contains("\u8bf7\u7a0d\u5019"))
                return new FacetPage(new IOException("uIndex \u8fd4\u56de\u5b89\u5168\u9a8c\u8bc1\u9875"));
            List<SearchCore.Result> candidates = parseTopList(top, topUrl);
            if (candidates.isEmpty()) {
                String text = viaTextProxy(topUrl);
                candidates.addAll(parseTextProxy(text));
                for (SearchCore.Result row : candidates) row.note =
                    "uIndex \u516c\u5f00\u699c\u5355\u6b63\u6587\u4ee3\u7406\u672c\u5730\u5173\u952e\u8bcd\u8fc7\u6ee4\uff08\u641c\u7d22\u9875\u672a\u5f00\u653e\uff09\u00b7 \u672a\u6d4b\u505a\u79cd\u72b6\u6001";
            }
            return new FacetPage(candidates);
        } catch (IOException failure) {
            if (Thread.currentThread().isInterrupted()) return new FacetPage(new java.io.InterruptedIOException("\u5df2\u53d6\u6d88"));
            try {
                String text = viaTextProxy(topUrl);
                List<SearchCore.Result> rows = parseTextProxy(text);
                for (SearchCore.Result row : rows) row.note =
                    "uIndex \u516c\u5f00\u699c\u5355\u6b63\u6587\u4ee3\u7406\u672c\u5730\u5173\u952e\u8bcd\u8fc7\u6ee4\uff08\u641c\u7d22\u9875\u672a\u5f00\u653e\uff09\u00b7 \u672a\u6d4b\u505a\u79cd\u72b6\u6001";
                return new FacetPage(rows);
            } catch (IOException ignored) {
                if (Thread.currentThread().isInterrupted()) return new FacetPage(new java.io.InterruptedIOException("\u5df2\u53d6\u6d88"));
                return new FacetPage(failure);
            }
        }
    }

    private static final class FacetPage {
        final List<SearchCore.Result> candidates;
        final IOException failure;
        FacetPage(List<SearchCore.Result> candidates) { this.candidates = candidates; this.failure = null; }
        FacetPage(IOException failure) { this.candidates = null; this.failure = failure; }
    }

    private static final class SearchState {
        final String query;
        int nextFacet;
        SearchState(String query, int nextFacet) { this.query = query; this.nextFacet = nextFacet; }
    }


    /** Parse both the current top.php DOM and the older home-page table. */
    static List<SearchCore.Result> parseTopList(String body, String requestUrl) throws IOException {
        Document doc = org.jsoup.Jsoup.parse(body, requestUrl);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (Element rankCell : doc.select("td.top-col-rank, td.c-rank")) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element tr = rankCell.parent();
            if (tr == null) continue;
            Element magnet = tr.selectFirst("a.sr-magnet[href^=magnet:], a.uk-mag[href^=magnet:]");
            Element titleEl = tr.selectFirst("a.sr-torrent-link, a.uk-link");
            if (magnet == null || titleEl == null) continue;
            Element category = tr.selectFirst(".sr-cat-badge, .uk-cat");
            if (category != null && category.text().toUpperCase(Locale.ROOT).contains("XXX")) continue;
            String name = titleEl.text().trim();
            if (name.isEmpty()) continue;
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(name, magnet.attr("href"),
                    titleEl.hasAttr("href") ? titleEl.absUrl("href") : requestUrl, LABEL,
                    "uIndex 公开榜单本地关键词过滤（搜索页未开放）· 未测做种状态");
            } catch (IllegalArgumentException bad) {
                Matcher hm = BTIH.matcher(magnet.attr("href"));
                if (!hm.find()) continue;
                result = new SearchCore.Result(name, "magnet:?xt=urn:btih:" + hm.group().toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(name),
                    titleEl.hasAttr("href") ? titleEl.absUrl("href") : requestUrl, LABEL,
                    "uIndex 公开榜单本地关键词过滤（搜索页未开放）· 未测做种状态");
            }
            Element size = tr.selectFirst("td.sr-col-size, td.c-size");
            if (size != null) result.sizeBytes = SearchCore.parseSize(size.text());
            Element seeds = tr.selectFirst("span.sr-seed, span.uk-s, td.c-seed");
            if (seeds != null) result.seeders = SearchCore.parseInt(seeds.text().replace(",", ""));
            Element timeEl = tr.selectFirst("td.c-age time[datetime]");
            if (timeEl != null && timeEl.attr("datetime").length() >= 10) {
                result.dateMs = SearchCore.parseDateIso(timeEl.attr("datetime").substring(0, 10));
            } else {
                Element uploaded = tr.selectFirst("td.sr-col-uploaded, td.c-age");
                if (uploaded != null) result.dateMs = relativeAge(uploaded.attr("title").isEmpty() ? uploaded.text() : uploaded.attr("title"));
            }
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        for (Element tr : doc.select("table.hp-table tbody tr")) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element magnet = tr.selectFirst("a.hp-dl[href^=magnet:]");
            Element titleEl = tr.selectFirst("a[href^=/details.php]");
            if (magnet == null || titleEl == null) continue;
            String name = titleEl.text().trim();
            Matcher hm = BTIH.matcher(magnet.attr("href"));
            if (name.isEmpty() || !hm.find()) continue;
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(name, magnet.attr("href"),
                    titleEl.absUrl("href"), LABEL,
                    "uIndex 公开榜单本地关键词过滤（搜索页未开放）· 未测做种状态");
            } catch (IllegalArgumentException bad) {
                result = new SearchCore.Result(name, "magnet:?xt=urn:btih:" + hm.group().toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(name),
                    titleEl.absUrl("href"), LABEL,
                    "uIndex 公开榜单本地关键词过滤（搜索页未开放）· 未测做种状态");
            }
            Element size = tr.selectFirst("td.hp-td-size");
            if (size != null) result.sizeBytes = SearchCore.parseSize(size.text());
            Element seeds = tr.selectFirst("span.hp-seed-pill");
            if (seeds != null) result.seeders = SearchCore.parseInt(seeds.text());
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(rows.values());
    }

    private static long relativeAge(String text) {
        java.util.regex.Matcher m = PAT_HOISTED_3.matcher(text);
        if (!m.find()) return -1;
        double amount;
        try { amount = Double.parseDouble(m.group(1)); } catch (NumberFormatException e) { return -1; }
        long unit;
        switch (m.group(2)) {
            case "second": unit = 1000L; break;
            case "minute": unit = 60_000L; break;
            case "hour": unit = 3_600_000L; break;
            case "day": unit = 86_400_000L; break;
            case "week": unit = 604_800_000L; break;
            case "month": unit = 2_592_000_000L; break;
            case "year": unit = 31_536_000_000L; break;
            default: return -1;
        }
        return System.currentTimeMillis() - (long) (amount * unit);
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        Document doc = org.jsoup.Jsoup.parse(body, requestUrl);
        String title = doc.title().toLowerCase(Locale.ROOT);
        if (title.contains("just a moment") || title.contains("请稍候")) {
            throw new IOException("uIndex 返回安全验证页");
        }
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (Element tr : doc.select("table.sr-table tbody tr")) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element magnet = tr.selectFirst("a.sr-magnet[href^=magnet:]");
            Element titleEl = tr.selectFirst("a.sr-torrent-link");
            if (magnet == null || titleEl == null) continue;
            Element category = tr.selectFirst(".sr-cat-badge");
            if (category != null && category.text().toUpperCase(Locale.ROOT).contains("XXX")) continue;
            String href = magnet.attr("href");
            java.util.regex.Matcher m = BTIH.matcher(href);
            if (!m.find()) continue;
            String name = titleEl.text().trim();
            if (name.isEmpty()) continue;
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(name, href,
                    titleEl.hasAttr("href") ? titleEl.absUrl("href") : requestUrl,
                    LABEL, "公开索引页直接提供磁链 · 未测做种状态");
            } catch (IllegalArgumentException bad) {
                result = new SearchCore.Result(name, "magnet:?xt=urn:btih:" + m.group().toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(name),
                    titleEl.hasAttr("href") ? titleEl.absUrl("href") : requestUrl,
                    LABEL, "公开索引页直接提供磁链 · 未测做种状态");
            }
            Element size = tr.selectFirst(".sr-col-size");
            if (size != null) result.sizeBytes = SearchCore.parseSize(size.text());
            Element seeds = tr.selectFirst(".sr-seed");
            if (seeds != null) result.seeders = SearchCore.parseInt(seeds.text());
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(rows.values());
    }
}
