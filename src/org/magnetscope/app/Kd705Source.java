package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** kd705 / CLKD publishes a keyword API with BTIH, sizes, dates and the torrent's file list. */
public final class Kd705Source implements SearchCore.Source {
    private static final String ORIGIN = "https://kd705.site";
    private static final String LABEL = "磁力口袋";

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    private final Fetcher fallback;
    public Kd705Source() { this(SearchCore::get); }
    public Kd705Source(Fetcher fetcher) { this(fetcher, null); }
    Kd705Source(Fetcher fetcher, Fetcher fallback) { this.fetcher = fetcher; this.fallback = fallback; }
    public static Kd705Source withFallback(Fetcher direct, Fetcher fallback) { return new Kd705Source(direct, fallback); }

    @Override public String id() { return "kd705"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    static String searchUrl(String query, int page) {
        return ORIGIN + "/clkd/api/search?keyword=" + SearchCore.enc(query.trim()) + "&page=" + page;
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = searchUrl(query, page);
        try {
            return parse(new String(fetcher.get(url), StandardCharsets.UTF_8), query);
        } catch (IOException directFailure) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            if (fallback == null) throw directFailure;
            return parse(new String(fallback.get(url), StandardCharsets.UTF_8), query);
        }
    }

    static String title(String raw) {
        return raw == null ? "" : raw.replaceAll("(?s)<[^>]+>", "").replace("&amp;", "&")
                .replace("&quot;", "\"").replace("&#39;", "'").trim();
    }

    static List<SearchCore.Result> parse(String body, String query) throws IOException {
        try {
            JSONObject root = new JSONObject(body);
            if (root.optInt("code", -1) != 200) throw new IOException("磁力口袋返回错误码 " + root.optInt("code"));
            JSONObject data = root.optJSONObject("data");
            if (data == null) throw new IOException("磁力口袋响应缺少 data");
            JSONArray items = data.optJSONArray("list");
            if (items == null) throw new IOException("磁力口袋响应缺少 data.list");
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            for (int i = 0; i < items.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String hash = item.optString("hashInfo", "").toLowerCase(Locale.ROOT);
                String name = title(item.optString("torrentName", ""));
                if (!hash.matches("[a-f0-9]{40}") || name.isEmpty()) continue;
                String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(name);
                SearchCore.Result r = new SearchCore.Result(name, magnet,
                    ORIGIN + "/#/detail/" + hash + "?keyword=" + SearchCore.enc(query), LABEL,
                    "信息哈希、大小、收录时间与文件清单来自磁力口袋公开接口 · 未测做种状态");
                long size = item.optLong("torrentSize", -1);
                if (size > 0) r.sizeBytes = size;
                String created = item.optString("createTime", "").trim();
                if (!created.isEmpty()) {
                    long parsed = SearchCore.parseDateIsoTimestamp(created);
                    if (parsed > 0) r.dateMs = parsed;
                }
                try {
                    JSONArray files = new JSONArray(item.optString("fileList", "[]"));
                    for (int f = 0; f < files.length(); f++) {
                        JSONObject file = files.optJSONObject(f);
                        if (file == null) continue;
                        String path = file.optString("path", "");
                        if (!path.isEmpty()) r.addFileName(path);
                    }
                } catch (org.json.JSONException ignored) { }
                SearchCore.Result prev = rows.putIfAbsent(r.key, r);
                if (prev != null) prev.merge(r);
            }
            if (items.length() > 0 && rows.isEmpty()) throw new IOException("磁力口袋返回条目但没有有效信息哈希");
            return new ArrayList<>(rows.values());
        } catch (org.json.JSONException e) { throw new IOException("磁力口袋响应不是有效 JSON", e); }
    }
}
