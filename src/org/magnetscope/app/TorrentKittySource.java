package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.jsoup.select.Elements;

/** Public TorrentKitty crawler HTML contract observed 2026-11-15; index rows do not prove download availability. */
public final class TorrentKittySource implements SearchCore.Source {
    interface Fetcher { byte[] get(String url) throws IOException; }
    /** Domains verified with live keyword/control/page-two requests in A098. */
    private static final List<String> ORIGINS = Arrays.asList(
        "https://www.torrentkitty.cam", "https://www.torrentkitty.ink");
    private final Fetcher fetcher;
    public TorrentKittySource(){ this(SearchCore::get); }
    TorrentKittySource(Fetcher fetcher){ this.fetcher = fetcher; }
    public String id(){ return "torrentkitty"; }
    public String label(){ return "TorrentKitty"; }
    public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        SearchCore.requirePage(page);
        // Mirrors are independent. Fetch them concurrently so one slow origin
        // cannot consume the whole per-source display budget.
        List<String> urls = new ArrayList<>();
        for (String origin : ORIGINS) urls.add(searchUrl(origin, query.trim(), page));
        ExecutorService pool = ParallelFetch.scopedPool(urls.size());
        CompletionService<List<SearchCore.Result>> completion = new ExecutorCompletionService<>(pool);
        for (String url : urls) {
            completion.submit(() -> parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url));
        }
        IOException last = new IOException("TorrentKitty 的所有已验证入口均不可用");
        boolean sawValidEmpty = false;
        try {
            long deadline = System.currentTimeMillis() + 25000L;
            for (int i = 0; i < urls.size(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) break;
                Future<List<SearchCore.Result>> future = completion.poll(remaining, TimeUnit.MILLISECONDS);
                if (future == null) break;
                try {
                    List<SearchCore.Result> rows = future.get();
                    if (rows != null) {
                        if (!rows.isEmpty()) return rows;
                        sawValidEmpty = true;
                    }
                } catch (ExecutionException failure) {
                    if (failure.getCause() instanceof IOException) last = (IOException) failure.getCause();
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException("已取消");
        } finally {
            pool.shutdownNow();
        }
        if (sawValidEmpty) return Collections.emptyList();
        throw last;
    }
    static String searchUrl(String origin, String query, int page) {
        SearchCore.requirePage(page);
        String url = origin + "/search/" + SearchCore.enc(query) + "/";
        return page == 1 ? url : url + page + "/";
    }
    public static List<SearchCore.Result> parse(String body, String url) throws IOException {
        Document doc = Jsoup.parse(body, url);
        Element table = doc.selectFirst("table#archiveResult");
        if (table == null) throw new IOException("TorrentKitty 页面格式不可识别；可能是验证页或站点变更");
        if (table.selectFirst("th.name") == null || table.selectFirst("th.date") == null) {
            throw new IOException("TorrentKitty 缺少已知表头");
        }
        LinkedHashMap<String, SearchCore.Result> results = new LinkedHashMap<>();
        Elements rows = table.select("tbody > tr:has(td.name), tbody > tr:not(:has(th))");
        if (rows.size() == 1) {
            Element name = rows.get(0).selectFirst("td.name");
            if (name != null && name.text().startsWith("No result - ")
                    && rows.get(0).select("a").isEmpty()
                    && rows.get(0).select("td.size, td.date, td.action").text().trim().isEmpty()) {
                return Collections.emptyList();
            }
        }
        int unsupported = 0;
        for (Element row : rows) {
            Element name = row.selectFirst("td.name");
            Element size = row.selectFirst("td.size");
            Element date = row.selectFirst("td.date");
            Element magnet = row.selectFirst("a[href^=magnet:]");
            if (name == null || magnet == null || name.text().trim().isEmpty()) { unsupported++; continue; }
            try {
                SearchCore.Result r = new SearchCore.Result(name.text().trim(), magnet.attr("href"), url, "TorrentKitty",
                    "站点 Torrent Size " + (size == null ? "未知" : size.text().trim()) + " · 上传日期 " + (date == null ? "未知" : date.text().trim()) + " · 未测做种状态");
                r.dateMs = SearchCore.parseDateIso(date == null ? null : date.text());
                SearchCore.Result old = results.get(r.key);
                if (old == null) results.put(r.key, r); else old.merge(r);
            } catch (IllegalArgumentException e) { unsupported++; }
        }
        if (results.isEmpty() && unsupported > 0) throw new IOException("TorrentKitty 条目缺少有效磁链；格式可能已变更");
        return new ArrayList<>(results.values());
    }
}
