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

/**
 * Sexy-Pics public magnet index. The live search form posts GET /search/ with
 * parameters q and m=1; the old first-letter slug route in public indexer
 * definitions now returns 403. A Cloudflare challenge keeps the HTTP 200 status
 * but replaces the table, so the response is checked before parsing.
 */
public final class SexyPicsSource implements SearchCore.Source {
    private static final String ORIGIN = "https://www.sexy-pics.us";
    private static final String LABEL = "Sexy-Pics（成人）";
    private static final Pattern BTIH = Pattern.compile("(?i)xt=urn:btih:([a-f0-9]{40})");
    private static final Pattern AGE = Pattern.compile("(\\d+)\\s*(day|week|month|year)s?");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public SexyPicsSource() { this(SearchCore::get); }
    SexyPicsSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "sexypics"; }
    @Override public String label() { return LABEL; }
    @Override public boolean enabledByDefault() { return false; }

    static String searchUrl(String query, int page) {
        SearchCore.requirePage(page);
        String keyword = query.trim();
        if (keyword.isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        // The current site search form is GET /search/?q=<keyword>&m=1.  Its result
        // page exposes no next-page control; &page=2 and &p=2 return the same rows.
        return ORIGIN + "/search/?q=" + SearchCore.enc(keyword) + "&m=1";
    }

    @Override public boolean supportsPagination() { return false; }

    private static long ageMillis(String text) {
        Matcher matcher = AGE.matcher(text == null ? "" : text.toLowerCase(Locale.ROOT));
        if (!matcher.find()) return -1;
        long count;
        try { count = Long.parseLong(matcher.group(1)); }
        catch (NumberFormatException ignored) { return -1; }
        long unit = 86400000L;
        switch (matcher.group(2)) {
            case "week": unit = 7 * 86400000L; break;
            case "month": unit = 30 * 86400000L; break;
            case "year": unit = 365 * 86400000L; break;
            default: break;
        }
        return System.currentTimeMillis() - count * unit;
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (page > 1) return new ArrayList<>();
        String target = searchUrl(query, page);
        String body = new String(fetcher.get(target), StandardCharsets.UTF_8);
        Document doc = Jsoup.parse(body, target);
        if (doc.selectFirst("table") == null) {
            // A solved page with no matching torrent is a legitimate "New Search Queries"
            // fallback. Cloudflare telemetry can appear in solved pages, so only a real
            // interstitial is an error; no table means no rows for this keyword.
            if (SolverBridge.isChallenge(body)) throw new IOException("Sexy-Pics 返回验证页");
            return new ArrayList<>();
        }
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (Element row : doc.select("tr")) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element magnet = row.selectFirst("td.m a[href^=magnet:?xt=]");
            Element name = row.selectFirst("td.n a[href^=/file/]");
            if (magnet == null || name == null) continue;
            Matcher hash = BTIH.matcher(magnet.attr("href").replace("&amp;", "&"));
            if (!hash.find()) continue;
            String title = name.attr("title");
            if (title.isEmpty()) title = name.text();
            title = title.replace('\u00a0', ' ').trim();
            if (title.isEmpty()) continue;
            String uri = magnet.attr("href").replace("&amp;", "&");
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(title, uri, name.absUrl("href"), LABEL,
                    "信息哈希与站点大小、做种数来自 Sexy-Pics · 未测做种状态");
            } catch (IllegalArgumentException bad) {
                result = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash.group(1).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
                    name.absUrl("href"), LABEL, "信息哈希与站点大小、做种数来自 Sexy-Pics · 未测做种状态");
            }
            org.jsoup.select.Elements cells = row.select("td");
            if (cells.size() >= 6) result.sizeBytes = SearchCore.parseSize(cells.get(5).text());
            if (cells.size() >= 2) result.dateMs = ageMillis(cells.get(2).text());
            Element seeds = row.selectFirst("td.s");
            if (seeds != null) result.seeders = SearchCore.parseInt(seeds.text());
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(rows.values());
    }
}