package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** S0461 heimacili.org: challenge-gated /search?keyword= with /detail/ BTIH pages. */
public final class HeimaciliSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("(?is)<a[^>]*class=\"result-resource-title[^\"]*\"[^>]*href=\"(/detail/[^\"]+)\"[^>]*>(.*?)</a>");
    private static final Pattern PAT_HOISTED_2 = Pattern.compile("(?i)magnet:\\?xt=urn:btih:([a-f0-9]{40})[^\\\"'<>\\s]*");
    private static final String ORIGIN = "https://heimacili.org";
    private static final String LABEL = "黑马磁力";
    interface Fetcher { byte[] get(String url) throws IOException; }
    /** Resolves the whole search (search page + detail BTIH) inside one bridge browser session. */
    interface Searcher { List<SolverBridge.MagnetHit> search(String query, int limit) throws IOException; }
    private final Fetcher fetcher;
    private final Searcher searcher;
    public HeimaciliSource() { this(SearchCore::get); }
    public HeimaciliSource(Fetcher fetcher) { this.fetcher = fetcher; this.searcher = null; }
    /** Bridge-backed constructor: full search resolved in one warm, cookie-sharing session. */
    public static HeimaciliSource withBridge(String bridge) {
        return new HeimaciliSource((query, limit) -> SolverBridge.heimaciliSearch(bridge, query, limit));
    }
    HeimaciliSource(Searcher searcher) { this.fetcher = null; this.searcher = searcher; }
    @Override public String id() { return "heimacili"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (searcher != null) {
            List<SolverBridge.MagnetHit> hits = searcher.search(query.trim(), 5);
            List<SearchCore.Result> rows = new ArrayList<>();
            for (SolverBridge.MagnetHit hit : hits) {
                if (hit == null || hit.magnet == null || !hit.magnet.contains("xt=urn:btih:")) continue;
                String title = (hit.title == null || hit.title.trim().isEmpty()) ? LABEL : hit.title.trim();
                SearchCore.Result r;
                try { r = new SearchCore.Result(title, hit.magnet, ORIGIN + "/search?keyword=" + SearchCore.enc(query.trim()), LABEL,
                        "BTIH 来自已解 Cloudflare 挑战的黑马磁力详情页 · 未测做种状态"); }
                catch (RuntimeException bad) { continue; }
                rows.add(r);
            }
            return rows;
        }
        String searchUrl = ORIGIN + "/search?keyword=" + SearchCore.enc(query.trim());
        String html = new String(fetcher.get(searchUrl), StandardCharsets.UTF_8);
        LinkedHashMap<String, String> titles = new LinkedHashMap<>();
        Matcher card = PAT_HOISTED_1.matcher(html);
        while (card.find()) {
            String href = card.group(1).replace("&amp;", "&");
            String title = card.group(2).replaceAll("(?is)<[^>]+>", "").replace("&nbsp;", " ").trim();
            if (title.isEmpty()) title = LABEL;
            titles.putIfAbsent(href, title);
        }
        if (titles.isEmpty()) return new ArrayList<>();
        List<SearchCore.Result> rows = new ArrayList<>();
        int used = 0;
        for (java.util.Map.Entry<String, String> e : titles.entrySet()) {
            if (used >= 5) break;
            used++;
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            String detailUrl = ORIGIN + e.getKey();
            String detail = new String(fetcher.get(detailUrl), StandardCharsets.UTF_8);
            Matcher m = PAT_HOISTED_2.matcher(detail);
            if (!m.find()) continue;
            String magnet = m.group().replace("&amp;", "&");
            SearchCore.Result r;
            try { r = new SearchCore.Result(e.getValue(), magnet, detailUrl, LABEL,
                    "BTIH 来自已解 Cloudflare 挑战的黑马磁力详情页 · 未测做种状态"); }
            catch (RuntimeException bad) { continue; }
            rows.add(r);
        }
        return rows;
    }
}
