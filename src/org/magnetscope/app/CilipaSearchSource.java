package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/**
 * Cilipa's public keyword search at cilipa.com. Its HTML result rows already carry
 * the site's magnet links and real BTIH; the page needs a browser challenge solver.
 * Distinct from CilibofangSource, which uses a different domain's DHT API.
 */
public final class CilipaSearchSource implements SearchCore.Source {
    private static final String ORIGIN = "https://cilipa.com";
    private static final String LABEL = "Cilipa 磁力爬搜索";
    /** The site injects this fixed hash into every page, including no-result pages. */
    private static final String SITE_HASH = "2f73a0fed6d54d315dccce998d37383f63c7615c";
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    public CilipaSearchSource() { this(SearchCore::get); }
    CilipaSearchSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "cilipa-search"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String keyword = query.trim();
        String url = ORIGIN + "/search/" + SearchCore.encPathSegment(keyword) + (page > 1 ? "?page=" + page : "");
        String html = new String(fetcher.get(url), StandardCharsets.UTF_8);
        String lower = html.toLowerCase(Locale.ROOT);
        org.jsoup.nodes.Document probe = Jsoup.parse(html);
        String pageTitle = probe.title().toLowerCase(Locale.ROOT);
        if (pageTitle.contains("just a moment") || pageTitle.contains("请稍候")) throw new IOException("Cilipa 返回验证页");
        LinkedHashMap<String, SearchCore.Result> rows = parse(html, url, keyword);
        if (rows.isEmpty() && lower.contains("<title") && !lower.contains(keyword.toLowerCase(Locale.ROOT)))
            throw new IOException("Cilipa 未返回关键词结果");
        return new ArrayList<>(rows.values());
    }

    static LinkedHashMap<String, SearchCore.Result> parse(String html, String url, String keyword) {
        Document doc = Jsoup.parse(html, url);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        String[] words = keyword.toLowerCase(Locale.ROOT).split("\\s+");
        for (Element link : doc.select("h5.item-title > a[href^=magnet:]")) {
            String title = link.text().replace('\u00a0', ' ').trim();
            if (title.isEmpty()) continue;
            String lower = title.toLowerCase(Locale.ROOT);
            boolean matched = false;
            for (String word : words) if (!word.isEmpty() && lower.contains(word)) { matched = true; break; }
            if (!matched) continue;
            String magnet = link.attr("href").replace("&amp;", "&");
            if (!magnet.contains("xt=urn:btih:")) continue;
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(title, magnet, url, LABEL, "Cilipa 搜索页公布磁链 · 未测做种状态");
            } catch (IllegalArgumentException bad) { continue; }
            if (result.key.endsWith(SITE_HASH)) continue;
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return rows;
    }
}
