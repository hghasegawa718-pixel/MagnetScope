package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Public LimeTorrents search pages; result rows carry BTIH through their .torrent link. */
public final class LimeTorrentsSource implements SearchCore.Source {
    private static final String ORIGIN = "https://www.limetorrents.fun";
    private static final String LABEL = "LimeTorrents";
    private static final Pattern HASH = Pattern.compile(
        "itorrents\\.net/torrent/([a-fA-F0-9]{40})\\.torrent", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIZE = Pattern.compile(
        "[0-9]+(?:[.,][0-9]+)?\\s*[KMGT]?B", Pattern.CASE_INSENSITIVE);

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;
    private final String origin;
    private final String sourceId;
    private final String sourceLabel;

    public LimeTorrentsSource() { this(SearchCore::get, ORIGIN, "limetorrents", LABEL); }
    public LimeTorrentsSource(Fetcher fetcher) { this(fetcher, ORIGIN, "limetorrents", LABEL); }
    public LimeTorrentsSource(Fetcher fetcher, String origin, String sourceId, String sourceLabel) {
        this.fetcher = fetcher;
        this.origin = origin;
        this.sourceId = sourceId;
        this.sourceLabel = sourceLabel;
    }

    @Override public String id() { return sourceId; }

    @Override public String label() { return sourceLabel; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = origin + "/search/all/" + SearchCore.enc(query.trim()) + "/date/" + page + "/";
        return parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url, sourceLabel);
    }

    static List<SearchCore.Result> parse(String body, String requestUrl, String label) throws IOException {
        Document doc = Jsoup.parse(body, requestUrl);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        int malformed = 0;
        for (Element row : doc.select("table.table2 tr")) {
            Element download = row.selectFirst("a[href*=itorrents.net/torrent/]");
            Element titleLink = null;
            for (Element link : row.select("div.tt-name a[href]")) {
                if (!link.attr("href").contains("itorrents.net/torrent/")) {
                    titleLink = link;
                    break;
                }
            }
            if (download == null && titleLink == null) continue;
            if (download == null || titleLink == null) {
                malformed++;
                continue;
            }
            Matcher hash = HASH.matcher(download.attr("href"));
            String title = titleLink.text().trim();
            if (!hash.find() || title.isEmpty()) {
                malformed++;
                continue;
            }

            String sizeText = "";
            for (Element cell : row.select("td.tdnormal")) {
                if (SIZE.matcher(cell.text().trim()).matches()) sizeText = cell.text().trim();
            }
            String infoHash = hash.group(1).toLowerCase(Locale.ROOT);
            String magnet = "magnet:?xt=urn:btih:" + infoHash + "&dn=" + SearchCore.enc(title);
            SearchCore.Result result = new SearchCore.Result(
                title,
                magnet,
                titleLink.absUrl("href"),
                label,
                "公开 HTML 搜索页 · 信息哈希来自结果行种子地址 · 做种数来自站点显示 · 未测下载可用性"
            );
            result.sizeBytes = SearchCore.parseSize(sizeText);
            Element seed = row.selectFirst("td.tdseed");
            result.seeders = SearchCore.parseInt(seed == null ? null : seed.text());
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }

        if (rows.isEmpty()) {
            String text = doc.text().toLowerCase(Locale.ROOT);
            if (malformed > 0 || !text.contains("no results found"))
                throw new IOException("LimeTorrents 页面无可识别结果；可能为验证页、空页或格式变更");
        }
        return new ArrayList<>(rows.values());
    }
}
