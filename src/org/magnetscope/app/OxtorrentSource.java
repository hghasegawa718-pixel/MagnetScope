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

/** oxtorrent.co: server-rendered /recherche/{q}; BTIH lives on /torrent/{id}/{slug} detail pages. */
public final class OxtorrentSource implements SearchCore.Source {
    private static final String ORIGIN = "https://www.oxtorrent.co";
    private static final String LABEL = "OxTorrent";
    private static final Pattern HASH = Pattern.compile("(?i)urn:btih:([a-f0-9]{40})");
    private static final Pattern SIZE = Pattern.compile("([0-9][0-9.,]*\\s*[KMGTPE]?B)", Pattern.CASE_INSENSITIVE);

    public interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    private final Fetcher relay;
    public OxtorrentSource() { this(SearchCore::get, null); }
    public OxtorrentSource(Fetcher fetcher) { this(fetcher, null); }
    private OxtorrentSource(Fetcher fetcher, Fetcher relay) { this.fetcher = fetcher; this.relay = relay; }
    /** Relay first when the host has a configured body relay for this slow Cloudflare site. */
    public static OxtorrentSource withRelayFirst(Fetcher relay, Fetcher direct) { return new OxtorrentSource(direct, relay); }

    @Override public String id() { return "oxtorrent"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    static String searchUrl(String query) { return ORIGIN + "/recherche/" + SearchCore.enc(query.trim()); }
    private String get(String url) throws IOException {
        if (relay != null) {
            try { return new String(relay.get(url), StandardCharsets.UTF_8); }
            catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            }
        }
        return new String(fetcher.get(url), StandardCharsets.UTF_8);
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (page > 1) return java.util.Collections.emptyList();
        String url = searchUrl(query);
        List<Ref> refs = parseSearch(get(url), url);
        if (refs.isEmpty()) throw new IOException("OxTorrent 搜索页没有可解析条目");
        int limit = Math.min(refs.size(), 8);
        List<ParallelFetch.Attempt<SearchCore.Result>> details = ParallelFetch.map(limit, 8, index -> {
            SearchCore.Result r = parseDetail(get(refs.get(index).detail), refs.get(index));
            if (r == null) throw new IOException("OxTorrent 详情页没有可用磁链");
            return r;
        });
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (int i = 0; i < limit; i++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            if (details.get(i) == null || details.get(i).value == null) continue;
            SearchCore.Result r = details.get(i).value;
            SearchCore.Result prev = rows.putIfAbsent(r.key, r);
            if (prev != null) prev.merge(r);
        }
        if (rows.isEmpty()) throw new IOException("OxTorrent 详情页没有可用真实 BTIH");
        return new ArrayList<>(rows.values());
    }

    static List<Ref> parseSearch(String html, String requestUrl) {
        Document doc = Jsoup.parse(html, requestUrl);
        List<Ref> out = new ArrayList<>();
        for (Element link : doc.select("a[href^=/torrent/]")) {
            String href = link.attr("href");
            if (!href.matches("/torrent/\\d+/.*")) continue;
            String title = link.text().trim();
            if (title.isEmpty()) {
                Element img = link.selectFirst("img[title]");
                if (img != null) title = img.attr("title").trim();
            }
            if (title.isEmpty()) continue;
            Ref ref = new Ref(title, link.absUrl("href"));
            Element parent = link.parent();
            if (parent != null) {
                Matcher size = SIZE.matcher(parent.text());
                if (size.find()) ref.size = SearchCore.parseSize(size.group());
            }
            out.add(ref);
        }
        return out;
    }

    static SearchCore.Result parseDetail(String html, Ref ref) {
        Document doc = Jsoup.parse(html);
        String magnet = null;
        for (Element a : doc.select("a[href]")) {
            if (a.attr("href").regionMatches(true, 0, "magnet:?xt=urn:btih:", 0, 19)) { magnet = a.attr("href"); break; }
        }
        if (magnet == null) return null;
        Matcher hash = HASH.matcher(magnet);
        if (!hash.find()) return null;
        Element heading = doc.selectFirst("h1");
        String title = heading == null ? ref.title : heading.text().trim();
        if (title.isEmpty()) title = ref.title;
        SearchCore.Result r = new SearchCore.Result(title,
            "magnet:?xt=urn:btih:" + hash.group(1).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
            ref.detail, LABEL, "BTIH 来自 OxTorrent 详情页公开磁链 · 未测做种状态");
        if (ref.size > 0) r.sizeBytes = ref.size;
        return r;
    }

    static final class Ref {
        final String title, detail;
        long size = -1;
        Ref(String title, String detail) { this.title = title; this.detail = detail; }
    }
}
