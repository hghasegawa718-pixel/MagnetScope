package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Public WordPress audio torrent posts: search rows list posts, each detail page publishes the magnet. */
public final class PluginTorrentSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("(?i)magnet:\\?xt=urn:btih:([a-f0-9]{40})[^\\\"\'\\s<]*");
    private static final String ORIGIN = "https://plugintorrent.com";
    private static final String LABEL = "Plugintorrent";
    private static final Pattern BTIH = Pattern.compile("(?i)urn:btih:([a-f0-9]{40})");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public PluginTorrentSource() { this(SearchCore::get); }
    public PluginTorrentSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "plugintorrent"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }
    @Override public int timeoutMs() { return 90000; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String clean = query.trim();
        // WordPress publishes the same posts as JSON with the magnet already in
        // content.rendered. One REST request replaces 30 serial detail fetches.
        String rest = restUrl(clean, page);
        try {
            List<SearchCore.Result> jsonRows = parseRest(
                new String(fetcher.get(rest), StandardCharsets.UTF_8), rest);
            if (!jsonRows.isEmpty()) return jsonRows;
        } catch (IOException failure) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
        }
        String url = searchUrl(clean, page);
        PageInfo found = parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
        if (found.rows.isEmpty() || page > found.maxPage) return new ArrayList<>();

        // The site lists 30 posts; 30 detail pages arrive in several slow waves and
        // the watchdog discards everything. One bounded wave keeps real results.
        List<Row> detailRows = found.rows.size() <= 16 ? found.rows : found.rows.subList(0, 16);
        List<ParallelFetch.Attempt<SearchCore.Result>> details = ParallelFetch.map(detailRows.size(), 6, index -> {
            Row row = detailRows.get(index);
            byte[] body = fetcher.get(row.page);
            String magnet = detailMagnet(new String(body, StandardCharsets.UTF_8));
            if (magnet == null) throw new IOException("详情页未提供有效磁链");
            SearchCore.Result result = new SearchCore.Result(row.title, magnet, row.page, LABEL,
                "完整磁链来自文章详情页，日期来自搜索页 · 未测做种状态");
            result.dateMs = row.dateMs;
            return result;
        });
        List<SearchCore.Result> rows = new ArrayList<>();
        int failed = 0;
        for (int i = 0; i < detailRows.size(); i++) {
            ParallelFetch.Attempt<SearchCore.Result> attempt = details.get(i);
            if (attempt.failure != null || attempt.value == null) { failed++; continue; }
            rows.add(attempt.value);
        }
        if (rows.isEmpty()) throw new IOException("Plugintorrent 详情页未找到有效磁链");
        if (failed > 0) for (SearchCore.Result row : rows)
            row.note += " · " + failed + " 项详情读取失败";
        return rows;
    }

    static String restUrl(String query, int page) {
        return ORIGIN + "/wp-json/wp/v2/posts?search=" + SearchCore.enc(query)
            + "&per_page=30&page=" + page + "&orderby=date&order=desc"
            + "&_fields=id,link,title,content.rendered,date";
    }

    static List<SearchCore.Result> parseRest(String body, String requestUrl) throws IOException {
        if (body == null) throw new IOException("Plugintorrent REST 响应为空");
        String value = body.trim();
        if (value.startsWith("<") || value.isEmpty()) throw new IOException("Plugintorrent REST 响应不是 JSON");
        JSONArray items;
        try { items = new JSONArray(value); }
        catch (JSONException invalid) { throw new IOException("Plugintorrent REST 响应不是有效 JSON"); }
        List<SearchCore.Result> rows = new ArrayList<>();
        java.util.regex.Matcher matcher = PAT_HOISTED_1.matcher("");
        for (int i = 0; i < items.length(); i++) {
            JSONObject item;
            try { item = items.getJSONObject(i); }
            catch (JSONException invalid) { throw new IOException("Plugintorrent REST 条目无效"); }
            String content = item.optJSONObject("content") == null ? ""
                : item.optJSONObject("content").optString("rendered", "");
            matcher.reset(content.replace("&amp;", "&"));
            if (!matcher.find()) continue;
            String magnet;
            try {
                magnet = SearchCore.normalizeMagnet(matcher.group());
                SearchCore.identity(magnet);
            } catch (IllegalArgumentException invalid) { continue; }
            JSONObject title = item.optJSONObject("title");
            String titleText = title == null ? "" : Jsoup.parse(title.optString("rendered", "")).text().trim();
            if (titleText.isEmpty()) titleText = "Plugintorrent " + item.optLong("id");
            SearchCore.Result row = new SearchCore.Result(titleText, magnet,
                item.optString("link", requestUrl), LABEL,
                "完整磁链来自 WordPress 公开 REST 文章正文 · 未测做种状态");
            String date = item.optString("date", "");
            if (date.length() >= 19) {
                try {
                    SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
                    format.setLenient(false);
                    format.setTimeZone(TimeZone.getTimeZone("UTC"));
                    row.dateMs = format.parse(date.substring(0, 19)).getTime();
                } catch (java.text.ParseException ignored) { }
            }
            rows.add(row);
        }
        return rows;
    }

    static String searchUrl(String query, int page) {
        String path = page > 1 ? "/page/" + page + "/" : "/";
        return ORIGIN + path + "?s=" + SearchCore.enc(query) + "&orderby=date&order=DESC&post_type=post";
    }

    static PageInfo parse(String body, String requestUrl) throws IOException {
        if (body == null) throw new IOException("Plugintorrent 响应为空");
        Document doc = Jsoup.parse(body, requestUrl);
        List<Row> rows = new ArrayList<>();
        for (Element article : doc.select("article")) {
            Element link = article.selectFirst("h2.entry-title a[href]");
            if (link == null) continue;
            String title = link.attr("title");
            if (title.trim().isEmpty()) title = link.text();
            title = title.trim();
            if (title.regionMatches(true, 0, "Permalink to ", 0, 13)) title = title.substring(13).trim();
            if (title.isEmpty()) continue;
            String pageUrl = link.absUrl("href");
            if (pageUrl.isEmpty()) pageUrl = link.attr("href");
            if (!pageUrl.startsWith(ORIGIN + "/")) continue;
            Row row = new Row();
            row.title = title;
            row.page = pageUrl;
            Element date = article.selectFirst("span.date");
            row.dateMs = parseDate(date == null ? "" : date.text().trim());
            rows.add(row);
        }
        int maxPage = 1;
        Element older = doc.selectFirst("div.nav-previous a[href]");
        if (older != null) {
            try { maxPage = Integer.parseInt(older.text().replaceAll("[^0-9]", "")); }
            catch (RuntimeException ignored) { /* link presence alone still means another page */ }
            if (maxPage <= 1) maxPage = Integer.MAX_VALUE;
        }
        return new PageInfo(rows, maxPage);
    }

    static String detailMagnet(String body) {
        if (body == null) return null;
        Document doc = Jsoup.parse(body);
        Element link = doc.selectFirst("a[href^=magnet:?xt=urn:btih:]");
        if (link == null) return null;
        String href = link.attr("href");
        if (!BTIH.matcher(href).find()) return null;
        try {
            String normalized = SearchCore.normalizeMagnet(href);
            SearchCore.identity(normalized);
            return normalized;
        } catch (IllegalArgumentException invalid) { return null; }
    }

    private static long parseDate(String text) {
        if (text.isEmpty()) return -1;
        try {
            SimpleDateFormat formatter = new SimpleDateFormat("MMMM d, yyyy", Locale.US);
            formatter.setLenient(false);
            formatter.setTimeZone(TimeZone.getTimeZone("UTC"));
            ParsePosition position = new ParsePosition(0);
            Date parsed = formatter.parse(text, position);
            return parsed != null && position.getIndex() == text.length() ? parsed.getTime() : -1;
        } catch (RuntimeException failure) { return -1; }
    }

    static final class Row {
        String title, page;
        long dateMs = -1;
    }
    static final class PageInfo {
        final List<Row> rows;
        final int maxPage;
        PageInfo(List<Row> rows, int maxPage) { this.rows = rows; this.maxPage = maxPage; }
    }
}
