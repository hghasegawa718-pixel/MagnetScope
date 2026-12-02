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
import org.jsoup.select.Elements;

/** DHT.so publishes the BTIH in each search result's /torrent/<hex> link. */
public final class DhtSoSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("([0-9.,]+\\s*(?:[KMGTPE]i?B|[KMGTPE]B))", Pattern.CASE_INSENSITIVE);
    private static final String ORIGIN = "https://dht.so";
    private static final Pattern HASH_PATH = Pattern.compile("(?i)/torrent/([a-f0-9]{40})");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public DhtSoSource() { this(SearchCore::get); }
    public DhtSoSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "dhtso"; }
    @Override public String label() { return "DHT.so"; }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String encoded = SearchCore.enc(query.trim());
        String url = ORIGIN + "/search?q=" + encoded + "&lang=auto&page=" + page + "&sort=relevance";
        String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
        if (isChallenge(body)) throw new IOException("DHT.so 返回访问验证页");
        if (!body.contains("DHT.so") || !body.contains("/search")) {
            throw new IOException("DHT.so 页面格式不可识别");
        }
        return parse(body, url);
    }

    static boolean isChallenge(String body) {
        return body.contains("Just a moment...") || body.contains("cf-challenge")
            || body.contains("验证码") || body.contains("Access Denied");
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) {
        Document doc = Jsoup.parse(body, requestUrl);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        Elements cards = doc.select("article.result");
        for (Element card : cards) {
            Element link = card.selectFirst("a[href^=/torrent/]");
            if (link == null) continue;
            Matcher hash = HASH_PATH.matcher(link.attr("href"));
            if (!hash.find()) continue;
            String btih = hash.group(1).toLowerCase(Locale.ROOT);
            Element titleNode = card.selectFirst("h2");
            String title = titleNode == null || titleNode.text().trim().isEmpty() ? btih : titleNode.text().trim();
            String added = "";
            Element collected = card.selectFirst("time.collected-time[datetime]");
            if (collected != null && collected.attr("datetime").length() >= 10) {
                added = collected.attr("datetime").substring(0, 10);
            }
            String meta = card.selectFirst(".result-meta") == null ? "" : card.selectFirst(".result-meta").text();
            Matcher size = PAT_HOISTED_1.matcher(meta);
            SearchCore.Result result = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + btih + "&dn=" + SearchCore.enc(title),
                link.absUrl("href").isEmpty() ? requestUrl : link.absUrl("href"), "DHT.so",
                "BTIH 来自站点索引，时间标为本站收录时间而非发布时间 · 未测做种状态");
            if (size.find()) result.sizeBytes = SearchCore.parseSize(size.group(1));
            result.dateMs = SearchCore.parseDateIso(added);
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(rows.values());
    }
}

