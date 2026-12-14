package org.magnetscope.app;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/**
 * ProjectJav's public movie list. The search form submits searchTerm/page and the
 * result page echoes the keyword in an h1. A no-hit query is rendered as a generic
 * "Popular movies" list, so that fallback must not be mistaken for search results.
 * Some Android egresses cannot reach the origin, so the public Jina Reader HTML
 * endpoint is a bounded fallback; its responses keep the same selectors.
 */
public final class ProjectJavSource implements SearchCore.Source {
    private static final String ORIGIN = "https://projectjav.com";
    private static final String READER = "https://r.jinaai.cn/";
    private static final String READER_LEGACY = "https://r.jina.ai/";
    private static final String LABEL = "ProjectJav（成人）";
    private static final Pattern BTIH = Pattern.compile("(?i)xt=urn:btih:([a-f0-9]{40})");
    private static final Pattern SEARCH_HEADER = Pattern.compile("<h1>\\s*Search:\\s*([^<]+?)\\s*</h1>", Pattern.CASE_INSENSITIVE);
    private static final Map<String, String> READER_HEADERS = Collections.singletonMap("X-Respond-With", "html");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher, reader;
    private volatile String lastQuery = "";
    private volatile int exhaustedAfterPage = Integer.MAX_VALUE;

    public ProjectJavSource() {
        this(SearchCore::get, ProjectJavSource::readerGetProduction);
    }
    /** Production wiring with a challenge fetcher and the public Reader HTML fallback. */
    static ProjectJavSource withReader(Fetcher fetcher) {
        return new ProjectJavSource(fetcher, ProjectJavSource::readerGetProduction);
    }
    private static byte[] readerGetProduction(String url) throws IOException {
        String target = url.startsWith(READER) ? url.substring(READER.length()) : url;
        IOException last = null;
        for (String endpoint : new String[] { READER, READER_LEGACY }) {
            try { return SearchCore.readerGet(endpoint + target, READER_HEADERS); }
            catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                last = failure;
            }
        }
        throw last != null ? last : new IOException("ProjectJav Reader 不可用");
    }
    ProjectJavSource(Fetcher fetcher) { this(fetcher, url -> { throw new IOException("no reader configured"); }); }
    ProjectJavSource(Fetcher fetcher, Fetcher reader) {
        this.fetcher = fetcher;
        this.reader = reader;
    }

    @Override public String id() { return "projectjav"; }
    @Override public String label() { return LABEL; }
    @Override public boolean enabledByDefault() { return false; }
    @Override public int timeoutMs() { return 210000; }

    static String readerUrl(String target) { return READER + SearchCore.enc(target); }

    private String fetch(String url) throws IOException {
        try {
            return new String(fetcher.get(url), StandardCharsets.UTF_8);
        } catch (IOException direct) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
            String viaReader = new String(reader.get(readerUrl(url)), StandardCharsets.UTF_8);
            String lower = viaReader.toLowerCase(Locale.ROOT);
            if (viaReader.isEmpty() || isBrowserError(viaReader) || lower.contains("just a moment")
                || lower.contains("security verification") || lower.contains("err_connection_"))
                throw direct;
            return viaReader;
        }
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String keyword = query.trim();
        if (page > 1 && keyword.equalsIgnoreCase(lastQuery) && page > exhaustedAfterPage) return new ArrayList<>();
        String url = ORIGIN + "/?searchTerm=" + SearchCore.enc(keyword) + (page > 1 ? "&page=" + page : "");
        String body = fetch(url);
        if (isBrowserError(body)) throw new IOException("ProjectJav 来源页面无法读取");
        if (!confirmsKeyword(body, keyword)) throw new IOException("ProjectJav 未确认搜索关键词");
        if (isNoHitFallback(body)) {
            lastQuery = keyword;
            exhaustedAfterPage = page - 1;
            return new ArrayList<>();
        }
        lastQuery = keyword;
        exhaustedAfterPage = hasNextPage(body, page) ? Integer.MAX_VALUE : page;
        return parse(body, url, LABEL);
    }

    static String unescape(String value) {
        String result = value;
        for (int i = 0; i < 3 && result.contains("&amp;"); i++) result = result.replace("&amp;", "&");
        return result;
    }

    static boolean confirmsKeyword(String body, String keyword) {
        Matcher matcher = SEARCH_HEADER.matcher(body);
        String submitted = null;
        while (matcher.find()) submitted = matcher.group(1);
        if (submitted == null) return false;
        submitted = unescape(submitted).replace('\u00a0', ' ').trim();
        return submitted.equalsIgnoreCase(keyword.trim().replace('\u00a0', ' '));
    }

    /** FlareSolverr can echo Chrome's own network diagnostics as HTTP 200. */
    static boolean isBrowserError(String body) {
        if (body == null) return true;
        String lower = body.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("err_connection_closed") || lower.contains("err_connection_timed_out")
            || lower.contains("err_name_not_resolved") || lower.contains("err_proxy_connection_failed")
            || lower.contains("this site can't be reached") || lower.contains("无法访问此网站");
    }
    static boolean isNoHitFallback(String body) {
        return body.contains("No movies found") || body.contains("Popular movies");
    }

    private static long parseSlashDate(String text) {
        try {
            SimpleDateFormat formatter = new SimpleDateFormat("MM/dd/yy", Locale.US);
            formatter.setTimeZone(java.util.TimeZone.getTimeZone("GMT+08:00"));
            formatter.setLenient(false);
            ParsePosition position = new ParsePosition(0);
            Date parsed = formatter.parse(text.trim(), position);
            return parsed != null && position.getIndex() == text.trim().length() ? parsed.getTime() : -1;
        } catch (RuntimeException failure) { return -1; }
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        return parse(body, requestUrl, LABEL);
    }

    static List<SearchCore.Result> parse(String body, String requestUrl, String sourceLabel) throws IOException {
        String activeLabel = (sourceLabel == null || sourceLabel.isEmpty()) ? LABEL : sourceLabel;
        Document doc = Jsoup.parse(body, requestUrl);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (Element item : doc.select("div.video-item")) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element nameLink = item.selectFirst("div.name a[href^=/movie/]");
            String movieTitle = nameLink == null ? "" : nameLink.text().replace('\u00a0', ' ').trim();
            if (movieTitle.isEmpty()) continue;
            for (Element magnetLink : item.select("a.magnet-click-track")) {
                String href = magnetLink.attr("href");
                if (!href.startsWith("magnet:")) continue;
                Matcher hash = BTIH.matcher(unescape(href));
                if (!hash.find()) continue;
                String magnet = unescape(href);
                String title = decodedName(magnet, movieTitle);
                if (!magnet.contains("&dn=")) magnet += "&dn=" + SearchCore.enc(title);
                SearchCore.Result result;
                try {
                    result = new SearchCore.Result(title, magnet,
                        nameLink.absUrl("href"), activeLabel,
                        activeLabel + " 公开列表给出信息哈希、大小、做种数和日期 · 未测做种状态");
                } catch (IllegalArgumentException bad) {
                    result = new SearchCore.Result(title,
                        "magnet:?xt=urn:btih:" + hash.group(1).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
                        nameLink.absUrl("href"), activeLabel,
                        activeLabel + " 公开列表给出信息哈希、大小、做种数和日期 · 未测做种状态");
                }
                result.sizeBytes = parseCell(item, "fa-weight-hanging");
                result.seeders = SearchCore.parseInt(cellTextByContains(item, "S:"));
                result.dateMs = parseSlashDate(cellText(item, "fa-calendar-alt"));
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
        }
        return new ArrayList<>(rows.values());
    }

    private static final Pattern DN_PATTERN = Pattern.compile("(?:^|&)dn=([^&]+)");

    private static String decodedName(String magnet, String fallback) {
        Matcher matcher = DN_PATTERN.matcher(magnet);
        if (!matcher.find()) return fallback;
        try {
            String decoded = java.net.URLDecoder.decode(matcher.group(1), "UTF-8").replace('+', ' ').trim();
            return decoded.isEmpty() ? fallback : decoded;
        } catch (java.io.UnsupportedEncodingException | IllegalArgumentException failure) { return fallback; }
    }

    private static String cellText(Element item, String iconClass) {
        for (Element cell : item.select("td")) {
            if (cell.selectFirst("i." + iconClass) != null) return cell.text().trim();
        }
        return "";
    }

    private static String cellTextByContains(Element item, String marker) {
        for (Element cell : item.select("td")) {
            if (cell.text().contains(marker)) return cell.text().trim();
        }
        return "";
    }

    private static long parseCell(Element item, String iconClass) {
        String text = cellText(item, iconClass);
        return text.isEmpty() ? -1 : SearchCore.parseSize(text);
    }

    static boolean hasNextPage(String body, int page) {
        Document doc = Jsoup.parse(body);
        int wanted = page + 1;
        for (Element link : doc.select("a.btn")) {
            if (link.text().trim().equals(String.valueOf(wanted)) && link.attr("href").contains("page=" + wanted)) return true;
        }
        return false;
    }
}