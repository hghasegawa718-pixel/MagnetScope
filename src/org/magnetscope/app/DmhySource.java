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

/** 動漫花園 DMHY public keyword RSS: each item carries a real magnet enclosure. */
public final class DmhySource implements SearchCore.Source {
    private static final String ORIGIN = "https://share.dmhy.org";
    private static final String LABEL = "動漫花園 DMHY";
    private static final Pattern ITEM = Pattern.compile("<item>(.*?)</item>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TITLE = Pattern.compile("<title[^>]*>(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern LINK = Pattern.compile("<link[^>]*>(.*?)</link>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern DATE = Pattern.compile("<pubDate[^>]*>(.*?)</pubDate>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern ENCLOSURE = Pattern.compile("<enclosure[^>]+url\\s*=\\s*\"([^\"]+)\"", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern BTIH = Pattern.compile("magnet:\\?xt=urn:btih:([a-zA-Z2-7]{32}|[a-fA-F0-9]{40})[^'\"<\\s]*", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRACKER_PARAM = Pattern.compile("(?i)&tr=([^&]+)");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public DmhySource() { this(SearchCore::get); }
    DmhySource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "dmhy"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    static String searchUrl(String query) {
        return ORIGIN + "/topics/rss/rss.xml?keyword=" + SearchCore.enc(query.trim());
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String body = new String(fetcher.get(searchUrl(query)), StandardCharsets.UTF_8);
        if (!body.contains("<rss") || !body.contains("<channel")) throw new IOException("DMHY 搜索响应不是 RSS 文档");
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        Matcher items = ITEM.matcher(body);
        while (items.find()) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            String item = items.group(1);
            String title = unescape(tag(item, TITLE)).trim();
            String detail = unescape(tag(item, LINK)).trim();
            if (detail.startsWith("http://" + ORIGIN.substring(8))) detail = "https://" + detail.substring(7);
            if (!detail.startsWith("https://")) detail = ORIGIN + "/";
            long date = SearchCore.parseDateRFC822(unescape(tag(item, DATE)));
            String enclosure = unescape(tag(item, ENCLOSURE));
            Matcher magnet = BTIH.matcher(enclosure);
            if (!magnet.find()) continue;
            String hash = magnet.group(1).toLowerCase(Locale.ROOT);
            // Some RSS items repeat dozens of trackers and exceed the 32 KiB magnet limit.
            // Keep the publisher hash, the real title and a bounded tracker subset.
            StringBuilder compact = new StringBuilder("magnet:?xt=urn:btih:").append(hash)
                .append("&dn=").append(SearchCore.enc(title));
            Matcher trackers = TRACKER_PARAM.matcher(magnet.group());
            int kept = 0;
            while (trackers.find() && kept < 4) {
                String tracker = trackers.group(1);
                if (tracker.length() <= 512) { compact.append("&tr=").append(tracker); kept++; }
            }
            String uri = compact.toString();
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(
                    title.isEmpty() ? "urn:btih:" + hash : title, uri, detail, LABEL,
                    "信息哈希来自 DMHY 公开 RSS 的 magnet enclosure · 未测做种状态");
            } catch (IllegalArgumentException bad) {
                result = new SearchCore.Result(
                    title.isEmpty() ? "urn:btih:" + hash : title,
                    "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title.isEmpty() ? hash : title),
                    detail, LABEL, "信息哈希来自 DMHY 公开 RSS 的 magnet enclosure · 未测做种状态");
            }
            if (date > 0) result.dateMs = date;
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(rows.values());
    }

    private static String tag(String item, Pattern pattern) {
        Matcher matcher = pattern.matcher(item);
        return matcher.find() ? matcher.group(1).trim() : "";
    }

    private static String unescape(String value) {
        return value.isEmpty() ? value : Parser.unescapeEntities(value, false);
    }
}
