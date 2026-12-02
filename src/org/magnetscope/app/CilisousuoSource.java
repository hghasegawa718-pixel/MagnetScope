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

/** cilisousuo.cc: /search?q= lists /magnet/{id}; BTIH lives on the detail page. */
public final class CilisousuoSource implements SearchCore.Source {
    private static final String ORIGIN = "https://cilisousuo.cc";
    private static final String LABEL = "磁力搜索（cilisousuo）";
    private static final Pattern HASH = Pattern.compile("(?i)urn:btih:([a-f0-9]{40})");
    private static final Pattern SIZE = Pattern.compile("([0-9][0-9.,]*\\s*[KMGTPE]?B)", Pattern.CASE_INSENSITIVE);

    public interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    public CilisousuoSource() { this(SearchCore::get); }
    public CilisousuoSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "cilisousuo"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    static String searchUrl(String query) { return ORIGIN + "/search?q=" + SearchCore.enc(query.trim()); }
    private String get(String url) throws IOException { return new String(fetcher.get(url), StandardCharsets.UTF_8); }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (page > 1) return java.util.Collections.emptyList();
        String url = searchUrl(query);
        List<Ref> refs = parseSearch(get(url), url);
        if (refs.isEmpty()) throw new IOException("磁力搜索页没有可解析条目");
        int limit = Math.min(refs.size(), 8);
        List<ParallelFetch.Attempt<SearchCore.Result>> details = ParallelFetch.map(limit, 8, index -> {
            SearchCore.Result r = parseDetail(get(refs.get(index).detail), refs.get(index));
            if (r == null) throw new IOException("磁力搜索详情页没有可用磁链");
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
        if (rows.isEmpty()) throw new IOException("磁力搜索详情页没有可用真实 BTIH");
        return new ArrayList<>(rows.values());
    }

    static List<Ref> parseSearch(String html, String requestUrl) {
        Document doc = Jsoup.parse(html, requestUrl);
        List<Ref> out = new ArrayList<>();
        for (Element link : doc.select("a[href^=/magnet/]")) {
            Element item = link.closest("li.item");
            Element titleNode = item == null ? null : item.selectFirst("div.result-title");
            String title = titleNode == null ? link.text().trim() : titleNode.text().trim();
            if (title.isEmpty()) title = link.attr("title").trim();
            if (title.isEmpty()) continue;
            String abs = link.absUrl("href");
            if (abs.isEmpty()) continue;
            Ref ref = new Ref(title, abs);
            Element sizeNode = item == null ? null : item.selectFirst("div.size");
            String meta = sizeNode == null ? "" : sizeNode.text();
            Matcher size = SIZE.matcher(meta);
            if (size.find()) ref.size = SearchCore.parseSize(size.group());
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
        if (magnet == null) {
            Element input = doc.selectFirst("input#input-magnet");
            if (input != null && input.attr("value").contains("magnet:?")) magnet = input.attr("value");
        }
        if (magnet == null) return null;
        Matcher hash = HASH.matcher(magnet);
        if (!hash.find()) return null;
        Element heading = doc.selectFirst("h1.title");
        String title = heading == null ? ref.title : heading.text().trim();
        if (title.isEmpty()) title = ref.title;
        SearchCore.Result r = new SearchCore.Result(title,
            "magnet:?xt=urn:btih:" + hash.group(1).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
            ref.detail, LABEL, "BTIH 来自磁力搜索详情页公开磁链 · 未测做种状态");
        if (ref.size > 0) r.sizeBytes = ref.size;
        return r;
    }

    static final class Ref {
        final String title, detail;
        long size = -1;
        Ref(String title, String detail) { this.title = title; this.detail = detail; }
    }
}
