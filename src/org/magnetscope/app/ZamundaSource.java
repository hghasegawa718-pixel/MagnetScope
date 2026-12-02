package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Zamunda LIFE public JSON search with offset pagination and a local keyword guard. */
public final class ZamundaSource implements SearchCore.Source {
    private static final String ORIGIN = "https://zamunda.life";
    private static final String LABEL = "Zamunda LIFE";
    private static final int LIMIT = 20;

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public ZamundaSource() { this(SearchCore::get); }
    public ZamundaSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "zamunda"; }
    @Override public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String trimmed = query.trim();
        int offset = (page - 1) * LIMIT;
        String url = ORIGIN + "/api/torrents?q=" + SearchCore.enc(trimmed)
            + "&limit=" + LIMIT + "&offset=" + offset;
        return parse(new String(fetcher.get(url), StandardCharsets.UTF_8), trimmed);
    }

    static List<SearchCore.Result> parse(String body, String query) throws IOException {
        try {
            JSONArray items = new JSONArray(body);
            String[] words = query.toLowerCase(Locale.ROOT).split("\\s+");
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            for (int i = 0; i < items.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String magnet = item.optString("link", "");
                if (!magnet.contains("xt=urn:btih:")) continue;
                String title = item.optString("title", "").trim();
                String description = item.optString("description", "");
                if (title.isEmpty()) continue;
                // The site matches descriptions too; require every keyword in the title to avoid
                // unrelated rows that merely mention the word in their description.
                String titleLower = title.toLowerCase(Locale.ROOT);
                boolean match = true;
                for (String word : words) if (!word.isEmpty() && !titleLower.contains(word)) { match = false; break; }
                if (!match) continue;
                SearchCore.Result result;
                try {
                    result = new SearchCore.Result(title, magnet, ORIGIN + "/", LABEL,
                        "信息哈希来自 Zamunda LIFE · 大小按站点文本读取 · 未测做种状态");
                } catch (IllegalArgumentException bad) {
                    continue;
                }
                long size = SearchCore.parseSize(item.optString("size", ""));
                if (size > 0) result.sizeBytes = size;
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
            return new ArrayList<>(rows.values());
        } catch (JSONException e) {
            throw new IOException("Zamunda JSON 格式无法识别", e);
        }
    }
}
