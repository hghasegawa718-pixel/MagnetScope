package org.magnetscope.app;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Wuji / Tiantiancili family (CSV S0085, S0827, S0860).
 *
 * The public result page posts {page,keyword,order_by,_in_app} to /api/v1/search.
 * With in_app=false the same response clears every hash field; in_app=true
 * returns the real 40-hex BTIH. The exact host whitelist and compact hit
 * projection are implemented in the local bridge because the observed egress
 * proxy presents a certificate with a mismatched SAN for these hosts.
 */
public final class WujiSource implements SearchCore.Source {
    public static final String NOTE = "BTIH 来自无极磁链 in_app 搜索接口 · 未测做种状态";

    public static final class Hit {
        public final String magnet, title, size, href;
        public Hit(String magnet, String title, String size, String href) {
            this.magnet = magnet == null ? "" : magnet;
            this.title = title == null ? "" : title;
            this.size = size == null ? "" : size;
            this.href = href == null ? "" : href;
        }
    }

    public interface Searcher { List<Hit> search(String query, int limit) throws IOException; }

    private final String id, label, host;
    private final Searcher searcher;

    public WujiSource(Searcher searcher) {
        this("wuji", "无极磁链（天天/新新，3 域名）", "xinxincilikk.com", searcher);
    }

    WujiSource(String id, String label, String host, Searcher searcher) {
        this.id = id; this.label = label; this.host = host; this.searcher = searcher;
    }

    @Override public String id() { return id; }
    @Override public String label() { return label; }
    @Override public boolean enabledByDefault() { return true; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<SearchCore.Result>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (searcher == null) throw new IOException("无极磁链需要配置本机求解桥");
        return toResults(searcher.search(query.trim(), 10), query.trim(), label, host);
    }

    /** Project the bridge's compact JSON into App results; also used by offline fixtures. */
    public static List<SearchCore.Result> parseResponse(String json, String query, String label, String host) throws IOException {
        JSONObject root;
        try { root = new JSONObject(json); }
        catch (org.json.JSONException failure) { throw new IOException("无极磁链桥返回格式无法识别", failure); }
        if (!"ok".equalsIgnoreCase(root.optString("status", ""))) {
            throw new IOException(root.optString("description", "无极磁链桥未完成"));
        }
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException("无极磁链桥未返回正文");
        JSONArray rows;
        try { rows = new JSONArray(solution.optString("response", "[]")); }
        catch (org.json.JSONException failure) { throw new IOException("无极磁链结果无法识别", failure); }
        List<Hit> hits = new ArrayList<Hit>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            hits.add(new Hit(row.optString("magnet", ""), row.optString("title", ""),
                    row.optString("size", ""), row.optString("href", "")));
        }
        return toResults(hits, query, label, host);
    }

    private static List<SearchCore.Result> toResults(List<Hit> hits, String query, String label, String host) {
        List<SearchCore.Result> rows = new ArrayList<SearchCore.Result>();
        Set<String> seen = new LinkedHashSet<String>();
        if (hits == null) return rows;
        for (Hit hit : hits) {
            if (hit == null || hit.magnet == null) continue;
            String magnet = hit.magnet.trim();
            int hashAt = magnet.toLowerCase(java.util.Locale.ROOT).indexOf("btih:");
            if (hashAt < 0) continue;
            String digest = magnet.substring(hashAt + 5).split("&", 2)[0].toLowerCase(java.util.Locale.ROOT);
            if (!digest.matches("[a-f0-9]{40}") || !seen.add(digest)) continue;
            String title = hit.title == null || hit.title.trim().isEmpty() ? label : hit.title.trim();
            String pageUrl = hit.href == null || hit.href.trim().isEmpty()
                    ? "https://" + host + "/sh/result?keyword=" + SearchCore.enc(query)
                    : hit.href.trim();
            String note = NOTE + (hit.size == null || hit.size.trim().isEmpty() ? "" : " · 站点报告大小 " + hit.size.trim());
            try {
                SearchCore.Result r = new SearchCore.Result(title, magnet, pageUrl, label, note);
                long sz = SearchCore.parseSize(hit.size);
                if (sz > 0) r.sizeBytes = sz;
                rows.add(r);
            } catch (RuntimeException ignored) { }
        }
        return rows;
    }
}
