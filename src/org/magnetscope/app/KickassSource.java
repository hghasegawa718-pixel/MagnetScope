package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.jsoup.select.Elements;

/** Kickass Torrents public mirror contract: server-rendered BTIH in each result row. */
public final class KickassSource implements SearchCore.Source {
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    private final KickassSxSource.Fetcher sxFallback;
    public KickassSource(Fetcher fetcher) { this(fetcher, null); }
    private KickassSource(Fetcher fetcher, KickassSxSource.Fetcher sxFallback) {
        this.fetcher = fetcher;
        this.sxFallback = sxFallback;
    }
    public static KickassSource withSxFallback(Fetcher primary, KickassSxSource.Fetcher sxFallback) {
        return new KickassSource(primary, sxFallback);
    }
    public String id() { return "kickass"; }
    public String label() { return "Kickass Torrents"; }

    static String url(String query, int page) {
        SearchCore.requirePage(page);
        String base = "https://kickass.torrentbay.st/search/?";
        if (page > 1) base += "page=" + page + "&";
        return base + "q=" + SearchCore.enc(query);
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String target = url(query.trim(), page);
        try {
            return parse(new String(fetcher.get(target), StandardCharsets.UTF_8), target);
        } catch (IOException primaryFailure) {
            if (SearchCore.isCancellation(primaryFailure) || Thread.currentThread().isInterrupted()) {
                throw new java.io.InterruptedIOException("已取消");
            }
            if (sxFallback == null) throw primaryFailure;
            if (page > 1) return Collections.emptyList();
            List<SearchCore.Result> sxRows = new KickassSxSource(sxFallback).search(query.trim(), 1);
            List<SearchCore.Result> out = new ArrayList<>();
            for (SearchCore.Result r : sxRows) {
                SearchCore.Result mapped = new SearchCore.Result(r.title, r.magnet, r.page,
                    "Kickass Torrents", "BTIH 来自 Kickass 公开镜像详情页 · 未测做种状态");
                mapped.sizeBytes = r.sizeBytes;
                mapped.seeders = r.seeders;
                mapped.dateMs = r.dateMs;
                out.add(mapped);
            }
            return out;
        }
    }

    public static List<SearchCore.Result> parse(String body, String pageUrl) throws IOException {
        Document doc = Jsoup.parse(body, pageUrl);
        boolean emptyMarked = doc.text().matches("(?s).*\\(0 results\\).*");
        Element magnetSample = doc.selectFirst("a[title='Download magnet']");
        if (!emptyMarked && magnetSample == null) {
            throw new IOException("Kickass Torrents 搜索页格式不可识别；可能是挑战页或站点变更");
        }
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        int unsupported = 0;
        for (Element magnet : doc.select("a[title='Download magnet'][href^=magnet:]")) {
            Element row = magnet.closest("tr");
            Element title = row == null ? null : row.selectFirst("a.cellMainLink");
            Elements cells = row == null ? new Elements() : row.select("td");
            if (title == null || cells.size() < 5) { unsupported++; continue; }
            String text = title.text().trim();
            String age = cells.get(3).text().trim();
            String note = (age.isEmpty() ? "" : "索引时间 " + age + " · ")
                + "做种数来自站点索引 · 未测做种状态";
            try {
                SearchCore.Result result = new SearchCore.Result(text, magnet.attr("href"), pageUrl,
                    "Kickass Torrents", note);
                result.sizeBytes = SearchCore.parseSize(cells.get(1).text());
                result.seeders = SearchCore.parseInt(cells.get(4).text());
                SearchCore.Result previous = rows.get(result.key);
                if (previous != null) previous.merge(result); else rows.put(result.key, result);
            } catch (IllegalArgumentException failure) { unsupported++; }
        }
        if (rows.isEmpty() && unsupported > 0)
            throw new IOException("Kickass Torrents 结果行缺少有效磁链；格式可能已变更");
        return new ArrayList<>(rows.values());
    }
}



