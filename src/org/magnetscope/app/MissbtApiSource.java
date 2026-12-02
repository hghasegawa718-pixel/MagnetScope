package org.magnetscope.app;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** MissBT public search API exposes hash, magnet and publisher-reported peer counts. */
public final class MissbtApiSource implements SearchCore.Source {
    public interface Fetcher { byte[] get(String url) throws IOException; }
    private static final String LABEL = "MissBT";
    private static final String ORIGIN = "https://missbt.com";
    private final Fetcher fetcher;

    public MissbtApiSource() { this(SearchCore::get); }
    MissbtApiSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "missbt-api"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new IOException("关键词不能为空");
        String url = ORIGIN + "/api/search?q=" + SearchCore.enc(q)
            + "&page=" + page + "&limit=20&sort=relevance&lang=en";
        JSONObject data = new JSONObject(new String(fetcher.get(url), StandardCharsets.UTF_8));
        JSONArray items = data.optJSONArray("results");
        if (items == null) throw new IOException("MissBT API 响应缺少 results");
        List<SearchCore.Result> rows = new ArrayList<SearchCore.Result>();
        for (int i = 0; i < items.length(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String hash = item.optString("hash", "");
            if (!hash.matches("(?i)[a-f0-9]{40}")) continue;
            String title = item.optString("name", hash);
            String magnet = item.optString("magnetLink", "");
            if (!magnet.startsWith("magnet:?")) magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title);
            String slug = title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
            if (slug.length() > 80) slug = slug.substring(0, 80);
            String detail = ORIGIN + "/en/torrent/" + hash + "/" + SearchCore.enc(slug);
            String note = "MissBT 公开 API；站点报告做种数，未本机实测做种状态";
            SearchCore.Result row;
            try {
                row = new SearchCore.Result(title, magnet, detail, LABEL, note);
            } catch (IllegalArgumentException bad) {
                row = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash.toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title), detail, LABEL, note);
            }
            row.addFileName(title);
            row.sizeBytes = item.optLong("size", -1);
            row.seeders = item.optInt("seeders", -1);
            String added = item.optString("addedAt", item.optString("lastSeen", ""));
            row.dateMs = SearchCore.parseDateIso(added.length() >= 10 ? added.substring(0, 10) : added);
            rows.add(row);
        }
        return rows;
    }
}
