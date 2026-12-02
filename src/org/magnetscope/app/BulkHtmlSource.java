package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Two independently verified CSV sites with distinct but simple public HTML contracts. */
public final class BulkHtmlSource implements SearchCore.Source {
    interface Fetcher { byte[] get(String url) throws IOException; }
    interface QueryFetcher { byte[] get(String query, int page) throws IOException; }
    private final String id, label, origin, note, param, detailSuffix;
    private final boolean inlineMagnet;
    private final Fetcher fetcher;
    private final QueryFetcher queryFetcher;

    private BulkHtmlSource(String id, String label, String origin, String note, String param,
                           String detailSuffix, boolean inlineMagnet, Fetcher fetcher) {
        this(id, label, origin, note, param, detailSuffix, inlineMagnet, fetcher, null);
    }

    private BulkHtmlSource(String id, String label, String origin, String note, String param,
                           String detailSuffix, boolean inlineMagnet, Fetcher fetcher, QueryFetcher queryFetcher) {
        this.id=id; this.label=label; this.origin=origin; this.note=note; this.param=param;
        this.detailSuffix=detailSuffix; this.inlineMagnet=inlineMagnet; this.fetcher=fetcher;
        this.queryFetcher=queryFetcher;
    }

    /** S1349 langzhu.sbs: /search?kw= -> /{hash}.html detail publishes the magnet. */
    public static BulkHtmlSource langzhu(Fetcher fetcher) {
        return new BulkHtmlSource("langzhu", "蓝竹磁力", "https://langzhu.sbs",
            "BTIH 来自站点搜索结果，磁链来自详情页 · 未测做种状态", "kw", ".html", false, fetcher);
    }
    /** The verified bridge command resolves the current 蓝竹/磁力天堂 mirror, falling back to langzhu direct when bridge is offline. */
    public static BulkHtmlSource langzhuBridge(String bridge) {
        return langzhuBridge(bridge, SearchCore::get);
    }

    public static BulkHtmlSource langzhuBridge(String bridge, Fetcher directFallback) {
        if (bridge == null || bridge.trim().isEmpty()) {
            return langzhu(directFallback != null ? directFallback : SearchCore::get);
        }
        final BulkHtmlSource fallback = langzhu(directFallback != null ? directFallback : SearchCore::get);
        Fetcher detail = url -> {
            try { return SolverBridge.get(bridge, url); }
            catch (IOException err) {
                if (SearchCore.isCancellation(err)) throw new java.io.InterruptedIOException("已取消");
                return (directFallback != null ? directFallback : (Fetcher) SearchCore::get).get(url);
            }
        };
        QueryFetcher query = (queryText, page) -> {
            try { return SolverBridge.getLanzhuPage(bridge, queryText, page); }
            catch (IOException err) {
                if (SearchCore.isCancellation(err)) throw new java.io.InterruptedIOException("已取消");
                return (directFallback != null ? directFallback : (Fetcher) SearchCore::get).get(fallback.searchUrl(queryText));
            }
        };
        return new BulkHtmlSource("langzhu", "蓝竹磁力", "https://voicing1.sbs",
            "BTIH 来自站点搜索结果，磁链来自详情页 · 未测做种状态", "kw", ".html", false, detail, query);
    }

    /** S1236 magnetdl.app: working MagnetDL mirror, /search.php?q= publishes inline magnets. */
    public static BulkHtmlSource magnetdlApp(Fetcher fetcher) {
        return new BulkHtmlSource("magnetdl-app", "MagnetDL（app 镜像）", "https://magnetdl.app",
            "磁链、大小与做种数由 MagnetDL 镜像搜索页公布 · 未测做种状态", "q", "", true, fetcher);
    }

    @Override public String id() { return id; }
    @Override public String label() { return label; }
    @Override public boolean supportsPagination() { return false; }

    String searchUrl(String query) {
        String path = inlineMagnet ? "/search.php?" : "/search?";
        return origin + path + param + "=" + SearchCore.enc(query.trim());
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = searchUrl(query);
        String html = queryFetcher == null
            ? new String(fetcher.get(url), StandardCharsets.UTF_8)
            : new String(queryFetcher.get(query.trim(), page), StandardCharsets.UTF_8);
        Document doc = Jsoup.parse(html, url);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        List<Element> pendingDetailAnchors = new ArrayList<>();
        java.util.Set<String> seenDetails = new java.util.LinkedHashSet<>();
        for (Element a : doc.select("a[href]")) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            String href = a.attr("href");
            if (inlineMagnet && href.toLowerCase(Locale.ROOT).startsWith("magnet:?xt=urn:btih:")) {
                String magnet = href.replace("&amp;", "&");
                String title = a.text().trim();
                if (title.isEmpty()) title = a.attr("title").trim();
                if (title.isEmpty()) title = label;
                SearchCore.Result result;
                try { result = new SearchCore.Result(title, magnet, url, label, note); }
                catch (IllegalArgumentException bad) { continue; }
                Element p1 = a.parent();
                Element p2 = p1 == null ? null : p1.parent();
                String meta = p2 != null ? p2.text() : (p1 != null ? p1.text() : "");
                java.util.regex.Matcher size = SIZE_PAT.matcher(meta);
                if (size.find()) result.sizeBytes = SearchCore.parseSize(size.group(1) + " " + size.group(2));
                String rowHtml = p2 != null ? p2.html() : (p1 != null ? p1.html() : "");
                java.util.regex.Matcher seeds = SEEDS_PAT.matcher(rowHtml);
                if (seeds.find()) result.seeders = SearchCore.parseInt(seeds.group(1));
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            } else if (!inlineMagnet && href.matches("/detail/[a-fA-F0-9]{40}" + java.util.regex.Pattern.quote(detailSuffix))) {
                String hash = href.substring(8, 48).toLowerCase(Locale.ROOT);
                String title = a.text().trim();
                if (title.isEmpty()) title = a.attr("title").trim();
                if (title.isEmpty()) title = label;
                String detailUrl = origin + href;
                String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title);
                SearchCore.Result result;
                try { result = new SearchCore.Result(title, magnet, detailUrl, label, note); }
                catch (IllegalArgumentException bad) { continue; }
                Element card = a.closest("div.result");
                String meta = card != null ? card.text() : (a.parent() != null ? a.parent().text() : "");
                java.util.regex.Matcher size = SIZE_PAT.matcher(meta);
                if (size.find()) result.sizeBytes = SearchCore.parseSize(size.group(1) + " " + size.group(2));
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            } else if (!inlineMagnet && href.matches("/[a-fA-F0-9]{40}" + java.util.regex.Pattern.quote(detailSuffix))) {
                String detail = origin + href;
                if (seenDetails.add(detail) && pendingDetailAnchors.size() < 12) {
                    pendingDetailAnchors.add(a);
                }
            }
        }
        if (!pendingDetailAnchors.isEmpty()) {
            int detailWorkers = ParallelFetch.live() != null ? 6 : 1;
            List<ParallelFetch.Attempt<SearchCore.Result>> fetched = ParallelFetch.map(pendingDetailAnchors.size(), detailWorkers, idx -> {
                Element a = pendingDetailAnchors.get(idx);
                String detail = origin + a.attr("href");
                String body = new String(fetcher.get(detail), StandardCharsets.UTF_8);
                java.util.regex.Matcher m = MAGNET_PAT.matcher(body);
                if (!m.find()) throw new IOException("详情页缺少磁链");
                String magnet = m.group().replace("&amp;", "&");
                String title = a.text().trim();
                if (title.isEmpty()) title = a.attr("title").trim();
                if (title.isEmpty()) title = label;
                SearchCore.Result result;
                try { result = new SearchCore.Result(title, magnet, detail, label, note); }
                catch (IllegalArgumentException bad) { throw new IOException("详情页磁链格式无效", bad); }
                Element p1 = a.parent();
                Element p2 = p1 == null ? null : p1.parent();
                String meta = p2 != null ? p2.text() : (p1 != null ? p1.text() : "");
                java.util.regex.Matcher size = SIZE_PAT.matcher(meta);
                if (size.find()) result.sizeBytes = SearchCore.parseSize(size.group(1) + " " + size.group(2));
                return result;
            });
            for (ParallelFetch.Attempt<SearchCore.Result> att : fetched) {
                if (att.value == null) continue;
                SearchCore.Result previous = rows.putIfAbsent(att.value.key, att.value);
                if (previous != null) previous.merge(att.value);
            }
        }
        return new ArrayList<>(rows.values());
    }

    private static final java.util.regex.Pattern MAGNET_PAT = java.util.regex.Pattern.compile("magnet:\\?xt=urn:btih:[^\"'<\\s]+");
    private static final java.util.regex.Pattern SIZE_PAT = java.util.regex.Pattern.compile("([0-9]+(?:\\.[0-9]+)?)\\s*([KMGTPE]i?B|B)(?![a-zA-Z0-9])", java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern SEEDS_PAT = java.util.regex.Pattern.compile("(\\d[\\d,]*)\\s*</td>", java.util.regex.Pattern.DOTALL);
}
