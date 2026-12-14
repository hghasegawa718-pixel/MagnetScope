package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.json.JSONArray;
import org.json.JSONObject;

/** Byrutor current quick-search JSON: detail pages expose a 302-to-magnet download endpoint. */
public final class ByrutorSource implements SearchCore.Source {
    private static final String ORIGIN = "https://byrutgame.org";
    private static final String LABEL = "Byrutor";
    private static final String BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
        + "(KHTML, like Gecko) HeadlessChrome/157.0.0.0 Safari/537.36 Edg/157.0.0.0";
    private static final Pattern ID = Pattern.compile("do=download&id=(\\d+)&magnet=1");
    private static final Pattern SIZE = Pattern.compile("[0-9]+(?:[.,][0-9]+)?\\s*[KMGT]?B");

    interface Fetcher {
        byte[] get(String url, Map<String,String> headers) throws IOException;
        default byte[] get(String url) throws IOException { return get(url, new LinkedHashMap<String,String>()); }
    }
    interface Locator { String get(String url, Map<String,String> headers) throws IOException; }

    private final Fetcher fetcher;
    private final Locator locator;

    public ByrutorSource() { this(new Fetcher() {
        @Override public byte[] get(String url, Map<String,String> headers) throws IOException {
            return SearchCore.getWithHeaders(url, headers);
        }
    }, SearchCore::location); }
    ByrutorSource(Fetcher fetcher, Locator locator) { this.fetcher = fetcher; this.locator = locator; }

    public static ByrutorSource withBridge(final String bridge) {
        if (bridge == null || bridge.trim().isEmpty()) return new ByrutorSource();
        return new ByrutorSource((url, headers) -> {
            try { return SolverBridge.getWithHeadersNoDns(bridge, url, headers); }
            catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
                return SearchCore.getWithHeaders(url, headers);
            }
        }, (url, headers) -> {
            try {
                String loc = SolverBridge.getLocationNoDns(bridge, url, headers);
                if (loc != null && loc.startsWith("magnet:?")) return loc;
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
            }
            return SearchCore.location(url, headers);
        });
    }

    @Override public String id() { return "byrutor"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = ORIGIN + "/engine/ajax/controller.php?mod=game_search&action=suggest&q=" + SearchCore.enc(query.trim());
        Map<String,String> xhr = new LinkedHashMap<>();
        xhr.put("User-Agent", BROWSER_UA);
        xhr.put("X-Requested-With", "XMLHttpRequest");
        xhr.put("Referer", ORIGIN + "/");
        String body = new String(fetcher.get(url, xhr), StandardCharsets.UTF_8);
        JSONArray items;
        int total = -1;
        try {
            JSONObject response = new JSONObject(body);
            items = response.optJSONArray("items");
            total = response.optInt("total", -1);
        } catch (org.json.JSONException invalid) { throw new IOException("Byrutor 搜索 JSON 无法识别", invalid); }
        List<SearchCore.Result> rows = new ArrayList<>();
        // An explicit zero total with no items is a valid empty page. Treating it as
        // a detail failure misreports a normal no-hit search as a source outage.
        if (items == null || (items.length() == 0 && total == 0)) return rows;
        final List<JSONObject> candidates = new ArrayList<>();
        for (int i = 0; i < items.length() && candidates.size() < 12; i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null || item.optBoolean("adult", false) || item.optBoolean("no_torrent", false)) continue;
            String title = item.optString("title", "").trim();
            String detailUrl = item.optString("url", "");
            if (title.isEmpty() || !detailUrl.startsWith(ORIGIN + "/")) continue;
            candidates.add(item);
        }
        if (candidates.isEmpty()) throw new IOException("Byrutor 没有取得有效磁链");
        List<ParallelFetch.Attempt<SearchCore.Result>> attempts = ParallelFetch.map(candidates.size(), 6, index -> {
            JSONObject item = candidates.get(index);
            String title = item.optString("title", "").trim();
            String detailUrl = item.optString("url", "");
            Map<String,String> headers = new LinkedHashMap<>();
            headers.put("User-Agent", BROWSER_UA);
            headers.put("Referer", ORIGIN + "/");
            Document detail = Jsoup.parse(new String(fetcher.get(detailUrl, headers), StandardCharsets.UTF_8), detailUrl);
            Element magnetButton = detail.selectFirst("a.itemdown_magnet[href]");
            if (magnetButton == null) throw new IOException("详情页没有 magnet 按钮");
            Matcher id = ID.matcher(magnetButton.attr("href"));
            if (!id.find()) throw new IOException("magnet 按钮缺少记录 id");
            String download = ORIGIN + "/index.php?do=download&id=" + id.group(1) + "&magnet=1";
            Map<String,String> navigate = new LinkedHashMap<>();
            navigate.put("User-Agent", BROWSER_UA);
            navigate.put("Referer", detailUrl);
            String magnet = locator.get(download, navigate);
            if (magnet == null || !magnet.startsWith("magnet:?")) throw new IOException("下载端点未返回 magnet 跳转");
            String normalized = SearchCore.normalizeMagnet(magnet);
            SearchCore.Result result = new SearchCore.Result(title, normalized, detailUrl, LABEL,
                "信息哈希来自站点 magnet 跳转；大小来自详情页 · 未测做种状态");
            Element torrent = detail.selectFirst("a.itemdown_games[href]");
            if (torrent != null) result.torrentUrl = torrent.absUrl("href");
            Element size = detail.selectFirst("span.itemdown_size");
            if (size != null) {
                String sizeText = size.text().trim()
                    .replace("ТБ", "TB").replace("ГБ", "GB")
                    .replace("МБ", "MB").replace("КБ", "KB").replace("Б", "B");
                if (SIZE.matcher(sizeText).matches()) result.sizeBytes = SearchCore.parseSize(sizeText);
            }
            return result;
        });
        int failed = 0;
        for (ParallelFetch.Attempt<SearchCore.Result> att : attempts) {
            if (att.value != null) rows.add(att.value);
            else failed++;
        }
        if (rows.isEmpty()) throw new IOException("Byrutor 没有取得有效磁链");
        if (failed > 0) for (SearchCore.Result row : rows) row.note += " · " + failed + " 项详情未完成";
        return rows;
    }

    static String magnetUrl(int id) { return ORIGIN + "/index.php?do=download&id=" + id + "&magnet=1"; }
}
