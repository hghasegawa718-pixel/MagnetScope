package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/** 0Magnet / ØMagnet search page lists short links; each detail page publishes the full magnet. */
public final class ZeroMagnetV2Source implements SearchCore.Source {
    private static final java.util.regex.Pattern PAT_HOISTED_1 = java.util.regex.Pattern.compile("(?i)[a-f0-9]{40}");
    public interface Fetcher { byte[] get(String url) throws IOException; }
    private static final String DEFAULT_ORIGIN = "https://16mag.net";
    private static final int DETAIL_LIMIT = 24;
    private final Fetcher fetcher;
    private final int detailLimit;
    private final String origin, sourceId, sourceLabel;

    public ZeroMagnetV2Source() { this(SearchCore::get, DETAIL_LIMIT); }
    public ZeroMagnetV2Source(String origin, String sourceId, String sourceLabel) { this(origin, sourceId, sourceLabel, SearchCore::get, DETAIL_LIMIT); }
    ZeroMagnetV2Source(Fetcher fetcher) { this(fetcher, DETAIL_LIMIT); }
    ZeroMagnetV2Source(Fetcher fetcher, int detailLimit) { this(DEFAULT_ORIGIN, "zeromagnetv2", "ØMagnet（0Magnet）", fetcher, detailLimit); }
    ZeroMagnetV2Source(String origin, String sourceId, String sourceLabel, Fetcher fetcher, int detailLimit) {
        this.origin = origin; this.sourceId = sourceId; this.sourceLabel = sourceLabel; this.fetcher = fetcher; this.detailLimit = detailLimit;
    }

    @Override public String id() { return sourceId; }
    @Override public String label() { return sourceLabel; }
    @Override public boolean supportsPagination() { return false; }

    static String searchUrl(String query) {
        return DEFAULT_ORIGIN + "/search?q=" + SearchCore.enc(query) + "&sort=relevance";
    }
    String searchUrlFor(String query) {
        return origin + "/search?q=" + SearchCore.enc(query) + "&sort=relevance";
    }
    String detailUrl(String href) { return origin + href; }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<SearchCore.Result>();
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new IOException("关键词不能为空");
        String url = searchUrlFor(q);
        Document doc = Jsoup.parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
        final List<Row> rows = new ArrayList<Row>();
        Set<String> seenHref = new LinkedHashSet<String>();
        for (Element tr : doc.select("table.file-list tr")) {
            Element a = tr.selectFirst("td.result-title a[href^=\"/!\"]");
            if (a == null) continue;
            String href = a.attr("href");
            if (!seenHref.add(href)) continue;
            Row row = new Row();
            row.href = href;
            row.title = a.text().trim();
            Element meta = tr.selectFirst("td.result-meta");
            if (meta != null) {
                Elements divs = meta.select("div");
                if (!divs.isEmpty()) row.size = divs.get(0).text().trim();
                Element date = meta.selectFirst(".result-date");
                if (date != null) row.date = date.text().trim();
            }
            rows.add(row);
            if (rows.size() >= detailLimit) break;
        }
        if (rows.isEmpty()) return new ArrayList<SearchCore.Result>();
        List<ParallelFetch.Attempt<SearchCore.Result>> details = ParallelFetch.map(rows.size(), 8, index -> {
            Row row = rows.get(index);
            String dUrl = detailUrl(row.href);
            String rawHtml = new String(fetcher.get(dUrl), StandardCharsets.UTF_8);
            Document detail = Jsoup.parse(rawHtml, dUrl);
            Element magnet = detail.selectFirst("a[href^=\"magnet:?xt=urn:btih:\"]");
            if (magnet == null) throw new IOException("详情页未取得 magnet");
            String href = magnet.attr("href");
            java.util.regex.Matcher m = PAT_HOISTED_1.matcher(href);
            if (!m.find()) throw new IOException("详情页缺少 BTIH");
            String note = "BTIH 与 tracker 来自站点详情页原始 magnet · 大小与日期来自搜索结果行 · 未测做种状态";
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(row.title, href, dUrl, label(), note);
            } catch (IllegalArgumentException bad) {
                result = new SearchCore.Result(row.title, "magnet:?xt=urn:btih:" + m.group().toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(row.title),
                    dUrl, label(), note);
            }
            result.sizeBytes = SearchCore.parseSize(row.size);
            if (row.date.length() >= 10) result.dateMs = SearchCore.parseDateIso(row.date.substring(0, 10));
            return result;
        });
        List<SearchCore.Result> results = new ArrayList<SearchCore.Result>();
        Set<String> seenHash = new LinkedHashSet<String>();
        int failures = 0;
        for (int i = 0; i < details.size(); i++) {
            ParallelFetch.Attempt<SearchCore.Result> att = details.get(i);
            if (att.value == null) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                failures++;
                continue;
            }
            if (seenHash.add(att.value.key)) results.add(att.value);
        }
        if (results.isEmpty() && failures > 0) throw new IOException(failures + " 个详情页未取得 magnet");
        return results;
    }

    private static final class Row { String href, title, size = "", date = ""; }
}
