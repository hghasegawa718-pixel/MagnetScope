package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Public 磁力搜索 HTML search; each result opens a detail page with the real magnet. */
public final class CilisousuoComSource implements SearchCore.Source {
    private static final String ORIGIN = "https://www.cilisousuo.com";
    private static final String LABEL = "磁力搜索";
    private static final int MAX_DETAILS = 6;
    private static final Pattern HASH = Pattern.compile("(?i)xt=urn:btih:([a-f0-9]{40})");
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public CilisousuoComSource() { this(SearchCore::get); }
    CilisousuoComSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "cilisousuo-com"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return Collections.emptyList();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = ORIGIN + "/search?q=" + SearchCore.enc(query.trim());
        Document doc = Jsoup.parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
        if (doc.title().toLowerCase(Locale.ROOT).contains("just a moment")) throw new IOException("磁力搜索返回验证页");
        List<Candidate> candidates = new ArrayList<>();
        for (Element li : doc.select("ul.list li.item")) {
            if (candidates.size() >= MAX_DETAILS) break;
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element link = li.selectFirst("a.link[href^=/magnet/]");
            Element title = li.selectFirst("div.result-title");
            if (link == null || title == null || title.text().trim().isEmpty()) continue;
            candidates.add(new Candidate(link.absUrl("href"), title.text().trim(), li.selectFirst("div.size") == null ? "" : li.selectFirst("div.size").text().trim()));
        }
        List<SearchCore.Result> details = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) details.add(null);
        List<IOException> failures = java.util.Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = ParallelFetch.scopedPool(Math.min(4, Math.max(1, candidates.size())));
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < candidates.size(); i++) {
                final int index = i;
                futures.add(pool.submit(() -> {
                    Candidate candidate = candidates.get(index);
                    if (Thread.currentThread().isInterrupted()) return;
                    try {
                        Document detail = Jsoup.parse(new String(fetcher.get(candidate.url), StandardCharsets.UTF_8), candidate.url);
                        String magnet = magnet(detail);
                        if (magnet == null) return;
                        SearchCore.Result result = new SearchCore.Result(candidate.title, magnet, candidate.url, LABEL,
                            "站点详情提供信息哈希 · 未测做种状态");
                        if (!candidate.size.isEmpty()) result.sizeBytes = SearchCore.parseSize(candidate.size);
                        details.set(index, result);
                    } catch (IOException failure) {
                        if (Thread.currentThread().isInterrupted()) return;
                        failures.add(failure);
                    }
                }));
            }
            for (Future<?> future : futures) {
                try { future.get(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new java.io.InterruptedIOException("已取消"); }
                catch (ExecutionException ignored) { }
            }
        } finally { pool.shutdownNow(); }
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (SearchCore.Result result : details) {
            if (result == null) continue;
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        if (rows.isEmpty() && !failures.isEmpty()) throw failures.get(0);
        return new ArrayList<>(rows.values());
    }

    static String magnet(Document doc) {
        Element input = doc.selectFirst("input#input-magnet");
        if (input == null) return null;
        String value = input.attr("value").replace("&amp;", "&").trim();
        Matcher hash = HASH.matcher(value);
        if (!hash.find() || !value.startsWith("magnet:?")) return null;
        return value;
    }

    private static final class Candidate {
        final String url, title, size;
        Candidate(String url, String title, String size) { this.url = url; this.title = title; this.size = size; }
    }
}
