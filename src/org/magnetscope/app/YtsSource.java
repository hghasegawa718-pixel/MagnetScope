package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Official YTS v2 JSON API; one request per page. */
public final class YtsSource implements SearchCore.Source {
    private static final String API = "https://movies-api.accel.li/api/v2/list_movies.json";
    private static final String LABEL = "YTS";
    private static final int LIMIT = 50;
    private static final Pattern BTIH = Pattern.compile("[a-fA-F0-9]{40}");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public YtsSource() { this(SearchCore::get); }
    public YtsSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "yts"; }
    @Override public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = API + "?query_term=" + SearchCore.enc(query.trim())
            + "&limit=" + LIMIT + "&page=" + page + "&sort_by=date_added";
        return parse(new String(fetcher.get(url), StandardCharsets.UTF_8));
    }

    static List<SearchCore.Result> parse(String body) throws IOException {
        try {
            JSONObject root = new JSONObject(body);
            if (!"ok".equals(root.optString("status"))) throw new IOException("YTS 搜索未成功");
            JSONObject data = root.getJSONObject("data");
            JSONArray movies = data.optJSONArray("movies");
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            if (movies != null) {
                for (int i = 0; i < movies.length(); i++) {
                    JSONObject movie = movies.optJSONObject(i);
                    if (movie == null) continue;
                    String title = text(movie, "title").trim();
                    if (title.isEmpty()) continue;
                    String details = text(movie, "url");
                    if (details.isEmpty()) details = "https://yts.mx/";
                    JSONArray torrents = movie.optJSONArray("torrents");
                    if (torrents == null) continue;
                    for (int j = 0; j < torrents.length(); j++) {
                        JSONObject torrent = torrents.optJSONObject(j);
                        if (torrent == null) continue;
                        String hash = text(torrent, "hash").trim();
                        if (!BTIH.matcher(hash).matches()) continue;
                        String quality = text(torrent, "quality").trim();
                        String type = text(torrent, "type").trim();
                        String display = title;
                        if (!quality.isEmpty() || !type.isEmpty()) {
                            display = title + " · " + (quality.isEmpty() ? type : quality + " " + type).trim();
                        }
                        SearchCore.Result result = new SearchCore.Result(display,
                            "magnet:?xt=urn:btih:" + hash.toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(display),
                            details, LABEL, "YTS 官方 API · 做种数来自站点快照 · 未测下载可用性");
                        long size = number(torrent, "size_bytes");
                        if (size > 0) result.sizeBytes = size;
                        long seeds = number(torrent, "seeds");
                        if (seeds >= 0 && seeds <= Integer.MAX_VALUE) result.seeders = (int) seeds;
                        long added = number(torrent, "date_uploaded_unix");
                        if (added > 0 && added <= Long.MAX_VALUE / 1000L) result.dateMs = added * 1000L;
                        SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                        if (previous != null) previous.merge(result);
                    }
                }
            }
            if (rows.isEmpty() && movies != null && movies.length() > 0) {
                throw new IOException("YTS 返回非空电影但没有可识别的 BTIH");
            }
            return new ArrayList<>(rows.values());
        } catch (JSONException error) {
            throw new IOException("YTS JSON 格式无法识别", error);
        }
    }

    private static String text(JSONObject object, String key) {
        Object value = object.opt(key);
        return value instanceof String ? (String) value : "";
    }

    private static long number(JSONObject object, String key) {
        Object value = object.opt(key);
        if (value instanceof Number) return Math.max(-1, ((Number) value).longValue());
        if (value instanceof String) {
            String text = ((String) value).trim();
            if (text.matches("[0-9]{1,18}")) return Long.parseLong(text);
        }
        return -1;
    }
}
