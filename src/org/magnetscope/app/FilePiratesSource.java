package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** S1211 filepirates.com: JS-rendered /search?q= with inline magnets in result cards. */
public final class FilePiratesSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("(?is)<article[^>]*data-url=\"(magnet:\\?xt=urn:btih:[^\"]+)\"[^>]*>(.*?)</article>");
    private static final Pattern PAT_HOISTED_2 = Pattern.compile("(?is)<h3[^>]*>(.*?)</h3>");
    private static final String ORIGIN = "https://filepirates.com";
    private static final String LABEL = "FilePirates";
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    public FilePiratesSource() { this(SearchCore::get); }
    public FilePiratesSource(Fetcher fetcher) { this.fetcher = fetcher; }
    @Override public String id() { return "filepirates"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = ORIGIN + "/search?q=" + SearchCore.enc(query.trim());
        String html = new String(fetcher.get(url), StandardCharsets.UTF_8);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        Matcher card = PAT_HOISTED_1.matcher(html);
        while (card.find()) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            String magnet = card.group(1).replace("&amp;", "&");
            String block = card.group(2);
            String title = "";
            Matcher tm = PAT_HOISTED_2.matcher(block);
            if (tm.find()) title = tm.group(1).replaceAll("<[^>]+>", "").replace("&amp;", "&").trim();
            if (title.isEmpty()) title = LABEL;
            SearchCore.Result r;
            try { r = new SearchCore.Result(title, magnet, url, LABEL, "BTIH 与磁链来自 FilePirates 搜索页 · 未测做种状态"); }
            catch (RuntimeException bad) { continue; }
            SearchCore.Result previous = rows.putIfAbsent(r.key, r);
            if (previous != null) previous.merge(r);
        }
        return new ArrayList<>(rows.values());
    }
}
