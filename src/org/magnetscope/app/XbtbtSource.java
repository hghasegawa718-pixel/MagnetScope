package org.magnetscope.app;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** x磁搜 (xbtbt) search pages list real BTIH as the article link path. */
public final class XbtbtSource implements SearchCore.Source {
    public interface Fetcher { byte[] get(String url) throws IOException; }

    private static final String LABEL = "x磁搜（xbtbt）";
    private static final String ORIGIN = "https://xbtbt.com";
    private static final Pattern BTIH = Pattern.compile("(?i)([a-f0-9]{40})");

    private final Fetcher fetcher;

    public XbtbtSource() { this(SearchCore::get); }
    XbtbtSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "xbtbt"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new IOException("关键词不能为空");
        String url = ORIGIN + "/search/" + SearchCore.enc(q) + "/all/relevance/any/" + page;
        Document doc = Jsoup.parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
        Elements articles = doc.select("article.result-item");
        if (articles.isEmpty()) throw new IOException("xbtbt 搜索页没有结果条目；页面合同可能已变化");

        List<SearchCore.Result> rows = new ArrayList<SearchCore.Result>();
        for (Element article : articles) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element link = article.selectFirst("h2 a[href]");
            if (link == null) continue;
            Matcher hash = BTIH.matcher(link.attr("href"));
            if (!hash.find()) continue;
            String btih = hash.group(1).toLowerCase(Locale.ROOT);
            String title = link.attr("title");
            if (title.trim().isEmpty()) title = link.text();
            if (title.trim().isEmpty()) title = btih;
            SearchCore.Result row = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + btih + "&dn=" + SearchCore.enc(title),
                ORIGIN + link.attr("href"), LABEL,
                "xbtbt 索引；热度不是做种数，未测做种状态");
            row.addFileName(title);
            row.sizeBytes = SearchCore.parseSize(meta(article, "大小："));
            row.dateMs = SearchCore.parseDateIso(meta(article, "收录："));
            rows.add(row);
        }
        if (rows.isEmpty()) throw new IOException("xbtbt 结果条目没有可识别的 BTIH");
        return rows;
    }

    private static String meta(Element article, String prefix) {
        Elements spans = article.select("span.meta-item[title]");
        for (Element span : spans) {
            String title = span.attr("title");
            if (title.startsWith(prefix)) {
                String value = span.selectFirst(".meta-value") == null ? title : span.selectFirst(".meta-value").text();
                return value.trim();
            }
        }
        return "";
    }
}
