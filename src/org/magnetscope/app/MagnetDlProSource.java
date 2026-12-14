package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Document;
import org.jsoup.select.Elements;

/** MagnetDL mirror at magnetdl.pro; its data.php rows publish BTIH and seeder counts directly. */
public final class MagnetDlProSource implements SearchCore.Source {
    interface Fetcher { byte[] get(String url) throws IOException; }
    private static final String ORIGIN = "https://magnetdl.pro";
    private static final String LABEL = "MagnetDL（镜像）";
    private final Fetcher fetcher;

    public MagnetDlProSource() { this(SearchCore::get); }
    public MagnetDlProSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "magnetdlpro"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    static String searchUrl(String query, int page) {
        SearchCore.requirePage(page);
        return ORIGIN + "/data.php?page=" + page + "&q=" + SearchCore.enc(query.trim());
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = searchUrl(query, page);
        String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
        if (body.trim().isEmpty()) return new ArrayList<>();
        return parse(body, url);
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        Elements rows = Jsoup.parse("<table>" + body + "</table>", requestUrl).select("tr");
        LinkedHashMap<String, SearchCore.Result> results = new LinkedHashMap<>();
        int usable = 0;
        for (Element row : rows) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element magnet = row.selectFirst("td.m a");
            if (magnet == null || !magnet.attr("href").startsWith("magnet:?xt=urn:btih:")) continue;
            Element name = null;
            for (Element candidate : row.select("td.n a")) {
                String href = candidate.attr("href");
                if (href.contains("/single/") && !candidate.hasClass("csprite_dl14")) { name = candidate; break; }
            }
            if (name == null) continue;
            String title = name.text().replace(' ', ' ').trim();
            if (title.isEmpty()) continue;
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(title, magnet.attr("href"),
                    name.absUrl("href"), LABEL,
                    "信息哈希与标题来自 MagnetDL 公开镜像 · 站点报告大小和做种数 · 未测做种状态");
            } catch (IllegalArgumentException bad) {
                continue;
            }
            Elements cells = row.select("td");
            if (cells.size() > 4) result.sizeBytes = SearchCore.parseSize(cells.get(4).text());
            Element seeds = row.selectFirst("td.s");
            if (seeds != null) result.seeders = SearchCore.parseInt(seeds.text());
            SearchCore.Result previous = results.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
            usable++;
        }
        if (usable == 0) {
            // The live mirror sometimes drops the table/row wrapper and emits a
            // flat sequence: magnet anchor, then a /single/ title anchor.
            Document flat = Jsoup.parse(body, requestUrl);
            List<Element> magnets = new ArrayList<>();
            for (Element anchor : flat.select("a[href]"))
                if (anchor.attr("href").startsWith("magnet:?xt=urn:btih:")) magnets.add(anchor);
            for (Element magnet : magnets) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                Element next = magnet.nextElementSibling();
                String title = "";
                while (next != null) {
                    if (next.attr("href").contains("/single/") && !next.hasClass("csprite_dl14")) {
                        title = next.text().replace('\u00a0', ' ').trim();
                        if (!title.isEmpty()) break;
                    }
                    next = next.nextElementSibling();
                }
                if (next == null || title.isEmpty()) continue;
                SearchCore.Result result;
                try { result = new SearchCore.Result(title, magnet.attr("href"), next.absUrl("href"), LABEL,
                        "信息哈希与标题来自 MagnetDL 公开镜像 · 未测做种状态"); }
                catch (IllegalArgumentException bad) { continue; }
                SearchCore.Result previous = results.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
                usable++;
            }
        }
        if (usable == 0) throw new IOException("MagnetDL 镜像行内没有可用磁链");
        return new ArrayList<>(results.values());
    }
}



