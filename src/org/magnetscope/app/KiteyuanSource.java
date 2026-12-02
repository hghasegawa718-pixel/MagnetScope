package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** Kiteyuan's public local index: a short-lived captcha token unlocks /magnet/search/local. */
public final class KiteyuanSource implements SearchCore.Source {
    private static final String ORIGIN = "https://magnet.kiteyuan.info";
    private static final String INIT = ORIGIN + "/api/v1/captcha/init";
    private static final String SEARCH = ORIGIN + "/api/v1/magnet/search/local";
    private static final Pattern HASH = Pattern.compile("(?i)[a-f0-9]{40}");

    interface Poster { byte[] post(String url, String json, java.util.Map<String,String> headers) throws IOException; }
    private final Poster poster;

    public KiteyuanSource() { this(KiteyuanSource::defaultPost); }
    KiteyuanSource(Poster poster) { this.poster = poster; }

    /** Same public captcha/local-index contract, fetched by the local bridge with automatic direct fallback when offline. */
    public static KiteyuanSource withBridge(String bridge) {
        return withBridge(bridge, KiteyuanSource::defaultPost);
    }

    static KiteyuanSource withBridge(String bridge, final Poster fallbackPoster) {
        final Poster fb = fallbackPoster != null ? fallbackPoster : KiteyuanSource::defaultPost;
        if (bridge == null || bridge.trim().isEmpty()) return new KiteyuanSource(fb);
        return new KiteyuanSource((url, json, headers) -> {
            java.util.Map<String, String> all = new java.util.LinkedHashMap<>(headers);
            all.put("Content-Type", "application/json");
            all.put("Origin", ORIGIN);
            all.put("Referer", ORIGIN + "/");
            try {
                return SolverBridge.post(bridge, url, json, all);
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
                return fb.post(url, json, headers);
            }
        });
    }

    private static byte[] defaultPost(String url, String json, java.util.Map<String,String> headers) throws IOException {
        java.util.Map<String,String> all = new java.util.LinkedHashMap<String,String>(headers);
        all.put("Content-Type", "application/json");
        all.put("Origin", ORIGIN);
        all.put("Referer", ORIGIN + "/");
        return SearchCore.postJson(url, json, all);
    }

    @Override public String id() { return "kiteyuan"; }
    @Override public String label() { return "纸鸢磁力（kiteyuan）"; }
    @Override public boolean supportsPagination() { return true; }

    static String initBody() {
        return "{\"action\":\"init\",\"client_id\":\"DEEPSEARCH100-WEB\",\"device_id\":\""
            + UUID.randomUUID().toString() + "\",\"meta\":{\"package_name\":\"magnet.kiteyuan.info\","
            + "\"timestamp\":\"" + System.currentTimeMillis() + "\",\"client_version\":\"1.0.0\"}}";
    }

    static String searchBody(String query, int page, String token) {
        return "{\"query\":" + JSONObject.quote(query) + ",\"page\":" + page
            + ",\"sort_key\":\"relevance\",\"resource_types\":[],\"captcha_token\":" + JSONObject.quote(token) + "}";
    }

    static String token(String body) throws IOException {
        JSONObject root;
        try { root = new JSONObject(body); }
        catch (org.json.JSONException e) { throw new IOException("captcha 初始化不是 JSON", e); }
        String value = root.optString("captcha_token", "");
        if (value.isEmpty()) throw new IOException("captcha 初始化未返回 token");
        return value;
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        IOException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            String token = token(new String(poster.post(INIT, initBody(), new java.util.LinkedHashMap<String,String>()), StandardCharsets.UTF_8));
            java.util.Map<String,String> headers = new java.util.LinkedHashMap<String,String>();
            headers.put("X-Captcha-Token", token);
            String body = new String(poster.post(SEARCH, searchBody(query.trim(), page, token), headers), StandardCharsets.UTF_8);
            if (!body.trim().startsWith("{")) { last = new IOException("网关未返回 JSON"); continue; }
            {
                JSONObject root = new JSONObject(body);
                JSONArray rows = root.optJSONArray("results");
                if (rows == null) throw new IOException("响应缺少 results");
                if (rows.length() == 0) return new ArrayList<SearchCore.Result>();
                LinkedHashMap<String, SearchCore.Result> found = new LinkedHashMap<String, SearchCore.Result>();
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row == null) continue;
                    String magnet = row.optString("magnet_url", row.optString("link", ""));
                    Matcher m = HASH.matcher(magnet);
                    if (!m.find()) continue;
                    String title = row.optString("name", "").trim();
                    if (title.isEmpty()) title = row.optString("title", "").trim();
                    if (title.isEmpty()) title = m.group();
                    SearchCore.Result result;
                    try {
                        result = new SearchCore.Result(title, magnet, SEARCH, label(), "公开本地索引 · 未测做种状态");
                    } catch (IllegalArgumentException bad) {
                        result = new SearchCore.Result(title,
                            "magnet:?xt=urn:btih:" + m.group().toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
                            SEARCH, label(), "公开本地索引 · 未测做种状态");
                    }
                    if (!found.containsKey(result.key)) found.put(result.key, result);
                }
                if (found.isEmpty()) throw new IOException("响应未取得 BTIH");
                return new ArrayList<SearchCore.Result>(found.values());
            }
        }
        throw last == null ? new IOException("搜索失败") : last;
    }
}
