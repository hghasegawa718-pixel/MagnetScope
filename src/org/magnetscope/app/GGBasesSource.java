package org.magnetscope.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.json.JSONArray;
import org.json.JSONObject;

/** S1130 GGBases: /search.so?qq=t&p=0&title= lists rows; the magnet JSON needs a fresh site session per row. */
public final class GGBasesSource implements SearchCore.Source {
    private static final String SEARCH_ORIGIN = "https://www.ggbases.com";
    private static final String DETAIL_ORIGIN = "https://ggb.dlgal.com";
    private static final String LABEL = "GGBases";
    private static final int ROW_LIMIT = 24;

    private static final Pattern ROW = Pattern.compile("(?is)<tr class='dtr'[^>]*>(.*?)</tr>");
    private static final Pattern ID = Pattern.compile("(?i)/magnet\\.so\\?id=(\\d+)");
    private static final Pattern TITLE = Pattern.compile("(?is)<a[^>]*href=\"[^\"]*view\\.so\\?id=\\d+\"[^>]*>(.*?)</a>");
    private static final Pattern SIZE = Pattern.compile("(?is)<span class='[^']*bc2[^']*'>([^<]+)</span>");
    private static final Pattern DATE = Pattern.compile("(?i)<td class='d' v=\"(\\d+)\"");
    private static final Pattern DOWNID = Pattern.compile("downid=([0-9a-f-]{36})");
    private static final Pattern HASH = Pattern.compile("(?i)\"hash\"\\s*:\\s*\"([0-9a-f]{40})\"");

    interface SearchFetcher { byte[] get(String url) throws IOException; }
    interface HashFetcher { String hash(String id) throws IOException; }
    interface BridgeFetcher { byte[] get(String url) throws IOException; }
    interface CompactFetcher { String get(String query, int page) throws IOException; }

    private final SearchFetcher searchFetcher;
    private final HashFetcher hashFetcher;
    private final BridgeFetcher bridgeFetcher;
    private final String bridgeBase;
    private final CompactFetcher compactFetcher;

    public GGBasesSource() { this(SearchCore::get, new NativeHashFetcher(), GGBasesSource::getBridge, "", null); }
    public static GGBasesSource withBridge(String bridge) {
        return new GGBasesSource(url -> SolverBridge.get(bridge, url), new NativeHashFetcher(), GGBasesSource::getBridge, "", null);
    }
    public static GGBasesSource withCompactBridge(String bridge) {
        return new GGBasesSource(SearchCore::get, new NativeHashFetcher(), GGBasesSource::getBridge, "",
            (q, page) -> SolverBridge.getGGBasesHits(bridge, q, page));
    }
    public static GGBasesSource withRelayBridge(String relayBase) {
        try {
            URL u = new URL(relayBase);
            String host = u.getHost();
            if (!"http".equalsIgnoreCase(u.getProtocol()) || !SearchCore.isLoopbackRelayHost(host)) {
                return new GGBasesSource();
            }
            return new GGBasesSource(SearchCore::get, new NativeHashFetcher(), GGBasesSource::getBridge,
                "http://" + host + ":8298/", null);
        } catch (java.net.MalformedURLException bad) {
            return new GGBasesSource();
        }
    }
    GGBasesSource(SearchFetcher searchFetcher, HashFetcher hashFetcher) {
        this(searchFetcher, hashFetcher, SearchCore::get, "", null);
    }
    GGBasesSource(SearchFetcher searchFetcher, HashFetcher hashFetcher,
                  BridgeFetcher bridgeFetcher, String bridgeBase) {
        this(searchFetcher, hashFetcher, bridgeFetcher, bridgeBase, null);
    }
    GGBasesSource(SearchFetcher searchFetcher, HashFetcher hashFetcher,
                  BridgeFetcher bridgeFetcher, String bridgeBase, CompactFetcher compactFetcher) {
        this.searchFetcher = searchFetcher;
        this.hashFetcher = hashFetcher;
        this.bridgeFetcher = bridgeFetcher;
        this.bridgeBase = bridgeBase == null ? "" : bridgeBase;
        this.compactFetcher = compactFetcher;
    }

    @Override public String id() { return "ggbases"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }
    @Override public int timeoutMs() { return 9500; }

    private static final class Row {
        String id, title, size;
        long dateMs = -1;
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String requestQuery = query.trim();
        if (compactFetcher != null) {
            try {
                return parseCompact(compactFetcher.get(requestQuery, page));
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
                if (searchFetcher == null || hashFetcher == null) throw bridgeErr;
            }
        }
        if (!bridgeBase.isEmpty()) {
            String bridgeUrl = bridgeBase + "?title=" + SearchCore.enc(requestQuery) + "&p=" + (page - 1);
            try {
                return parseBridge(new String(bridgeFetcher.get(bridgeUrl), StandardCharsets.UTF_8), bridgeUrl);
            } catch (IOException relayErr) {
                if (SearchCore.isCancellation(relayErr)) throw new java.io.InterruptedIOException("已取消");
                if (searchFetcher == null || hashFetcher == null) throw relayErr;
            }
        }
        String searchUrl = SEARCH_ORIGIN + "/search.so?qq=t&p=" + (page - 1) + "&title=" + SearchCore.enc(requestQuery);
        String html = new String(searchFetcher.get(searchUrl), StandardCharsets.UTF_8);
        List<Row> rows = parseRows(html);
        if (rows.isEmpty()) return new ArrayList<>();

        List<ParallelFetch.Attempt<SearchCore.Result>> attempts = ParallelFetch.map(rows.size(), 4, idx -> {
            Row row = rows.get(idx);
            String hash = hashFetcher.hash(row.id);
            if (hash == null || hash.isEmpty()) return null;
            String magnet = "magnet:?xt=urn:btih:" + hash.toLowerCase(Locale.ROOT)
                + "&dn=" + SearchCore.enc(row.title);
            SearchCore.Result result = new SearchCore.Result(row.title, magnet,
                SEARCH_ORIGIN + "/view.so?id=" + row.id, LABEL,
                "BTIH 来自 GGBases 的站内 magnet JSON · 站点直链为原始 .torrent · 未测做种状态");
            result.torrentUrl = SEARCH_ORIGIN + "/down.so?id=" + row.id;
            if (row.size != null) result.sizeBytes = SearchCore.parseSize(row.size);
            result.dateMs = row.dateMs;
            return result;
        });
        LinkedHashMap<String, SearchCore.Result> unique = new LinkedHashMap<>();
        IOException firstError = null;
        for (ParallelFetch.Attempt<SearchCore.Result> att : attempts) {
            if (att.failure != null && firstError == null) firstError = att.failure;
            if (att.value == null) continue;
            SearchCore.Result previous = unique.putIfAbsent(att.value.key, att.value);
            if (previous != null) previous.merge(att.value);
        }
        if (unique.isEmpty() && firstError != null) throw firstError;
        return new ArrayList<>(unique.values());
    }

    static List<SearchCore.Result> parseBridge(String json, String sourceUrl) throws IOException {
        JSONObject data;
        try { data = new JSONObject(json); }
        catch (Exception error) { throw new IOException("GGBases 桥响应格式无法识别", error); }
        if (data.has("error")) throw new IOException("GGBases 桥失败：" + data.optString("error"));
        JSONArray items = data.optJSONArray("items");
        LinkedHashMap<String, SearchCore.Result> unique = new LinkedHashMap<>();
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String hash = item.optString("hash", "");
            if (!hash.matches("(?i)[0-9a-f]{40}")) continue;
            String title = item.optString("title", "");
            if (title.isEmpty()) continue;
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(title,
                    "magnet:?xt=urn:btih:" + hash.toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
                    sourceUrl, LABEL, "BTIH 来自 GGBases 站内 magnet JSON（正文桥） · 未测做种状态");
            } catch (RuntimeException bad) { continue; }
            String id = item.optString("id", "");
            if (id.matches("\\d+")) result.torrentUrl = SEARCH_ORIGIN + "/down.so?id=" + id;
            long size = parseGgSize(item.optString("size", ""));
            if (size > 0) result.sizeBytes = size;
            result.dateMs = normalizeGgEpoch(item.optLong("dateMs", -1));
            SearchCore.Result previous = unique.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(unique.values());
    }

    private static long parseGgSize(String raw) {
        if (raw == null || raw.trim().isEmpty()) return -1L;
        String text = raw.trim();
        Matcher m = SIZE.matcher(text);
        if (m.find()) text = m.group(1).trim();
        else if (text.indexOf('<') >= 0) text = Jsoup.parseBodyFragment(text).text().trim();
        if (text.matches("(?i)[0-9.,]+\\s*[KMGTPE]")) text = text + "B";
        return SearchCore.parseSize(text);
    }

    private static long normalizeGgEpoch(long val) {
        if (val <= 0L) return -1L;
        return val < 100_000_000_000L ? val * 1000L : val;
    }

    static List<SearchCore.Result> parseCompact(String body) throws IOException {
        org.json.JSONObject root;
        try { root = new org.json.JSONObject(body); }
        catch (Exception bad) { throw new IOException("GGBases 桥结果无法识别", bad); }
        org.json.JSONArray hits = root.optJSONArray("hits");
        if (hits == null) throw new IOException("GGBases 桥结果缺少 hits");
        LinkedHashMap<String, SearchCore.Result> unique = new LinkedHashMap<String, SearchCore.Result>();
        for (int i = 0; i < hits.length(); i++) {
            org.json.JSONObject item = hits.optJSONObject(i);
            if (item == null) continue;
            String h = item.optString("hash", "");
            if (!h.matches("(?i)[a-f0-9]{40}") || SearchCore.isAllSameHex(h)) continue;
            String title = item.optString("title", h);
            String details = item.optString("details", SEARCH_ORIGIN);
            if (!SearchCore.isHttpUrl(details)) details = SEARCH_ORIGIN;
            SearchCore.Result r;
            try {
                r = new SearchCore.Result(title,
                    "magnet:?xt=urn:btih:" + h.toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
                    details, LABEL, "GGBases 公开详情 · 未测做种状态");
            } catch (RuntimeException bad) { continue; }
            String id = item.optString("id", "");
            if (id.matches("\\d+")) r.torrentUrl = SEARCH_ORIGIN + "/down.so?id=" + id;
            long sz = parseGgSize(item.optString("size", ""));
            if (sz > 0) r.sizeBytes = sz;
            String date = item.optString("date", "").trim();
            if (date.matches("\\d{10,13}")) {
                try { r.dateMs = normalizeGgEpoch(Long.parseLong(date)); } catch (NumberFormatException ignored) { }
            }
            SearchCore.Result prev = unique.putIfAbsent(r.key, r);
            if (prev != null) prev.merge(r);
        }
        return new ArrayList<SearchCore.Result>(unique.values());
    }

    static List<Row> parseRows(String html) throws IOException {
        if (html == null || !html.contains("ggbases")) throw new IOException("GGBases 搜索页格式无法识别");
        Matcher block = ROW.matcher(html);
        List<Row> rows = new ArrayList<>();
        while (block.find() && rows.size() < ROW_LIMIT) {
            String chunk = block.group(1);
            Matcher idMatch = ID.matcher(chunk);
            if (!idMatch.find()) continue;
            Row row = new Row();
            row.id = idMatch.group(1);
            Matcher titleMatch = TITLE.matcher(chunk);
            String title = titleMatch.find()
                ? Jsoup.parseBodyFragment(titleMatch.group(1)).text().trim() : "";
            if (title.isEmpty()) continue;
            row.title = title;
            Matcher sizeMatch = SIZE.matcher(chunk);
            if (sizeMatch.find()) {
                String value = sizeMatch.group(1).trim();
                row.size = value.matches("(?i)[0-9.,]+\\s*[KMGTPE]") ? value + "B" : value;
            }
            Matcher dateMatch = DATE.matcher(chunk);
            if (dateMatch.find()) {
                try { row.dateMs = normalizeGgEpoch(Long.parseLong(dateMatch.group(1))); } catch (NumberFormatException ignored) { }
            }
            rows.add(row);
        }
        return rows;
    }

    /** One fresh cookie jar per torrent: the site invalidates the previous session after a hash answer. */
    static final class NativeHashFetcher implements HashFetcher {
        @Override public String hash(String id) throws IOException {
            Map<String, Map<String, String>> jar = new LinkedHashMap<>();
            String detailRequest = SEARCH_ORIGIN + "/magnet.so?id=" + id;
            Map<String, String> detailHeaders = new LinkedHashMap<>();
            detailHeaders.put("Referer", SEARCH_ORIGIN + "/search.so?qq=t&p=0&title=" + id);
            byte[] detail = get(detailRequest, detailHeaders, jar);
            String downid = group(DOWNID, new String(detail, StandardCharsets.UTF_8));
            if (downid == null) throw new IOException("GGBases 详情未给出 downid");
            String ajax = DETAIL_ORIGIN + "/magnet.so?downid=" + downid + "&json=1&id=" + id;
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Referer", DETAIL_ORIGIN + "/magnet.so?id=" + id);
            headers.put("X-Requested-With", "XMLHttpRequest");
            headers.put("Accept", "application/json, text/javascript, */*; q=0.01");
            String json = new String(post(ajax, headers, jar), StandardCharsets.UTF_8);
            String hash = group(HASH, json);
            if (hash == null) throw new IOException("GGBases magnet JSON 未给出 hash");
            return hash;
        }
    }

    /** Restricted local bridge transport: only the Android host gateway or loopback is allowed. */
    static byte[] getBridge(String url) throws IOException {
        URL target = new URL(url);
        String host = target.getHost().toLowerCase(Locale.ROOT);
        if (!target.getProtocol().equals("http")
            || !SearchCore.isLoopbackRelayHost(host)
            || target.getUserInfo() != null) throw new IOException("桥地址不是本任务允许的本机地址");
        HttpURLConnection connection = (HttpURLConnection) target.openConnection(java.net.Proxy.NO_PROXY);
        connection.setConnectTimeout(3000);
        connection.setReadTimeout(8000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("User-Agent", SearchCore.USER_AGENT);
        SearchCore.trackConn(connection);
        try {
            int code = connection.getResponseCode();
            if (code != 200) throw new IOException("桥返回 HTTP " + code);
            try (InputStream in = connection.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = in.read(buffer)) >= 0) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                    if (out.size() + count > 2 * 1024 * 1024) throw new IOException("桥响应过大");
                    out.write(buffer, 0, count);
                }
                return SearchCore.decompress(out.toByteArray(), connection.getHeaderField("Content-Encoding"));
            }
        } finally { SearchCore.untrackConn(connection); connection.disconnect(); }
    }

    private static String group(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static byte[] post(String url, Map<String, String> headers, Map<String, Map<String, String>> jar) throws IOException {
        URL target = new URL(url);
        if (!"https".equalsIgnoreCase(target.getProtocol()) || target.getUserInfo() != null
                || SearchCore.isBlockedHost(target.getHost())) {
            throw new IOException("GGBases 仅接受公开无凭据 HTTPS 地址");
        }
        SearchCore.verifyResolvedPublicAddresses(target.getHost());
        HttpURLConnection connection = (HttpURLConnection) target.openConnection();
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setFixedLengthStreamingMode(0);
        connection.setConnectTimeout(3500);
        connection.setReadTimeout(6000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36");
        connection.setRequestProperty("Accept", "text/html,application/json,*/*;q=0.8");
        connection.setRequestProperty("Accept-Encoding", "gzip, deflate");
        StringBuilder cookies = new StringBuilder();
        Map<String, String> hostJar = jar.get(target.getHost().toLowerCase(Locale.ROOT));
        if (hostJar != null) {
            for (Map.Entry<String, String> cookie : hostJar.entrySet()) {
                if (cookies.length() > 0) cookies.append("; ");
                cookies.append(cookie.getKey()).append('=').append(cookie.getValue());
            }
        }
        if (cookies.length() > 0) connection.setRequestProperty("Cookie", cookies.toString());
        if (headers != null) for (Map.Entry<String, String> header : headers.entrySet())
            connection.setRequestProperty(header.getKey(), header.getValue());
        SearchCore.trackConn(connection);
        try {
            connection.getOutputStream().close();
            int code = connection.getResponseCode();
            if (code != 200) throw new IOException("GGBases HTTP " + code);
            try (InputStream in = connection.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = in.read(buffer)) >= 0) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                    if (out.size() + count > 2 * 1024 * 1024) throw new IOException("GGBases 响应过大");
                    out.write(buffer, 0, count);
                }
                return SearchCore.decompress(out.toByteArray(), connection.getHeaderField("Content-Encoding"));
            }
        } finally { SearchCore.untrackConn(connection); connection.disconnect(); }
    }

    private static byte[] get(String url, Map<String, String> headers, Map<String, Map<String, String>> jar) throws IOException {
        URL initialTarget = null;
        for (int redirects = 0; redirects < 4; redirects++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            URL target = new URL(url);
            if (!"https".equalsIgnoreCase(target.getProtocol()) || target.getUserInfo() != null
                    || SearchCore.isBlockedHost(target.getHost())) {
                throw new IOException("GGBases 仅接受公开无凭据 HTTPS 地址");
            }
            SearchCore.verifyResolvedPublicAddresses(target.getHost());
            if (initialTarget == null) initialTarget = target;
            boolean sameOrig = SearchCore.sameOrigin(initialTarget, target);
            String hostKey = target.getHost().toLowerCase(Locale.ROOT);
            HttpURLConnection connection = (HttpURLConnection) target.openConnection();
            connection.setConnectTimeout(3500);
            connection.setReadTimeout(6000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36");
            connection.setRequestProperty("Accept", "text/html,application/json,*/*;q=0.8");
            connection.setRequestProperty("Accept-Encoding", "gzip, deflate");
            StringBuilder cookies = new StringBuilder();
            Map<String, String> hostJar = jar.get(hostKey);
            if (hostJar != null) {
                for (Map.Entry<String, String> cookie : hostJar.entrySet()) {
                    if (cookies.length() > 0) cookies.append("; ");
                    cookies.append(cookie.getKey()).append('=').append(cookie.getValue());
                }
            }
            if (cookies.length() > 0) connection.setRequestProperty("Cookie", cookies.toString());
            if (sameOrig && headers != null) {
                for (Map.Entry<String, String> header : headers.entrySet())
                    connection.setRequestProperty(header.getKey(), header.getValue());
            }
            SearchCore.trackConn(connection);
            try {
                for (Map.Entry<String, List<String>> header : connection.getHeaderFields().entrySet()) {
                    if (header.getKey() == null || !header.getKey().equalsIgnoreCase("Set-Cookie")) continue;
                    for (String value : header.getValue()) {
                        if (value == null) continue;
                        String pair = value.split(";", 2)[0].trim();
                        int split = pair.indexOf('=');
                        if (split <= 0) continue;
                        Map<String, String> stored = jar.get(hostKey);
                        if (stored == null) { stored = new LinkedHashMap<>(); jar.put(hostKey, stored); }
                        stored.put(pair.substring(0, split).trim(), pair.substring(split + 1).trim());
                    }
                }
                int code = connection.getResponseCode();
                if (SearchCore.isRedirectStatus(code)) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("GGBases 重定向缺少地址");
                    url = SearchCore.resolveRedirectUrl(target, location);
                    continue;
                }
                if (code != 200) throw new IOException("GGBases HTTP " + code);
                try (InputStream in = connection.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = in.read(buffer)) >= 0) {
                        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                        if (out.size() + count > 2 * 1024 * 1024) throw new IOException("GGBases 响应过大");
                        out.write(buffer, 0, count);
                    }
                    return SearchCore.decompress(out.toByteArray(), connection.getHeaderField("Content-Encoding"));
                }
            } finally { SearchCore.untrackConn(connection); connection.disconnect(); }
        }
        throw new IOException("GGBases 重定向次数过多");
    }
}
