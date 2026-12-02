package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** redestorrents.com: search results link to detail pages publishing full magnet BTIHs. */
public final class RedestorrentsSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("(?is)<a[^>]*href=\"(https://redestorrents\\.com/[^\"]*?download/)\"[^>]*>(.*?)</a>");
    private static final Pattern PAT_HOISTED_2 = Pattern.compile("(?i)magnet:\\?xt=urn:btih:([a-f0-9]{40})[^\"'<>\\s]*");
    private static final String ORIGIN = "https://redestorrents.com";
    private static final String LABEL = "Redes Torrents";
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    public RedestorrentsSource() { this(SearchCore::get); }
    public RedestorrentsSource(Fetcher fetcher) { this.fetcher = fetcher; }
    @Override public String id() { return "redestorrents"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String searchUrl = ORIGIN + "/index.php?busca=" + SearchCore.enc(query.trim());
        String html = new String(fetcher.get(searchUrl), StandardCharsets.UTF_8);
        LinkedHashMap<String, String> links = new LinkedHashMap<>();
        Matcher card = PAT_HOISTED_1.matcher(html);
        while (card.find()) {
            String title = card.group(2).replaceAll("(?is)<[^>]+>", "").trim();
            if (title.isEmpty()) title = LABEL;
            links.putIfAbsent(card.group(1), title);
        }
        List<SearchCore.Result> rows = new ArrayList<>();
        int used = 0;
        for (java.util.Map.Entry<String, String> e : links.entrySet()) {
            if (used >= 3) break;
            used++;
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            String detail = new String(fetcher.get(e.getKey()), StandardCharsets.UTF_8);
            Matcher m = PAT_HOISTED_2.matcher(detail);
            if (!m.find()) continue;
            String magnet = m.group().replace("&amp;", "&");
            SearchCore.Result r;
            try { r = new SearchCore.Result(e.getValue(), magnet, e.getKey(), LABEL,
                    "BTIH 来自 redestorrents.com 详情页 · 未测做种状态"); }
            catch (RuntimeException bad) { continue; }
            rows.add(r);
        }
        return rows;
    }
}
