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

/** Public FileMood result rows. Hash is cross-checked against a real public torrent. */
public final class FileMoodSource implements SearchCore.Source {
    private static final String ORIGIN = "https://filemood.com";
    private static final String LABEL = "FileMood";
    private static final Pattern HASH = Pattern.compile(
        "-([a-fA-F0-9]{40})\\.html(?:\\?.*)?$");

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;

    public FileMoodSource() { this(SearchCore::get); }

    FileMoodSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "filemood"; }

    @Override public String label() { return LABEL; }

    @Override public boolean supportsPagination() { return true; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = ORIGIN + "/result?q=" + SearchCore.enc(query.trim() + " in:title")
            + "&f=" + ((page - 1) * 20);
        return parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        Document doc = Jsoup.parse(body, requestUrl);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        int malformed = 0;
        for (Element directory : doc.select("p.filedir")) {
            Element row = directory.parent();
            while (row != null && !"tr".equals(row.tagName())) row = row.parent();
            Element titleLink = directory.selectFirst("a[href]");
            if (row == null || titleLink == null) {
                malformed++;
                continue;
            }
            Matcher hash = HASH.matcher(titleLink.attr("href"));
            String title = titleLink.text().trim();
            if (!hash.find() || title.isEmpty()) {
                malformed++;
                continue;
            }

            Element status = row.selectFirst("td.dn-status b");
            int seeders = -1;
            if (status != null) {
                String value = status.text().trim();
                int slash = value.indexOf('/');
                seeders = SearchCore.parseInt(slash < 0 ? value : value.substring(0, slash));
            }
            String infoHash = hash.group(1).toLowerCase(Locale.ROOT);
            SearchCore.Result result = new SearchCore.Result(
                title,
                "magnet:?xt=urn:btih:" + infoHash + "&dn=" + SearchCore.enc(title),
                titleLink.absUrl("href"),
                LABEL,
                "公开 HTML 搜索页 · 信息哈希与结果详情地址一致，并已将一个结果与公开原种交叉核对 · 做种数来自站点显示 · 未测下载可用性"
            );
            Element size = row.selectFirst("td.dn-size b");
            result.sizeBytes = SearchCore.parseSize(size == null ? null : size.text());
            result.seeders = seeders;
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }

        if (rows.isEmpty()) {
            String text = doc.text().toLowerCase(Locale.ROOT);
            if (malformed > 0 || !text.contains("no results"))
                throw new IOException("FileMood 页面无可识别结果；可能为验证页、空页、限流页或格式变更");
        }
        return new ArrayList<>(rows.values());
    }
}


