package org.magnetscope.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** MagnetDog clgou.com: browser-discovered host plus POST /api/v1/search with in_app=true. */
public final class ClgouApiSource implements SearchCore.Source {
    static final String ORIGIN = "https://clgou.com";
    static final String NOTE = "MagnetDog API · 站点索引 · 未测做种状态";

    interface HostDiscovery { String discover(String query) throws IOException; }
    interface ApiFetcher { byte[] post(String host, String body) throws IOException; }

    private final HostDiscovery discovery;
    private final ApiFetcher fetcher;

    public ClgouApiSource() { this(ClgouApiSource::discoverHost, ClgouApiSource::postJson); }
    ClgouApiSource(HostDiscovery discovery, ApiFetcher fetcher) {
        this.discovery = discovery;
        this.fetcher = fetcher;
    }

    public static ClgouApiSource withBridgeFallback(final String bridge) {
        if (bridge == null || bridge.trim().isEmpty()) return new ClgouApiSource();
        return new ClgouApiSource(query -> {
            try { return discoverHost(query); }
            catch (IOException directErr) {
                if (SearchCore.isCancellation(directErr)) throw new java.io.InterruptedIOException("已取消");
                String finalUrl = SolverBridge.getFinalUrlNoDns(bridge, ORIGIN + "/search/?q=" + SearchCore.enc(query));
                String host = new URL(finalUrl).getHost();
                if (host == null || host.isEmpty() || host.equals("clgou.com") || SearchCore.isBlockedHost(host)) {
                    throw new IOException("MagnetDog 搜索入口未给出落地域：" + host);
                }
                return host;
            }
        }, (host, body) -> {
            try { return postJson(host, body); }
            catch (IOException directErr) {
                if (SearchCore.isCancellation(directErr)) throw new java.io.InterruptedIOException("已取消");
                java.util.Map<String, String> hdrs = new java.util.LinkedHashMap<String, String>();
                hdrs.put("Content-Type", "application/json; charset=UTF-8");
                return SolverBridge.postNoDns(bridge, "https://" + host + "/api/v1/search", body, hdrs);
            }
        });
    }

    @Override public String id() { return "clgou_api"; }
    @Override public String label() { return "MagnetDog（clgou API）"; }
    @Override public boolean supportsPagination() { return true; }
    @Override public int timeoutMs() { return 9500; }

    private static byte[] read(InputStream in, int limit, String encoding) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            total += n;
            if (total > limit) throw new IOException("响应超过 " + limit + " 字节");
            out.write(buffer, 0, n);
        }
        return SearchCore.decompress(out.toByteArray(), encoding);
    }

    static String discoverHost(String query) throws IOException {
        String target = ORIGIN + "/search/?q=" + SearchCore.enc(query);
        for (int hop = 0; hop < 8; hop++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            URL u = new URL(target);
            if (!"https".equalsIgnoreCase(u.getProtocol()) || u.getUserInfo() != null || SearchCore.isBlockedHost(u.getHost())) {
                throw new IOException("MagnetDog 入口目标受限");
            }
            SearchCore.verifyResolvedPublicAddresses(u.getHost());
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(4000);
            c.setReadTimeout(7000);
            c.setRequestProperty("User-Agent", SearchCore.USER_AGENT);
            SearchCore.trackConn(c);
            try {
                int code = c.getResponseCode();
                if (SearchCore.isRedirectStatus(code)) {
                    String location = c.getHeaderField("Location");
                    if (location == null || location.isEmpty()) {
                        throw new IOException("MagnetDog 重定向缺少 Location");
                    }
                    target = forceHttps(target, location);
                    continue;
                }
                if (code != 200) throw new IOException("MagnetDog 入口 HTTP " + code);
                String host = u.getHost();
                if (host == null || host.isEmpty() || host.equals("clgou.com")) {
                    throw new IOException("MagnetDog 搜索入口未给出落地域：" + host);
                }
                return host;
            } finally {
                SearchCore.untrackConn(c);
                c.disconnect();
            }
        }
        throw new IOException("MagnetDog 重定向次数过多");
    }

    static String forceHttps(String base, String location) throws IOException {
        URL resolved = new URL(new URL(base), location);
        String host = resolved.getHost();
        if (host == null || host.isEmpty() || resolved.getUserInfo() != null
                || SearchCore.isBlockedHost(host) || "10.0.2.2".equals(host)) {
            throw new IOException("MagnetDog 重定向目标无效");
        }
        StringBuilder sb = new StringBuilder("https://").append(host);
        int port = resolved.getPort();
        if (port > 0 && port != 80 && port != 443) sb.append(':').append(port);
        String file = resolved.getFile();
        if (file != null && !file.isEmpty()) sb.append(file);
        return sb.toString();
    }

    private static byte[] postJson(String host, String body) throws IOException {
        if (host == null || host.isEmpty() || host.indexOf('.') <= 0 || SearchCore.isBlockedHost(host)) {
            throw new IOException("MagnetDog 落地域无效");
        }
        SearchCore.verifyResolvedPublicAddresses(host);
        HttpURLConnection c = (HttpURLConnection) new URL("https://" + host + "/api/v1/search").openConnection();
        SearchCore.trackConn(c);
        try {
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(4000);
            c.setReadTimeout(7000);
            c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            c.setRequestProperty("Accept-Encoding", "gzip, deflate");
            c.setRequestProperty("User-Agent", SearchCore.USER_AGENT);
            try (OutputStream os = c.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("MagnetDog API HTTP " + code);
            return read(c.getInputStream(), SearchCore.MAX_BYTES, c.getHeaderField("Content-Encoding"));
        } finally {
            SearchCore.untrackConn(c);
            c.disconnect();
        }
    }

    static String requestBody(String query, int page) throws JSONException {
        JSONObject body = new JSONObject();
        body.put("page", Integer.toString(page));
        body.put("keyword", query);
        body.put("order_by", "_score");
        // The public site deliberately omits hashes unless in_app=true.
        body.put("in_app", true);
        return body.toString();
    }

    static List<SearchCore.Result> parse(byte[] response, String query) throws IOException {
        JSONObject data;
        try {
            data = new JSONObject(new String(response, StandardCharsets.UTF_8));
        } catch (JSONException bad) {
            throw new IOException("MagnetDog API 响应不是 JSON", bad);
        }
        if (!"SUCCESS".equals(data.optString("code"))) {
            throw new IOException("MagnetDog API 返回 " + data.optString("code"));
        }
        JSONObject payload = data.optJSONObject("data");
        JSONArray list = payload == null ? null : payload.optJSONArray("list");
        if (list == null) throw new IOException("MagnetDog API 未给出结果列表");
        if (list.length() == 0) return java.util.Collections.emptyList();
        List<SearchCore.Result> results = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("已取消");
            JSONObject item;
            try { item = list.getJSONObject(i); }
            catch (JSONException bad) { throw new IOException("MagnetDog API 结果行无法解析", bad); }
            String hash = item.optString("hash", "").toLowerCase(Locale.ROOT);
            if (!hash.matches("[a-f0-9]{40}")) continue;
            String title = item.optString("name", "");
            if (title.trim().isEmpty()) title = item.optString("sname", "");
            if (title.trim().isEmpty()) title = hash;
            String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title);
            String note = NOTE;
            long bytes = item.optLong("size", 0L);
            String created = item.optString("created_at", "");
            if (bytes > 0 || !created.isEmpty()) {
                note = NOTE + " · 大小 " + (bytes > 0 ? readableSize(bytes) : "未知")
                    + " · 收录 " + (created.isEmpty() ? "未知" : created);
            }
            SearchCore.Result value = new SearchCore.Result(title, magnet,
                ORIGIN + "/search/?q=" + SearchCore.enc(query), "MagnetDog", note);
            if (bytes > 0) value.sizeBytes = bytes;
            if (created.length() >= 10) value.dateMs = SearchCore.parseDateIso(created.substring(0, 10));
            value.addFileName(title);
            results.add(value);
        }
        if (results.isEmpty()) throw new IOException("MagnetDog API 未给出有效 BTIH");
        return results;
    }

    private static String readableSize(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.2f GB", bytes / 1073741824.0);
        if (bytes >= 1024L * 1024) return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
        return bytes + " B";
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String host = discovery.discover(query);
        String body;
        try { body = requestBody(query, page); }
        catch (JSONException bad) { throw new IOException("MagnetDog 请求体无法生成", bad); }
        return parse(fetcher.post(host, body), query);
    }
}
