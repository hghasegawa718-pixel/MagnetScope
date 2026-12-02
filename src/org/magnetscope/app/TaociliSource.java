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

/** taocili.com: server-rendered /search?q= with /magnet/{id} details carrying real BTIH. */
public final class TaociliSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("magnet:\\?xt=urn:btih:[a-fA-F0-9]{40}");
    private static final String ORIGIN = "https://taocili.com";
    private static final String LABEL = "淘磁力";
    private static final Pattern HASH = Pattern.compile("(?i)urn:btih:([a-f0-9]{40})");
    private static final Pattern DATE = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})");
    private static final Pattern SIZE = Pattern.compile("([0-9][0-9.,]*\\s*[KMGTPE]?B)", Pattern.CASE_INSENSITIVE);

    public interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    public TaociliSource() { this(SearchCore::get); }
    public TaociliSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "taocili"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    static String searchUrl(String query, int page) {
        return ORIGIN + "/search?q=" + SearchCore.enc(query.trim()) + "&page=" + page;
    }
    private String get(String url) throws IOException { return new String(fetcher.get(url), StandardCharsets.UTF_8); }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        List<Ref> refs = parseSearch(get(searchUrl(query, page)), searchUrl(query, page));
        if (refs.isEmpty()) throw new IOException(LABEL + " 搜索页没有可解析条目");
        int limit = Math.min(refs.size(), 8);
        List<ParallelFetch.Attempt<SearchCore.Result>> details = ParallelFetch.map(limit, 8, index -> {
            SearchCore.Result r = parseDetail(get(refs.get(index).detail), refs.get(index));
            if (r == null) throw new IOException(LABEL + " 详情页没有可用磁链");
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
        if (rows.isEmpty()) throw new IOException(LABEL + " 详情页没有可用真实 BTIH");
        return new ArrayList<>(rows.values());
    }

    static List<Ref> parseSearch(String html, String requestUrl) {
        Document doc = Jsoup.parse(html, requestUrl);
        List<Ref> out = new ArrayList<>();
        for (Element link : doc.select("a.resource-item[href^=/magnet/]")) {
            Element name = link.selectFirst("span.resource-name");
            String title = name == null ? link.text().trim() : name.text().trim();
            if (title.isEmpty()) continue;
            Ref ref = new Ref(title, link.absUrl("href"));
            for (Element file : link.select("span.hit-file-name")) {
                String value = file.text().trim();
                if (!value.isEmpty()) ref.files.add(value);
                if (ref.files.size() >= 12) break;
            }
            Element size = link.selectFirst("span.hit-file-size");
            if (size != null) {
                Matcher sm = SIZE.matcher(size.text());
                if (sm.find()) ref.size = SearchCore.parseSize(sm.group());
            }
            Matcher dm = DATE.matcher(link.text());
            if (dm.find()) ref.date = SearchCore.parseDateIso(dm.group(1));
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
            for (Element script : doc.select("script[type=application/ld+json]")) {
                java.util.regex.Matcher inline = PAT_HOISTED_1.matcher(script.data());
                if (inline.find()) { magnet = inline.group(); break; }
            }
        }
        if (magnet == null) {
            java.util.regex.Matcher inline = PAT_HOISTED_1.matcher(doc.text());
            if (inline.find()) magnet = inline.group();
        }
        if (magnet == null) return null;
        Matcher hash = HASH.matcher(magnet);
        if (!hash.find()) return null;
        SearchCore.Result r = new SearchCore.Result(ref.title,
            "magnet:?xt=urn:btih:" + hash.group(1).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(ref.title),
            ref.detail, LABEL, "BTIH 来自淘磁力详情页公开磁链 · 标题/大小/日期来自搜索页 · 未测做种状态");
        if (ref.size > 0) r.sizeBytes = ref.size;
        if (ref.date > 0) r.dateMs = ref.date;
        for (String name : ref.files) r.addFileName(name);
        return r;
    }

    static final class Ref {
        final String title, detail;
        final List<String> files = new ArrayList<>();
        long size = -1, date = -1;
        Ref(String title, String detail) { this.title = title; this.detail = detail; }
    }
}
