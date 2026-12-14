package org.magnetscope.app;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 磁力链接搜索 (cililianjie.cc).
 * Search page GET /search?q=<term> lists /magnet/<id> links; each detail page
 * carries the full magnet with BTIH, tracker list and xl= size.
 * The site ignores page parameters, so only one page is available.
 */
public final class CililianjieSource implements SearchCore.Source {
    static final String ORIGIN = "https://cililianjie.cc";
    private static final String LABEL = "磁力链接搜索";
    private static final Pattern HEX40 = Pattern.compile("(?i)\\b[a-f0-9]{40}\\b");
    private static final int MAX_DETAILS = 10;

    interface Fetcher { byte[] get(String url) throws IOException; }
    /** Concurrent, already-solved detail pages from the local bridge. */
    public interface DetailBatch { List<byte[]> get(List<String> urls) throws IOException; }
    interface PageFetcher { String get(String query, int page) throws IOException; }
    private final Fetcher fetcher;
    private final DetailBatch detailBatch;
    private final boolean parallelDetails;
    private final PageFetcher pageFetcher;

    public CililianjieSource() { this(SearchCore::get, null, true, null); }
    CililianjieSource(Fetcher fetcher) { this(fetcher, null, false, null); }
    CililianjieSource(Fetcher fetcher, DetailBatch detailBatch) { this(fetcher, detailBatch, true, null); }
    private CililianjieSource(Fetcher fetcher, DetailBatch detailBatch, boolean parallelDetails, PageFetcher pageFetcher) {
        this.fetcher = fetcher;
        this.detailBatch = detailBatch;
        this.parallelDetails = parallelDetails;
        this.pageFetcher = pageFetcher;
    }
    public static CililianjieSource withParallelFetcher(Fetcher fetcher) {
        return new CililianjieSource(fetcher != null ? fetcher : SearchCore::get, null, true, null);
    }
    public static CililianjieSource withBatch(DetailBatch batch) {
        return new CililianjieSource(SearchCore::get, batch, true, null);
    }
    public static CililianjieSource withBridge(String bridge) {
        return withBridge(bridge, SearchCore::get);
    }
    public static CililianjieSource withBridge(String bridge, Fetcher fallbackFetcher) {
        return new CililianjieSource(fallbackFetcher != null ? fallbackFetcher : SearchCore::get, null, true,
            (q, p) -> SolverBridge.getCililianjieHits(bridge, q, p));
    }

    @Override public String id() { return "cililianjie"; }
    @Override public String label() { return LABEL; }
    @Override public boolean enabledByDefault() { return true; }
    @Override public boolean supportsPagination() { return false; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return Collections.emptyList();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (pageFetcher != null) {
            try {
                return parseCompact(pageFetcher.get(query.trim(), page));
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
                if (fetcher == null) throw bridgeErr;
            }
        }
        String searchUrl = ORIGIN + "/search?q=" + SearchCore.enc(query.trim());
        String html = new String(fetcher.get(searchUrl), StandardCharsets.UTF_8);
        List<String> links = parseLinks(html);
        // 0.1.965: this source ended in 18 ms with zero rows and no error line, which means it
        // took the early-return at L83. That requires html.contains("form-search") AND an empty
        // link list, yet the live page carries 30 /magnet/ anchors. Log the two numbers so the
        // real cause is visible instead of guessed. android.util.Log.d is a throwing stub under
        // the plain-JVM test harness, so fall back to stderr there.
        String diag = "cililianjie-debug html=" + html.length()
            + " formSearch=" + html.contains("form-search") + " links=" + links.size();
        try { android.util.Log.d("MagnetScopeTiming", diag); }
        catch (Throwable noAndroidRuntime) { System.err.println(diag); }
        if (html.contains("form-search") && links.isEmpty()) return Collections.emptyList();
        if (links.isEmpty()) throw new IOException("磁力链接搜索 搜索页格式无法识别");

        List<String> batch = links.subList(0, Math.min(links.size(), MAX_DETAILS));
        List<String> detailUrls = new ArrayList<>();
        for (String link : batch) detailUrls.add(link.startsWith("http") ? link : ORIGIN + link);
        List<byte[]> bodies = null;
        if (detailBatch != null) {
            try { bodies = detailBatch.get(detailUrls); }
            catch (IOException ignored) {
                if (SearchCore.isCancellation(ignored)) throw new java.io.InterruptedIOException("已取消");
                bodies = null;
            }
        }
        final List<byte[]> prefetched = bodies;
        List<ParallelFetch.Attempt<SearchCore.Result>> attempts = ParallelFetch.map(
            detailUrls.size(), parallelDetails ? 4 : 1, i -> {
                String detailUrl = detailUrls.get(i);
                String detail;
                if (prefetched != null && i < prefetched.size() && prefetched.get(i) != null && prefetched.get(i).length > 0) {
                    detail = new String(prefetched.get(i), StandardCharsets.UTF_8);
                } else {
                    detail = new String(fetcher.get(detailUrl), StandardCharsets.UTF_8);
                }
                return parseDetail(detail, detailUrl);
            });
        Map<String, SearchCore.Result> unique = new LinkedHashMap<>();
        for (ParallelFetch.Attempt<SearchCore.Result> a : attempts) {
            if (a != null && a.value != null) unique.putIfAbsent(a.value.key, a.value);
        }
        if (unique.isEmpty()) throw new IOException("磁力链接搜索 详情页没有给出 BTIH");
        return new ArrayList<>(unique.values());
    }


    static List<SearchCore.Result> parseCompact(String body) throws IOException {
        // 0.1.968: this source returns in 15-17 ms with zero rows. It never reaches the HTML
        // path because withBridge() installs a pageFetcher, so the only way to end that fast is
        // for parseCompact to see an empty/absent "hits". Log the raw shape.
        String diag = "cililianjie-compact body=" + (body == null ? "null" : String.valueOf(body.length()))
            + " head=" + (body == null ? "" : body.substring(0, Math.min(160, body.length())).replace('\n', ' '));
        try { android.util.Log.d("MagnetScopeTiming", diag); }
        catch (Throwable noAndroidRuntime) { System.err.println(diag); }
        org.json.JSONObject root;
        try { root = new org.json.JSONObject(body); }
        catch (Exception bad) { throw new IOException("磁力链接搜索 桥结果无法识别", bad); }
        org.json.JSONArray hits = root.optJSONArray("hits");
        if (hits == null) throw new IOException("磁力链接搜索 桥结果缺少 hits");
        LinkedHashMap<String, SearchCore.Result> unique = new LinkedHashMap<String, SearchCore.Result>();
        java.util.regex.Matcher wall = HEX40.matcher("");
        for (int i = 0; i < hits.length(); i++) {
            org.json.JSONObject item = hits.optJSONObject(i);
            if (item == null) continue;
            String h = item.optString("hash", "");
            wall.reset(h);
            if (!wall.matches() || SearchCore.isAllSameHex(h)) continue;
            String title = item.optString("title", h);
            String rawMag = item.optString("magnet", "");
            String magnet = rawMag.regionMatches(true, 0, "magnet:?xt=urn:btih:", 0, 20)
                ? rawMag
                : ("magnet:?xt=urn:btih:" + h.toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title));
            String details = item.optString("details", ORIGIN + "/");
            if (!SearchCore.isHttpUrl(details)) details = ORIGIN + "/";
            try {
                SearchCore.Result r = new SearchCore.Result(title, magnet, details, LABEL,
                    "BTIH 来自磁力链接搜索公开详情页 · 未测做种状态");
                long sz = SearchCore.parseSize(item.optString("size", ""));
                if (sz > 0) r.sizeBytes = sz;
                SearchCore.Result prev = unique.putIfAbsent(r.key, r);
                if (prev != null) prev.merge(r);
            } catch (IllegalArgumentException ignored) { }
        }
        return new ArrayList<SearchCore.Result>(unique.values());
    }

    static List<String> parseLinks(String html) {
        Document doc = Jsoup.parse(html, ORIGIN);
        List<String> links = new ArrayList<>();
        // 0.1.965: the selector used to be `a[href^=/magnet/]` — unquoted. The `/` characters
        // make it ambiguous for the CSS parser, so it matched nothing and this source returned
        // an empty list in 18 ms (start -> end -> settle took=18) while the page actually
        // contains 30 such anchors. Quoting the value fixes it; the manual scan is a second
        // net in case a future value trips the parser again.
        for (Element a : doc.select("a[href^=\"/magnet/\"]")) {
            String href = a.attr("href");
            if (!links.contains(href)) links.add(href);
        }
        if (links.isEmpty()) {
            for (Element a : doc.select("a[href]")) {
                String href = a.attr("href");
                if (href.startsWith("/magnet/") && !links.contains(href)) links.add(href);
            }
        }
        return links;
    }

    private static final Pattern RAW_MAGNET = Pattern.compile("magnet:\\?xt=urn:btih:[^\\s\"'<]+");
    private static final Pattern DN_PARAM = Pattern.compile("(?i)[?&]dn=([^&]+)");
    private static final Pattern XL_PARAM = Pattern.compile("(?i)[?&]xl=(\\d+)");
    private static final Pattern SIZE_PAT = Pattern.compile("(?i)文件大小\\s*:\\s*([0-9.]+)\\s*(GB|MB|KB|B)");

    static SearchCore.Result parseDetail(String html, String detailUrl) {
        Document doc = Jsoup.parse(html, detailUrl);
        // The site publishes the magnet as text (often double HTML-escaped), not in an anchor href.
        Matcher rawMagnet = RAW_MAGNET.matcher(html);
        if (!rawMagnet.find()) return null;
        String link = rawMagnet.group()
                .replace("&amp;amp;", "&amp;").replace("&amp;", "&");
        Matcher m = HEX40.matcher(link);
        if (!m.find()) return null;
        String hash = m.group().toLowerCase(Locale.ROOT);
        Element h1 = doc.selectFirst("h1");
        String title = h1 == null ? "" : h1.text().trim();
        if (title.isEmpty()) {
            Matcher dn = DN_PARAM.matcher(link);
            if (dn.find()) {
                try { title = SearchCore.decode(dn.group(1)); } catch (RuntimeException ignored) { }
            }
        }
        if (title.isEmpty()) title = hash;
        SearchCore.Result row;
        try {
            row = new SearchCore.Result(title, link, detailUrl, LABEL, "磁力链接搜索公开详情页 · 未测做种状态");
        } catch (IllegalArgumentException bad) {
            row = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title),
                detailUrl, LABEL, "磁力链接搜索公开详情页 · 未测做种状态");
        }
        Matcher xl = XL_PARAM.matcher(link);
        if (xl.find()) {
            try { row.sizeBytes = Long.parseLong(xl.group(1)); } catch (NumberFormatException ignored) {}
        }
        if (row.sizeBytes < 0) {
            Matcher size = SIZE_PAT.matcher(doc.text());
            if (size.find()) row.sizeBytes = BtdigSource.parseSize(size.group(1) + " " + size.group(2));
        }
        return row;
    }
}
