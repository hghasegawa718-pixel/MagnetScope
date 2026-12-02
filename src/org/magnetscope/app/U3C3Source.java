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

/**
 * U3C3 public torrent list. Its search form uses a short-lived token that the site
 * prints next to the search button; requests with a stale token silently fall back to
 * the front page, so the token is read from the home page before each search and the
 * returned pagination is checked for the submitted keyword.
 */
public final class U3C3Source implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("var search_nm = \"([^\"]*)\"");
    private static final String ORIGIN = "https://u3c3u3c3.u3c3u3c3u3c3.com";
    private static final String LABEL = "U3C3（成人）";
    private static final Pattern TOKEN = Pattern.compile("(?m)^[ \\t]*var nmefafej\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern BTIH = Pattern.compile("(?i)xt=urn:btih:([a-f0-9]{40})");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public U3C3Source() { this(SearchCore::get); }
    U3C3Source(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "u3c3"; }
    @Override public String label() { return LABEL; }
    @Override public boolean enabledByDefault() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String keyword = SearchCore.enc(query.trim());
        String token = token(home());
        String url = ORIGIN + "/?search2=" + SearchCore.enc(token) + "&search=" + keyword + "&p=" + page;
        String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
        if (!confirmsKeyword(body, query.trim())) {
            // A token can rotate between the home and list requests. One fresh attempt
            // distinguishes rotation from a page that simply ignores the keyword.
            token = token(home());
            url = ORIGIN + "/?search2=" + SearchCore.enc(token) + "&search=" + keyword + "&p=" + page;
            body = new String(fetcher.get(url), StandardCharsets.UTF_8);
            if (!confirmsKeyword(body, query.trim())) throw new IOException("U3C3 搜索令牌已失效");
        }
        List<SearchCore.Result> parsed = parse(body, url);
        List<SearchCore.Result> matched = new ArrayList<>();
        for (SearchCore.Result row : parsed) {
            if (titleMatches(row.title, query.trim())) matched.add(row);
        }
        // The site echoes the keyword but lists an arbitrary catalogue when nothing
        // matches. Keep only titled matches; an empty page is an honest no-result.
        return matched;
    }

    private String home() throws IOException {
        return new String(fetcher.get(ORIGIN + "/"), StandardCharsets.UTF_8);
    }

    static String token(String home) throws IOException {
        Matcher matcher = TOKEN.matcher(home);
        String token = null;
        while (matcher.find()) token = matcher.group(1).trim();
        if (token == null || token.isEmpty()) throw new IOException("U3C3 首页未提供搜索令牌");
        return token;
    }

    /** The paginator JS repeats the submitted keyword; a stale token leaves it empty. */
    static boolean confirmsKeyword(String body, String keyword) {
        Matcher matcher = PAT_HOISTED_1.matcher(body);
        while (matcher.find()) {
            String value = matcher.group(1);
            if (value.equals(keyword) || value.equals(SearchCore.enc(keyword))) return true;
        }
        return false;
    }

    /**
     * The page echoes the keyword in its paginator even when it ignores the search.
     * Require at least one listed title to contain a keyword token before accepting rows.
     */
    static List<String> keywordTokens(String keyword) {
        List<String> tokens = new ArrayList<>();
        for (String part : keyword.trim().toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (part.length() >= 3) tokens.add(part);
        }
        if (tokens.isEmpty()) tokens.add(keyword.trim().toLowerCase(Locale.ROOT));
        return tokens;
    }

    static boolean titleMatches(String title, String keyword) {
        String lower = title.toLowerCase(Locale.ROOT);
        for (String token : keywordTokens(keyword)) if (lower.contains(token)) return true;
        return false;
    }

    static boolean confirmsResults(String body, String keyword) {
        Document doc = Jsoup.parse(body);
        for (Element row : doc.select("table.torrent-list tr")) {
            Element detail = row.selectFirst("a[href^=/view?id=]");
            if (detail == null) continue;
            if (titleMatches(detail.text(), keyword)) return true;
        }
        return false;
    }

    private static long parseDate(String text) {
        try {
            java.text.SimpleDateFormat formatter = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
            formatter.setTimeZone(java.util.TimeZone.getTimeZone("GMT+08:00"));
            formatter.setLenient(false);
            java.util.Date parsed = formatter.parse(text.trim());
            return parsed == null ? -1 : parsed.getTime();
        } catch (java.text.ParseException failure) { return -1; }
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        Document doc = Jsoup.parse(body, requestUrl);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (Element row : doc.select("table.torrent-list tr")) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element detail = row.selectFirst("a[href^=/view?id=]");
            Element magnet = row.selectFirst("a[href^=magnet:?xt=]");
            if (detail == null || magnet == null) continue;
            Matcher hash = BTIH.matcher(magnet.attr("href"));
            if (!hash.find()) continue;
            String title = detail.text().replace('\u00a0', ' ').trim();
            if (title.isEmpty()) continue;
            String published = magnet.attr("href").replace("&amp;", "&");
            String uri = published + (published.contains("&dn=") ? "" : "&dn=" + SearchCore.enc(title));
            String note = "U3C3 公开列表提供信息哈希 · 站点报告大小与日期 · 未测做种状态";
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(title, uri, detail.absUrl("href"), LABEL, note);
            } catch (IllegalArgumentException bad) {
                result = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash.group(1).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
                    detail.absUrl("href"), LABEL, note);
            }
            org.jsoup.select.Elements cells = row.select("td");
            if (cells.size() >= 4) result.sizeBytes = SearchCore.parseSize(cells.get(3).text());
            if (cells.size() >= 5) result.dateMs = parseDate(cells.get(4).text());
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(rows.values());
    }
}
