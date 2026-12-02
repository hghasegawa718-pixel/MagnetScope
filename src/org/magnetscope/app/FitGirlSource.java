package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.parser.Parser;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** FitGirl's public WordPress REST search: post content publishes real magnet links. */
public final class FitGirlSource implements SearchCore.Source {
    private static final String ORIGIN = "https://fitgirl-repacks.site";
    private static final String LABEL = "FitGirl Repacks";
    private static final Pattern MAGNET = Pattern.compile("magnet:\\?xt=urn:btih:[a-fA-F0-9]{40}[^\"'<\\s]*");
    private static final Pattern DISPLAY = Pattern.compile("[?&]dn=([^&\"'\\s]+)");
    private static final Pattern REPACK_SIZE = Pattern.compile(
        "Repack Size:\\s*(?:from\\s+)?([0-9]+(?:[.,][0-9]+)?)(?:/[0-9]+(?:[.,][0-9]+)?)?\\s*([KMGTP]?B)",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern ISO_TIME = Pattern.compile(
        "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    private final Fetcher fallback;

    public FitGirlSource() { this(SearchCore::get, null); }
    FitGirlSource(Fetcher fetcher) { this(fetcher, null); }
    FitGirlSource(Fetcher fetcher, Fetcher fallback) {
        this.fetcher = fetcher;
        this.fallback = fallback;
    }

    /** Prefer the public WordPress REST endpoint; use the browser bridge only if direct fails. */
    public static FitGirlSource withFallback(Fetcher direct, Fetcher fallback) {
        return new FitGirlSource(direct, fallback);
    }

    @Override public String id() { return "fitgirl"; }
    @Override public String label() { return LABEL; }

    static String searchUrl(String query, int page) {
        SearchCore.requirePage(page);
        return ORIGIN + "/wp-json/wp/v2/posts?search=" + SearchCore.enc(query.trim())
            + "&per_page=20&page=" + page;
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String target = searchUrl(query, page);
        String body;
        try {
            body = new String(fetcher.get(target), StandardCharsets.UTF_8);
        } catch (IOException directFailure) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            // WordPress returns HTTP 400 when the requested page is past the last
            // result page. That is a valid empty result, not a reason to pay for a
            // full browser challenge round.
            if (directFailure instanceof SearchCore.HttpStatusFailure
                && ((SearchCore.HttpStatusFailure) directFailure).status == 400) return new ArrayList<>();
            if (fallback == null) throw directFailure;
            body = new String(fallback.get(target), StandardCharsets.UTF_8);
        }
        JSONArray posts;
        try { posts = new JSONArray(body); }
        catch (JSONException e) { throw new IOException("FitGirl WordPress 接口响应不是 JSON 数组", e); }

        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (int i = 0; i < posts.length(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            JSONObject post;
            try { post = posts.getJSONObject(i); }
            catch (JSONException e) { throw new IOException("FitGirl 搜索条目格式无法识别", e); }

            JSONObject contentObj = post.optJSONObject("content");
            JSONObject titleObj = post.optJSONObject("title");
            String renderedContent = contentObj == null ? "" : contentObj.optString("rendered", "");
            String content = unescape(renderedContent);
            String plain = content
                .replaceAll("<[^>]+>", " ").replace('\u00a0', ' ').replaceAll("\\s+", " ").trim();
            String postTitle = plainTitle(titleObj == null ? "" : titleObj.optString("rendered", ""));
            String detail = normalizePage(post.optString("link", ""));
            long date = parseDate(post.optString("date_gmt", post.optString("date", "")));
            Matcher size = REPACK_SIZE.matcher(plain);
            long sizeBytes = size.find() ? SearchCore.parseSize(size.group(1) + " " + size.group(2)) : -1;

            Matcher magnets = MAGNET.matcher(content);
            while (magnets.find()) {
                String uri = magnets.group();
                Matcher display = DISPLAY.matcher(uri);
                String title = postTitle;
                if (display.find()) {
                    String decoded = unescapeName(display.group(1));
                    if (!decoded.trim().isEmpty()) title = decoded.trim();
                }
                if (title.isEmpty()) title = "FitGirl Repack";
                SearchCore.Result result;
                try {
                    result = new SearchCore.Result(title, uri, detail, LABEL,
                        "信息哈希来自 FitGirl 官方发布页 WordPress 接口 · 大小为站点标称打包体积 · 未测做种状态");
                } catch (IllegalArgumentException bad) {
                    continue;
                }
                if (sizeBytes > 0) result.sizeBytes = sizeBytes;
                if (date > 0) result.dateMs = date;
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
        }
        return new ArrayList<>(rows.values());
    }

    private static String normalizePage(String value) {
        String page = unescape(value).trim();
        return page.startsWith("https://") ? page : ORIGIN + "/";
    }

    private static String plainTitle(String value) {
        return unescape(value).replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
    }

    private static String unescapeName(String value) {
        try { return Parser.unescapeEntities(java.net.URLDecoder.decode(value, "UTF-8"), false); }
        catch (Exception ignored) { return unescape(value); }
    }

    private static String unescape(String value) {
        return value == null || value.isEmpty() ? "" : Parser.unescapeEntities(value, false);
    }

    private static long parseDate(String text) {
        if (!ISO_TIME.matcher(text).matches()) return -1;
        SimpleDateFormat formatter = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
        formatter.setLenient(false);
        formatter.setTimeZone(TimeZone.getTimeZone("UTC"));
        try { return formatter.parse(text).getTime(); }
        catch (ParseException e) { return -1; }
    }
}
