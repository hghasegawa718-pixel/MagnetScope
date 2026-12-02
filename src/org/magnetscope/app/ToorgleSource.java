package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * S1064 toorgle.com: a public meta-search page linking to third-party torrent detail pages.
 * The search page itself has no BTIH; each linked detail page publishes a real magnet.
 */
public final class ToorgleSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");
    public interface Fetcher { byte[] get(String url, Map<String, String> headers) throws IOException; }
    private static final String ORIGIN = "https://toorgle.com";
    private static final String LABEL = "Toorgle";
    private static final int DETAIL_LIMIT = 24;
    private static final Pattern TARGET = Pattern.compile("(?is)data-target=\"(https?://[^\"]+/torrent/\\d+/[^\"]+)\"");
    private static final Pattern MAGNET = Pattern.compile("(?is)href=[\"'](magnet:\\?xt=urn:btih:[^\"']+)[\"']");
    private static final Pattern BTIH = Pattern.compile("(?i)(?<![a-f0-9])[a-f0-9]{40}(?![a-f0-9])");
    private static final Pattern TITLE = Pattern.compile("(?is)<div id=[\"']title[\"']>(.*?)</div>");
    private static final Pattern DETAIL = Pattern.compile("(?is)<dt>([^<]+)</dt>\\s*<dd[^>]*>(.*?)(?:</dd>|(?=<dt>))");
    private static final Pattern DATE = Pattern.compile("^(\\d{4})-(\\d{2})-(\\d{2})");

    private final Fetcher fetcher;
    private final String origin;
    private final String label;
    public ToorgleSource() { this(ToorgleSource::defaultFetch, ORIGIN, LABEL); }
    ToorgleSource(Fetcher fetcher) { this(fetcher, ORIGIN, LABEL); }
    public ToorgleSource(Fetcher fetcher, String origin) {
        this(fetcher, origin, origin != null && origin.contains("torrenty") ? "Torrenty" : LABEL);
    }
    private ToorgleSource(Fetcher fetcher, String origin, String label) {
        this.fetcher = fetcher; this.origin = origin; this.label = label;
    }
    private static byte[] defaultFetch(String url, Map<String, String> headers) throws IOException {
        return SearchCore.getWithHeaders(url, headers);
    }
    @Override public String id() { return label.equals("Torrenty") ? "torrenty" : "toorgle"; }
    @Override public String label() { return label; }
    @Override public boolean supportsPagination() { return true; }
    @Override public int timeoutMs() { return 9000; }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new IOException("搜索词不能为空");
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("Accept-Language", "en-US,en;q=0.9");
        String searchUrl = origin + "/search/?q=" + SearchCore.enc(q) + "&page=" + page;
        String html = new String(fetcher.get(searchUrl, headers), StandardCharsets.UTF_8);
        if (html.trim().isEmpty()) throw new IOException(label + " 搜索页为空");
        LinkedHashMap<String, String> targets = new LinkedHashMap<String, String>();
        Matcher links = TARGET.matcher(html);
        while (links.find() && targets.size() < DETAIL_LIMIT) targets.put(links.group(1), links.group(1));
        if (targets.isEmpty()) return new ArrayList<SearchCore.Result>();
        final String referer = searchUrl;
        final List<String> detailUrls = new ArrayList<String>(targets.keySet());
        List<ParallelFetch.Attempt<SearchCore.Result>> attempts = ParallelFetch.map(detailUrls.size(), 6, new ParallelFetch.Work<SearchCore.Result>() {
            @Override public SearchCore.Result run(int index) throws IOException {
                Map<String, String> detailHeaders = new LinkedHashMap<String, String>(headers);
                detailHeaders.put("Referer", referer);
                String detail = new String(fetcher.get(detailUrls.get(index), detailHeaders), StandardCharsets.UTF_8);
                return parseDetail(detail, detailUrls.get(index), label);
            }
        });
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<String, SearchCore.Result>();
        int failures = 0;
        for (ParallelFetch.Attempt<SearchCore.Result> attempt : attempts) {
            if (attempt.value == null) { failures++; continue; }
            SearchCore.Result previous = rows.putIfAbsent(attempt.value.key, attempt.value);
            if (previous != null) previous.merge(attempt.value);
        }
        if (rows.isEmpty() && failures == detailUrls.size())
            throw new IOException(label + " 详情请求全部失败，搜索合同未能验证");
        return new ArrayList<SearchCore.Result>(rows.values());
    }

    static SearchCore.Result parseDetail(String html, String pageUrl) throws IOException {
        return parseDetail(html, pageUrl, LABEL);
    }

    static SearchCore.Result parseDetail(String html, String pageUrl, String sourceLabel) throws IOException {
        Matcher magnet = MAGNET.matcher(html);
        if (!magnet.find()) throw new IOException("Toorgle 详情缺少 magnet 链接");
        String raw = magnet.group(1).replace("&amp;", "&");
        Matcher hash = BTIH.matcher(raw);
        if (!hash.find()) throw new IOException("Toorgle magnet 缺少 BTIH");
        String title = "";
        Matcher titleTag = TITLE.matcher(html);
        if (titleTag.find()) title = clean(titleTag.group(1));
        if (title.isEmpty()) {
            Matcher head = PAT_HOISTED_1.matcher(html);
            if (head.find()) title = clean(head.group(1)).replace(" - The Pirate Bay", "");
        }
        if (title.isEmpty()) title = hash.group(0);
        String effLabel = (sourceLabel == null || sourceLabel.isEmpty()) ? LABEL : sourceLabel;
        String note = effLabel + " 聚合搜索；BTIH 与磁链来自第三方详情页 · 站点报告，未测本机做种状态";
        SearchCore.Result row;
        try {
            row = new SearchCore.Result(title, raw, pageUrl, effLabel, note);
        } catch (IllegalArgumentException bad) {
            row = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash.group(0).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title), pageUrl, effLabel, note);
        }
        Matcher pair = DETAIL.matcher(html);
        while (pair.find()) {
            String key = clean(pair.group(1)).toLowerCase(Locale.ROOT);
            String value = clean(pair.group(2));
            if (key.startsWith("size")) row.sizeBytes = SearchCore.parseSize(value.replace("&nbsp;", " "));
            else if (key.startsWith("seeders")) row.seeders = SearchCore.parseInt(value);
            else if (key.startsWith("uploaded")) {
                Matcher date = DATE.matcher(value);
                if (date.find()) {
                    try {
                        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
                        format.setTimeZone(TimeZone.getTimeZone("UTC"));
                        row.dateMs = format.parse(date.group(1) + "-" + date.group(2) + "-" + date.group(3)).getTime();
                    } catch (java.text.ParseException ignored) { }
                }
            }
        }
        return row;
    }
    private static String clean(String text) {
        if (text == null) return "";
        return text.replaceAll("<[^>]+>", " ").replace("&amp;", "&").replace("&nbsp;", " ")
            .replace("&quot;", "\"").replaceAll("\\s+", " ").trim();
    }
}
