package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/** BTdirectory publishes the BTIH in each result's /hash/<hex>.html link. */
public final class BtmuluSource implements SearchCore.Source {
    static final List<String> DEFAULT_ORIGINS = Arrays.asList("https://btmulu.cyou", "https://btmulu.beauty", "https://btmulu.live", "https://btmulu.cfd", "https://btmulu.net");
    private static final Pattern HASH_PATH = Pattern.compile("(?i)/hash/([a-f0-9]{40})\\.html");
    private static final Pattern SIZE = Pattern.compile("(?<![0-9.])([0-9]+(?:[.,][0-9]+)*[ \\u00a0\\u202f]*[KMGTPE]?B)", Pattern.CASE_INSENSITIVE);

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final List<String> origins;
    private final Fetcher fetcher;

    public BtmuluSource() { this(DEFAULT_ORIGINS, SearchCore::get); }
    public BtmuluSource(List<String> origins, Fetcher fetcher) {
        this.origins = new ArrayList<>(origins);
        this.fetcher = fetcher;
    }

    @Override public String id() { return "btdirectory"; }
    @Override public String label() { return "BTdirectory（BT目录）"; }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String encoded = SearchCore.enc(query.trim());
        String encodedPath = SearchCore.encPathSegment(query.trim());
        List<String> errors = new ArrayList<>();
        for (String origin : origins) {
            String url = page == 1 ? origin + "/search.html?name=" + encoded
                : origin + "/search/" + encodedPath + "/page-" + page + ".html";
            try {
                String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
                List<SearchCore.Result> rows = parse(body, url);
                if (rows.isEmpty() && isChallenge(body)) throw new IOException("BTdirectory 返回访问验证页");
                if (!isSearchPage(body)) throw new IOException("BTdirectory 页面格式不可识别");
                return rows;
            } catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw failure;
                if (failure instanceof SearchCore.HttpStatusFailure
                        && ((SearchCore.HttpStatusFailure) failure).accessRestricted()) throw failure;
                errors.add(origin.replaceFirst("^https://", "") + ": " + SearchCore.describeFailure(failure));
            }
        }
        throw new IOException(SearchCore.join("; ", errors));
    }

    static boolean isChallenge(String body) {
        return body.contains("正在验证访问") || body.contains("Just a moment...")
            || body.contains("cf-challenge") || body.contains("网址安全中心");
    }

    private static boolean isSearchPage(String body) {
        return body.contains("BT目录") && body.contains("/search.html");
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) {
        Document doc = Jsoup.parse(body, requestUrl);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        Elements cards = doc.select("article.item");
        for (Element card : cards) {
            Element link = card.selectFirst("a[href^=/hash/]");
            if (link == null) continue;
            Matcher hash = HASH_PATH.matcher(link.attr("href"));
            if (!hash.find()) continue;
            Element heading = card.selectFirst("h4");
            if (heading == null) continue;
            Element clone = heading.clone();
            clone.select(".label").remove();
            String title = clone.text().trim();
            String btih = hash.group(1).toLowerCase(Locale.ROOT);
            if (title.isEmpty()) title = btih;
            String metadata = card.selectFirst("p") == null ? "" : card.selectFirst("p").text();
            Matcher size = SIZE.matcher(metadata.replace((char)0x00a0, ' ').replace((char)0x202f, ' '));
            String added = "";
            Element time = card.selectFirst("time[datetime]");
            if (time != null && time.attr("datetime").length() >= 10) added = time.attr("datetime").substring(0, 10);
            SearchCore.Result result = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + btih + "&dn=" + SearchCore.enc(title),
                link.absUrl("href").isEmpty() ? requestUrl : link.absUrl("href"), "BTdirectory",
                "BTIH 来自站点搜索页，大小与收录时间来自同一行 · 未测做种状态");
            result.sizeBytes = size.find() ? SearchCore.parseSize(size.group(1)) : -1;
            result.dateMs = SearchCore.parseDateIso(added);
            Element fileList = card.selectFirst(".file-list");
            if (fileList != null) for (String line : fileList.html().split("<br\\s*/?>", -1)) {
                String name = Jsoup.parse(line).text().trim();
                if (!name.isEmpty()) result.addFileName(name);
            }
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(rows.values());
    }
}

