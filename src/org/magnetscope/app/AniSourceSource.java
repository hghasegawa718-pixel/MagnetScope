package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.parser.Parser;

/**
 * AniSource public HTML index. The 40-hex showprofile id is the BTIH.
 * The site publishes no literal magnet: link, so the app constructs one.
 *
 * Keyword search has only one result page. Live probes on 2026-11-21 showed
 * that both "?search=<term>&tpage=2" and "?search=<term>&page=2" redirect to
 * the unfiltered catalog at https://asnet.pw, returning the same unrelated
 * 12 hashes for any keyword. Bare "/?tpage=3" works for the catalog but does
 * not carry a keyword, so it cannot serve as search page 3.
 */
public final class AniSourceSource implements SearchCore.Source {
    private static final String ORIGIN = "https://asnet.pw";
    private static final String LABEL = "AniSource";
    private static final int LAST_PAGE = 1;
    private static final Pattern ITEM = Pattern.compile(
        "<div\\s+class=\"item\\d+\"[^>]*>(.*?)</div>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern LINK = Pattern.compile(
        "<a\\s+href=\"([^\"]*?/showprofile/([a-fA-F0-9]{40})/?)\"([^>]*)>",
        Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TITLE_ATTR = Pattern.compile("title=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern FONT_TEXT = Pattern.compile("<font[^>]*>(.*?)</font>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern CATEGORY_TAG = Pattern.compile("<span\\s+class=\"category\"[^>]*>(.*?)</span>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final Pattern DATE = Pattern.compile("Date:\\s*(\\d{4}-\\d{2}-\\d{2})\\s+at\\s+(\\d{2}:\\d{2})", Pattern.CASE_INSENSITIVE);
    interface Fetcher { byte[] get(String url) throws IOException; }
    interface PageFetcher { byte[] get(String query, int page) throws IOException; }
    private final Fetcher fetcher;
    private final PageFetcher pageFetcher;

    public AniSourceSource() { this(SearchCore::get, null); }
    AniSourceSource(Fetcher fetcher) { this(fetcher, null); }
    private AniSourceSource(Fetcher fetcher, PageFetcher pageFetcher) {
        this.fetcher = fetcher; this.pageFetcher = pageFetcher;
    }
    public static AniSourceSource withBridge(String bridge) {
        return withBridge(bridge, SearchCore::get);
    }
    public static AniSourceSource withBridge(String bridge, Fetcher fallbackFetcher) {
        return new AniSourceSource(fallbackFetcher != null ? fallbackFetcher : SearchCore::get,
            (query, page) -> SolverBridge.getAniSourcePage(bridge, query, page));
    }

    @Override public String id() { return "anisource"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    static String searchUrl(String query, int page) {
        String base = ORIGIN + "/?search=" + SearchCore.enc(query.trim());
        return page > 1 ? base + "&tpage=" + page : base;
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (page > LAST_PAGE) return new ArrayList<>();
        String url = searchUrl(query, page);
        byte[] raw = null;
        if (pageFetcher != null) {
            try {
                raw = pageFetcher.get(query.trim(), page);
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
                if (fetcher == null) throw bridgeErr;
            }
        }
        if (raw == null) raw = fetcher.get(url);
        String body = new String(raw, StandardCharsets.UTF_8);
        if (!body.contains("showprofile/") && !body.contains("class=\"content\"")) {
            throw new IOException("AniSource 搜索响应格式无法识别");
        }
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        Matcher items = ITEM.matcher(body);
        while (items.find()) {
            if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled()) throw new java.io.InterruptedIOException("已取消");
            Matcher link = LINK.matcher(items.group(1));
            if (!link.find()) continue;
            String hash = link.group(2).toLowerCase(Locale.ROOT);
            String detail = link.group(1);
            if (detail.startsWith("/")) detail = ORIGIN + detail;
            if (!detail.startsWith("https://")) detail = ORIGIN + "/";
            String title = title(link.group(3), items.group(1), hash);
            String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title);
            SearchCore.Result result = new SearchCore.Result(title, magnet, detail, LABEL,
                "信息哈希来自 AniSource 公开 showprofile 记录 · 站点不公布做种数与大小 · 未测做种状态");
            Matcher catM = CATEGORY_TAG.matcher(items.group(1));
            if (catM.find()) {
                String cat = unescape(catM.group(1)).trim().toLowerCase(Locale.ROOT);
                if (cat.contains("music") || cat.contains("audio") || cat.contains("ost")) result.fileTypes.add("音频");
                else if (cat.contains("book") || cat.contains("manga")) result.fileTypes.add("文档");
                else result.fileTypes.add("视频");
            } else if (result.fileTypes.isEmpty()) {
                result.fileTypes.add("视频");
            }
            result.dateMs = parseDate(items.group(1));
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(rows.values());
    }

    private static String title(String linkTail, String item, String hash) {
        Matcher attr = TITLE_ATTR.matcher(linkTail);
        String value = attr.find() ? unescape(attr.group(1)) : "";
        if (value.startsWith("Download ")) value = value.substring("Download ".length()).trim();
        if (!value.isEmpty()) return value;
        Matcher font = FONT_TEXT.matcher(item);
        if (font.find()) {
            String inner = unescape(font.group(1)).trim();
            if (!inner.isEmpty()) return inner;
        }
        return "urn:btih:" + hash;
    }

    private static long parseDate(String item) {
        Matcher matcher = DATE.matcher(item);
        if (!matcher.find()) return -1;
        try {
            SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm Z", Locale.US);
            format.setLenient(false);
            ParsePosition position = new ParsePosition(0);
            Date parsed = format.parse(matcher.group(1) + " " + matcher.group(2) + " -0900", position);
            return parsed != null && position.getIndex() > 0 ? parsed.getTime() : -1;
        } catch (RuntimeException e) { return -1; }
    }

    private static String unescape(String value) {
        return value.isEmpty() ? value : Parser.unescapeEntities(value, false);
    }
}
