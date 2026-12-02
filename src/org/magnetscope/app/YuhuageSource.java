package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** 雨花阁 search contract recovered 2026-11-27: iyuhuage.fun redirects to
 *  www.iyuhuage.site; /search.php?keyword= lists /hash/<BTIH>.html cards and
 *  each detail page publishes an actual magnet link. No bridge is required. */
public final class YuhuageSource implements SearchCore.Source {
    private static final java.util.regex.Pattern PAT_HOISTED_1 = java.util.regex.Pattern.compile("(?i)/hash/([a-f0-9]{40})\\.html");
    private static final java.util.regex.Pattern PAT_HOISTED_2 = java.util.regex.Pattern.compile("(?i)magnet:\\?xt=urn:btih:[a-f0-9]{40}");
    private static final java.util.regex.Pattern PAT_HOISTED_3 = java.util.regex.Pattern.compile("(?i)\"([^\"]+\\.(?:mkv|mp4|avi|mov|rmvb|ts|zip|rar|iso|epub|pdf|flac|mp3))\"\\s*:");
    interface Fetcher { byte[] get(String url) throws IOException; }
    static final String ORIGIN = "https://www.iyuhuage.site";
    private final Fetcher fetcher;
    public YuhuageSource(){ this(SearchCore::get); }
    YuhuageSource(Fetcher fetcher){ this.fetcher = fetcher; }
    public String id(){ return "yuhuage"; }
    public String label(){ return "雨花阁"; }
    public boolean enabledByDefault(){ return true; }
    @Override public boolean supportsPagination(){ return false; }

    public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (page > 1) return Collections.emptyList();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = ORIGIN + "/search.php?keyword=" + SearchCore.enc(query.trim());
        Document doc = Jsoup.parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
        LinkedHashMap<String,String> titles = new LinkedHashMap<>();
        for (Element a : doc.select("div.search-item h3 a[href]")) {
            String href = a.attr("href");
            java.util.regex.Matcher m = PAT_HOISTED_1.matcher(href);
            if (m.find()) titles.putIfAbsent(m.group(1).toUpperCase(Locale.ROOT), a.text().trim());
        }
        if (titles.isEmpty()) throw new IOException("雨花阁搜索页未给出 /hash/ BTIH 结果");
        List<String> hashes = new ArrayList<>(titles.keySet());
        int limit = Math.min(hashes.size(), 8);
        ExecutorService pool = ParallelFetch.scopedPool(4);
        List<Future<SearchCore.Result>> futures = new ArrayList<>();
        for (int i = 0; i < limit; i++) {
            final String hash = hashes.get(i), title = titles.get(hash);
            futures.add(pool.submit(() -> {
                String detail = ORIGIN + "/hash/" + hash + ".html";
                String body = new String(fetcher.get(detail), StandardCharsets.UTF_8);
                java.util.regex.Matcher mm = PAT_HOISTED_2.matcher(body);
                if (!mm.find()) throw new IOException("雨花阁详情页缺少 magnet: " + hash);
                SearchCore.Result r = new SearchCore.Result(title, mm.group(), detail, "雨花阁", "站点公开详情页给出的磁力链接 · 未测做种状态");
                java.util.regex.Matcher fm = PAT_HOISTED_3.matcher(body);
                while (fm.find() && r.sourceFileNames.size() < 20) r.addFileName(fm.group(1));
                return r;
            }));
        }
        List<SearchCore.Result> results = new ArrayList<>();
        try {
            for (Future<SearchCore.Result> f : futures) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                try { SearchCore.Result r = f.get(8L, TimeUnit.SECONDS); if (r != null) results.add(r); }
                catch (TimeoutException | ExecutionException ignored) { }
            }
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new java.io.InterruptedIOException("已取消"); }
        finally { pool.shutdownNow(); }
        if (results.isEmpty()) throw new IOException("雨花阁详情页均未取得 magnet");
        return results;
    }
}
