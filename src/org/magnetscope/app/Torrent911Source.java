package org.magnetscope.app;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Torrent911 public search. GET /recherche/<term> lists /torrent/<id>/<slug>;
 * detail pages publish a magnet link with the 40-hex BTIH.
 */
public final class Torrent911Source implements SearchCore.Source {
    static final String ORIGIN = "https://www.torrent911.app";
    private static final String LABEL = "Torrent911";
    private static final Pattern HEX40 = Pattern.compile("(?i)\\b[a-f0-9]{40}\\b");
    private static final Pattern MAGNET = Pattern.compile("magnet:\\?xt=urn:btih:[^\\s\"'<]+");
    private static final int MAX_DETAILS = 8;

    interface Fetcher { byte[] get(String url) throws IOException; }
    public interface DetailBatch { List<byte[]> get(List<String> urls) throws IOException; }
    private final Fetcher fetcher;
    private final DetailBatch detailBatch;
    private final boolean parallelDetails;

    public Torrent911Source() { this(SearchCore::get, null, true); }
    Torrent911Source(Fetcher fetcher) { this(fetcher, null, false); }
    Torrent911Source(Fetcher fetcher, DetailBatch detailBatch) { this(fetcher, detailBatch, true); }
    private Torrent911Source(Fetcher fetcher, DetailBatch detailBatch, boolean parallelDetails) {
        this.fetcher = fetcher;
        this.detailBatch = detailBatch;
        this.parallelDetails = parallelDetails;
    }
    public static Torrent911Source withBatch(DetailBatch batch) { return new Torrent911Source(SearchCore::get, batch, true); }

    @Override public String id() { return "torrent911"; }
    @Override public String label() { return LABEL; }
    @Override public boolean enabledByDefault() { return true; }
    @Override public boolean supportsPagination() { return false; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return java.util.Collections.emptyList();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String searchUrl = ORIGIN + "/recherche/" + SearchCore.encPathSegment(query.trim());
        String html = new String(fetcher.get(searchUrl), StandardCharsets.UTF_8);
        List<String> links = parseLinks(html);
        if (links.isEmpty()) return java.util.Collections.emptyList();
        List<String> batch = links.subList(0, Math.min(links.size(), MAX_DETAILS));
        List<String> detailUrls = new ArrayList<>();
        for (String link : batch) detailUrls.add(link.startsWith("http") ? link : ORIGIN + link);
        List<byte[]> bodies = null;
        if (detailBatch != null) {
            try { bodies = detailBatch.get(detailUrls); } catch (IOException ignored) { bodies = null; }
        }
        final List<byte[]> prefetched = bodies;
        List<ParallelFetch.Attempt<SearchCore.Result>> attempts = ParallelFetch.map(
            detailUrls.size(), parallelDetails ? 4 : 1, i -> {
                String detailUrl = detailUrls.get(i);
                String detail;
                if (prefetched != null && i < prefetched.size() && prefetched.get(i) != null && prefetched.get(i).length > 0) {
                    detail = new String(prefetched.get(i), StandardCharsets.UTF_8);
                } else {
                    detail = new String(fetcher.get(detailUrl), StandardCharsets.UTF_8);
                }
                return parseDetail(detail, detailUrl);
            });
        Map<String, SearchCore.Result> unique = new LinkedHashMap<>();
        for (ParallelFetch.Attempt<SearchCore.Result> a : attempts) {
            if (a != null && a.value != null) unique.putIfAbsent(a.value.key, a.value);
        }
        if (unique.isEmpty()) throw new IOException("Torrent911 详情页没有给出 BTIH");
        return new ArrayList<>(unique.values());
    }

    static List<String> parseLinks(String html) {
        Document doc = Jsoup.parse(html, ORIGIN);
        List<String> links = new ArrayList<>();
        for (Element a : doc.select("a[href^=/torrent/]")) {
            String href = a.attr("href");
            if (!links.contains(href)) links.add(href);
        }
        return links;
    }

    static SearchCore.Result parseDetail(String html, String detailUrl) {
        Matcher magnetMatch = MAGNET.matcher(html);
        if (!magnetMatch.find()) return null;
        String link = magnetMatch.group().replace("&amp;", "&");
        Matcher hashMatch = HEX40.matcher(link);
        if (!hashMatch.find()) return null;
        String hash = hashMatch.group().toLowerCase(Locale.ROOT);
        // The first magnet is the current torrent; later hashes are related items.
        Document doc = Jsoup.parse(html, detailUrl);
        Element titleEl = doc.selectFirst("title");
        String title = titleEl == null ? "" : titleEl.text().trim();
        if (title.isEmpty()) title = hash;
        try {
            return new SearchCore.Result(title, link, detailUrl, LABEL, "Torrent911 公开详情页 · 未测做种状态");
        } catch (IllegalArgumentException bad) {
            return new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title),
                detailUrl, LABEL, "Torrent911 公开详情页 · 未测做种状态");
        }
    }
}
