package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** Public BlackHoleBay API exposes real magnets, seeders and published sizes. */
public final class BlackHoleBayApiSource implements SearchCore.Source {
    private static final String ORIGIN = "https://theblackholebay.lol";
    private static final String LABEL = "BlackHoleBay";

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public BlackHoleBayApiSource() { this(SearchCore::get); }
    public BlackHoleBayApiSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "blackholebay"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = ORIGIN + "/api/search?q=" + SearchCore.enc(query.trim()) + "&category=0";
        String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
        return parse(body, url);
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        try {
            JSONObject root = new JSONObject(body);
            String echoedQuery = root.optString("query", "\u0000").trim();
            String reqLower = requestUrl.toLowerCase(Locale.ROOT);
            String echoLower = echoedQuery.toLowerCase(Locale.ROOT);
            String echoEncLower = SearchCore.enc(echoedQuery).toLowerCase(Locale.ROOT);
            String echoLowerEnc = SearchCore.enc(echoLower).toLowerCase(Locale.ROOT);
            if (echoedQuery.isEmpty()
                    || (!reqLower.contains(echoLower)
                        && !reqLower.contains(echoEncLower)
                        && !reqLower.contains(echoLowerEnc))) {
                throw new IOException("BlackHoleBay 响应 query 与请求不一致");
            }
            JSONArray items = root.getJSONArray("results");
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String name = item.optString("name", "").trim();
                String hash = item.optString("info_hash", "").toLowerCase(Locale.ROOT);
                String magnet = item.optString("magnet", "");
                if (name.isEmpty() || !hash.matches("[a-f0-9]{40}")) continue;
                String fallbackMagnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(name);
                if (magnet.isEmpty()) magnet = fallbackMagnet;
                SearchCore.Result result;
                try {
                    result = new SearchCore.Result(name, magnet, ORIGIN + "/", LABEL,
                        "API 给出站点报告的大小、做种与收录时间；做种数未在本机实测");
                } catch (IllegalArgumentException bad) {
                    result = new SearchCore.Result(name, fallbackMagnet, ORIGIN + "/", LABEL,
                        "API 给出站点报告的大小、做种与收录时间；做种数未在本机实测");
                }
                long size = item.optLong("size", -1);
                if (size > 0) result.sizeBytes = size;
                long seeds = item.optLong("seeders", -1);
                if (seeds >= 0 && seeds <= Integer.MAX_VALUE) result.seeders = (int) seeds;
                String added = item.optString("added", "");
                if (added.matches("\\d{9,13}")) {
                    long seconds = Long.parseLong(added);
                    result.dateMs = seconds > 100000000000L ? seconds : seconds * 1000;
                }
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
            if (items.length() != 0 && rows.isEmpty()) throw new IOException("BlackHoleBay 响应格式无法识别");
            return new ArrayList<>(rows.values());
        } catch (org.json.JSONException e) {
            throw new IOException("BlackHoleBay 响应不是有效 JSON", e);
        }
    }
}
