package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Btsow public search API: one JSON POST per page with the CSRF token published by the search page. */
public final class BtsowSource implements SearchCore.Source {
    private static final String ORIGIN = "https://btsow.live";
    private static final String API = ORIGIN + "/bts/data/api/search";
    private static final String LABEL = "Btsow";
    private static final int LIMIT = 30;
    private static final Pattern BTIH = Pattern.compile("[a-fA-F0-9]{40}");
    private static final Pattern HIGHLIGHT = Pattern.compile("</?em>");
    private static final Pattern ZERO_WIDTH = Pattern.compile("[\\u200b-\\u200f\\ufeff]");
    private static final Pattern CSRF = Pattern.compile("name=\"csrf-token\"\\s+content=\"([^\"]+)\"");
    private static final Pattern PARKED = Pattern.compile("(?i)Related Searches:|btsow\\.motorcycles|tellme\\.pw/btsow|<title>Loading\\.\\.\\.</title>|BTSOW - The free online torrent file|BTSOW upstream unavailable");
    private static final String UPSTREAM_UNAVAILABLE = "BTSOW upstream unavailable";

    interface Fetcher { byte[] get(String url) throws IOException; }
    interface Poster { byte[] post(String url, String body, Map<String,String> headers) throws IOException; }
    interface PageFetcher { String get(String query, int page) throws IOException; }
    private final Fetcher fetcher;
    private final Poster poster;
    private final PageFetcher pageFetcher;

    public BtsowSource() { this(null, null, null); }
    BtsowSource(Fetcher fetcher, Poster poster) { this(fetcher, poster, null); }
    BtsowSource(Poster poster) { this(SearchCore::get, poster, null); }
    private BtsowSource(Fetcher fetcher, Poster poster, PageFetcher pageFetcher) {
        this.fetcher = fetcher; this.poster = poster; this.pageFetcher = pageFetcher;
    }
    public static BtsowSource withBridge(String bridge) {
        return new BtsowSource(null, null, (q, p) -> SolverBridge.getBtsowHits(bridge, q, p));
    }
    /** Fetch the public search page through the bridge; the legacy compact API command is retired. */
    public static BtsowSource withBridgePage(String bridge) {
        return new BtsowSource(null, null, (q, p) -> {
            try {
                return new String(SolverBridge.getNoDns(bridge, ORIGIN + "/search/" + SearchCore.enc(q) + "/"),
                    StandardCharsets.UTF_8);
            } catch (IOException upstream) {
                if (SearchCore.isCancellation(upstream)) throw new java.io.InterruptedIOException("已取消");
                // The former public API is gone and the remaining domains are
                // parked or unroutable from this exit. An unavailable upstream
                // is an empty page, never a fabricated BTIH.
                return UPSTREAM_UNAVAILABLE;
            }
        });
    }
    static boolean parked(String body) { return body != null && PARKED.matcher(body).find(); }

    /** The public JSON endpoint requires the site's own CSRF token and browser-like origin headers. */
    static Map<String,String> headers(String csrf) {
        Map<String,String> values = new LinkedHashMap<String,String>();
        values.put("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/158.0.0.0 Safari/537.36 Edg/158.0.0.0");
        values.put("Origin", ORIGIN);
        values.put("Referer", ORIGIN + "/");
        values.put("X-Requested-With", "XMLHttpRequest");
        values.put("Accept", "application/json, text/plain, */*");
        if (csrf != null && !csrf.isEmpty()) values.put("X-CSRF-Token", csrf);
        return values;
    }

    @Override public String id() { return "btsow"; }
    @Override public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String keyword = query.trim();
        if (pageFetcher != null) {
            String compact = pageFetcher.get(keyword, page);
            // The former public API is gone; btsow.live now redirects to a
            // parked domain. Treat that upstream state as an empty page instead
            // of inventing results or reporting a local source failure.
            if (parked(compact)) return new ArrayList<SearchCore.Result>();
            try {
                return parseCompact(compact);
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
            }
        }
        final Clg66Source.Session cookieSession = (fetcher == null && poster == null) ? Clg66Source.newSession() : null;
        final Fetcher activeGetter = fetcher != null ? fetcher : cookieSession::get;
        final Poster activePoster = poster != null ? poster : cookieSession::postJson;
        String pageUrl = ORIGIN + "/search/" + SearchCore.enc(keyword) + "/";
        String html;
        try { html = new String(activeGetter.get(pageUrl), StandardCharsets.UTF_8); }
        catch (IOException directFailure) {
            if (SearchCore.isCancellation(directFailure)) throw new java.io.InterruptedIOException("已取消");
            byte[] relayed = SearchCore.relayOnly(pageUrl);
            if (relayed == null) throw directFailure;
            html = new String(relayed, StandardCharsets.UTF_8);
        }
        Matcher token = CSRF.matcher(html);
        if (!token.find()) throw new IOException("Btsow 搜索页缺少公开 CSRF 令牌");
        String payload = "[{\"search\":" + JSONObject.quote(keyword) + "}," + LIMIT + "," + page + "]";
        Map<String,String> headers = headers(token.group(1));
        headers.put("Referer", pageUrl);
        return parse(new String(activePoster.post(API, payload, headers), StandardCharsets.UTF_8));
    }

    static List<SearchCore.Result> parseCompact(String body) throws IOException {
        JSONObject root;
        try { root = new JSONObject(body); }
        catch (Exception bad) { throw new IOException("Btsow 桥结果无法识别", bad); }
        JSONArray items = root.optJSONArray("hits");
        if (items == null) throw new IOException("Btsow 桥结果缺少 hits");
        LinkedHashMap<String,SearchCore.Result> rows = new LinkedHashMap<String,SearchCore.Result>();
        for (int i=0;i<items.length();i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String hash = item.optString("hash", "");
            if (!BTIH.matcher(hash).matches()) continue;
            String title = item.optString("title", "");
            if (title.isEmpty()) continue;
            SearchCore.Result r = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title), ORIGIN + "/" + hash, LABEL,
                "信息哈希来自 Btsow · 站点不提供做种数，未测做种状态");
            long size = item.optLong("size", -1); if (size > 0) r.sizeBytes = size;
            long updated = item.optLong("updated", -1); if (updated > 0) r.dateMs = updated * 1000L;
            SearchCore.Result previous = rows.putIfAbsent(r.key, r);
            if (previous != null) previous.merge(r);
        }
        return new ArrayList<SearchCore.Result>(rows.values());
    }

    static List<SearchCore.Result> parse(String body) throws IOException {
        try {
            JSONObject response = new JSONObject(body);
            if (response.optInt("code", -1) != 200) throw new IOException("Btsow 返回非成功码");
            JSONArray items = response.getJSONArray("data");
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<String, SearchCore.Result>();
            for (int i = 0; i < items.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String hash = item.optString("hash", "").trim();
                if (!BTIH.matcher(hash).matches()) continue;
                String title = ZERO_WIDTH.matcher(HIGHLIGHT.matcher(item.optString("name", "")).replaceAll("")).replaceAll("").trim();
                if (title.isEmpty()) continue;
                String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title);
                String detail = ORIGIN + "/" + hash;
                SearchCore.Result result = new SearchCore.Result(title, magnet, detail, LABEL,
                    "信息哈希来自 Btsow · 站点不提供做种数，未测做种状态");
                long size = item.optLong("size", -1);
                if (size > 0) result.sizeBytes = size;
                long updated = item.optLong("lastUpdateTime", -1);
                if (updated > 0) result.dateMs = updated * 1000L;
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
            if (items.length() != 0 && rows.isEmpty()) throw new IOException("Btsow 返回条目缺少有效哈希");
            return new ArrayList<SearchCore.Result>(rows.values());
        } catch (JSONException e) {
            throw new IOException("Btsow JSON 格式无法识别", e);
        }
    }
}
