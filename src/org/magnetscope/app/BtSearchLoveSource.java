package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.json.JSONArray;
import org.json.JSONObject;

/** BTSearch.love publishes a signed JSON API; the signature scheme is reconstructed from its own bundle. */
public final class BtSearchLoveSource implements SearchCore.Source {
    private static final String ORIGIN = "https://btsearch.love";
    private static final String LABEL = "BTSearch";
    private static final int PAGE_SIZE = 20;

    interface Fetcher { byte[] get(String url, Map<String, String> headers) throws IOException; }
    private final Fetcher fetcher;
    public BtSearchLoveSource() { this(SearchCore::getWithHeaders); }
    BtSearchLoveSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "btsearchlove"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    static Map<String, String> params(String query, int page) {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("keyword", query.trim());
        p.put("limit", Integer.toString(PAGE_SIZE));
        p.put("offset", Integer.toString((page - 1) * PAGE_SIZE));
        p.put("mode", ""); p.put("time", ""); p.put("sort", "");
        p.put("sort_type", "asc"); p.put("size", "");
        return p;
    }

    static String queryString(Map<String, String> params) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (out.length() > 0) out.append('&');
            out.append(e.getKey()).append('=').append(SearchCore.enc(e.getValue()));
        }
        return out.toString();
    }

    /** MD5(sorted("k=v" pairs + timestamp + nonce) + "&key=long2ice"), uppercase, as in the site bundle. */
    static String sign(String timestamp, String nonce, Map<String, String> params) {
        List<String> parts = new ArrayList<>();
        parts.add("timestamp=" + timestamp);
        parts.add("nonce=" + nonce);
        for (Map.Entry<String, String> e : params.entrySet()) parts.add(e.getKey() + "=" + e.getValue());
        Collections.sort(parts);
        StringBuilder raw = new StringBuilder(String.join("&", parts)).append("&key=long2ice");
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(raw.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            return hex.toString().toUpperCase(Locale.ROOT);
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static String nonce() {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 8; i++) out.append(alphabet.charAt(ThreadLocalRandom.current().nextInt(alphabet.length())));
        return out.toString();
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        Map<String, String> p = params(query, page);
        String timestamp = Long.toString(System.currentTimeMillis()).substring(0, 10);
        String n = nonce();
        Map<String, String> headers = new HashMap<>();
        headers.put("x-timestamp", timestamp);
        headers.put("x-nonce", n);
        headers.put("x-sign", sign(timestamp, n, p));
        headers.put("Accept", "application/json, text/plain, */*");
        String url = ORIGIN + "/api/search?" + queryString(p);
        return parse(new String(fetcher.get(url, headers), StandardCharsets.UTF_8), query);
    }

    static String title(String raw) {
        return raw == null ? "" : raw.replaceAll("(?s)<[^>]+>", "").replace("&amp;", "&")
                .replace("&quot;", "\"").replace("&#39;", "'").trim();
    }

    static List<SearchCore.Result> parse(String body, String query) throws IOException {
        try {
            JSONObject root = new JSONObject(body);
            JSONArray rows = root.optJSONArray("data");
            if (rows == null) throw new IOException("BTSearch 响应缺少 data 列表");
            LinkedHashMap<String, SearchCore.Result> found = new LinkedHashMap<>();
            for (int i = 0; i < rows.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                JSONObject item = rows.optJSONObject(i);
                if (item == null) continue;
                String hash = item.optString("hash", "").toLowerCase(Locale.ROOT);
                String name = title(item.optString("name", ""));
                if (!hash.matches("[a-f0-9]{40}") || name.isEmpty()) continue;
                String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(name);
                SearchCore.Result r = new SearchCore.Result(name, magnet,
                    ORIGIN + "/torrent/" + item.optLong("id") + "?keyword=" + SearchCore.enc(query), LABEL,
                    "信息哈希、大小与收录时间来自 BTSearch 公开接口 · 未测做种状态");
                long size = item.optLong("size", -1);
                if (size > 0) r.sizeBytes = size;
                String created = item.optString("created_at", "");
                if (!created.isEmpty()) {
                    long parsedDate = SearchCore.parseDateIsoTimestamp(created);
                    if (parsedDate > 0) r.dateMs = parsedDate;
                }
                SearchCore.Result prev = found.putIfAbsent(r.key, r);
                if (prev != null) prev.merge(r);
            }
            if (rows.length() > 0 && found.isEmpty()) throw new IOException("BTSearch 返回条目但没有有效信息哈希");
            return new ArrayList<>(found.values());
        } catch (org.json.JSONException e) { throw new IOException("BTSearch 响应不是有效 JSON", e); }
    }
}
