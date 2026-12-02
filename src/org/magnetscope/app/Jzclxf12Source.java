package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** C0036/S0862 jzclxf12.shop: POST /api/ssbc publishes infohash JSON. */
public final class Jzclxf12Source implements SearchCore.Source {
    private static final String ENDPOINT = "https://jzclxf12.shop/api/ssbc";
    private static final String LABEL = "clxf.cc";
    interface Poster { byte[] post(String url, String body) throws IOException; }
    private final Poster poster;
    public Jzclxf12Source() { this(SearchCore::post); }
    public Jzclxf12Source(Poster poster) { this.poster = poster; }
    public static Jzclxf12Source withBridge(String bridge) {
        return withBridge(bridge, SearchCore::post);
    }

    static Jzclxf12Source withBridge(String bridge, final Poster fallbackPoster) {
        final Poster fb = fallbackPoster != null ? fallbackPoster : SearchCore::post;
        if (bridge == null || bridge.trim().isEmpty()) return new Jzclxf12Source(fb);
        java.util.Map<String,String> headers = new java.util.HashMap<String,String>();
        headers.put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        return new Jzclxf12Source((url, body) -> {
            try {
                return SolverBridge.post(bridge, url, body, headers);
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
                return fb.post(url, body);
            }
        });
    }
    @Override public String id() { return "jzclxf12"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String form = "key=" + SearchCore.enc(query.trim()) + "&type=all&from=1";
        String json = new String(poster.post(ENDPOINT, form), StandardCharsets.UTF_8);
        JSONObject root;
        try { root = new JSONObject(json); }
        catch (org.json.JSONException bad) { throw new IOException("jzclxf12 JSON 无法解析", bad); }
        JSONObject infos = root.optJSONObject("data") == null ? null : root.optJSONObject("data").optJSONObject("infos");
        JSONArray rows = infos == null ? null : infos.optJSONArray("torrent");
        List<SearchCore.Result> out = new ArrayList<>();
        if (rows == null) return out;
        for (int i = 0; i < rows.length(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            JSONObject r = rows.optJSONObject(i);
            if (r == null) continue;
            String hash = r.optString("infohash", "").trim();
            if (!hash.matches("(?i)[a-f0-9]{40}")) continue;
            String title = r.optString("name_simple", "").trim();
            if (title.isEmpty()) title = r.optString("name_IK", "").replaceAll("(?is)<[^>]+>", "").trim();
            if (title.isEmpty()) title = LABEL;
            String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title);
            SearchCore.Result result;
            try { result = new SearchCore.Result(title, magnet, ENDPOINT, LABEL,
                    "BTIH 来自 jzclxf12.shop /api/ssbc · 未测做种状态"); }
            catch (RuntimeException bad) { continue; }
            String size = r.optString("size", "");
            if (!size.isEmpty()) try { result.sizeBytes = Long.parseLong(size); } catch (NumberFormatException ignored) {}
            out.add(result);
        }
        return out;
    }
}
