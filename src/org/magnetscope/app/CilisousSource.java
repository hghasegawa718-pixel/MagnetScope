package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Public JSON search contract of the 磁力发 / 磁力狐 mirror family.
 * The site's own script encrypts the keyword only to fill a hidden field; the result API accepts the plain keyword.
 */
public final class CilisousSource implements SearchCore.Source {
    private static final String[] ORIGINS = {
        "https://www.cilisous.shop",
        "https://www.jzcilihss.shop"
    };
    private static final String LABEL = "磁力发 / 磁力狐";
    private static final Pattern BTIH = Pattern.compile("[a-fA-F0-9]{40}");

    interface Fetcher { byte[] post(String url, String formBody) throws IOException; }

    private final Fetcher fetcher;
    private volatile String activeOrigin;

    public CilisousSource() { this(SearchCore::post); }

    CilisousSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "cilisous"; }

    @Override public String label() { return LABEL; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String keyword = query.trim();
        String body = "key=" + SearchCore.enc(keyword) + "&type=all&from=" + page;
        List<String> errors = new ArrayList<>();
        for (String origin : candidates()) {
            try {
                List<SearchCore.Result> rows = parse(new String(fetcher.post(origin + "/api/ssbc", body), StandardCharsets.UTF_8), origin);
                activeOrigin = origin;
                return rows;
            } catch (IOException e) {
                if (Thread.currentThread().isInterrupted()) throw e;
                if (e instanceof SearchCore.HttpStatusFailure && ((SearchCore.HttpStatusFailure) e).accessRestricted()) throw e;
                errors.add(origin + ": " + SearchCore.describeFailure(e));
            }
        }
        throw new IOException(SearchCore.join("; ", errors));
    }

    private List<String> candidates() {
        List<String> list = new ArrayList<>();
        if (activeOrigin != null) list.add(activeOrigin);
        for (String origin : ORIGINS) if (!list.contains(origin)) list.add(origin);
        return list;
    }

    static List<SearchCore.Result> parse(String body, String origin) throws IOException {
        try {
            JSONObject response = new JSONObject(body);
            if (response.optInt("code", -1) != 200) throw new IOException("磁力发 / 磁力狐 搜索未成功");
            JSONObject infos = response.getJSONObject("data").getJSONObject("infos");
            JSONArray torrents = infos.optJSONArray("torrent");
            if (torrents == null) torrents = new JSONArray();
            LinkedHashMap<String, SearchCore.Result> results = new LinkedHashMap<>();
            for (int i = 0; i < torrents.length(); i++) {
                JSONObject item = torrents.optJSONObject(i);
                if (item == null) continue;
                String hash = optText(item, "infohash");
                String title = optText(item, "name_simple").trim();
                if (title.isEmpty()) title = stripMarkup(optText(item, "name_IK")).trim();
                if (!BTIH.matcher(hash).matches() || title.isEmpty()) continue;
                SearchCore.Result result = new SearchCore.Result(title,
                        "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title),
                        origin + "/list.html", LABEL, "站方公开索引 · 未测做种状态");
                result.sizeBytes = number(item, "size");
                result.dateMs = SearchCore.parseDateIso(optText(item, "createdate"));
                String category = optText(item, "category");
                if (!category.isEmpty()) result.note = "站方公开索引 · " + category + " · 未测做种状态";
                SearchCore.Result previous = results.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
            return new ArrayList<>(results.values());
        } catch (JSONException e) {
            throw new IOException("磁力发 / 磁力狐 JSON 格式无法识别", e);
        }
    }

    private static String optText(JSONObject object, String key) {
        Object value = object.opt(key);
        return value instanceof String ? (String) value : "";
    }

    private static long number(JSONObject object, String key) {
        Object value = object.opt(key);
        if (value instanceof Number) return Math.max(-1, ((Number) value).longValue());
        if (value instanceof String && ((String) value).matches("[0-9]{1,18}")) {
            try { return Long.parseLong((String) value); } catch (NumberFormatException e) { return -1; }
        }
        return -1;
    }

    private static String stripMarkup(String text) {
        return text.replaceAll("<[^>]+>", "");
    }
}
