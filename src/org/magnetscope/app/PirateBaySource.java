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
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;

/** One bounded request to The Pirate Bay's public apibay.org JSON search API. */
public final class PirateBaySource implements SearchCore.Source {
    private static final String API = "https://apibay.org/q.php?q=";
    private static final String SITE = "https://thepiratebay.org";
    private static final String PARTY = "https://tpb.party";
    private static final String HIDDEN_BAY = "https://thehiddenbay.com";
    private static final String LABEL = "The Pirate Bay";
    private static final Pattern BTIH = Pattern.compile("[a-fA-F0-9]{40}");
    private static final Pattern RECORD_ID = Pattern.compile("[0-9]{1,20}");

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;

    public PirateBaySource() { this(SearchCore::get); }

    PirateBaySource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "piratebay"; }

    @Override public String label() { return LABEL; }

    @Override public boolean supportsPagination() { return true; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String term = query.trim();
        if (page == 1) {
            String url = API + SearchCore.enc(term) + "&cat=";
            try {
                return parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
            } catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                return partyFallback(term, page, failure);
            }
        }
        return partyFallback(term, page, null);
    }

    /** apibay has no page two; public HTML mirrors expose numbered search pages. */
    private List<SearchCore.Result> partyFallback(String term, int page, IOException cause) throws IOException {
        IOException last = cause;
        for (String[] mirror : new String[][] {
                { PARTY, PARTY + "/search/" + SearchCore.enc(term) + "/" + page + "/99/0", "tpb.party" },
                { HIDDEN_BAY, HIDDEN_BAY + "/search/" + SearchCore.enc(term) + "/" + page + "/99/0", "thehiddenbay.com" } }) {
            String url = mirror[1];
            try {
                List<SearchCore.Result> rows = parseParty(new String(fetcher.get(url), StandardCharsets.UTF_8), url, term, mirror[2]);
                if (!rows.isEmpty()) return rows;
                last = new IOException("The Pirate Bay HTML 镜像 " + mirror[2] + " 没有匹配条目");
            } catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                last = failure;
            }
        }
        throw last != null ? last : new IOException("The Pirate Bay HTML 镜像没有匹配条目");
    }

    /** The mirror answers unknown terms with popular rows, so every title must match the query. */
    static List<SearchCore.Result> parseParty(String body, String requestUrl, String query) throws IOException {
        return parseParty(body, requestUrl, query, "tpb.party");
    }

    static List<SearchCore.Result> parseParty(String body, String requestUrl, String query, String mirror) throws IOException {
        Document doc = Jsoup.parse(body, requestUrl);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        String[] words = query.toLowerCase(Locale.ROOT).split("\\s+");
        for (Element tr : doc.select("tr")) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element magnet = tr.selectFirst("a[href^=magnet:]");
            Element title = tr.selectFirst("a[href*=\"/torrent/\"]");
            if (magnet == null || title == null) continue;
            java.util.regex.Matcher hash = BTIH.matcher(magnet.attr("href"));
            if (!hash.find()) continue;
            String name = Parser.unescapeEntities(title.text(), false).trim();
            if (name.isEmpty()) continue;
            String lower = name.toLowerCase(Locale.ROOT);
            boolean match = true;
            for (String word : words) if (!word.isEmpty() && !lower.contains(word)) match = false;
            if (!match) continue;
            String href = magnet.attr("href");
            SearchCore.Result result = new SearchCore.Result(name,
                "magnet:?xt=urn:btih:" + hash.group().toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(name),
                title.hasAttr("href") ? title.absUrl("href") : requestUrl, LABEL,
                "公开 HTML 镜像 " + mirror + " · 做种数来自站点快照 · 未测下载可用性");
            java.util.List<Element> numbers = tr.select("td[align=right]");
            if (numbers.size() >= 1) result.sizeBytes = SearchCore.parseSize(numbers.get(0).text());
            if (numbers.size() >= 2) {
                int seeds = SearchCore.parseInt(numbers.get(1).text());
                if (seeds >= 0) result.seeders = seeds;
            }
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(rows.values());
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        try {
            String json = body.trim();
            if (!json.startsWith("[") || !json.endsWith("]")) {
                throw new IOException("The Pirate Bay 响应不是完整 JSON 数组");
            }
            JSONArray items = new JSONArray(json);
            if (items.length() == 1) {
                JSONObject only = items.optJSONObject(0);
                if (only != null && ("0".equals(text(only, "id"))
                    || "No results returned".equalsIgnoreCase(text(only, "name")))) {
                    return Collections.emptyList();
                }
            }

            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String hash = text(item, "info_hash");
                String title = Parser.unescapeEntities(text(item, "name"), false).trim();
                if (!BTIH.matcher(hash).matches() || title.isEmpty()) continue;
                String id = text(item, "id");
                String details = RECORD_ID.matcher(id).matches()
                    ? SITE + "/description.php?id=" + id
                    : requestUrl;
                SearchCore.Result result = new SearchCore.Result(
                    title,
                    "magnet:?xt=urn:btih:" + hash.toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
                    details,
                    LABEL,
                    "公开 JSON 索引 · 做种数来自站点快照 · 未测下载可用性"
                );
                long size = nonNegativeLong(item, "size");
                if (size > 0) result.sizeBytes = size;
                long seeders = nonNegativeLong(item, "seeders");
                if (seeders <= Integer.MAX_VALUE) result.seeders = (int) seeders;
                long added = nonNegativeLong(item, "added");
                if (added > 0 && added <= Long.MAX_VALUE / 1000L) result.dateMs = added * 1000L;
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
            if (rows.isEmpty() && items.length() != 0) {
                throw new IOException("The Pirate Bay 返回非空响应，但没有可识别的 BTIH 条目");
            }
            return new ArrayList<>(rows.values());
        } catch (JSONException error) {
            throw new IOException("The Pirate Bay JSON 格式无法识别", error);
        }
    }

    private static String text(JSONObject object, String key) {
        Object value = object.opt(key);
        return value instanceof String ? (String) value : "";
    }

    private static long nonNegativeLong(JSONObject object, String key) {
        String value = text(object, key);
        if (!value.matches("[0-9]{1,18}")) return -1;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException error) {
            return -1;
        }
    }
}
