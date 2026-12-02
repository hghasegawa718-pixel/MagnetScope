package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** One bounded public HTML search request to TorrentGalaxy's public mirror. */
public final class TorrentGalaxySource implements SearchCore.Source {
    private static final String ORIGIN = "https://torrentgalaxy.online";
    private static final String LABEL = "TorrentGalaxyClone";
    private static final Pattern BTIH = Pattern.compile("(?i)urn:btih:([a-f0-9]{40})");
    private static final Pattern SIZE = Pattern.compile("[0-9]+(?:[.,][0-9]+)?\\s*[KMGT]?B");

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;

    public TorrentGalaxySource() { this(SearchCore::get); }

    TorrentGalaxySource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "torrentgalaxy"; }

    @Override public String label() { return LABEL; }

    @Override public boolean supportsPagination() { return false; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return Collections.emptyList();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = ORIGIN + "/get-posts/keywords:" + SearchCore.enc(query.trim());
        return parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        return parse(body, requestUrl, LABEL);
    }

    static List<SearchCore.Result> parse(String body, String requestUrl, String label) throws IOException {
        Document doc = Jsoup.parse(body, requestUrl);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        int malformed = 0;
        for (Element row : doc.select("div.tgxtablerow")) {
            Element magnet = row.selectFirst("a[href^=magnet:]");
            Element titleLink = row.selectFirst("a[title]");
            if (magnet == null || titleLink == null) continue;
            Matcher hash = BTIH.matcher(magnet.attr("href"));
            String title = titleLink.attr("title").trim();
            if (!hash.find() || title.isEmpty()) {
                malformed++;
                continue;
            }
            Element detail = row.selectFirst(".clickable-row[data-href], a[href^=\"/post-detail/\"]");
            String page = detail == null ? requestUrl :
                new java.net.URL(new java.net.URL(requestUrl), detail.hasAttr("data-href")
                    ? detail.attr("data-href") : detail.attr("href")).toString();
            String sizeText = "";
            for (Element badge : row.select("span.badge.badge-secondary")) {
                if (SIZE.matcher(badge.text()).matches()) {
                    sizeText = badge.text();
                    break;
                }
            }
            Element seedElement = row.selectFirst(
                "span[title=Seeders/Leechers] font[color=green] b, div.tgxtablecell span[title=Seeders/Leechers] font[color=green] b");
            String note = "公开 HTML 搜索页 · 做种数来自站点显示 · 未测下载可用性";
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(title, magnet.attr("href"), page, label, note);
            } catch (IllegalArgumentException bad) {
                result = new SearchCore.Result(title,
                    "magnet:?xt=urn:btih:" + hash.group(1).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
                    page, label, note);
            }
            result.sizeBytes = SearchCore.parseSize(sizeText);
            result.seeders = SearchCore.parseInt(seedElement == null ? null : seedElement.text());
            Element date = row.selectFirst("small.added-date");
            result.dateMs = parseDate(date == null ? null : date.text());
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        if (rows.isEmpty()) {
            String text = doc.text().toLowerCase(Locale.ROOT);
            if (malformed > 0 || !(text.contains("no results") || text.contains("nothing found"))) {
                throw new IOException(label + " 页面无可识别磁力结果；可能为验证页、空页或格式变更");
            }
        }
        return new ArrayList<>(rows.values());
    }

    private static long parseDate(String text) {
        if (text == null || !text.trim().matches("[0-9]{2}/[0-9]{2}/[0-9]{2} [0-9]{2}:[0-9]{2}")) return -1;
        SimpleDateFormat formatter = new SimpleDateFormat("dd/MM/yy HH:mm", Locale.US);
        formatter.setLenient(false);
        formatter.setTimeZone(TimeZone.getTimeZone("UTC"));
        ParsePosition position = new ParsePosition(0);
        Date date = formatter.parse(text.trim(), position);
        return date != null && position.getIndex() == text.trim().length() ? date.getTime() : -1;
    }
}
