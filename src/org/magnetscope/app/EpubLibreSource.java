package org.magnetscope.app;

import java.io.IOException;
import java.net.URL;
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

/** EpubLibre: session-bound CSRF search -> book details -> published magnet links. */
public final class EpubLibreSource implements SearchCore.Source {
    private static final String BASE = "https://epublibre.org";
    private static final String FORM = BASE + "/catalogo/index";
    private static final Pattern TOKEN = Pattern.compile("name=\"csrf_test_name\"\\s+value=\"([^\"]+)\"");
    private static final Pattern HASH = Pattern.compile("(?i)magnet:\\?xt=urn:btih:([a-f0-9]{40})");
    interface Fetcher {
        byte[] get(String url) throws IOException;
        byte[] post(String url, String formBody) throws IOException;
    }
    interface PageFetcher { String get(String query, int page) throws IOException; }
    private final Fetcher customFetcher;
    private final PageFetcher pageFetcher;

    public EpubLibreSource() { this(null, null); }
    EpubLibreSource(Fetcher fetcher) { this(fetcher, null); }
    private EpubLibreSource(Fetcher fetcher, PageFetcher pageFetcher) {
        this.customFetcher = fetcher; this.pageFetcher = pageFetcher;
    }
    public static EpubLibreSource withBridge(String bridge) {
        return new EpubLibreSource(null, (q, p) -> SolverBridge.getEpubLibreHits(bridge, q, p));
    }

    private Fetcher openFetcher() {
        if (customFetcher != null) return customFetcher;
        final Clg66Source.Session session = Clg66Source.newSession();
        return new Fetcher() {
            @Override public byte[] get(String url) throws IOException { return session.get(url); }
            @Override public byte[] post(String url, String formBody) throws IOException { return session.post(url, formBody); }
        };
    }

    @Override public String id() { return "epublibre"; }
    @Override public String label() { return "EpubLibre（西班牙语电子书）"; }
    @Override public boolean supportsPagination() { return false; }

    static List<SearchCore.Result> parseCompact(String body) throws IOException {
        org.json.JSONObject root;
        try { root = new org.json.JSONObject(body); }
        catch (Exception bad) { throw new IOException("EpubLibre 桥结果无法识别", bad); }
        org.json.JSONArray hits = root.optJSONArray("hits");
        if (hits == null) throw new IOException("EpubLibre 桥结果缺少 hits");
        LinkedHashMap<String, SearchCore.Result> out = new LinkedHashMap<String, SearchCore.Result>();
        for (int i=0;i<hits.length();i++) {
            org.json.JSONObject item = hits.optJSONObject(i);
            if (item == null) continue;
            String h = item.optString("hash", "").trim();
            if (!h.matches("(?i)[0-9a-f]{40}") || SearchCore.isAllSameHex(h)) continue;
            String lowerHash = h.toLowerCase(Locale.ROOT);
            String title = item.optString("title", lowerHash);
            String details = item.optString("details", FORM);
            if (!SearchCore.canFetchUrl(details)) details = FORM;
            try {
                SearchCore.Result r = new SearchCore.Result(title,
                    "magnet:?xt=urn:btih:" + lowerHash + "&dn=" + SearchCore.enc(title), details,
                    "EpubLibre（西班牙语电子书）", "EpubLibre 公开详情页磁链 · 未测做种状态");
                SearchCore.Result prev = out.putIfAbsent(r.key, r);
                if (prev != null) prev.merge(r);
            } catch (IllegalArgumentException ignored) { }
        }
        return new ArrayList<SearchCore.Result>(out.values());
    }

    static class Book { final String url, title; Book(String url, String title) { this.url = url; this.title = title; } }

    static List<Book> books(String body) {
        Document doc = Jsoup.parse(body, FORM);
        List<Book> out = new ArrayList<Book>();
        for (Element a : doc.select("a[href]")) {
            String href = a.attr("href").trim();
            if (!href.contains("/libro/detalle/")) continue;
            String title = a.text().trim();
            if (title.length() < 3) continue;
            String url;
            if (href.startsWith("https://") || href.startsWith("http://")) {
                try {
                    URL u = new URL(href);
                    String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
                    if (!host.equals("epublibre.org") && !host.equals("www.epublibre.org")) continue;
                    url = "https://" + host + u.getFile();
                } catch (Exception bad) {
                    continue;
                }
            } else {
                url = BASE + (href.startsWith("/") ? href : "/" + href);
            }
            out.add(new Book(url, title));
        }
        return out;
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<SearchCore.Result>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (pageFetcher != null) {
            try {
                return parseCompact(pageFetcher.get(query.trim(), page));
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
            }
        }
        final Fetcher activeFetcher = openFetcher();
        String form = new String(activeFetcher.get(FORM), StandardCharsets.UTF_8);
        Matcher m = TOKEN.matcher(form);
        if (!m.find()) throw new IOException("EpubLibre 搜索表单未给出 CSRF token");
        String body = new String(activeFetcher.post(FORM,
            "csrf_test_name=" + SearchCore.enc(m.group(1)) + "&bus=" + SearchCore.enc(query.trim())),
            StandardCharsets.UTF_8);
        List<Book> books = books(body);
        if (books.isEmpty()) {
            if (!body.contains("Just a moment") && (body.contains("epublibre") || body.contains("catalogo") || body.contains("No se han encontrado"))) {
                return new ArrayList<SearchCore.Result>();
            }
            throw new IOException("EpubLibre 搜索页没有书籍详情链接");
        }
        final List<Book> limited = books.subList(0, Math.min(8, books.size()));
        List<ParallelFetch.Attempt<SearchCore.Result>> attempts = ParallelFetch.map(limited.size(), 4, idx -> {
            Book book = limited.get(idx);
            String detail = new String(activeFetcher.get(book.url), StandardCharsets.UTF_8);
            Matcher h = HASH.matcher(detail);
            if (!h.find()) return null;
            String hash = h.group(1).toLowerCase(Locale.ROOT);
            String display = book.title + " · " + hash.substring(0, 8);
            return new SearchCore.Result(display,
                "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(display),
                book.url, label(), "EpubLibre 公开详情页磁链 · 未测做种状态");
        });
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<String, SearchCore.Result>();
        for (ParallelFetch.Attempt<SearchCore.Result> att : attempts) {
            if (att.value != null) rows.putIfAbsent(att.value.key, att.value);
        }
        if (rows.isEmpty()) throw new IOException("EpubLibre 详情未取得 BTIH");
        return new ArrayList<SearchCore.Result>(rows.values());
    }
}
