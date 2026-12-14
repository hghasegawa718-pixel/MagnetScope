package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** FindMagnet exposes direct magnet links and sizes in a small HTML table. */
public final class FindMagnetSource implements SearchCore.Source {
    private static final String ORIGIN = "https://findmagnet.org";
    private static final Pattern HASH = Pattern.compile("(?i)urn:btih:([a-f0-9]{40})");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    public FindMagnetSource() { this(SearchCore::get); }
    public static FindMagnetSource withBridge(String bridge) {
        return new FindMagnetSource(url -> SolverBridge.getNoDns(bridge, url));
    }
    FindMagnetSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "findmagnet"; }
    @Override public String label() { return "FindMagnet"; }
    @Override public boolean supportsPagination() { return true; }

    static String searchUrl(String query, int page) {
        String url = ORIGIN + "/?q=" + SearchCore.enc(query.trim());
        return page > 1 ? url + "&p=" + page : url;
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = searchUrl(query, page);
        return parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
    }

    static List<SearchCore.Result> parse(String html, String requestUrl) {
        Document doc = Jsoup.parse(html, requestUrl);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (Element anchor : doc.select("a[href]")) {
            if (Thread.currentThread().isInterrupted()) return new ArrayList<>(rows.values());
            String href = anchor.attr("href");
            if (!href.regionMatches(true, 0, "magnet:?xt=urn:btih:", 0, 19)) continue;
            Matcher hash = HASH.matcher(href);
            if (!hash.find()) continue;
            String title = anchor.text().replace('\u00a0', ' ').trim();
            String btih = hash.group(1).toLowerCase(Locale.ROOT);
            if (title.isEmpty()) title = btih;
            SearchCore.Result r = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + btih + "&dn=" + SearchCore.enc(title), requestUrl,
                LABEL(), "BTIH 与标题来自公开搜索页，站点报告大小 · 未测做种状态");
            Element cell = anchor.parent() == null ? null : anchor.parent().nextElementSibling();
            if (cell != null) r.sizeBytes = SearchCore.parseSize(cell.text().replace('\u00a0', ' ').trim());
            SearchCore.Result prev = rows.putIfAbsent(r.key, r);
            if (prev != null) prev.merge(r);
        }
        return new ArrayList<>(rows.values());
    }
    private static String LABEL() { return "FindMagnet"; }
}
