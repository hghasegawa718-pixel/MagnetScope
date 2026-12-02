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
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** JacRed 3.x native torrent search API. No webpage token is required on this route. */
public final class JacRedSource implements SearchCore.Source {
    private static final String ORIGIN = "https://api.jacred.su";
    private static final String LABEL = "JacRed";
    private static final Pattern BTih = Pattern.compile(
        "(?i)xt=urn:btih:([a-f0-9]{40}|[a-z2-7]{32})");
    private static final Pattern DATE_WITH_ZONE = Pattern.compile(
        "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,9})?(?:Z|[+-][0-9]{2}:[0-9]{2})");
    private static final Pattern DATE_LOCAL = Pattern.compile(
        "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}");

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;

    public JacRedSource() { this(SearchCore::get); }
    JacRedSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "jacred"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }
    @Override public int timeoutMs() { return 9500; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return java.util.Collections.emptyList();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = ORIGIN + "/api/v1.0/torrents?search=" + SearchCore.enc(query.trim());
        String body = new String(fetcher.get(url), StandardCharsets.UTF_8).trim();
        return parse(body, url);
    }

    static List<SearchCore.Result> parse(String body, String sourceUrl) throws IOException {
        if (body == null || body.isEmpty()) throw new IOException("JacRed 响应为空");
        JSONArray items;
        try {
            Object value = new JSONTokener(body).nextValue();
            if (value instanceof JSONArray) {
                items = (JSONArray) value;
            } else if (value instanceof JSONObject && ((JSONObject) value).length() == 0) {
                items = new JSONArray();
            } else {
                throw new IOException("JacRed JSON 格式无法识别");
            }
        } catch (JSONException e) {
            throw new IOException("JacRed JSON 格式无法识别", e);
        }
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String magnet = item.optString("magnet", "");
            Matcher matcher = BTih.matcher(magnet);
            if (!matcher.find()) continue;
            String title = firstNonEmpty(item, "title", "originalname", "name");
            if (title.isEmpty()) continue;
            String pageUrl = item.optString("url", "");
            if (!pageUrl.startsWith("https://")) pageUrl = "https://jacred.su/";
            String tracker = item.optString("tracker", "").trim();
            String note = tracker.isEmpty()
                ? "信息哈希与索引元数据来自 JacRed · 未测做种状态"
                : "信息哈希与索引元数据来自 JacRed / " + tracker + " · 未测做种状态";
            SearchCore.Result row;
            try {
                row = new SearchCore.Result(title, magnet, pageUrl, LABEL, note);
            } catch (IllegalArgumentException invalid) {
                continue;
            }
            long size = item.optLong("size", -1L);
            if (size > 0) row.sizeBytes = size;
            int sid = item.optInt("sid", -1);
            if (sid >= 0) row.seeders = sid;
            row.dateMs = parseDate(item.optString("createTime", ""));
            SearchCore.Result previous = rows.putIfAbsent(row.key, row);
            if (previous != null) previous.merge(row);
        }
        return new ArrayList<>(rows.values());
    }

    private static String firstNonEmpty(JSONObject item, String... keys) {
        for (String key : keys) {
            Object value = item.opt(key);
            if (value instanceof String && !((String) value).trim().isEmpty()) return ((String) value).trim();
        }
        return "";
    }

    private static long parseDate(String value) {
        if (value == null || value.isEmpty()) return -1;
        if (DATE_WITH_ZONE.matcher(value).matches() || DATE_LOCAL.matcher(value).matches()) {
            return SearchCore.parseDateIsoTimestamp(value);
        }
        return -1;
    }
}
