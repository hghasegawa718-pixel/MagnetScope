package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One request per page of Bitsearch's documented free search API. */
public final class BitsearchApiSource implements SearchCore.Source {
    private static final String ORIGIN = "https://bitsearch.eu";
    private static final String LABEL = "Bitsearch";
    private static final Pattern BTIH = Pattern.compile("[a-fA-F0-9]{40}");
    private static final Pattern ITEM_ID = Pattern.compile("[a-fA-F0-9]{24}");
    private static final Pattern ISO_TIME = Pattern.compile(
        "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{3})?(?:Z|[+-][0-9]{2}:[0-9]{2})");

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;
    private SearchState active;

    public BitsearchApiSource() { this(SearchCore::get); }

    public BitsearchApiSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "bitsearch"; }

    @Override public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String encoded = SearchCore.enc(query.trim());
        SearchState current;
        synchronized (this) {
            if (active == null || !active.query.equals(encoded) || page == 1) active = new SearchState(encoded);
            current = active;
            if (page > current.lastPage) return Collections.emptyList();
        }

        String url = ORIGIN + "/api/v1/search?q=" + encoded + "&limit=20&page=" + page;
        Page response = parse(new String(fetcher.get(url), StandardCharsets.UTF_8), page, encoded);
        if (!response.hasNext) {
            synchronized (this) { current.lastPage = Math.min(page, current.lastPage); }
        }
        return response.rows;
    }

    private static Page parse(String body, int requestedPage, String query) throws IOException {
        try {
            JSONObject response = new JSONObject(body);
            if (!Boolean.TRUE.equals(response.opt("success"))) throw new IOException("Bitsearch 搜索未成功");
            JSONObject pagination = response.getJSONObject("pagination");
            Object hasNext = pagination.get("hasNext");
            if (number(pagination, "page") != requestedPage || !(hasNext instanceof Boolean)) {
                throw new IOException("Bitsearch 分页格式无法识别");
            }

            JSONArray items = response.getJSONArray("results");
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String hash = text(item, "infohash");
                String title = text(item, "title").trim();
                if (!BTIH.matcher(hash).matches() || title.isEmpty()) continue;
                String id = text(item, "id");
                String link = ITEM_ID.matcher(id).matches() ? ORIGIN + "/torrent/" + id
                    : ORIGIN + "/search?q=" + query + "&page=" + requestedPage;
                String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title);
                SearchCore.Result result = new SearchCore.Result(title, magnet, link, LABEL,
                    "信息哈希与做种数来自 Bitsearch · 未测做种状态");
                result.sizeBytes = number(item, "size");
                long seeds = number(item, "seeders");
                if (seeds <= Integer.MAX_VALUE) result.seeders = (int) seeds;
                result.dateMs = parseCreatedAt(text(item, "createdAt"));
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
            if (rows.isEmpty() && (items.length() != 0 || Boolean.TRUE.equals(hasNext))) {
                throw new IOException("Bitsearch 返回非空或可续页结果，但未找到有效条目");
            }
            return new Page(new ArrayList<>(rows.values()), (Boolean) hasNext);
        } catch (JSONException e) {
            throw new IOException("Bitsearch JSON 格式无法识别", e);
        }
    }

    private static String text(JSONObject object, String key) {
        Object value = object.opt(key);
        return value instanceof String ? (String) value : "";
    }

    private static long number(JSONObject object, String key) {
        Object value = object.opt(key);
        if (!(value instanceof Integer) && !(value instanceof Long)) return -1;
        return Math.max(-1, ((Number) value).longValue());
    }

    private static long parseCreatedAt(String text) {
        if (!ISO_TIME.matcher(text).matches()) return -1;
        String pattern = text.contains(".") ? "yyyy-MM-dd'T'HH:mm:ss.SSSXXX" : "yyyy-MM-dd'T'HH:mm:ssXXX";
        SimpleDateFormat formatter = new SimpleDateFormat(pattern, Locale.US);
        formatter.setLenient(false);
        ParsePosition position = new ParsePosition(0);
        Date parsed = formatter.parse(text, position);
        return parsed != null && position.getIndex() == text.length() ? parsed.getTime() : -1;
    }

    private static final class SearchState {
        final String query;
        int lastPage = Integer.MAX_VALUE;

        SearchState(String query) { this.query = query; }
    }

    private static final class Page {
        final List<SearchCore.Result> rows;
        final boolean hasNext;

        Page(List<SearchCore.Result> rows, boolean hasNext) {
            this.rows = rows;
            this.hasNext = hasNext;
        }
    }
}
