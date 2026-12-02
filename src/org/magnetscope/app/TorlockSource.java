package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.parser.Parser;

/** Torlock's documented key-free Torznab search feed, including infohash and ready magnets. */
public final class TorlockSource implements SearchCore.Source {
    private static final String BASE = "https://www.torlock.com";
    private static final String LABEL = "Torlock";
    private static final int LIMIT = 100;
    private static final Pattern ITEM = Pattern.compile("<item>(.*?)</item>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TITLE = Pattern.compile("<title[^>]*>(.*?)</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern GUID = Pattern.compile("<guid[^>]*>(.*?)</guid>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern SIZE = Pattern.compile("<size[^>]*>\\s*(\\d+)\\s*</size>", Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE = Pattern.compile("<pubDate[^>]*>(.*?)</pubDate>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern ATTR = Pattern.compile("<torznab:attr\\s+name=\"([^\"]+)\"\\s+value=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern HASH = Pattern.compile("[a-fA-F0-9]{40}");
    private static final Pattern BTIH = Pattern.compile("(?i)btih:([a-f0-9]{40})");

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;

    public TorlockSource() { this(SearchCore::get); }

    TorlockSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "torlock"; }

    @Override public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        long offset = ((long) page - 1) * LIMIT;
        String url = BASE + "/torznab/api?t=search&q=" + SearchCore.enc(query.trim())
            + "&limit=" + LIMIT + "&offset=" + offset;
        String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
        if (isChallenge(body)) throw new IOException("Torlock 返回安全验证页");
        return parse(unwrapPre(body), url);
    }

    static String unwrapPre(String body) {
        if (body == null) return "";
        String text = body.trim();
        if (text.startsWith("<rss") || text.startsWith("<?xml")) return text;
        int start = text.indexOf("<pre");
        if (start >= 0) {
            int open = text.indexOf('>', start);
            int end = text.indexOf("</pre>", start);
            if (open > 0 && end > open) {
                return text.substring(open + 1, end)
                    .replace("&lt;", "<").replace("&gt;", ">")
                    .replace("&quot;", "\"").replace("&#39;", "'")
                    .replace("&amp;", "&").trim();
            }
        }
        return body;
    }

    private static boolean isChallenge(String body) {
        String lower = body.toLowerCase(Locale.ROOT);
        return lower.contains("just a moment") || lower.contains("challenge-platform")
            || lower.contains("attention required");
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        if (!body.contains("<rss") || !body.contains("<channel")) {
            throw new IOException("Torlock Torznab 响应不是 RSS 文档");
        }
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        int unsupported = 0;
        Matcher items = ITEM.matcher(body);
        while (items.find()) {
            if (Thread.currentThread().isInterrupted()) {
                throw new java.io.InterruptedIOException("已取消");
            }
            String item = items.group(1);
            LinkedHashMap<String, String> attrs = new LinkedHashMap<>();
            Matcher attribute = ATTR.matcher(item);
            while (attribute.find()) {
                attrs.put(attribute.group(1).toLowerCase(Locale.ROOT), unescape(attribute.group(2)));
            }
            String hash = attrs.get("infohash");
            if (hash == null || !HASH.matcher(hash).matches()) {
                Matcher fromMagnet = BTIH.matcher(attrs.get("magneturl") == null ? "" : attrs.get("magneturl"));
                hash = fromMagnet.find() ? fromMagnet.group(1) : "";
            }
            String title = unescape(tag(item, TITLE)).trim();
            if (!HASH.matcher(hash).matches() || title.isEmpty()) { unsupported++; continue; }
            String normalizedHash = hash.toLowerCase(Locale.ROOT);
            String magnet = attrs.get("magneturl");
            if (magnet == null || !BTIH.matcher(magnet).find()
                    || !normalizedHash.equals(hashFromMagnet(magnet))) {
                magnet = "magnet:?xt=urn:btih:" + normalizedHash + "&dn=" + SearchCore.enc(title);
            }
            String detail = unescape(tag(item, GUID)).trim();
            if (!detail.startsWith("https://")) detail = requestUrl;
            String fallbackMagnet = "magnet:?xt=urn:btih:" + normalizedHash + "&dn=" + SearchCore.enc(title);
            String note = "官方 Torznab 公开接口 · 大小与做种数来自站点索引 · 未测下载可用性";
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(title, magnet, detail, LABEL, note);
            } catch (IllegalArgumentException bad) {
                result = new SearchCore.Result(title, fallbackMagnet, detail, LABEL, note);
            }
            long size = number(tag(item, SIZE));
            if (size > 0) result.sizeBytes = size;
            long seeders = number(attrs.get("seeders"));
            if (seeders >= 0 && seeders <= Integer.MAX_VALUE) result.seeders = (int) seeders;
            result.dateMs = SearchCore.parseDateRFC822(unescape(tag(item, DATE)));
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        if (rows.isEmpty() && unsupported > 0) {
            throw new IOException("Torlock 返回非空结果，但没有可识别的 BTIH 条目");
        }
        return new ArrayList<>(rows.values());
    }

    private static String tag(String item, Pattern pattern) {
        Matcher matcher = pattern.matcher(item);
        return matcher.find() ? matcher.group(1).trim() : "";
    }

    private static String hashFromMagnet(String magnet) {
        Matcher matcher = BTIH.matcher(magnet);
        return matcher.find() ? matcher.group(1).toLowerCase(Locale.ROOT) : "";
    }

    private static String unescape(String value) {
        return value.isEmpty() ? value : Parser.unescapeEntities(value, false);
    }

    private static long number(String value) {
        try { return Long.parseLong(value.trim()); }
        catch (Exception ignored) { return -1; }
    }
}