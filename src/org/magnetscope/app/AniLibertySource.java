package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** AniLiberty public release/torrent API. Release search and per-release magnets are separate calls. */
public final class AniLibertySource implements SearchCore.Source {
    public interface Fetcher { byte[] get(String url) throws IOException; }
    private static final String ORIGIN = "https://aniliberty.top";
    private static final String RELEASE_INCLUDE = "id,name,year,alias";
    private static final String TORRENT_INCLUDE = "id,hash,size,type,quality,label,magnet,filename,seeders,leechers,updated_at,created_at,description";
    private static final int PAGE_SIZE = 8;
    private final Fetcher fetcher;

    public AniLibertySource() { this(SearchCore::get); }
    AniLibertySource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "aniliberty"; }
    @Override public String label() { return "AniLiberty"; }
    @Override public boolean supportsPagination() { return true; }

    static String releasesUrl(String query) {
        return ORIGIN + "/api/v1/app/search/releases?query=" + SearchCore.enc(query)
            + "&include=" + RELEASE_INCLUDE;
    }
    static String torrentsUrl(int releaseId) {
        return ORIGIN + "/api/v1/anime/torrents/release/" + releaseId + "?include=" + TORRENT_INCLUDE;
    }
    static String animeUrl(String alias, int torrentId) {
        String path = alias == null || alias.trim().isEmpty() ? String.valueOf(torrentId) : alias.trim();
        return ORIGIN + "/anime/" + SearchCore.enc(path) + "#torrent-" + torrentId;
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new IOException("关键词不能为空");
        JSONArray releases = new JSONArray(new String(fetcher.get(releasesUrl(q)), StandardCharsets.UTF_8));
        int from = (page - 1) * PAGE_SIZE;
        if (from >= releases.length()) return Collections.emptyList();
        int to = Math.min(releases.length(), from + PAGE_SIZE);
        final JSONArray selected = new JSONArray();
        for (int i = from; i < to; i++) selected.put(releases.getJSONObject(i));
        List<ParallelFetch.Attempt<List<SearchCore.Result>>> attempts = ParallelFetch.map(selected.length(), 8, index -> {
            try {
                JSONObject release = selected.getJSONObject(index);
                int id = release.optInt("id");
                if (id <= 0) throw new IOException("release 缺少有效 id");
                JSONArray torrents = new JSONArray(new String(fetcher.get(torrentsUrl(id)), StandardCharsets.UTF_8));
                List<SearchCore.Result> relRows = new ArrayList<>();
                for (int j = 0; j < torrents.length(); j++) {
                    JSONObject item = torrents.getJSONObject(j);
                    String magnet = item.optString("magnet", "");
                    String hash = item.optString("hash", "").toLowerCase(Locale.ROOT);
                    if (!magnet.startsWith("magnet:") || !hash.matches("[a-f0-9]{40}")) continue;
                    if (!magnet.toLowerCase(Locale.ROOT).contains(hash)) continue;
                    String label = item.optString("label", "");
                    JSONObject name = release.optJSONObject("name");
                    String releaseName = name == null ? "" : name.optString("main", name.optString("english", ""));
                    String title = releaseName.trim().isEmpty() ? label : releaseName.trim() + " (" + label + ")";
                    String pageUrl = animeUrl(release.optString("alias", ""), item.optInt("id"));
                    String itemNote = "BTIH、原始 magnet、大小与做种数来自 AniLiberty 官方 API · 未测做种状态";
                    SearchCore.Result result;
                    try {
                        result = new SearchCore.Result(title, magnet, pageUrl, label(), itemNote);
                    } catch (IllegalArgumentException bad) {
                        result = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title), pageUrl, label(), itemNote);
                    }
                    result.sizeBytes = item.optLong("size", -1);
                    result.seeders = item.optInt("seeders", -1);
                    String date = item.optString("created_at", item.optString("updated_at", ""));
                    if (date.length() >= 10) result.dateMs = SearchCore.parseDateIso(date.substring(0, 10));
                    String fileName = item.optString("filename", "");
                    if (!fileName.isEmpty()) result.addFileName(fileName);
                    relRows.add(result);
                }
                return relRows;
            } catch (org.json.JSONException e) {
                throw new IOException("AniLiberty 响应不是有效 JSON", e);
            }
        });
        List<SearchCore.Result> rows = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        int failures = 0;
        for (int i = 0; i < attempts.size(); i++) {
            ParallelFetch.Attempt<List<SearchCore.Result>> attempt = attempts.get(i);
            if (attempt.failure != null || attempt.value == null) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                failures++;
                continue;
            }
            for (SearchCore.Result r : attempt.value) {
                if (seen.add(r.key)) rows.add(r);
            }
        }
        if (rows.isEmpty() && failures > 0) throw new IOException(failures + " 个 release 的种子请求失败");
        return rows;
    }
}
