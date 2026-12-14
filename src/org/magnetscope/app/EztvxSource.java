package org.magnetscope.app;

import java.io.IOException;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * EZTV through its documented public API. The site search page is behind a browser
 * challenge, so a title is first resolved to IMDb ids using IMDb's public suggestion
 * endpoint, then those ids are queried against EZTV's JSON API. Series candidates are
 * preferred because EZTV indexes television releases.
 */
public final class EztvxSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("(?is)<pre[^>]*>(.*?)</pre>");
    private static final String SUGGEST = "https://v2.sg.media-imdb.com/suggestion/%s/%s.json";
    private static final String API = "https://eztv.yt/api/get-torrents?imdb_id=%s&limit=20&page=%d";
    private static final String LATEST = "https://eztv.yt/api/get-torrents?limit=20&page=%d";
    /** Jackett's current public EZTV mirrors; each exposes the same solved site search. */
    private static final String[] SEARCH_MIRRORS = {
        "https://eztvx.to/search/", "https://eztv.wf/search/", "https://eztv.tf/search/",
        "https://eztv1.xyz/search/", "https://eztv.yt/search/"
    };
    private static final String[] PAGE_ORIGINS = {
        "https://eztvx.to", "https://eztv.wf", "https://eztv.tf", "https://eztv1.xyz", "https://eztv.yt"
    };
    private static final String[] ALL_EP_ORIGINS = {
        "https://eztv.wf", "https://eztv.tf", "https://eztv1.xyz", "https://eztv.yt", "https://eztvx.to"
    };
    private static final String LABEL = "EZTVx";
    private static final int MAX_IDS = 6;
    private static final int MAX_SEARCH_DETAILS = 5;
    private static final long SEARCH_DETAIL_BUDGET_MS = 90_000L;
    private static final Pattern HASH = Pattern.compile("(?i)^[a-f0-9]{40}$");
    private static final Pattern IMDB_ID = Pattern.compile("(?i)^tt([0-9]{1,9})$");

    interface Fetcher { byte[] get(String url) throws IOException; }
    interface BatchFetcher { List<byte[]> get(List<String> urls) throws IOException; }
    /** Bridge-side magnet extraction keeps multi-megabyte detail pages off the device link. */
    interface MagnetBatch { List<SolverBridge.MagnetHit> get(List<String> urls) throws IOException; }

    /** The site's own client definition sends these ordinary display cookies. */
    public static final java.util.Map<String, String> SEARCH_COOKIES;
    static {
        java.util.Map<String, String> values = new java.util.LinkedHashMap<>();
        values.put("sort_no", "100");
        values.put("q_filter", "all");
        values.put("q_filter_web", "on");
        values.put("q_filter_reality", "on");
        values.put("q_filter_x265", "on");
        values.put("layout", "def_wlinks");
        SEARCH_COOKIES = java.util.Collections.unmodifiableMap(values);
    }

    private final Fetcher fetcher;
    private final Fetcher pages;
    private final Fetcher mirrors;
    private final BatchFetcher detailBatch;
    private final MagnetBatch magnetBatch;
    /** Keyword whose solved site index was already read in this search session. */
    private volatile String solvedSiteKeyword = "";
    /** The app's solved site page is challenge-bound; prefer the public API before it. */
    private boolean apiFirst = false;

    public EztvxSource() { this(SearchCore::get); }
    EztvxSource(Fetcher fetcher) { this(fetcher, null, null, null, null); }
    EztvxSource(Fetcher fetcher, Fetcher pages) { this(fetcher, pages, null, null, null); }
    EztvxSource(Fetcher fetcher, Fetcher pages, Fetcher mirrors) { this(fetcher, pages, mirrors, null, null); }
    EztvxSource(Fetcher fetcher, Fetcher pages, Fetcher mirrors, BatchFetcher detailBatch) {
        this(fetcher, pages, mirrors, detailBatch, null);
    }
    EztvxSource(Fetcher fetcher, Fetcher pages, Fetcher mirrors, BatchFetcher detailBatch, MagnetBatch magnetBatch) {
        this.fetcher = fetcher;
        this.pages = pages;
        this.mirrors = mirrors;
        this.detailBatch = detailBatch;
        this.magnetBatch = magnetBatch;
    }


    /** Prefer the cleared site search page with its magnet links already expanded. */
    public static EztvxSource withClearedSearch(Fetcher fetcher, String bridge) {
        if (bridge == null || bridge.trim().isEmpty()) return new EztvxSource(fetcher);
        Fetcher pages = url -> SolverBridge.getEztvCleared(bridge, url);
        return new EztvxSource(fetcher, pages);
    }
    /** Add the site search page as a fallback for an API that does not filter by keyword. */
    public static EztvxSource withSearchPage(Fetcher fetcher, String bridge) {
        if (bridge == null || bridge.trim().isEmpty()) return new EztvxSource(fetcher);
        SolverBridge solver = new SolverBridge(bridge);
        Fetcher pages = url -> solver.get(url, SEARCH_COOKIES);
        Fetcher mirrors = url -> solver.get(url, SEARCH_COOKIES);
        BatchFetcher details = solver::getBatch;
        MagnetBatch magnets = urls -> SolverBridge.getMagnets(bridge, urls, 9000L);
        EztvxSource configured = new EztvxSource(fetcher, pages, mirrors, details, magnets);
        configured.apiFirst = true;
        return configured;
    }
    @Override public String id() { return "eztvx"; }
    @Override public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null) throw new IllegalArgumentException("搜索词不能为空");
        String keyword = query.trim();
        if (keyword.equalsIgnoreCase("eztv:latest") || keyword.equalsIgnoreCase("eztv latest") || keyword.isEmpty()) return latest(page);
        IOException pageFailure = null;
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        // When a solved site page is available it is the real keyword index. The
        // public API no longer filters by keyword, so prefer the site page and skip
        // the IMDb candidate round entirely on a successful hit.
        if (pages != null && page > 1) {
            // Live 2026-11-24 probes of the solved site keyword index: ?page=2 and
            // ?p=2 return the same 200 rows as page 1, and /search/<kw>/2 returns
            // zero rows. The site has no search pagination. Once page 1 was served
            // by that index, end later rounds at once instead of falling through
            // to the global API, which ignores the keyword and burns the budget.
            if (keyword.equalsIgnoreCase(solvedSiteKeyword)) return new ArrayList<>();
            String siteUrl = PAGE_ORIGINS[0] + "/search/" + SearchCore.enc(keyword);
            String sitePage;
            try {
                sitePage = new String(pages.get(siteUrl), StandardCharsets.UTF_8);
            } catch (IOException transport) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                // A bridge transport failure cannot create another page; report an
                // honest end of results instead of a source failure on page two.
                return new ArrayList<>();
            }
            if (SolverBridge.isChallenge(sitePage)) {
                throw new IOException("EZTVx 站点搜索页仍是挑战页，无法确认第二页");
            }
            solvedSiteKeyword = keyword;
            return new ArrayList<>();
        }
        List<String> apiIds = new ArrayList<>();
        IOException apiFailure = null;
        if (apiFirst) {
            try { apiIds = resolve(keyword); }
            catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                apiFailure = failure;
            }
        }
        if (apiFirst && !apiIds.isEmpty()) {
            try {
                List<SearchCore.Result> apiRows = apiRows(apiIds, keyword, page);
                if (!apiRows.isEmpty()) return apiRows;
            } catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                apiFailure = failure;
            }
        }
        if (mirrors != null && detailBatch != null && page == 1) {
            // One bridge round trip can solve a search page and its bounded detail
            // set. This keeps a wide keyword inside the 9 s per-source budget.
            boolean[] solvedEmpty = {false};
            List<SearchCore.Result> combined = combinedBatchSearch(detailBatch, magnetBatch, keyword, solvedEmpty);
            if (!combined.isEmpty()) return combined;
            if (solvedEmpty[0]) {
                solvedSiteKeyword = keyword;
                return new ArrayList<>();
            }
        }
        if (pages != null && page == 1) {
            // Try the same fast mirrors in order before the canonical host: a fresh
            // Cloudflare challenge on eztv.yt can consume the whole 9 s budget.
            for (String origin : PAGE_ORIGINS) {
                String searchUrl = origin + "/search/" + SearchCore.enc(keyword);
                try {
                    String html = new String(pages.get(searchUrl), StandardCharsets.UTF_8);
                    if (SolverBridge.isChallenge(html)) continue;
                    rows.putAll(searchPage(html, searchUrl));
                    solvedSiteKeyword = keyword;
                    if (rows.isEmpty()) rows.putAll(searchDetails(pages, detailBatch, html, searchUrl));
                    if (!rows.isEmpty()) return new ArrayList<>(rows.values());
                    String lowerHtml = html.toLowerCase(Locale.ROOT);
                    if (html.length() > 2000 && lowerHtml.contains("<title") && lowerHtml.contains("eztv")) {
                        return new ArrayList<>();
                    }
                } catch (IOException failure) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                    pageFailure = failure;
                }
            }
        }
        if (rows.isEmpty() && mirrors != null && page == 1) {
            try {
                List<SearchCore.Result> mirrored = mirrorRows(mirrors, detailBatch, keyword);
                if (!mirrored.isEmpty()) return new ArrayList<>(mirrored);
            } catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                pageFailure = failure;
            }
        }
        if (!apiFirst && rows.isEmpty()) {
            List<String> legacyIds = new ArrayList<>();
            try { legacyIds = resolve(keyword); }
            catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                apiFailure = failure;
            }
            if (!legacyIds.isEmpty()) {
                try {
                    for (SearchCore.Result row : apiRows(legacyIds, keyword, page)) {
                        SearchCore.Result previous = rows.putIfAbsent(row.key, row);
                        if (previous != null) previous.merge(row);
                    }
                } catch (IOException failure) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                    apiFailure = failure;
                }
            }
        }
        if (rows.isEmpty() && apiFailure != null) throw apiFailure;
        return new ArrayList<>(rows.values());
    }

    private List<SearchCore.Result> apiRows(List<String> ids, String keyword, int page) throws IOException {
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        IOException lastFailure = null;
        // One API request per IMDb candidate. Each goes through the same browser
        // bridge, so fetching them serially spends the source budget before a
        // keyword search can finish. Keep the candidate order and dedup behaviour.
        ExecutorService apiPool = ParallelFetch.scopedPool(Math.min(4, Math.max(1, ids.size())));
        List<Future<String>> apiBodies = new ArrayList<>();
        for (String id : ids) {
            final String candidate = id;
            apiBodies.add(apiPool.submit(new Callable<String>() {
                @Override public String call() throws IOException {
                    String url = String.format(Locale.ROOT, API, candidate, page);
                    return new String(fetcher.get(url), StandardCharsets.UTF_8);
                }
            }));
        }
        try {
            for (int index = 0; index < ids.size(); index++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                String id = ids.get(index);
                try {
                    String body;
                    try { body = jsonBody(apiBodies.get(index).get(90L, TimeUnit.SECONDS)); }
                    catch (TimeoutException timeout) { throw new IOException("EZTV API 请求超时", timeout); }
                    catch (java.util.concurrent.ExecutionException failure) {
                        if (failure.getCause() instanceof IOException) throw (IOException) failure.getCause();
                        throw new IOException("EZTV API 请求失败", failure.getCause());
                    }
                    JSONObject data;
                    try { data = new JSONObject(body); }
                    catch (org.json.JSONException e) { throw new IOException("EZTV API 返回格式无法识别", e); }
                    String echoed = data.optString("imdb_id", "");
                    if (!echoed.isEmpty() && !echoed.equals(id)) {
                        throw new IOException("EZTV API 未按请求的 IMDb 标识过滤结果");
                    }
                    // Some responses omit the echo, so keep the local title guard for
                    // those: an unrelated latest release must never be a keyword hit.
                    boolean serverFiltered = !echoed.isEmpty();
                    JSONArray items = data.optJSONArray("torrents");
                    if (items == null) {
                        if (data.optInt("torrents_count", -1) == 0) continue;
                        throw new IOException("EZTV API 缺少 torrents 列表");
                    }
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject item = items.optJSONObject(i);
                        if (item == null) continue;
                        String hash = item.optString("hash", "");
                        String magnet = item.optString("magnet_url", "");
                        String lowerHash = hash.toLowerCase(Locale.ROOT);
                        if (!HASH.matcher(hash).matches() || !magnet.toLowerCase(Locale.ROOT).contains("xt=urn:btih:" + lowerHash)) continue;
                        String title = item.optString("title", "").trim();
                        if (title.isEmpty()) title = item.optString("filename", "").trim();
                        if (title.isEmpty()) continue;
                        if (!serverFiltered && !matchesKeyword(title, keyword)) continue;
                        String sourceUrl = "https://eztv.yt/api/get-torrents?imdb_id=" + id;
                        SearchCore.Result result;
                        try {
                            result = new SearchCore.Result(title, magnet, sourceUrl, LABEL,
                                "EZTV 官方公开 API · 未测做种状态");
                        } catch (IllegalArgumentException bad) {
                            result = new SearchCore.Result(title,
                                "magnet:?xt=urn:btih:" + hash.toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
                                sourceUrl, LABEL, "EZTV 官方公开 API · 未测做种状态");
                        }
                        long size = item.optLong("size_bytes", -1);
                        if (size > 0) result.sizeBytes = size;
                        int seeds = item.optInt("seeds", -1);
                        if (seeds >= 0) result.seeders = seeds;
                        long released = item.optLong("date_released_unix", -1);
                        if (released > 0) result.dateMs = released * 1000L;
                        SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                        if (previous != null) previous.merge(result);
                    }
                } catch (IOException failure) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                    lastFailure = failure;
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException("已取消");
        } finally {
            apiPool.shutdownNow();
        }
        if (rows.isEmpty() && lastFailure != null) throw lastFailure;
        return new ArrayList<>(rows.values());
    }

    /** Match the public client definition: drop season tags, ampersands and old hyphens. */
    static String searchSlug(String keyword) {
        String value = keyword.trim().replaceAll("(?i)\\bS\\d{2,3}\\b", "").trim();
        value = value.replace("&", "");
        value = value.replaceAll("\\s+", "-");
        return SearchCore.enc(value);
    }

    /** One keyword page from the current public mirrors. Failures move to the next mirror. */
    /** Solve the search page and a bounded detail set in one bridge batch. */
    static List<SearchCore.Result> combinedBatchSearch(BatchFetcher batch, MagnetBatch magnets, String keyword) {
        return combinedBatchSearch(batch, magnets, keyword, null);
    }

    static List<SearchCore.Result> combinedBatchSearch(BatchFetcher batch, MagnetBatch magnets, String keyword, boolean[] solvedEmptyOut) {
        if (batch == null) return new ArrayList<>();
        String slug = searchSlug(keyword);
        if (slug.isEmpty()) return new ArrayList<>();
        for (String origin : SEARCH_MIRRORS) {
            String pageUrl = origin + slug;
            // The site exposes BTIH only after its own "Show links" POST. Let a
            // solved browser session submit that form and return the real rows
            // before spending time fetching and expanding detail pages separately.
            if (magnets != null) {
                try {
                    List<SolverBridge.MagnetHit> shown = magnets.get(java.util.Collections.singletonList(pageUrl));
                    LinkedHashMap<String, SearchCore.Result> shownRows = new LinkedHashMap<>();
                    if (shown != null) {
                        for (SolverBridge.MagnetHit hit : shown) {
                            String title = hit.title == null ? "" : hit.title.trim();
                            if (title.isEmpty() || hit.magnet == null || !matchesKeyword(title, keyword)) continue;
                            SearchCore.Result row;
                            try {
                                row = new SearchCore.Result(title, hit.magnet, pageUrl, LABEL,
                                    "EZTV 站点 Show links · 未测做种状态");
                            } catch (IllegalArgumentException bad) { continue; }
                            SearchCore.Result previous = shownRows.putIfAbsent(row.key, row);
                            if (previous != null) previous.merge(row);
                        }
                    }
                    if (!shownRows.isEmpty()) return new ArrayList<>(shownRows.values());
                } catch (IOException failure) {
                    System.err.println("[MagnetScopeEztv] shown failure " + failure);
                    if (Thread.currentThread().isInterrupted()) return new ArrayList<>();
                }
            }
            String html = "";
            try {
                List<byte[]> first = batch.get(java.util.Collections.singletonList(pageUrl));
                if (first == null || first.isEmpty()) continue;
                html = new String(first.get(0), StandardCharsets.UTF_8);
                if (SolverBridge.isChallenge(html)) continue;
                List<String> targets = new ArrayList<>();
                System.err.println("[MagnetScopeEztv] html=" + html.length() + " url=" + pageUrl);
                Document doc = Jsoup.parse(html, pageUrl);
                for (Element link : doc.select("a[href^=/ep/]")) {
                    if (targets.size() >= MAX_SEARCH_DETAILS) break;
                    if (link.hasClass("epinfo")) {
                        String epTitle = link.text().replace('\u00a0', ' ').trim();
                        if (epTitle.length() >= 8 && !matchesKeyword(epTitle, keyword)) continue;
                    }
                    String url = link.absUrl("href");
                    boolean known = false;
                    for (String ep : ALL_EP_ORIGINS) if (url.startsWith(ep + "/ep/")) { known = true; break; }
                    if (known) targets.add(url);
                }
                List<SearchCore.Result> rows = new ArrayList<>();
                Map<String, SearchCore.Result> inline = searchPage(html, pageUrl);
                for (SearchCore.Result row : inline.values()) {
                    if (matchesKeyword(row.title, keyword)) { row.note = "EZTV mirror · seed status untested"; rows.add(row); }
                }
                System.err.println("[MagnetScopeEztv] targets=" + targets.size() + " inline=" + rows.size());
                if (targets.isEmpty()) {
                    if (!rows.isEmpty()) return rows;
                    String lowerHtml = html.toLowerCase(Locale.ROOT);
                    if (html.length() > 2000 && lowerHtml.contains("<title") && lowerHtml.contains("eztv")) {
                        if (solvedEmptyOut != null && solvedEmptyOut.length > 0) solvedEmptyOut[0] = true;
                        return rows;
                    }
                    continue;
                }
                if (magnets != null) {
                    List<SolverBridge.MagnetHit> hits = magnets.get(targets);
                    if (hits != null) {
                        for (SolverBridge.MagnetHit hit : hits) {
                            String title = hit.title == null ? "" : hit.title.trim();
                            if (title.isEmpty() || hit.magnet == null || !matchesKeyword(title, keyword)) continue;
                            try {
                                SearchCore.Result row = new SearchCore.Result(title, hit.magnet, pageUrl, LABEL,
                                    "EZTV 镜像详情页 · 未测做种状态");
                                rows.add(row);
                            } catch (IllegalArgumentException ignored) { }
                        }
                    }
                } else {
                    List<byte[]> bodies = batch.get(targets);
                    if (bodies == null) continue;
                    for (int i = 0; i < targets.size() && i < bodies.size(); i++) {
                        SearchCore.Result row = parseDetailPage(targets.get(i), bodies.get(i));
                        if (row == null || !matchesKeyword(row.title, keyword)) continue;
                        row.note = "EZTV 镜像详情页 · 未测做种状态";
                        rows.add(row);
                    }
                }
                if (!rows.isEmpty()) return rows;
                String lowerHtml = html.toLowerCase(Locale.ROOT);
                if (html.length() > 2000 && lowerHtml.contains("<title") && lowerHtml.contains("eztv")) {
                    if (solvedEmptyOut != null && solvedEmptyOut.length > 0) solvedEmptyOut[0] = true;
                    return rows;
                }
            } catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) return new ArrayList<>();
            }
        }
        return new ArrayList<>();
    }

    static List<SearchCore.Result> mirrorRows(Fetcher mirrors, BatchFetcher batch, String keyword) throws IOException {
        String slug = searchSlug(keyword);
        if (slug.isEmpty()) return new ArrayList<>();
        for (String origin : SEARCH_MIRRORS) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            String url = origin + slug;
            IOException failure = null;
            try {
                String html = new String(mirrors.get(url), StandardCharsets.UTF_8);
                Map<String, SearchCore.Result> parsed = searchPage(html, url);
                List<SearchCore.Result> matched = new ArrayList<>();
                for (SearchCore.Result row : parsed.values()) {
                    if (!matchesKeyword(row.title, keyword)) continue;
                    row.note = "EZTV 镜像公开搜索页 · 未测做种状态";
                    matched.add(row);
                }
                if (matched.isEmpty()) {
                    System.err.println("[Eztvx] debug mirror=" + url + " inline=" + parsed.size()
                        + " epLinks=" + Jsoup.parse(html, url).select("a[href^=/ep/]").size()
                        + " batch=" + (batch != null));
                    // A wide keyword can return /ep/ links without inline magnets.
                    // Resolve a bounded set through the same solved mirror so the
                    // publisher's real BTIH is used.
                    Map<String, SearchCore.Result> details = searchDetails(mirrors, batch, html, url);
                    for (SearchCore.Result row : details.values()) {
                        if (!matchesKeyword(row.title, keyword)) continue;
                        row.note = "EZTV 镜像详情页 · 未测做种状态";
                        matched.add(row);
                    }
                }
                if (!matched.isEmpty()) return matched;
            } catch (IOException attempt) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                System.err.println("[Eztvx] debug mirror failure url=" + url + " error=" + attempt);
                failure = attempt;
            }
            if (failure != null) continue;
        }
        return new ArrayList<>();
    }

    private static final Pattern DETAIL_BTIH_PAT = Pattern.compile("(?i)xt=urn:btih:([a-f0-9]{40})");

    static SearchCore.Result parseDetailPage(String url, byte[] body) {
        Document detailDoc = Jsoup.parse(new String(body, StandardCharsets.UTF_8), url);
        Element magnet = detailDoc.selectFirst("a[href^=magnet:]");
        if (magnet == null) return null;
        String href = magnet.attr("href").replace("&amp;", "&");
        Matcher hash = DETAIL_BTIH_PAT.matcher(href);
        if (!hash.find()) return null;
        String title = detailDoc.title().replaceFirst("(?i)\\s*EZTV Download Torrent\\s*-\\s*EZTV\\s*$", "").trim();
        if (title.isEmpty()) return null;
        try {
            return new SearchCore.Result(title, href, url, LABEL, "EZTV 站点详情页 · 未测做种状态");
        } catch (IllegalArgumentException bad) {
            return new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash.group(1).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
                url, LABEL, "EZTV 站点详情页 · 未测做种状态");
        }
    }

    /**
     * The solved keyword page can list /ep/ result links without exposing a magnet.
     * Follow a bounded number of those detail pages and take the site's own magnet.
     */
    static LinkedHashMap<String, SearchCore.Result> searchDetails(Fetcher pages, String html, String pageUrl) throws IOException {
        return searchDetails(pages, null, html, pageUrl);
    }
    static LinkedHashMap<String, SearchCore.Result> searchDetails(Fetcher pages, BatchFetcher batch, String html, String pageUrl) throws IOException {
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        if (pages == null || html == null) return rows;
        Document doc = Jsoup.parse(html, pageUrl);
        long deadline = System.currentTimeMillis() + SEARCH_DETAIL_BUDGET_MS;
        List<String> targets = new ArrayList<>();
        for (Element link : doc.select("a[href^=/ep/]")) {
            if (targets.size() >= MAX_SEARCH_DETAILS || System.currentTimeMillis() >= deadline) break;
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            String url = link.absUrl("href");
            boolean known = false;
            for (String origin : ALL_EP_ORIGINS) if (url.startsWith(origin + "/ep/")) { known = true; break; }
            if (!known) continue;
            targets.add(url);
        }
        if (targets.isEmpty()) return rows;
        if (batch != null) {
            List<byte[]> bodies = batch.get(targets);
            for (int i = 0; i < targets.size() && i < bodies.size(); i++) {
                SearchCore.Result result = parseDetailPage(targets.get(i), bodies.get(i));
                if (result == null) continue;
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
            return rows;
        }
        // Details are independent browser solves. Fetching the bounded set in
        // parallel prevents one source from consuming the whole aggregation budget.
        ExecutorService pool = ParallelFetch.scopedPool(Math.min(4, targets.size()));
        List<Future<SearchCore.Result>> pending = new ArrayList<>();
        for (String url : targets) {
            pending.add(pool.submit(new Callable<SearchCore.Result>() {
                @Override public SearchCore.Result call() throws IOException {
                    String detail = new String(pages.get(url), StandardCharsets.UTF_8);
                    Document detailDoc = Jsoup.parse(detail, url);
                    Element magnet = detailDoc.selectFirst("a[href^=magnet:]");
                    if (magnet == null) return null;
                    String href = magnet.attr("href").replace("&amp;", "&");
                    Matcher hash = DETAIL_BTIH_PAT.matcher(href);
                    if (!hash.find()) return null;
                    String title = detailDoc.title().replaceFirst("(?i)\\s*EZTV Download Torrent\\s*-\\s*EZTV\\s*$", "").trim();
                    if (title.isEmpty()) return null;
                    try {
                        return new SearchCore.Result(title, href, url, LABEL,
                            "EZTV 站点详情页 · 未测做种状态");
                    } catch (IllegalArgumentException bad) {
                        return new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash.group(1).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
                            url, LABEL, "EZTV 站点详情页 · 未测做种状态");
                    }
                }
            }));
        }
        try {
            for (Future<SearchCore.Result> future : pending) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                long remaining = deadline - System.currentTimeMillis();
                SearchCore.Result result;
                try { result = future.get(Math.max(1L, remaining), TimeUnit.MILLISECONDS); }
                catch (TimeoutException timeout) { continue; }
                catch (java.util.concurrent.ExecutionException failure) {
                    if (failure.getCause() instanceof IOException) continue;
                    throw new IOException("EZTV 详情页读取失败", failure.getCause());
                }
                if (result == null) continue;
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException("已取消");
        } finally {
            pool.shutdownNow();
        }
        return rows;
    }


    /** Parse the site's solved keyword page; the public client uses layout=def_wlinks. */
    static java.util.Map<String, SearchCore.Result> searchPage(String html, String url) throws IOException {
        Document doc = Jsoup.parse(html, url);
        java.util.Map<String, SearchCore.Result> rows = new java.util.LinkedHashMap<>();
        for (Element tr : doc.select("tr[name=hover]")) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element name = tr.selectFirst("a.epinfo");
            Element magnet = tr.selectFirst("a.magnet[href^=magnet:]");
            if (name == null || magnet == null) continue;
            String title = name.text().replace('\u00a0', ' ').trim();
            String href = magnet.attr("href").replace("&amp;", "&");
            java.util.regex.Matcher found = DETAIL_BTIH_PAT.matcher(href);
            if (!found.find() || title.isEmpty()) continue;
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(title, href, name.absUrl("href"), LABEL,
                    "EZTV 站点公开搜索页 · 未测做种状态");
            } catch (IllegalArgumentException bad) {
                result = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + found.group(1).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
                    name.absUrl("href"), LABEL, "EZTV 站点公开搜索页 · 未测做种状态");
            }
            long size = SearchCore.parseSize(tr.text());
            if (size > 0) result.sizeBytes = size;
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return rows;
    }
    /** Without a keyword, EZTV's public API exposes the newest releases directly. */
    private List<SearchCore.Result> latest(int page) throws IOException {
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        String url = String.format(Locale.ROOT, LATEST, page);
        String body = jsonBody(new String(fetcher.get(url), StandardCharsets.UTF_8));
        JSONObject data;
        try { data = new JSONObject(body); }
        catch (org.json.JSONException e) { throw new IOException("EZTV API 返回格式无法识别", e); }
        JSONArray items = data.optJSONArray("torrents");
        if (items == null) throw new IOException("EZTV API 缺少 torrents 列表");
        for (int i = 0; i < items.length(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String hash = item.optString("hash", "");
            String magnet = item.optString("magnet_url", "");
            String lowerHash = hash.toLowerCase(Locale.ROOT);
            if (!HASH.matcher(hash).matches() || !magnet.toLowerCase(Locale.ROOT).contains("xt=urn:btih:" + lowerHash)) continue;
            String title = item.optString("title", "").trim();
            if (title.isEmpty()) title = item.optString("filename", "").trim();
            if (title.isEmpty()) continue;
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(title, magnet,
                    "https://eztv.yt/api/get-torrents?page=" + page, LABEL,
                    "EZTV 官方公开 API 的最新剧集 · 未测做种状态");
            } catch (IllegalArgumentException bad) {
                result = new SearchCore.Result(title,
                    "magnet:?xt=urn:btih:" + hash.toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
                    "https://eztv.yt/api/get-torrents?page=" + page, LABEL,
                    "EZTV 官方公开 API 的最新剧集 · 未测做种状态");
            }
            long size = item.optLong("size_bytes", -1);
            if (size > 0) result.sizeBytes = size;
            int seeds = item.optInt("seeds", -1);
            if (seeds >= 0) result.seeders = seeds;
            long released = item.optLong("date_released_unix", -1);
            if (released > 0) result.dateMs = released * 1000L;
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(rows.values());
    }

    private List<String> resolve(String query) throws IOException {
        Matcher direct = IMDB_ID.matcher(query);
        if (direct.matches()) {
            List<String> one = new ArrayList<>();
            one.add(direct.group(1));
            return one;
        }
        String lower = query.toLowerCase(Locale.ROOT);
        char first = lower.charAt(0);
        if (!((first >= 'a' && first <= 'z') || (first >= '0' && first <= '9'))) first = 'a';
        String url = String.format(Locale.ROOT, SUGGEST, first, SearchCore.enc(query));
        String body = jsonBody(new String(fetcher.get(url), StandardCharsets.UTF_8));
        JSONObject root;
        try { root = new JSONObject(body); }
        catch (org.json.JSONException e) { throw new IOException("IMDb 联想接口返回格式无法识别", e); }
        JSONArray entries = root.optJSONArray("d");
        List<Candidate> candidates = new ArrayList<>();
        if (entries != null) {
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.optJSONObject(i);
                if (entry == null) continue;
                String id = entry.optString("id", "");
                Matcher candidate = IMDB_ID.matcher(id);
                if (!candidate.matches()) continue;
                String title = entry.optString("l", "").toLowerCase(Locale.ROOT).trim();
                int rank;
                if (title.equals(lower)) rank = 0;
                else if (title.startsWith(lower)) rank = 1;
                else if (title.contains(lower)) rank = 2;
                else if (lower.contains(title) && title.length() >= 3) rank = 3;
                else continue;
                String kind = entry.optString("q", "").toLowerCase(Locale.ROOT);
                int kindRank = kind.startsWith("tv") ? 0 : 1;
                candidates.add(new Candidate(candidate.group(1), kindRank, rank, title.length()));
            }
        }
        candidates.sort(Comparator.comparingInt((Candidate c) -> c.kindRank)
            .thenComparingInt(c -> c.rank).thenComparingInt(c -> c.length));
        List<String> ids = new ArrayList<>();
        for (Candidate candidate : candidates) {
            if (ids.size() >= MAX_IDS) break;
            if (!ids.contains(candidate.id)) ids.add(candidate.id);
        }
        return ids;
    }

    static boolean matchesKeyword(String title, String keyword) {
        String lower = SearchCore.foldedText(title);
        String kw = SearchCore.foldedText(keyword);
        if (kw.isEmpty()) return false;
        boolean matched = false;
        boolean hasLong = false;
        for (String token : kw.split("[^\\p{L}\\p{N}]+")) {
            if (token.length() >= 3) {
                hasLong = true;
                if (!lower.contains(token)) return false;
                matched = true;
            }
        }
        if (hasLong) return matched;
        for (String token : kw.split("[^\\p{L}\\p{N}]+")) {
            if (token.isEmpty()) continue;
            if (!Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(token) + "(?![\\p{L}\\p{N}])").matcher(lower).find()) {
                return false;
            }
            matched = true;
        }
        return matched;
    }

    /** Browser-based bridges may return JSON as the browser's <pre> text viewer. */
    static String jsonBody(String body) {
        String trimmed = body == null ? "" : body.trim();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) return trimmed;
        Matcher pre = PAT_HOISTED_1.matcher(trimmed);
        if (!pre.find()) return trimmed;
        return pre.group(1).trim().replace("&quot;", "\"").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&#39;", "'").replace("&amp;", "&");
    }
    private static final class Candidate {
        final String id;
        final int kindRank;
        final int rank;
        final int length;
        Candidate(String id, int kindRank, int rank, int length) {
            this.id = id; this.kindRank = kindRank; this.rank = rank; this.length = length;
        }
    }
}
