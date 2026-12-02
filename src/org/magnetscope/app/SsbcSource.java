package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** The SSBC family redirects its brand domain to a shop origin, then answers a form POST at /api/ssbc. */
public final class SsbcSource implements SearchCore.Source {
    private static final List<String> ORIGINS = java.util.Arrays.asList(
        "https://berrl.com", "https://movih.com", "https://jzcilifa1.shop", "https://www.cilisous.shop", "https://cilibao90.shop",
        "https://www.cilimaosou.shop", "https://www.btfox.shop", "https://movih.shop");
    private static final String LABEL = "磁力天堂/磁力皇";

    interface Redirect { String location(String url) throws IOException; }
    interface Poster { byte[] post(String url, String form) throws IOException; }
    private final Redirect redirect;
    private final Poster poster;
    public SsbcSource() { this(url -> SearchCore.location(url, java.util.Collections.<String,String>emptyMap()), SearchCore::post); }
    SsbcSource(Redirect redirect, Poster poster) { this.redirect = redirect; this.poster = poster; }
    public static SsbcSource withBridge(String bridge) {
        if (bridge == null || bridge.trim().isEmpty()) return new SsbcSource();
        Redirect redirect = url -> {
            if (url.contains("berrl.com") || url.contains("movih.com")) {
                try { return SearchCore.location(url, java.util.Collections.<String,String>emptyMap()); }
                catch (IOException err) {
                    if (SearchCore.isCancellation(err)) throw new java.io.InterruptedIOException("已取消");
                    return null;
                }
            }
            return url;
        };
        java.util.Map<String,String> headers = new java.util.HashMap<String,String>();
        headers.put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        Poster poster = (url, form) -> {
            try {
                return SolverBridge.post(bridge, url, form, headers);
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
                return SearchCore.post(url, form);
            }
        };
        return new SsbcSource(redirect, poster);
    }

    @Override public String id() { return "ssbc"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    static String form(String query, int page) {
        return "key=" + SearchCore.enc(query.trim()) + "&type=all&from=" + (1 + (page - 1) * 20);
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        IOException last = null;
        java.util.Set<String> triedApis = new java.util.HashSet<>();
        for (String origin : ORIGINS) {
            try {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                String finalUrl = redirect.location(origin + "/");
                java.net.URL resolvedUrl = (finalUrl == null || finalUrl.trim().isEmpty())
                    ? new java.net.URL(origin + "/")
                    : new java.net.URL(new java.net.URL(origin + "/"), finalUrl.trim());
                if (!"https".equalsIgnoreCase(resolvedUrl.getProtocol()) || SearchCore.isBlockedHost(resolvedUrl.getHost())) {
                    throw new IOException("SSBC 重定向目标无效");
                }
                int port = resolvedUrl.getPort();
                String authority = port > 0 && port != 443 ? (resolvedUrl.getHost() + ":" + port) : resolvedUrl.getHost();
                String api = "https://" + authority + "/api/ssbc";
                if (!triedApis.add(api)) continue;
                return parse(new String(poster.post(api, form(query, page)), StandardCharsets.UTF_8), api);
            } catch (IOException | RuntimeException failure) {
                if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                last = failure instanceof IOException ? (IOException) failure : new IOException(failure.getMessage(), failure);
            }
        }
        throw last != null ? last : new IOException("SSBC 没有可用入口");
    }

    static String clean(String raw) {
        return raw == null ? "" : raw.replaceAll("(?s)<[^>]+>", "").replace("&amp;", "&").trim();
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        try {
            JSONObject root = new JSONObject(body);
            if (root.optInt("code", -1) != 200) throw new IOException("SSBC 返回错误码 " + root.optInt("code"));
            JSONObject data = root.optJSONObject("data");
            JSONObject infos = data == null ? null : data.optJSONObject("infos");
            JSONArray rows = infos == null ? null : infos.optJSONArray("torrent");
            if (rows == null) throw new IOException("SSBC 响应缺少 data.infos.torrent");
            LinkedHashMap<String, SearchCore.Result> found = new LinkedHashMap<>();
            for (int i = 0; i < rows.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                JSONObject item = rows.optJSONObject(i);
                if (item == null) continue;
                String hash = item.optString("infohash", item.optString("infohash_IK", "")).toLowerCase(Locale.ROOT);
                String name = clean(item.optString("name_simple", item.optString("name_IK", "")));
                if (!hash.matches("[a-f0-9]{40}") || name.isEmpty()) continue;
                String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(name);
                SearchCore.Result r = new SearchCore.Result(name, magnet,
                    requestUrl, LABEL, "信息哈希、大小与收录日期来自 SSBC 公开接口 · 未测做种状态");
                long size = item.optLong("size", -1);
                if (size > 0) r.sizeBytes = size;
                String created = item.optString("createdate", "").trim();
                if (created.length() >= 10) {
                    r.dateMs = SearchCore.parseDateIso(created.substring(0, 10));
                }
                SearchCore.Result prev = found.putIfAbsent(r.key, r);
                if (prev != null) prev.merge(r);
            }
            if (rows.length() > 0 && found.isEmpty()) throw new IOException("SSBC 返回条目但没有有效信息哈希");
            return new ArrayList<>(found.values());
        } catch (org.json.JSONException e) { throw new IOException("SSBC 响应不是有效 JSON", e); }
    }
}
