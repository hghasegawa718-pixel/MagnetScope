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
    /** Bridge-backed variant for installations where the site answers the
     *  device HTTP stack with a Turnstile page; the split Scrapling session
     *  returns the same /hash/ cards. */
    public static YuhuageSource withBridge(String bridge) {
        return new YuhuageSource(url -> SolverBridge.get(bridge, url));
    }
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
        List<SearchCore.Result> results = new ArrayList<>();
        for (Element card : doc.select("div.search-item")) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element link = card.selectFirst("h3 a[href]");
            if (link == null) continue;
            java.util.regex.Matcher m = PAT_HOISTED_1.matcher(link.attr("href"));
            if (!m.find()) continue;
            String hash = m.group(1).toUpperCase(Locale.ROOT);
            String title = link.text().trim();
            if (title.isEmpty()) continue;
            String detail = ORIGIN + "/hash/" + hash + ".html";
            SearchCore.Result r = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + hash, detail, "雨花阁",
                "站点公开搜索页给出的 BTIH 与文件名 · 未测做种状态");
            java.util.regex.Matcher fm = PAT_HOISTED_3.matcher(card.text());
            while (fm.find() && r.sourceFileNames.size() < 20) r.addFileName(fm.group(1));
            results.add(r);
        }
        if (results.isEmpty()) throw new IOException("雨花阁搜索页未给出 /hash/ BTIH 结果");
        return results;
    }
}
