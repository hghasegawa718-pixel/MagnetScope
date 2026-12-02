package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** SubsPlease public JSON search; one request returns the whole result set. */
public final class SubsPleaseSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("(?i)xt=urn:btih:([^&]+)");
    private static final String API = "https://subsplease.org/api/?f=search&s=";
    private static final String LABEL = "SubsPlease";
    private static final Pattern BTIH = Pattern.compile("(?i)[a-z0-9]{32}|[a-fA-F0-9]{40}");
    private static final Pattern XL = Pattern.compile("(?:^|&)xl=([0-9]{1,18})(?:&|$)");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public SubsPleaseSource() { this(SearchCore::get); }
    public SubsPleaseSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "subsplease"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("\u5173\u952e\u8bcd\u4e0d\u80fd\u4e3a\u7a7a");
        if (page > 1) return new ArrayList<>();
        String url = API + SearchCore.enc(query.trim()) + "&tz=UTC";
        return parse(new String(fetcher.get(url), StandardCharsets.UTF_8));
    }

    static List<SearchCore.Result> parse(String body) throws IOException {
        Object root;
        try { root = new JSONArray(body); }
        catch (Exception arrayFailure) {
            try { root = new JSONObject(body); }
            catch (Exception objectFailure) { throw new IOException("SubsPlease JSON \u683c\u5f0f\u65e0\u6cd5\u8bc6\u522b", objectFailure); }
        }
        if (root instanceof JSONArray && ((JSONArray) root).length() == 0) return new ArrayList<>();
        if (!(root instanceof JSONObject)) throw new IOException("SubsPlease \u641c\u7d22\u54cd\u5e94\u7c7b\u578b\u672a\u77e5");
        JSONObject items = (JSONObject) root;
        ArrayList<SearchCore.Result> rows = new ArrayList<>();
        java.util.LinkedHashMap<String,SearchCore.Result> byHash = new java.util.LinkedHashMap<>();
        java.util.Iterator<String> keys = items.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("\u5df2\u53d6\u6d88");
            JSONObject item = items.optJSONObject(key);
            if (item == null) continue;
            String title = item.optString("show", key).trim();
            String episode = item.optString("episode", "").trim();
            String display = title;
            if (!episode.isEmpty() && !title.contains(episode)) display = title + " - " + episode;
            JSONArray downloads = item.optJSONArray("downloads");
            if (downloads == null) continue;
            for (int i = 0; i < downloads.length(); i++) {
                JSONObject download = downloads.optJSONObject(i);
                if (download == null) continue;
                String magnet = download.optString("magnet", "").trim();
                Matcher xt = PAT_HOISTED_1.matcher(magnet);
                if (!xt.find() || !BTIH.matcher(xt.group(1)).matches()) continue;
                String normalized;
                try { normalized = SearchCore.normalizeMagnet(magnet); }
                catch (IllegalArgumentException invalid) { continue; }
                String hash = SearchCore.identity(normalized);
                String res = download.optString("res", "").trim();
                String variant = display + (res.isEmpty() ? "" : " " + res + "p");
                SearchCore.Result row = new SearchCore.Result(variant, normalized,
                    "https://subsplease.org/", LABEL,
                    "SubsPlease \u5b98\u65b9 API \u7684\u516c\u5f00\u78c1\u94fe \u00b7 \u672a\u6d4b\u505a\u79cd\u72b6\u6001");
                Matcher xl = XL.matcher(magnet);
                if (xl.find()) {
                    try { row.sizeBytes = Long.parseLong(xl.group(1)); } catch (NumberFormatException ignored) { }
                }
                long date = parseDate(item.optString("release_date", ""));
                if (date > 0) row.dateMs = date;
                SearchCore.Result previous = byHash.get(hash);
                if (previous == null) { byHash.put(hash, row); rows.add(row); }
                else previous.merge(row);
            }
        }
        if (rows.isEmpty() && items.length() > 0)
            throw new IOException("SubsPlease \u8fd4\u56de\u6761\u76ee\u4f46\u6ca1\u6709\u53ef\u8bc6\u522b BTIH");
        return rows;
    }

    private static long parseDate(String value) {
        if (value == null || value.trim().isEmpty()) return -1;
        SimpleDateFormat format = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US);
        format.setLenient(false);
        ParsePosition position = new ParsePosition(0);
        Date parsed = format.parse(value.trim(), position);
        return parsed != null && position.getIndex() == value.trim().length() ? parsed.getTime() : -1;
    }
}
