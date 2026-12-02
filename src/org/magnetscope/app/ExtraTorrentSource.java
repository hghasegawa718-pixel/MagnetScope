package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.jsoup.select.Elements;

/** Public HTML search observed on ExtraTorrent.st, including server-rendered BTIH magnet links. */
public final class ExtraTorrentSource implements SearchCore.Source {
    interface Fetcher { byte[] get(String url) throws IOException; }
    interface PageFetcher { byte[] get(String query, int page) throws IOException; }
    private final Fetcher fetcher;
    private final PageFetcher pageFetcher;
    public ExtraTorrentSource(Fetcher fetcher) { this(fetcher, null); }
    private ExtraTorrentSource(Fetcher fetcher, PageFetcher pageFetcher) { this.fetcher = fetcher; this.pageFetcher = pageFetcher; }
    public static ExtraTorrentSource withBridge(String bridge) {
        return withBridge(bridge, SearchCore::get);
    }
    public static ExtraTorrentSource withBridge(String bridge, Fetcher fallbackFetcher) {
        return new ExtraTorrentSource(fallbackFetcher != null ? fallbackFetcher : SearchCore::get,
            (query, page) -> SolverBridge.getExtraTorrentPage(bridge, query, page));
    }
    public String id() { return "extratorrent"; }
    public String label() { return "ExtraTorrent"; }

    static String url(String query, int page) {
        SearchCore.requirePage(page);
        String base = "https://extratorrent.st/search/?";
        if (page > 1) base += "page=" + page + "&";
        return base + "srt=added&order=desc&search=" + SearchCore.enc(query) + "&new=1&x=0&y=0";
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String target = url(query.trim(), page);
        byte[] raw = null;
        if (pageFetcher != null) {
            try {
                raw = pageFetcher.get(query.trim(), page);
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
                if (fetcher == null) throw bridgeErr;
            }
        }
        if (raw == null) raw = fetcher.get(target);
        return parse(new String(raw, StandardCharsets.UTF_8), target);
    }

    public static List<SearchCore.Result> parse(String body, String pageUrl) throws IOException {
        Document doc = Jsoup.parse(body, pageUrl);
        boolean emptyMarked = doc.text().matches("(?s).*total\\s+0\\s+torrents found.*");
        Element table = doc.selectFirst("table.tl");
        if (!emptyMarked && (table == null || table.selectFirst("tbody") == null
                || !table.text().contains("Health"))) {
            throw new IOException("ExtraTorrent 搜索页格式不可识别；可能是验证页或站点变更");
        }
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        int unsupported = 0;
        for (Element row : doc.select("table.tl > tbody > tr.tlr, table.tl > tbody > tr.tlz")) {
            Elements cells = row.select("td");
            Element link = row.selectFirst("a[href^=magnet:]");
            if (cells.size() < 6 || link == null) { unsupported++; continue; }
            Element name = cells.get(1).selectFirst("a[href^=/torrent/]");
            if (name == null) { unsupported++; continue; }
            String title = name.attr("title").trim();
            if (title.startsWith("view ") && title.endsWith(" torrent"))
                title = title.substring(5, title.length() - 8).trim();
            if (title.isEmpty()) title = name.text().trim();
            String age = cells.get(2).text().trim();
            String note = "索引时间 " + age + " · 做种数来自站点索引 · 未测做种状态";
            try {
                String href = name.attr("href").trim();
                String detailUrl = href.startsWith("/torrent/") ? ("https://extratorrent.st" + href) : pageUrl;
                SearchCore.Result result = new SearchCore.Result(title, link.attr("href"), detailUrl, "ExtraTorrent", note);
                result.sizeBytes = SearchCore.parseSize(cells.get(3).text());
                result.seeders = SearchCore.parseInt(cells.get(4).text());
                SearchCore.Result previous = rows.get(result.key);
                if (previous != null) previous.merge(result); else rows.put(result.key, result);
            } catch (IllegalArgumentException failure) { unsupported++; }
        }
        if (rows.isEmpty() && unsupported > 0)
            throw new IOException("ExtraTorrent 结果行缺少有效磁链；格式可能已变更");
        return new ArrayList<>(rows.values());
    }
}




