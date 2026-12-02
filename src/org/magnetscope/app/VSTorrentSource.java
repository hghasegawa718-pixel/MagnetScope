package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/**
 * VSTorrent's public WordPress search. The search page only gives titles; the
 * publisher's detail page carries the real magnet URI. A title must contain the
 * keyword as a whole word, otherwise the site's fuzzy search would add unrelated
 * posts to an aggregate query.
 */
public final class VSTorrentSource implements SearchCore.Source {
    private static final String ORIGIN = "https://vstorrent.org";
    private static final String LABEL = "VSTorrent";
    private static final int MAX_DETAILS = 6;

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;

    public VSTorrentSource() { this(SearchCore::get); }
    public VSTorrentSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "vstorrent"; }
    @Override public String label() { return LABEL; }
    @Override public int timeoutMs() { return 120000; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String keyword = query.trim();
        String url = ORIGIN + "/?s=" + SearchCore.enc(keyword)
            + "&orderby=date&order=DESC&post_type=post" + (page > 1 ? "&paged=" + page : "");
        String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
        List<Hit> hits = parseSearch(body, keyword, url);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (Hit hit : hits) {
            if (rows.size() >= MAX_DETAILS) break;
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            String detail = new String(fetcher.get(hit.url), StandardCharsets.UTF_8);
            SearchCore.Result result = parseDetail(detail, hit, url);
            if (result == null) continue;
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(rows.values());
    }

    static List<Hit> parseSearch(String body, String keyword, String requestUrl) throws IOException {
        Document doc = Jsoup.parse(body, requestUrl);
        List<Hit> hits = new ArrayList<>();
        for (Element link : doc.select("article h2.entry-title a[href]")) {
            String title = link.text().replace('\u00a0', ' ').trim();
            String href = link.absUrl("href");
            if (title.isEmpty() || !href.startsWith(ORIGIN + "/") || !matchesWord(title, keyword)) continue;
            hits.add(new Hit(title, href));
        }
        return hits;
    }

    /** Whole-word matching keeps "Lair" out of "Blair" and "Claire". */
    static boolean matchesWord(String title, String keyword) {
        String[] terms = keyword.toLowerCase(Locale.ROOT).split("\\s+");
        String haystack = title.toLowerCase(Locale.ROOT);
        boolean hasLong = false;
        for (String term : terms) {
            if (term.length() >= 3) {
                hasLong = true;
                String quoted = Pattern.quote(term);
                if (Pattern.compile("(?<![\\p{L}\\p{N}])" + quoted + "(?![\\p{L}\\p{N}])")
                    .matcher(haystack).find()) return true;
            }
        }
        if (hasLong) return false;
        for (String term : terms) {
            if (term.isEmpty()) continue;
            String quoted = Pattern.quote(term);
            if (Pattern.compile("(?<![\\p{L}\\p{N}])" + quoted + "(?![\\p{L}\\p{N}])")
                .matcher(haystack).find()) return true;
        }
        return false;
    }

    static SearchCore.Result parseDetail(String body, Hit hit, String requestUrl) throws IOException {
        Document doc = Jsoup.parse(body, hit.url);
        Element magnetLink = doc.selectFirst("a[href^=magnet]");
        if (magnetLink == null) return null;
        String magnet = magnetLink.attr("href").replace("&amp;", "&");
        if (!magnet.regionMatches(true, 0, "magnet:?xt=", 0, 11)) return null;
        String title = hit.title;
        int dn = magnet.indexOf("&dn=");
        if (dn >= 0) {
            String value = magnet.substring(dn + 4);
            int end = value.indexOf('&');
            if (end >= 0) value = value.substring(0, end);
            try {
                String decoded = SearchCore.decode(value);
                if (!decoded.trim().isEmpty()) title = decoded.trim();
            } catch (RuntimeException ignored) { }
        }
        SearchCore.Result result;
        try {
            result = new SearchCore.Result(title, magnet, hit.url, LABEL,
                "VSTorrent 详情页公开的磁力 · 未测做种状态");
        } catch (IllegalArgumentException bad) {
            return null;
        }
        Element torrent = doc.selectFirst("a[href$=torrent]");
        if (torrent != null) {
            String href = torrent.absUrl("href");
            if (href.startsWith("https://")) result.torrentUrl = href;
        }
        result.note += result.torrentUrl == null ? "" : " · 站点提供 .torrent 直链";
        return result;
    }

    static final class Hit {
        final String title, url;
        Hit(String title, String url) { this.title = title; this.url = url; }
    }
}



