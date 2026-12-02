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

/** AnimeTosho's documented public JSON feed; qx=1 enables keyword search and paging. */
public final class AnimeToshoSource implements SearchCore.Source {
    private static final String ORIGIN = "https://feed.animetosho.net";
    private static final String LABEL = "AnimeTosho";
    private static final Pattern BTIH = Pattern.compile("(?i)[a-f0-9]{40}");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public AnimeToshoSource() { this(SearchCore::get); }
    AnimeToshoSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "animetosho"; }
    @Override public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = ORIGIN + "/json?qx=1&q=" + SearchCore.enc(query.trim()) + "&page=" + page;
        return parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        try {
            JSONArray items = new JSONArray(body);
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            for (int i = 0; i < items.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String hash = text(item, "info_hash");
                String title = text(item, "title").trim();
                if (!BTIH.matcher(hash).matches() || title.isEmpty()) continue;
                String lower = hash.toLowerCase(Locale.ROOT);
                String magnet = text(item, "magnet_uri");
                if (!magnet.toLowerCase(Locale.ROOT).contains(lower)) magnet = "";
                try {
                    if (!magnet.isEmpty()) SearchCore.normalizeMagnet(magnet);
                } catch (IllegalArgumentException invalid) {
                    magnet = "";
                }
                if (magnet.isEmpty()) {
                    magnet = "magnet:?xt=urn:btih:" + lower + "&dn=" + SearchCore.enc(title);
                }
                String detail = text(item, "link");
                if (!detail.startsWith("https://")) detail = "https://animetosho.net/";
                SearchCore.Result row = new SearchCore.Result(title, magnet, detail, LABEL,
                    "标题、字节数、做种数与时间来自 AnimeTosho 公开 JSON 源 · 未测做种状态");
                row.sizeBytes = number(item, "total_size");
                long seeds = number(item, "seeders");
                if (seeds >= 0 && seeds <= Integer.MAX_VALUE) row.seeders = (int) seeds;
                long time = number(item, "timestamp");
                if (time > 0 && time <= Integer.MAX_VALUE) row.dateMs = time * 1000L;
                SearchCore.Result previous = rows.putIfAbsent(row.key, row);
                if (previous != null) previous.merge(row);
            }
            if (rows.isEmpty() && items.length() != 0) {
                throw new IOException("AnimeTosho 返回条目但没有可验证的哈希和标题");
            }
            return new ArrayList<>(rows.values());
        } catch (JSONException e) {
            throw new IOException("AnimeTosho JSON 格式无法识别", e);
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
}
