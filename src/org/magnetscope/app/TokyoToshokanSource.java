package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Tokyo Toshokan public HTML search; magnets carry 32-character Base32 BTIH. */
public final class TokyoToshokanSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("(?i)xt=urn:btih:([a-z0-9]+)");
    private static final List<String> ORIGINS = Arrays.asList(
        "https://tokyo-tosho.net", "https://tokyotosho.info", "https://www.tokyotosho.info");
    private static final String LABEL = "东京图书馆";
    private static final Pattern HASH = Pattern.compile("(?i)^(?:[a-f0-9]{40}|[a-z2-7]{32})$");
    private static final Pattern SIZE = Pattern.compile("(?i)([0-9]+(?:\\.[0-9]+)?)\\s*(TiB|GiB|MiB|KiB|TB|GB|MB|KB|B)\\b");
    private static final Pattern RANGE = Pattern.compile("Showing results\\s+[0-9]+\\s+to\\s+[0-9]+\\s+of\\s+[0-9]+");
    private static final Pattern DATE = Pattern.compile("Date:\\s*([0-9]{4}-[0-9]{2}-[0-9]{2}\\s+[0-9]{2}:[0-9]{2})\\s+UTC");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public TokyoToshokanSource() { this(SearchCore::get); }
    TokyoToshokanSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "tokyotosho"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    static String searchUrl(String query, int page) {
        SearchCore.requirePage(page);
        String url = ORIGINS.get(0) + "/search.php?terms=" + SearchCore.enc(query.trim()) + "&cat=0";
        return page > 1 ? url + "&page=" + page : url;
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String encoded = SearchCore.enc(query.trim());
        IOException last = new IOException("东京图书馆的所有公开入口均不可用");
        for (String origin : ORIGINS) {
            String url = origin + "/search.php?terms=" + encoded + "&cat=0";
            if (page > 1) url += "&page=" + page;
            for (int attempt = 0; attempt < 2; attempt++) {
                String body;
                try {
                    body = new String(fetcher.get(url), StandardCharsets.UTF_8);
                } catch (IOException transportFailure) {
                    if (SearchCore.isCancellation(transportFailure)) throw new java.io.InterruptedIOException("已取消");
                    last = transportFailure;
                    break; // Move immediately to next mirror on network/HTTP error
                }
                if (blocked(body)) {
                    last = new IOException("东京图书馆返回安全验证或上游超时页");
                    break;
                }
                try {
                    return parse(body, url);
                } catch (IOException failure) {
                    if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                    last = failure;
                }
            }
        }
        throw last;
    }

    private static boolean blocked(String body) {
        if (body == null) return true;
        String title = Jsoup.parse(body).title().toLowerCase(Locale.ROOT);
        return title.contains("just a moment") || title.contains("请稍候")
            || title.contains("正在进行安全验证") || title.contains("522")
            || title.contains("connection timed out");
    }
    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        if (blocked(body)) throw new IOException("东京图书馆返回安全验证或上游超时页");
        Document doc = Jsoup.parse(body, requestUrl);
        java.util.LinkedHashMap<String, SearchCore.Result> unique = new java.util.LinkedHashMap<>();
        for (Element tr : doc.select("tr")) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element magnetLink = tr.selectFirst("a[href^=magnet:?xt=urn:btih:]");
            if (magnetLink == null) continue;
            String magnet = magnetLink.attr("href");
            String hash = hash(magnet);
            if (hash == null) continue;
            Element nameLink = tr.selectFirst("a[type=application/x-bittorrent]");
            if (nameLink == null) continue;
            Element clean = nameLink.clone();
            clean.select("span.s").remove();
            String name = clean.text().trim();
            if (name.isEmpty()) continue;
            Element details = tr.selectFirst("a[href^=details.php?id=]");
            String pageUrl = details == null ? requestUrl : details.absUrl("href");
            String note = "索引提供 Base32 信息哈希 · 站点报告做种数 · 未测做种状态";
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(name, magnet, pageUrl, LABEL, note);
            } catch (IllegalArgumentException bad) {
                result = new SearchCore.Result(name, "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(name), pageUrl, LABEL, note);
            }
            String direct = nameLink.absUrl("href");
            if (direct.startsWith("https://") && direct.toLowerCase(Locale.ROOT).endsWith(".torrent")) {
                result.torrentUrl = direct;
            }
            Element footer = tr.nextElementSibling();
            if (footer != null && footer.selectFirst("td.desc-bot") != null) {
                String text = footer.selectFirst("td.desc-bot").text();
                Matcher size = SIZE.matcher(text);
                if (size.find()) result.sizeBytes = SearchCore.parseSize(size.group(1) + " " + size.group(2));
                Matcher date = DATE.matcher(text);
                if (date.find()) result.dateMs = dateMs(date.group(1));
            }
            Element seeders = footer == null ? null : footer.selectFirst("td.stats span");
            if (seeders != null) result.seeders = SearchCore.parseInt(seeders.text());
            SearchCore.Result prev = unique.putIfAbsent(result.key, result);
            if (prev != null) prev.merge(result);
        }
        List<SearchCore.Result> rows = new ArrayList<>(unique.values());
        String lower = body.toLowerCase(Locale.ROOT);
        if (rows.isEmpty() && (lower.contains("no results returned") || lower.contains("returned 0 results")
                || RANGE.matcher(body).find())) {
            return rows;
        }
        if (rows.isEmpty()) throw new IOException("东京图书馆搜索页没有可验证的磁力结果");
        return rows;
    }

    static String hash(String magnet) {
        Matcher xt = PAT_HOISTED_1.matcher(magnet);
        if (!xt.find()) return null;
        String value = xt.group(1);
        return HASH.matcher(value).matches() ? value.toLowerCase(Locale.ROOT) : null;
    }

    private static long dateMs(String text) {
        try {
            SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
            format.setLenient(false);
            format.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            ParsePosition position = new ParsePosition(0);
            Date parsed = format.parse(text, position);
            return parsed != null && position.getIndex() == text.length() ? parsed.getTime() : -1;
        } catch (IllegalArgumentException failure) { return -1; }
    }
}

