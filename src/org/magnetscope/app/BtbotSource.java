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

/** BTBOT public HTML search: /zh/torrent/search?k=keyword */
public final class BtbotSource implements SearchCore.Source {
    private static final String ORIGIN = "https://btbot.net";
    private static final String LABEL = "BTBOT";
    private static final Pattern BTIH = Pattern.compile("(?i)urn:btih:([a-f0-9]{40})");
    private static final Pattern SIZE = Pattern.compile("[0-9]+(?:[.,][0-9]+)?\\s*[KMGT]?B", Pattern.CASE_INSENSITIVE);

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public BtbotSource() { this(SearchCore::get); }
    BtbotSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "btbot"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return Collections.emptyList();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = ORIGIN + "/zh/torrent/search?k=" + SearchCore.enc(query.trim());
        return parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        Document doc = Jsoup.parse(body, requestUrl);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (Element card : doc.select("div.torrent-card")) {
            Element titleLink = card.selectFirst("a.torrent-title");
            Element magnet = card.selectFirst("a.download-btn[href^=magnet:]");
            if (titleLink == null || magnet == null) continue;
            Matcher hash = BTIH.matcher(magnet.attr("href"));
            String title = titleLink.attr("title").trim();
            if (title.isEmpty()) title = titleLink.text().trim();
            if (!hash.find() || title.isEmpty()) continue;
            String detail = titleLink.attr("href").isEmpty() ? requestUrl :
                    new java.net.URL(new java.net.URL(requestUrl), titleLink.attr("href")).toString();
            SearchCore.Result result = new SearchCore.Result(
                    title, magnet.attr("href"), detail, LABEL,
                    "公开 HTML 搜索页 · 站点未提供做种数 · 未测下载可用性");
            String dateText = "";
            String sizeText = "";
            for (Element span : card.select(".torrent-meta span")) {
                String value = span.text().trim();
                if (value.matches("[0-9]{4}/[0-9]{2}/[0-9]{2}")) dateText = value;
                else if (SIZE.matcher(value).find()) sizeText = value;
            }
            result.sizeBytes = SearchCore.parseSize(sizeText);
            result.dateMs = parseDate(dateText);
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        String text = doc.text().toLowerCase(Locale.ROOT);
        if (rows.isEmpty() && !text.contains("搜索结果")) {
            throw new IOException("BTBOT 页面无可识别磁力结果；可能为验证页、空页或格式变更");
        }
        return new ArrayList<>(rows.values());
    }

    private static long parseDate(String text) {
        if (text == null || !text.matches("[0-9]{4}/[0-9]{2}/[0-9]{2}")) return -1;
        SimpleDateFormat formatter = new SimpleDateFormat("yyyy/MM/dd", Locale.US);
        formatter.setLenient(false);
        formatter.setTimeZone(TimeZone.getTimeZone("UTC"));
        ParsePosition position = new ParsePosition(0);
        Date date = formatter.parse(text, position);
        return date != null && position.getIndex() == text.length() ? date.getTime() : -1;
    }
}

