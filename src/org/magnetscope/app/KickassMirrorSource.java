package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/** Kickass Torrents public mirror: search rows link to detail pages carrying the BTIH magnet. */
public final class KickassMirrorSource implements SearchCore.Source {
    private static final String ORIGIN = "https://kickasstorrents.to";
    private static final String LABEL = "Kickass Torrents";
    private static final int MAX_DETAILS = 8;
    private static final Pattern BTIH = Pattern.compile("(?i)[a-f0-9]{40}");
    private static final String[] JINA_ENDPOINTS = {"https://r.jinaai.cn/", "https://r.jina.ai/"};

    interface Fetcher { byte[] get(String url) throws IOException; }
    interface HeaderFetcher { byte[] get(String url, Map<String, String> headers) throws IOException; }
    private final Fetcher fetcher;
    private final HeaderFetcher headerFetcher;

    public KickassMirrorSource() { this(SearchCore::get, SearchCore::readerGet); }
    KickassMirrorSource(Fetcher fetcher) { this(fetcher, null); }
    KickassMirrorSource(Fetcher fetcher, HeaderFetcher headerFetcher) {
        this.fetcher = fetcher;
        this.headerFetcher = headerFetcher;
    }

    @Override public String id() { return "kickass"; }
    @Override public String label() { return LABEL; }

    /** This mirror stalls at DNS on blocked egress; the official reader mirrors preserve the same HTML. */
    private String page(String url) throws IOException {
        IOException readerFailure = null;
        if (headerFetcher != null) {
            for (String reader : JINA_ENDPOINTS) {
                Map<String, String> headers = new LinkedHashMap<>();
                headers.put("X-Return-Format", "html");
                headers.put("X-Respond-With", "html");
                headers.put("X-Timeout", "30");
                try {
                    String body = new String(headerFetcher.get(reader + url, headers), StandardCharsets.UTF_8);
                    if (body.contains("cellMainLink") || body.contains("href=\"magnet:")) return body;
                    readerFailure = new IOException("Kickass Torrents reader returned an unrecognized body");
                } catch (IOException failure) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("cancelled");
                    readerFailure = failure;
                }
            }
        }
        try {
            String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
            if (body.contains("cellMainLink") || body.contains("href=\"magnet:")) return body;
        } catch (IOException failure) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("cancelled");
            if (readerFailure == null) readerFailure = failure;
        }
        throw readerFailure != null ? readerFailure
            : new IOException("Kickass Torrents returned an unrecognized body");
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String target = ORIGIN + "/search/" + SearchCore.enc(query.trim()) + "/" + page + "/";
        Document doc = Jsoup.parse(page(target), target);
        Elements links = doc.select("a.cellMainLink[href]");
        if (links.isEmpty()) throw new IOException("Kickass Torrents 搜索页没有结果行");
        // Collect bounded candidates first, then resolve detail pages in parallel.
        // Eight serial bridge requests used to consume the whole display budget even
        // though every individual page finished in about one second.
        final List<Element> candidates = new ArrayList<Element>();
        for (Element link : links) {
            if (candidates.size() >= MAX_DETAILS) break;
            Element row = link.closest("tr");
            String title = link.text().trim();
            if (row == null || title.isEmpty()) continue;
            String detailUrl = link.absUrl("href");
            if (!detailUrl.startsWith(ORIGIN + "/")) continue;
            candidates.add(link);
        }
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<String, SearchCore.Result>();
        List<ParallelFetch.Attempt<SearchCore.Result>> attempts = ParallelFetch.map(candidates.size(), 8, index -> {
            Element link = candidates.get(index);
            String detailUrl = link.absUrl("href");
            Document detail = Jsoup.parse(page(detailUrl), detailUrl);
            Element magnetLink = detail.selectFirst("a[href^=magnet:]");
            String magnet = magnetLink == null ? "" : magnetLink.attr("href");
            java.util.regex.Matcher matcher = BTIH.matcher(magnet);
            if (!matcher.find()) throw new IOException("详情页没有有效信息哈希");
            SearchCore.Result result = new SearchCore.Result(link.text().trim(), magnet, detailUrl, LABEL,
                "信息哈希取自站点公开详情页 · 站点报告的做种数，未测做种状态");
            Elements cells = link.closest("tr").select("td");
            if (cells.size() >= 5) {
                result.sizeBytes = SearchCore.parseSize(cells.get(1).text());
                result.seeders = SearchCore.parseInt(cells.get(4).text());
            }
            return result;
        }, result -> {
            synchronized (rows) {
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
        });
        int failed = 0;
        for (ParallelFetch.Attempt<SearchCore.Result> attempt : attempts)
            if (attempt.failure != null) failed++;
        if (rows.isEmpty()) throw new IOException("Kickass Torrents 详情页未找到有效信息哈希"
            + (failed > 0 ? "（" + failed + " 个详情请求失败）" : ""));
        return new ArrayList<SearchCore.Result>(rows.values());
    }
}
