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
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Bangumi Moe public JSON API; the site also exposes the same rows as an undocumented POST endpoint. */
public final class BangumiMoeSource implements SearchCore.Source {
    interface Fetcher { byte[] get(String url) throws IOException; }
    private static final String ORIGIN = "https://bangumi.moe";
    private static final String LABEL = "Bangumi Moe";
    private static final Pattern BTIH = Pattern.compile("(?i)[a-f0-9]{40}");
    private static final Pattern ISO_TIME = Pattern.compile(
        "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{3})?Z");
    private final Fetcher fetcher;

    public BangumiMoeSource() { this(SearchCore::get); }
    public BangumiMoeSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "bangumimoe"; }
    @Override public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = "https://bangumi.moe/api/v2/torrent/search?query=" + SearchCore.enc(query.trim())
            + "&p=" + page + "&limit=50";
        return parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        try {
            JSONObject response = new JSONObject(body);
            JSONArray torrents = response.optJSONArray("torrents");
            if (torrents == null) throw new IOException("Bangumi Moe 响应缺少 torrents 列表");
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            for (int i = 0; i < torrents.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                JSONObject item = torrents.optJSONObject(i);
                if (item == null) continue;
                String hash = text(item, "infoHash");
                String title = text(item, "title").trim();
                if (!BTIH.matcher(hash).matches() || title.isEmpty()) continue;
                String value = hash.toLowerCase(Locale.ROOT);
                String magnet = text(item, "magnet");
                if (!magnet.toLowerCase(Locale.ROOT).contains(value)) magnet = "";
                if (!magnet.isEmpty()) {
                    try { SearchCore.normalizeMagnet(magnet); }
                    catch (IllegalArgumentException invalid) { magnet = ""; }
                }
                if (magnet.isEmpty()) magnet = "magnet:?xt=urn:btih:" + value + "&dn=" + SearchCore.enc(title);
                String recordId = text(item, "_id");
                String detail = recordId.matches("[a-f0-9]{24}")
                    ? "https://bangumi.moe/torrent/" + recordId : "https://bangumi.moe/";
                SearchCore.Result result = new SearchCore.Result(title, magnet, detail, LABEL,
                    "标题、字节数与发布时间来自 Bangumi Moe 公开 JSON 接口 · 未测做种状态");
                result.sizeBytes = SearchCore.parseSize(text(item, "size"));
                long seeds = number(item, "seeders");
                if (seeds >= 0 && seeds <= Integer.MAX_VALUE) result.seeders = (int) seeds;
                result.dateMs = parseTime(text(item, "publish_time"));
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
            if (rows.isEmpty() && torrents.length() != 0)
                throw new IOException("Bangumi Moe 返回项目却没有可验证的公开哈希");
            return new ArrayList<>(rows.values());
        } catch (JSONException e) {
            throw new IOException("Bangumi Moe JSON 格式无法识别", e);
        }
    }

    private static String text(JSONObject object, String key) {
        Object value = object.opt(key);
        return value instanceof String ? (String) value : "";
    }

    private static long number(JSONObject object, String key) {
        Object value = object.opt(key);
        if (!(value instanceof Integer) && !(value instanceof Long)) return -1;
        return ((Number) value).longValue();
    }

    private static long parseTime(String text) {
        if (!ISO_TIME.matcher(text).matches()) return -1;
        return SearchCore.parseDateIsoTimestamp(text);
    }
}
