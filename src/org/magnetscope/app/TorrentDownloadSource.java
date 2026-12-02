package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.Date;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.jsoup.parser.Parser;

/** TorrentDownload public HTML search; the public RSS supplies the same detail-path hash. */
public final class TorrentDownloadSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("Size:\\s*([0-9.,]+\\s*[KMGT]?B)", Pattern.CASE_INSENSITIVE);
    private static final String ORIGIN = "https://www.torrentdownload.info";
    private static final String LABEL = "TorrentDownload";
    private static final String READER = "https://r.jinaai.cn/";
    private static final Pattern DETAIL = Pattern.compile("/([a-fA-F0-9]{40})/.*");
    private static final Pattern ITEM = Pattern.compile("<item>(.*?)</item>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TITLE = Pattern.compile("<title[^>]*>(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern LINK = Pattern.compile("<link[^>]*>\\s*([^<\\r\\n]+)");
    private static final Pattern DESCRIPTION = Pattern.compile("<description[^>]*>(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?</description>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern HASH = Pattern.compile("Hash:\\s*([a-fA-F0-9]{40})", Pattern.CASE_INSENSITIVE);
    private static final Pattern SEEDS = Pattern.compile("Seeds:\\s*([\\d,]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE = Pattern.compile("<pubdate[^>]*>(.*?)</pubdate>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    interface Fetcher { byte[] get(String url) throws IOException; }
    interface HeaderFetcher { byte[] get(String url, Map<String, String> headers) throws IOException; }
    private final Fetcher fetcher;
    private final HeaderFetcher headerFetcher;
    public TorrentDownloadSource() { this(SearchCore::get, SearchCore::readerGet); }
    TorrentDownloadSource(Fetcher fetcher) { this(fetcher, null); }
    TorrentDownloadSource(Fetcher fetcher, HeaderFetcher headerFetcher) {
        this.fetcher = fetcher;
        this.headerFetcher = headerFetcher;
    }

    @Override public String id() { return "torrentdownload"; }
    @Override public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String encoded = SearchCore.enc(query.trim());
        String url = ORIGIN + "/search?q=" + encoded + "&p=" + page;
        List<SearchCore.Result> direct;
        try {
            direct = parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
        } catch (IOException failure) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            try {
                direct = parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
            } catch (IOException second) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                direct = new ArrayList<>();
            }
        }
        if (!direct.isEmpty()) return direct;
        // The feed ignores p=, so only the first page may be served from it.
        if (headerFetcher == null || page != 1 || !SearchCore.readerAvailable(READER)) return direct;
        String feedUrl = ORIGIN + "/feed?q=" + encoded;
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Return-Format", "html");
        headers.put("X-Respond-With", "html");
        headers.put("X-No-Cache", "true");
        headers.put("X-Cache-Tolerance", "0");
        headers.put("X-Timeout", "30");
        try {
            String body = new String(headerFetcher.get(READER + feedUrl, headers), StandardCharsets.UTF_8);
            if (body.toLowerCase(Locale.ROOT).contains("<rss")) {
                List<SearchCore.Result> rows = parseFeed(body, feedUrl);
                if (!rows.isEmpty()) return rows;
            }
        } catch (IOException failure) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
        }
        return direct;
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        Document doc = Jsoup.parse(body, requestUrl);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (Element row : doc.select("table.table2 tr")) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element link = row.selectFirst("td.tdleft .tt-name a[href]");
            if (link == null) continue;
            String href = link.attr("href");
            java.util.regex.Matcher match = DETAIL.matcher(href);
            if (!match.find()) continue;
            String hash = match.group(1).toLowerCase(Locale.ROOT);
            String title = link.text().trim();
            if (title.isEmpty()) continue;
            SearchCore.Result result = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title),
                link.absUrl("href"), LABEL,
                "信息哈希取自站方公开详情路径 · 详情页公布的种子直链 · 站点报告的大小和做种数 · 未测做种状态");
            result.torrentUrl = directTorrent(hash);
            Elements normal = row.select("td.tdnormal");
            if (normal.size() >= 2) result.sizeBytes = SearchCore.parseSize(normal.get(1).text());
            Element seeds = row.selectFirst("td.tdseed");
            if (seeds != null) result.seeders = SearchCore.parseInt(seeds.text().replace(",", ""));
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        if (rows.isEmpty() && doc.select("table.table2 .tt-name a[href^=/]").size() > 2) {
            throw new IOException("TorrentDownload 页面有链接但没有可验证详情哈希");
        }
        return new ArrayList<>(rows.values());
    }

    /** The site RSS and the detail page carry the same BTIH in Hash: and magnet:?xt=urn:btih:. */
    static List<SearchCore.Result> parseFeed(String body, String requestUrl) {
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        Matcher items = ITEM.matcher(body);
        while (items.find()) {
            if (Thread.currentThread().isInterrupted()) throw new RuntimeException(new java.io.InterruptedIOException("已取消"));
            String item = items.group(1);
            String title = unescape(tag(item, TITLE)).trim();
            Matcher hash = HASH.matcher(item);
            if (title.isEmpty() || !hash.find()) continue;
            String value = hash.group(1).toLowerCase(Locale.ROOT);
            String magnet = "magnet:?xt=urn:btih:" + value + "&dn=" + SearchCore.enc(title);
            String detail = unescape(tag(item, LINK)).trim();
            if (detail.startsWith("/")) detail = ORIGIN + detail;
            if (!detail.startsWith("https://")) detail = requestUrl;
            SearchCore.Result result = new SearchCore.Result(title, magnet, detail, LABEL,
                "公开搜索 RSS 的 Hash 与详情磁链一致 · 详情页公布的种子直链 · 站点报告的做种数 · 未测做种状态");
            result.torrentUrl = directTorrent(value);
            String description = unescape(tag(item, DESCRIPTION));
            Matcher size = PAT_HOISTED_1.matcher(description);
            if (size.find()) result.sizeBytes = SearchCore.parseSize(size.group(1));
            Matcher seeds = SEEDS.matcher(description);
            if (seeds.find()) result.seeders = SearchCore.parseInt(seeds.group(1).replace(",", ""));
            result.dateMs = parseFeedDate(unescape(tag(item, DATE)));
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(rows.values());
    }

    /** Detail pages publish itorrents.net/torrent/<BTIH>.torrent; the hash alone is enough. */
    static String directTorrent(String hash) {
        return "https://itorrents.net/torrent/" + hash.toLowerCase(Locale.ROOT) + ".torrent";
    }

    private static String tag(String item, Pattern pattern) {
        Matcher matcher = pattern.matcher(item);
        return matcher.find() ? matcher.group(1).trim() : "";
    }

    private static String unescape(String value) {
        return value.isEmpty() ? value : Parser.unescapeEntities(value, false);
    }

    /** The site publishes "31 Mar 2011 20:51:29 +0200" without an RFC 822 weekday. */
    private static long parseFeedDate(String value) {
        if (value == null) return -1;
        String text = value.trim();
        SimpleDateFormat parser = new SimpleDateFormat("dd MMM yyyy HH:mm:ss Z", Locale.US);
        parser.setLenient(false);
        parser.setTimeZone(TimeZone.getTimeZone("UTC"));
        ParsePosition position = new ParsePosition(0);
        Date parsed = parser.parse(text, position);
        return parsed != null && position.getIndex() == text.length() ? parsed.getTime() : -1;
    }
}
