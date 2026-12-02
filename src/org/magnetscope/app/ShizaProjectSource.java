package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** ShizaProject public GraphQL search; one request returns all matching releases. */
public final class ShizaProjectSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("(?i)xt=urn:btih:([^&]+)");
    private static final String API = "https://shizaproject.com/graphql";
    private static final String LABEL = "ShizaProject";
    private static final String NOTE = "ShizaProject \u5b98\u65b9 GraphQL \u7684\u516c\u5f00\u78c1\u94fe \u00b7 \u672a\u6d4b\u505a\u79cd\u72b6\u6001";
    private static final String GRAPHQL =
        "query fetchReleases($first: Int, $query: String) { releases(first: $first, query: $query) { edges { node { "
        + "name type originalName publishedAt slug torrents { synopsis downloaded seeders leechers size magnetUri "
        + "updatedAt file { url } videoQualities } } } } }";
    private static final Pattern BTIH = Pattern.compile("(?i)[a-f0-9]{40}");
    private static final Pattern SEASON_EPISODE = Pattern.compile("\\s+(?:[Ss]\\d{1,2}(?:[Ee]\\d{1,4})?|[Ee][Pp]?\\d{1,4})$");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public ShizaProjectSource() { this(SearchCore::get); }
    ShizaProjectSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "shizaproject"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    static String searchTerm(String query) {
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("\u5173\u952e\u8bcd\u4e0d\u80fd\u4e3a\u7a7a");
        String trimmed = query.trim();
        String stripped = SEASON_EPISODE.matcher(trimmed).replaceAll("").trim();
        return stripped.isEmpty() ? trimmed : stripped;
    }

    static String buildUrl(String query) {
        try {
            JSONObject variables = new JSONObject();
            variables.put("first", 50);
            variables.put("query", searchTerm(query));
            return API + "?query=" + SearchCore.enc(GRAPHQL) + "&variables=" + SearchCore.enc(variables.toString());
        } catch (Exception e) {
            throw new IllegalArgumentException("查询参数无法编码", e);
        }
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<SearchCore.Result>();
        String url = buildUrl(query);
        return parse(new String(fetcher.get(url), StandardCharsets.UTF_8));
    }

    static List<SearchCore.Result> parse(String body) throws IOException {
        JSONObject root;
        try { root = new JSONObject(body); }
        catch (Exception e) { throw new IOException("ShizaProject JSON \u683c\u5f0f\u65e0\u6cd5\u8bc6\u522b", e); }
        if (root.opt("errors") != null) throw new IOException("ShizaProject GraphQL \u8fd4\u56de\u9519\u8bef");
        JSONObject data = root.optJSONObject("data");
        JSONObject releases = data == null ? null : data.optJSONObject("releases");
        JSONArray edges = releases == null ? null : releases.optJSONArray("edges");
        if (edges == null) throw new IOException("ShizaProject \u54cd\u5e94\u7f3a\u5c11 releases.edges");
        ArrayList<SearchCore.Result> rows = new ArrayList<SearchCore.Result>();
        LinkedHashMap<String,SearchCore.Result> byHash = new LinkedHashMap<String,SearchCore.Result>();
        for (int i = 0; i < edges.length(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("\u5df2\u53d6\u6d88");
            JSONObject edge = edges.optJSONObject(i);
            JSONObject node = edge == null ? null : edge.optJSONObject("node");
            if (node == null) continue;
            String release = node.optString("originalName", "").trim();
            if (release.isEmpty()) release = node.optString("name", "").trim();
            String slug = node.optString("slug", "").trim();
            String pageUrl = slug.isEmpty() ? API : "https://shizaproject.com/releases/" + SearchCore.enc(slug) + "/";
            JSONArray torrents = node.optJSONArray("torrents");
            if (torrents == null) continue;
            for (int j = 0; j < torrents.length(); j++) {
                JSONObject torrent = torrents.optJSONObject(j);
                if (torrent == null) continue;
                String magnet = torrent.optString("magnetUri", "").trim();
                Matcher xt = PAT_HOISTED_1.matcher(magnet);
                if (!xt.find() || !BTIH.matcher(xt.group(1)).matches()) continue;
                String normalized;
                try { normalized = SearchCore.normalizeMagnet(magnet); }
                catch (IllegalArgumentException invalid) { continue; }
                String title = release;
                String synopsis = torrent.optString("synopsis", "").trim();
                if (!synopsis.isEmpty() && !title.contains(synopsis)) title = title + " - " + synopsis;
                JSONArray qualities = torrent.optJSONArray("videoQualities");
                if (qualities != null && qualities.length() > 0) title += " [" + qualities.optString(0) + "]";
                SearchCore.Result row = new SearchCore.Result(title, normalized, pageUrl, LABEL, NOTE);
                String size = torrent.optString("size", "").trim();
                try { if (!size.isEmpty()) row.sizeBytes = Long.parseLong(size); } catch (NumberFormatException ignored) { }
                int seeds = torrent.optInt("seeders", -1);
                row.seeders = seeds;
                long date = parseDate(node.optString("publishedAt", ""));
                if (date < 0) date = parseDate(torrent.optString("updatedAt", ""));
                if (date > 0) row.dateMs = date;
                JSONObject file = torrent.optJSONObject("file");
                if (file != null) {
                    String direct = file.optString("url", "").trim();
                    if (direct.startsWith("https://")) row.torrentUrl = direct;
                }
                String hash = SearchCore.identity(normalized);
                SearchCore.Result previous = byHash.get(hash);
                if (previous == null) { byHash.put(hash, row); rows.add(row); }
                else previous.merge(row);
            }
        }
        if (rows.isEmpty() && edges.length() > 0)
            throw new IOException("ShizaProject \u8fd4\u56de\u6761\u76ee\u4f46\u6ca1\u6709\u53ef\u8bc6\u522b BTIH");
        return rows;
    }

    private static long parseDate(String value) {
        if (value == null || value.trim().isEmpty()) return -1;
        String text = value.trim();
        String pattern = text.contains(".") ? "yyyy-MM-dd'T'HH:mm:ss.SSSXXX" : "yyyy-MM-dd'T'HH:mm:ssXXX";
        SimpleDateFormat format = new SimpleDateFormat(pattern, Locale.US);
        format.setLenient(false);
        ParsePosition position = new ParsePosition(0);
        Date parsed = format.parse(text, position);
        return parsed != null && position.getIndex() == text.length() ? parsed.getTime() : -1;
    }
}
