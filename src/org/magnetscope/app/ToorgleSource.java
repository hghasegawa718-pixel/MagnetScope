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

    private static final String DEAD_TPB_PROXY_PREFIX = "https://www1.thepiratebay3.to/torrent/";
    private static final String LIVE_TPB_MIRROR_PREFIX = "https://thepiratebay10.info/torrent/";

    private final Fetcher fetcher;
    private final String origin;
    private final String label;
    public ToorgleSource() { this(ToorgleSource::defaultFetch, ORIGIN, LABEL); }
    public static ToorgleSource withBridge(String bridge, String origin) {
        return new ToorgleSource((url, headers) -> SolverBridge.getNoDns(bridge, url), origin);
    }
    public static ToorgleSource withBridge(String bridge, String origin, String label) {
        return new ToorgleSource((url, headers) -> SolverBridge.getNoDns(bridge, url), origin, label);
    }
    ToorgleSource(Fetcher fetcher) { this(fetcher, ORIGIN, LABEL); }
    public ToorgleSource(Fetcher fetcher, String origin) {
        this(fetcher, origin, origin != null && origin.contains("torrenty") ? "Torrenty" : LABEL);
    }
    ToorgleSource(Fetcher fetcher, String origin, String label) {
        this.fetcher = fetcher; this.origin = origin; this.label = label;
    }
    private static byte[] defaultFetch(String url, Map<String, String> headers) throws IOException {
        return SearchCore.getWithHeaders(url, headers);
    }
    @Override public String id() { return label.equals("Torrenty") ? "torrenty" : "toorgle"; }
    @Override public String label() { return label; }
    @Override public boolean supportsPagination() { return true; }
    @Override public int timeoutMs() { return 20000; }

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
        while (links.find() && targets.size() < DETAIL_LIMIT) {
            String target = links.group(1);
            // 0.1.992: a third of every result page is anon.toorgle.com/uv/service/<base64>
            // redirector shells. They answer 404 / 1,865 B for every torrent, so they only burn
            // half of the 24 detail slots. Measured on page 1: 30 targets = 20 TPB + 10 anon.
            if (target.contains("anon.toorgle.com/uv/service/")) continue;
            targets.put(target, target);
        }
        if (targets.isEmpty()) return new ArrayList<SearchCore.Result>();
        final String referer = searchUrl;
        final List<String> detailUrls = new ArrayList<String>(targets.keySet());
        List<ParallelFetch.Attempt<SearchCore.Result>> attempts = ParallelFetch.map(detailUrls.size(), 6, new ParallelFetch.Work<SearchCore.Result>() {
            @Override public SearchCore.Result run(int index) throws IOException {
                Map<String, String> detailHeaders = new LinkedHashMap<String, String>(headers);
                detailHeaders.put("Referer", referer);
                String targetUrl = detailUrls.get(index);
                // 0.1.991: every search row points at /torrent/<id>/…, and apibay.org publishes
                // the same record (info_hash, name, size, added) as 737 bytes of JSON. Scraping the
                // listing mirror instead meant up to 24 concurrent 19 KB HTML fetches against a
                // host that rate-limits them — which is exactly why this source reported
                // "详情请求全部失败，搜索合同未能验证" in R236 and R237 while the same detail URLs
                // answered fine when probed one at a time. Ask the API first, keep the page path as
                // the fallback.
                String tpbId = tpbIdOf(targetUrl);
                if (tpbId != null) {
                    try {
                        byte[] apiBytes = fetcher.get("https://apibay.org/t.php?id=" + tpbId, detailHeaders);
                        SearchCore.Result fromApi = parseApibay(
                            new String(apiBytes, StandardCharsets.UTF_8), targetUrl, label);
                        if (fromApi != null) return fromApi;
                    } catch (IOException apiFailed) {
                        if (SearchCore.isCancellation(apiFailed)) throw new java.io.InterruptedIOException("已取消");
                    }
                }
                byte[] bodyBytes;
                try {
                    bodyBytes = fetcher.get(targetUrl, detailHeaders);
                } catch (IOException primaryFailure) {
                    if (SearchCore.isCancellation(primaryFailure)) throw new java.io.InterruptedIOException("已取消");
                    if (targetUrl.startsWith(DEAD_TPB_PROXY_PREFIX)) {
                        String mirrorUrl = LIVE_TPB_MIRROR_PREFIX + targetUrl.substring(DEAD_TPB_PROXY_PREFIX.length());
                        bodyBytes = fetcher.get(mirrorUrl, detailHeaders);
                        targetUrl = mirrorUrl;
                    } else {
                        throw primaryFailure;
                    }
                }
                String detail = new String(bodyBytes, StandardCharsets.UTF_8);
                return parseDetail(detail, targetUrl, label);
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

    /** The numeric TPB id carried by every search row, or null when the URL is not TPB-shaped. */
    static String tpbIdOf(String targetUrl) {
        if (targetUrl == null) return null;
        Matcher m = Pattern.compile("/torrent/(\\d+)/").matcher(targetUrl);
        return m.find() ? m.group(1) : null;
    }

    /**
     * apibay.org/t.php?id= replies with a flat JSON object; "no such torrent" is signalled by
     * id 0 and an all-zero info_hash, which is rejected here so the caller falls back to the HTML.
     */
    static SearchCore.Result parseApibay(String json, String pageUrl, String sourceLabel) {
        if (json == null || json.trim().isEmpty()) return null;
        org.json.JSONObject root;
        // android.jar declares JSONException extends Exception while json-20240303.jar declares it
        // extends RuntimeException, so a multi-catch of both is rejected as "related by
        // subclassing". Catching Exception covers either declaration.
        try { root = new org.json.JSONObject(json.trim()); }
        catch (Exception bad) { return null; }
        String hash = root.optString("info_hash", "").trim();
        if (hash.length() != 40) return null;
        boolean allZero = true;
        for (int i = 0; i < hash.length(); i++) if (hash.charAt(i) != '0') { allZero = false; break; }
        if (allZero) return null;
        String name = root.optString("name", "").trim();
        if (name.isEmpty() || "No results returned".equalsIgnoreCase(name)) return null;
        String lower = hash.toLowerCase(java.util.Locale.ROOT);
        try {
            SearchCore.Result row = new SearchCore.Result(name,
                "magnet:?xt=urn:btih:" + lower + "&dn=" + SearchCore.enc(name),
                pageUrl, sourceLabel, "BTIH 来自 TPB apibay JSON · 未测做种状态");
            long size = 0L;
            try { size = Long.parseLong(root.optString("size", "0").trim()); }
            catch (NumberFormatException ignored) { }
            if (size > 0L) row.sizeBytes = size;
            long added = 0L;
            try { added = Long.parseLong(root.optString("added", "0").trim()); }
            catch (NumberFormatException ignored) { }
            if (added > 0L) row.dateMs = added * 1000L;
            row.addFileName(name);
            return row;
        } catch (IllegalArgumentException rejected) {
            return null;
        }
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
