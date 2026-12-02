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

/** ciligege1.com publishes BTIH in /magnet/<hex> links on server-rendered pages. */
public final class CiligegeMirrorSource implements SearchCore.Source {
    private static final String ORIGIN = "https://www.ciligege1.com";
    private static final Pattern HASH_PATH = Pattern.compile("(?i)/magnet/([a-f0-9]{40})");
    private static final Pattern TOTAL = Pattern.compile("大约有\\s*(\\d+)\\s*个相关内容");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public CiligegeMirrorSource() { this(SearchCore::get); }
    public CiligegeMirrorSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "ciligege1"; }
    @Override public String label() { return "CiLiGeGe（镜像）"; }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String encoded = SearchCore.enc(query.trim());
        String url = ORIGIN + "/search/" + encoded + "/" + page;
        String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
        if (isChallenge(body)) throw new IOException("CiLiGeGe 镜像返回访问验证页");
        return parse(body, url);
    }

    static boolean isChallenge(String body) {
        return body.contains("Just a moment...") || body.contains("cf-challenge")
            || body.contains("网址安全中心") || body.contains("Access Denied");
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        Document doc = Jsoup.parse(body, requestUrl);
        Elements cards = doc.select(".bt-card");
        Matcher total = TOTAL.matcher(doc.text());
        boolean zero = total.find() && total.group(1).matches("0+");
        if (cards.isEmpty()) {
            if (zero) return new ArrayList<>();
            throw new IOException("CiLiGeGe 镜像没有可识别结果，且未声明零结果");
        }
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (Element card : cards) {
            Element link = card.selectFirst("a.bt-title[href]");
            if (link == null) continue;
            Matcher hash = HASH_PATH.matcher(link.attr("href"));
            if (!hash.find()) continue;
            String btih = hash.group(1).toLowerCase(Locale.ROOT);
            String title = link.text().trim();
            if (title.isEmpty()) title = btih;
            String size = "", added = "", files = "";
            for (Element span : card.select(".bt-card-body span")) {
                String value = span.text().trim();
                if (value.startsWith("\u5927\u5c0f:")) size = value.substring(value.indexOf(':') + 1).trim();
                else if (value.startsWith("\u6536\u5f55:")) added = value.substring(value.indexOf(':') + 1).trim();
                else if (value.startsWith("\u6587\u4ef6:")) files = value.substring(value.indexOf(':') + 1).trim();
            }
            SearchCore.Result result = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + btih + "&dn=" + SearchCore.enc(title),
                link.absUrl("href").isEmpty() ? requestUrl : link.absUrl("href"), "CiLiGeGe（镜像）",
                "BTIH 来自站点搜索页" + (files.isEmpty() ? "" : "，站方报告文件数 " + files) + " · 未测做种状态");
            result.sizeBytes = SearchCore.parseSize(size);
            result.dateMs = SearchCore.parseDateIso(added);
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        if (rows.isEmpty()) throw new IOException("CiLiGeGe 镜像条目格式无法识别");
        return new ArrayList<>(rows.values());
    }
}
