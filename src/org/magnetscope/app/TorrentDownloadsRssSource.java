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

/** TorrentDownloads' public search RSS exposes info_hash directly, without detail requests. */
public final class TorrentDownloadsRssSource implements SearchCore.Source {
    private static final String ORIGIN = "https://www.torrentdownloads.pro";
    private static final String LABEL = "TorrentDownloads";
    private static final Pattern ITEM = Pattern.compile("<item>(.*?)</item>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TITLE = Pattern.compile("<title[^>]*>(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern LINK = Pattern.compile("<link[^>]*>(.*?)</link>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern HASH = Pattern.compile("<info_hash[^>]*>\\s*([a-fA-F0-9]{40})\\s*</info_hash>", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIZE = Pattern.compile("<size[^>]*>\\s*(\\d+)\\s*</size>", Pattern.CASE_INSENSITIVE);
    private static final Pattern SEEDS = Pattern.compile("<seeders[^>]*>\\s*(\\d+)\\s*</seeders>", Pattern.CASE_INSENSITIVE);
    private static final Pattern LECHERS = Pattern.compile("<leechers[^>]*>\\s*(\\d+)\\s*</leechers>", Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE = Pattern.compile("<pubDate[^>]*>(.*?)</pubDate>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    interface Fetcher { byte[] get(String url) throws IOException; }
    interface PageFetcher { String get(String query, int page) throws IOException; }

    private final Fetcher fetcher;
    private final PageFetcher pageFetcher;

    public TorrentDownloadsRssSource() { this(SearchCore::get, null); }
    public TorrentDownloadsRssSource(Fetcher fetcher) { this(fetcher, null); }
    private TorrentDownloadsRssSource(Fetcher fetcher, PageFetcher pageFetcher) {
        this.fetcher = fetcher; this.pageFetcher = pageFetcher;
    }
    public static TorrentDownloadsRssSource withBridge(String bridge) {
        return withBridge(bridge, SearchCore::get);
    }
    public static TorrentDownloadsRssSource withBridge(String bridge, Fetcher fallbackFetcher) {
        return new TorrentDownloadsRssSource(fallbackFetcher != null ? fallbackFetcher : SearchCore::get,
            (q, p) -> SolverBridge.getTorrentDownloadsHits(bridge, q, p));
    }

    @Override public String id() { return "torrentdownloads"; }

    @Override public String label() { return LABEL; }

    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (page > 1) return new ArrayList<>();
        String url = ORIGIN + "/rss.xml?type=search&search=" + SearchCore.enc(query.trim());
        if (pageFetcher != null) {
            try {
                return parseCompact(pageFetcher.get(query.trim(), page));
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
                if (fetcher == null) throw bridgeErr;
            }
        }
        String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
        if (isChallenge(body)) throw new IOException("TorrentDownloads 返回安全验证页");
        return parse(body, url);
    }

    private static boolean isChallenge(String body) {
        String lower = body.toLowerCase(Locale.ROOT);
        return lower.contains("<html") && !lower.contains("<rss");
    }

    static List<SearchCore.Result> parseCompact(String body) throws IOException {
        org.json.JSONObject root;
        try { root = new org.json.JSONObject(body); }
        catch (Exception bad) { throw new IOException("TorrentDownloads 桥结果无法识别", bad); }
        org.json.JSONArray hits = root.optJSONArray("hits");
        if (hits == null) throw new IOException("TorrentDownloads 桥结果缺少 hits");
        LinkedHashMap<String, SearchCore.Result> out = new LinkedHashMap<String, SearchCore.Result>();
        for (int i=0;i<hits.length();i++) {
            org.json.JSONObject item = hits.optJSONObject(i);
            if (item == null) continue;
            String h = item.optString("hash", "").trim();
            if (!h.matches("(?i)[0-9a-f]{40}") || SearchCore.isAllSameHex(h)) continue;
            String lowerHash = h.toLowerCase(Locale.ROOT);
            String title = item.optString("title", lowerHash);
            String details = item.optString("details", ORIGIN + "/");
            if (!SearchCore.canFetchUrl(details)) details = ORIGIN + "/";
            try {
                SearchCore.Result r = new SearchCore.Result(title,
                    "magnet:?xt=urn:btih:" + lowerHash + "&dn=" + SearchCore.enc(title),
                    details, LABEL,
                    "公开搜索页与详情页提供 BTIH 和标题 · 未测下载可用性");
                long sz = item.optLong("size", -1L);
                if (sz <= 0) sz = SearchCore.parseSize(item.optString("size", ""));
                if (sz > 0) r.sizeBytes = sz;
                int sd = SearchCore.parseInt(item.optString("seeders", ""));
                if (sd >= 0) r.seeders = sd;
                long dt = SearchCore.parseDateRFC822(item.optString("date", ""));
                if (dt <= 0 && item.optString("date", "").length() >= 10) {
                    dt = SearchCore.parseDateIso(item.optString("date", "").substring(0, 10));
                }
                if (dt > 0) r.dateMs = dt;
                SearchCore.Result prev = out.putIfAbsent(r.key, r);
                if (prev != null) prev.merge(r);
            } catch (IllegalArgumentException ignored) { }
        }
        return new ArrayList<SearchCore.Result>(out.values());
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        if (!body.contains("<rss")) throw new IOException("TorrentDownloads RSS 响应不是 RSS 文档");
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        int unsupported = 0;
        Matcher items = ITEM.matcher(body);
        while (items.find()) {
            if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled()) {
                throw new java.io.InterruptedIOException("已取消");
            }
            String item = items.group(1);
            Matcher hashMatcher = HASH.matcher(item);
            String title = unescape(tag(item, TITLE)).trim();
            if (!hashMatcher.find() || title.isEmpty()) { unsupported++; continue; }
            String hash = hashMatcher.group(1).toLowerCase(Locale.ROOT);
            String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title);
            String detail = unescape(tag(item, LINK)).trim();
            if (detail.startsWith("/")) detail = ORIGIN + detail;
            if (!detail.startsWith("https://")) detail = requestUrl;
            SearchCore.Result result = new SearchCore.Result(title, magnet, detail, LABEL,
                "公开搜索 RSS 提供 info_hash 与站点做种快照 · 未测下载可用性");
            long size = number(tag(item, SIZE));
            if (size > 0) result.sizeBytes = size;
            long seeders = number(tag(item, SEEDS));
            if (seeders >= 0 && seeders <= Integer.MAX_VALUE) result.seeders = (int) seeders;
            result.dateMs = SearchCore.parseDateRFC822(unescape(tag(item, DATE)));
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        if (rows.isEmpty() && unsupported > 0) {
            throw new IOException("TorrentDownloads 返回非空结果，但没有可识别的 info_hash");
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

    private static long number(String value) {
        try { return Long.parseLong(value.trim()); }
        catch (Exception ignored) { return -1; }
    }
}