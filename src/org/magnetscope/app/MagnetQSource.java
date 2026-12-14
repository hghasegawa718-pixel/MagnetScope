package org.magnetscope.app;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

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

/**
 * MagnetQ public torrent search.
 * GET /search.html?q=<term> lists /download/<id>.html links; each download
 * page carries the full magnet with a 40-hex BTIH.
 */
public final class MagnetQSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("(?i)[?&]dn=([^&]+)");
    static final String ORIGIN = "https://www.magnetq.com";
    private static final String LABEL = "MagnetQ";
    private static final Pattern HEX40 = Pattern.compile("(?i)\\b[a-f0-9]{40}\\b");
    private static final Pattern MAGNET = Pattern.compile("magnet:\\?xt=urn:btih:[^\\s\"'<]+");
    private static final int MAX_DETAILS = 8;

    interface Fetcher { byte[] get(String url) throws IOException; }
    public interface DetailBatch { List<byte[]> get(List<String> urls) throws IOException; }
    private final Fetcher fetcher;
    private final DetailBatch detailBatch;
    private final boolean parallelDetails;

    public MagnetQSource() { this(SearchCore::get, null, true); }
    MagnetQSource(Fetcher fetcher) { this(fetcher, null, false); }
    MagnetQSource(Fetcher fetcher, DetailBatch detailBatch) { this(fetcher, detailBatch, true); }
    private MagnetQSource(Fetcher fetcher, DetailBatch detailBatch, boolean parallelDetails) {
        this.fetcher = fetcher;
        this.detailBatch = detailBatch;
        this.parallelDetails = parallelDetails;
    }
    static MagnetQSource withParallel(Fetcher fetcher) { return new MagnetQSource(fetcher, null, true); }
    public static MagnetQSource withBatch(DetailBatch batch) { return new MagnetQSource(SearchCore::get, batch, true); }

    @Override public String id() { return "magnetq"; }
    @Override public String label() { return LABEL; }
    @Override public boolean enabledByDefault() { return true; }
    @Override public boolean supportsPagination() { return false; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return Collections.emptyList();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String searchUrl = ORIGIN + "/search.html?q=" + SearchCore.enc(query.trim());
        String html = new String(fetcher.get(searchUrl), StandardCharsets.UTF_8);
        List<String> links = parseLinks(html);
        if (links.isEmpty()) {
            if (html.contains("search.html") || html.contains("Search results")) return Collections.emptyList();
            throw new IOException("MagnetQ 搜索页格式无法识别");
        }
        List<String> batch = links.subList(0, Math.min(links.size(), MAX_DETAILS));
        List<String> detailUrls = new ArrayList<>();
        for (String link : batch) detailUrls.add(link.startsWith("http") ? link : ORIGIN + link);
        List<byte[]> bodies = null;
        if (detailBatch != null) {
            try { bodies = detailBatch.get(detailUrls); }
            catch (IOException batchErr) {
                if (SearchCore.isCancellation(batchErr)) throw new java.io.InterruptedIOException("已取消");
                bodies = Collections.nCopies(detailUrls.size(), new byte[0]);
            }
        }
        final List<byte[]> prefetched = bodies;
        List<ParallelFetch.Attempt<SearchCore.Result>> attempts = ParallelFetch.map(
            detailUrls.size(), parallelDetails ? 4 : 1, i -> {
                String detailUrl = detailUrls.get(i);
                String detail;
                if (prefetched != null) {
                    byte[] raw = (i < prefetched.size() && prefetched.get(i) != null) ? prefetched.get(i) : new byte[0];
                    if (raw.length == 0) return null;
                    detail = new String(raw, StandardCharsets.UTF_8);
                } else {
                    detail = new String(fetcher.get(detailUrl), StandardCharsets.UTF_8);
                }
                return parseDetail(detail, detailUrl);
            });
        Map<String, SearchCore.Result> unique = new LinkedHashMap<>();
        for (ParallelFetch.Attempt<SearchCore.Result> a : attempts) {
            if (a != null && a.value != null) unique.putIfAbsent(a.value.key, a.value);
        }
        if (unique.isEmpty()) {
            if (detailBatch != null) return Collections.emptyList();
            throw new IOException("MagnetQ 详情页没有给出 BTIH");
        }
        return new ArrayList<>(unique.values());
    }

    static List<String> parseLinks(String html) {
        Document doc = Jsoup.parse(html, ORIGIN);
        List<String> links = new ArrayList<>();
        for (Element a : doc.select("a[href^=/download/]")) {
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
        Document doc = Jsoup.parse(html, detailUrl);
        Element h1 = doc.selectFirst("h1");
        String title = h1 == null ? "" : h1.text().trim();
        Matcher dn = PAT_HOISTED_1.matcher(link);
        if (title.isEmpty() && dn.find()) {
            try { title = SearchCore.decode(dn.group(1)); } catch (RuntimeException ignored) { }
        }
        if (title.isEmpty()) title = hash;
        SearchCore.Result row;
        try {
            row = new SearchCore.Result(title, link, detailUrl, LABEL, "MagnetQ 公开索引详情 · 未测做种状态");
        } catch (IllegalArgumentException bad) {
            row = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title),
                detailUrl, LABEL, "MagnetQ 公开索引详情 · 未测做种状态");
        }
        return row;
    }
}
