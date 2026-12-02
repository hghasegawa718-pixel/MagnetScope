package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Mikan Project public keyword search; the result rows publish real BT magnets. */
public final class MikanSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("([0-9]+(?:[.,][0-9]+)?\\s*(?:[KMGTPE]i?B|B))(?![a-zA-Z0-9])", Pattern.CASE_INSENSITIVE);
    interface Fetcher { byte[] get(String url) throws IOException; }
    interface HeaderFetcher { byte[] get(String url, Map<String, String> headers) throws IOException; }
    private static final String ORIGIN = "https://mikanani.me";
    private static final String LABEL = "Mikan 动漫";
    private static final String READER = "https://r.jinaai.cn/";
    private static final Pattern HASH = Pattern.compile("(?i)xt=urn:btih:([a-f0-9]{40})");
    private static final int MAX_ROWS = 40;
    private final Fetcher fetcher;
    private final HeaderFetcher headerFetcher;

    public MikanSource() { this(SearchCore::get, SearchCore::readerGet); }
    MikanSource(Fetcher fetcher) { this(fetcher, null); }
    MikanSource(Fetcher fetcher, HeaderFetcher headerFetcher) {
        this.fetcher = fetcher;
        this.headerFetcher = headerFetcher;
    }

    @Override public String id() { return "mikan"; }
    @Override public String label() { return "Mikan 动漫"; }
    @Override public boolean supportsPagination() { return false; }
    @Override public boolean enabledByDefault() { return false; }

    static String searchUrl(String query) {
        return ORIGIN + "/Home/Search?searchstr=" + SearchCore.enc(query);
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return Collections.emptyList();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String term = query.trim();
        String url = searchUrl(term);
        String body;
        try {
            body = new String(fetcher.get(url), StandardCharsets.UTF_8);
            if (body.contains("Just a moment") && !body.contains("js-search-results-row")) {
                throw new IOException("Mikan 返回验证页");
            }
        } catch (IOException direct) {
            if (SearchCore.isCancellation(direct)) throw new java.io.InterruptedIOException("已取消");
            if (headerFetcher == null) throw direct;
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("X-Return-Format", "html");
            headers.put("X-Respond-With", "html");
            headers.put("X-Timeout", "30");
            body = new String(headerFetcher.get(READER + url, headers), StandardCharsets.UTF_8);
        }
        return parse(body, url, term);
    }

    static List<SearchCore.Result> parse(String body, String requestUrl, String term) {
        Document doc = Jsoup.parse(body, requestUrl);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (Element row : doc.select("tr.js-search-results-row")) {
            if (rows.size() >= MAX_ROWS) break;
            if (Thread.currentThread().isInterrupted()) throw new RuntimeException(new java.io.InterruptedIOException("已取消"));
            String magnet = row.attr("data-magnet");
            if (magnet.isEmpty()) {
                Element copy = row.selectFirst("[data-clipboard-text]");
                magnet = copy == null ? "" : copy.attr("data-clipboard-text");
            }
            Matcher hash = HASH.matcher(magnet);
            if (!hash.find() || !magnet.startsWith("magnet:?")) continue;
            Element titleLink = row.selectFirst("a.magnet-link-wrap");
            String title = titleLink == null ? "" : titleLink.text().trim();
            if (title.isEmpty()) continue;
            // The site silently substitutes a popular list for unmatched queries; require the term in a title.
            if (!relevant(title, term)) continue;
            String value = hash.group(1).toLowerCase(Locale.ROOT);
            String detail = titleLink.hasAttr("href") ? titleLink.absUrl("href") : requestUrl;
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(title, magnet, detail, LABEL,
                    "Mikan 搜索行公开的磁链与信息哈希 · 站点报告的大小和日期 · 未测做种状态");
            } catch (IllegalArgumentException bad) {
                result = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + value + "&dn=" + SearchCore.enc(title),
                    detail, LABEL, "Mikan 搜索行公开的磁链与信息哈希 · 站点报告的大小和日期 · 未测做种状态");
            }
            String cells = row.text();
            Matcher size = PAT_HOISTED_1.matcher(cells);
            if (size.find()) result.sizeBytes = SearchCore.parseSize(size.group(1));
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(rows.values());
    }

    /** Chinese title tokens and whole ASCII words both count; unrelated controls must yield nothing. */
    static boolean relevant(String title, String term) {
        if (title == null || term == null || term.trim().isEmpty()) return false;
        String body = SearchCore.foldedText(title);
        String t = SearchCore.foldedText(term);
        if (t.isEmpty()) return false;
        if (body.contains(t)) return true;
        String compactBody = body.replaceAll("[^\\p{L}\\p{N}]+", "");
        boolean any = false;
        for (String word : t.split("[^\\p{L}\\p{N}]+")) {
            if (word.isEmpty()) continue;
            if (word.length() < 2 && !SearchCore.isCjkCodePoint(word.codePointAt(0))) continue;
            any = true;
            if (!body.contains(word) && !compactBody.contains(word)) return false;
        }
        return any;
    }
}
