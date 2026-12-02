package org.magnetscope.app;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Magnet Cat publishes the BTIH directly in each search row's /hash/<btih>.html link. */
public final class MagnetCatSource implements SearchCore.Source {
    private static final String LABEL = "Magnet Cat（磁力猫）";
    private static final Pattern HASH_PATH = Pattern.compile("(?i)/hash/([a-f0-9]{40})\\.html");
    private static final Pattern DATE_ONLY = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    /** Live hosts from the current public Jackett definition and its GitHub mirror list. */
    static final List<String> DEFAULT_ORIGINS = java.util.Arrays.asList(
        "https://8ctnktjz.8800591.xyz", "https://ig0n7egp.8800592.xyz",
        "https://ig207pnf.8800593.xyz", "https://ig2kxlps.8800594.xyz",
        "https://kdahz0jv.8800592.xyz", "https://hsg8scvc.8800593.xyz",
        "https://0dz0z4ll.8800594.xyz");

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final List<String> origins;
    private final Fetcher fetcher;

    public MagnetCatSource() { this(DEFAULT_ORIGINS, SearchCore::get); }
    public MagnetCatSource(List<String> origins, Fetcher fetcher) {
        this.origins = new ArrayList<>(origins);
        this.fetcher = fetcher;
    }

    @Override public String id() { return "magnetcat"; }
    @Override public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String encoded = SearchCore.encPathSegment(query.trim()).replace("-", "%2D");
        List<String> errors = new ArrayList<>();
        for (String origin : origins) {
            String url = origin + "/search-" + encoded + "-0-2-" + page + ".html"
                + (page > 1 ? "?pager_direction=next&time_range=all" : "");
            try {
                String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
                List<SearchCore.Result> rows = parse(body, url);
                if (rows.isEmpty() && isChallenge(body)) {
                    throw new IOException("Magnet Cat 返回访问验证页");
                }
                return rows;
            } catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                if (failure instanceof SearchCore.HttpStatusFailure
                        && ((SearchCore.HttpStatusFailure) failure).accessRestricted()) throw failure;
                errors.add(origin.replaceFirst("^https://", "") + ": " + SearchCore.describeFailure(failure));
            }
        }
        throw new IOException(SearchCore.join("; ", errors));
    }

    static boolean isChallenge(String body) {
        return body.contains("正在验证访问") || body.contains("Just a moment...")
            || body.contains("cf-challenge");
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) {
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (Element card : Jsoup.parse(body, requestUrl).select("article.zsky-result-row")) {
            Element link = card.selectFirst("a[href^=\"/hash/\"]");
            if (link == null) continue;
            Matcher hash = HASH_PATH.matcher(link.attr("href"));
            if (!hash.find()) continue;
            String btih = hash.group(1).toLowerCase(Locale.ROOT);
            Element clone = link.clone();
            clone.select(".magcat-category").remove();
            String title = clone.text().trim();
            if (title.isEmpty()) title = btih;
            String added = "", size = "";
            for (Element meta : card.select(".zsky-result-meta span")) {
                String value = meta.text().trim();
                if (value.startsWith("添加时间：")) added = value.substring(value.indexOf('：') + 1).trim();
                else if (value.startsWith("大小：")) size = value.substring(value.indexOf('：') + 1).trim();
            }
            SearchCore.Result result = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + btih + "&dn=" + SearchCore.enc(title),
                link.absUrl("href").isEmpty() ? requestUrl : link.absUrl("href"), LABEL,
                "BTIH 来自站点搜索页，大小与日期来自同一行 · 未测做种状态");
            result.sizeBytes = SearchCore.parseSize(size);
            result.dateMs = parseDate(added);
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(rows.values());
    }

    private static long parseDate(String text) {
        if (!DATE_ONLY.matcher(text).matches()) return -1;
        try {
            SimpleDateFormat formatter = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            formatter.setLenient(false);
            formatter.setTimeZone(TimeZone.getTimeZone("UTC"));
            ParsePosition position = new ParsePosition(0);
            Date parsed = formatter.parse(text, position);
            return parsed != null && position.getIndex() == text.length() ? parsed.getTime() : -1;
        } catch (RuntimeException failure) { return -1; }
    }
}
