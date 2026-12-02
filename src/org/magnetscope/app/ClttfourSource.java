package org.magnetscope.app;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 磁力天堂 search pages expose a BTIH-named detail link for every result. */
public final class ClttfourSource implements SearchCore.Source {
    public interface Fetcher { byte[] get(String url) throws IOException; }
    public interface PageFetcher { byte[] get(String query, int page) throws IOException; }
    private static final String LABEL = "磁力天堂";
    private static final String ORIGIN = "https://voicing1.sbs";
    private static final Pattern BTIH = Pattern.compile("(?i)([a-f0-9]{40})");
    private final Fetcher fetcher;
    private final PageFetcher pageFetcher;

    public ClttfourSource() { this(SearchCore::get); }
    ClttfourSource(Fetcher fetcher) { this(fetcher, null); }
    private ClttfourSource(Fetcher fetcher, PageFetcher pageFetcher) { this.fetcher = fetcher; this.pageFetcher = pageFetcher; }
    public static ClttfourSource withBridge(String bridge) {
        return withBridge(bridge, url -> new SolverBridge(bridge).get(url));
    }
    public static ClttfourSource withBridge(String bridge, Fetcher fallbackFetcher) {
        return new ClttfourSource(fallbackFetcher != null ? fallbackFetcher : SearchCore::get,
            (query, page) -> SolverBridge.getClttfourPage(bridge, query, page));
    }

    @Override public String id() { return "clttfour"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new IOException("关键词不能为空");
        String url = ORIGIN + "/search/" + SearchCore.enc(q) + "_ctime_" + page + ".html";
        byte[] raw = null;
        if (pageFetcher != null) {
            try {
                raw = pageFetcher.get(q, page);
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
                if (fetcher == null) throw bridgeErr;
            }
        }
        if (raw == null) raw = fetcher.get(url);
        String html = new String(raw, StandardCharsets.UTF_8);
        if (SolverBridge.isChallenge(html)) throw new IOException("磁力天堂返回访问验证页");
        Document doc = Jsoup.parse(html, url);
        Elements nodes = doc.select("div.result");
        if (nodes.isEmpty()) {
            if (html.contains("磁力天堂") || html.contains("voicing")
                    || doc.selectFirst("form[action*=/search], #searchForm, .search-container") != null) {
                return java.util.Collections.emptyList();
            }
            throw new IOException("磁力天堂搜索页没有结果条目；合同可能已变化");
        }
        java.util.LinkedHashMap<String, SearchCore.Result> rows = new java.util.LinkedHashMap<String, SearchCore.Result>();
        for (Element node : nodes) {
            if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled()) throw new java.io.InterruptedIOException("已取消");
            Element link = node.selectFirst("h3 a[href]");
            if (link == null) continue;
            String href = link.attr("href").trim();
            Matcher hash = BTIH.matcher(href);
            if (!hash.find()) continue;
            String btih = hash.group(1).toLowerCase(Locale.ROOT);
            if (SearchCore.isAllSameHex(btih)) continue;
            String title = link.text().trim();
            if (title.isEmpty()) title = btih;
            String detailUrl = href.startsWith("https://") ? href : (ORIGIN + (href.startsWith("/") ? href : "/" + href));
            if (!SearchCore.isHttpUrl(detailUrl)) detailUrl = url;
            SearchCore.Result row = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + btih + "&dn=" + SearchCore.enc(title),
                detailUrl, LABEL,
                "磁力天堂索引；BTIH 来自详情页链接，未测做种状态");
            for (Element span : node.select("div.result-info span")) {
                String value = span.text().trim();
                if (value.startsWith("大小：") && value.length() > 3) row.sizeBytes = SearchCore.parseSize(value.substring(3));
                else if (value.startsWith("时间：") && value.length() > 3) row.dateMs = SearchCore.parseDateIso(value.substring(3));
            }
            SearchCore.Result prev = rows.putIfAbsent(row.key, row);
            if (prev != null) prev.merge(row);
        }
        if (rows.isEmpty()) throw new IOException("磁力天堂结果没有可识别的 BTIH");
        return new ArrayList<SearchCore.Result>(rows.values());
    }
}
