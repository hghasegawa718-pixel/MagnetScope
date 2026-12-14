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

/** Seed8/zzb family: base64 keyword search, BTIH on /seed/{id} detail pages. */
public final class ZzbSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("点击：\\s*(\\d+)");
    // 0.1.978: zzb05.top and zhongziba.cc both stopped answering (https 502 / http no route for
    // two sweeps). The 种子吧 index moved to zzb01.top — its own front page lists
    // "常用地址 zhongziba.cc 或 seed8.org" while zzb01.top serves the real thing:
    //   GET https://zzb01.top/search?wd=<base64>&sort=rel&page=1  -> 200, 15 div.media-body rows,
    //   15 /seed/ links, search-file and search-info all present (page 2 identical).
    // Detail pages carry real magnets: /seed/1vjLZN -> 132D60F8AAEC5DE69025E28B3CA2F30513EA292C.
    // zzb01.top goes first because the other two are dead; they stay as a fallback in case the
    // host rotates back.
    private static final List<String> ORIGINS = java.util.Arrays.asList(
        "https://zzb01.top", "https://zzb05.top", "https://zhongziba.cc");
    private static final String LABEL = "种子吧（zzb05）";
    private static final Pattern HASH = Pattern.compile("(?i)urn:btih:([a-f0-9]{40})");
    private static final Pattern DATE = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})");
    private static final Pattern SIZE = Pattern.compile("([0-9][0-9.,]*\\s*[KMGTPE]?B)", Pattern.CASE_INSENSITIVE);

    public interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    public ZzbSource() { this(SearchCore::get); }
    public ZzbSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "zzb"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    static String searchUrl(String origin, String query, int page) {
        String token = B64.standardEncode(query.trim().getBytes(StandardCharsets.UTF_8))
                .replace("+", "%2B").replace("/", "%2F");
        return origin + "/search?wd=" + token + "&sort=rel&page=" + page;
    }
    private String get(String url) throws IOException { return new String(fetcher.get(url), StandardCharsets.UTF_8); }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        IOException last = null;
        for (String origin : ORIGINS) {
            try {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                String url = searchUrl(origin, query, page);
                List<Ref> refs = parseSearch(get(url), url);
                if (refs.isEmpty()) throw new IOException("种子吧搜索页没有可解析条目");
                int limit = Math.min(refs.size(), 8);
                List<ParallelFetch.Attempt<SearchCore.Result>> details = ParallelFetch.map(limit, 8, index -> {
                    SearchCore.Result r = parseDetail(get(refs.get(index).detail), refs.get(index));
                    if (r == null) throw new IOException("种子吧详情页没有可用磁链");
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
                if (rows.isEmpty()) throw new IOException("种子吧详情页没有可用真实 BTIH");
                return new ArrayList<>(rows.values());
            } catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                last = failure;
            }
        }
        throw last != null ? last : new IOException("种子吧没有可用入口");
    }

    static List<Ref> parseSearch(String html, String requestUrl) {
        Document doc = Jsoup.parse(html, requestUrl);
        List<Ref> out = new ArrayList<>();
        for (Element card : doc.select("div.media-body")) {
            Element link = card.selectFirst("a[href^=/seed/]");
            if (link == null) continue;
            String title = link.text().trim();
            if (title.isEmpty()) title = link.attr("title").trim();
            if (title.isEmpty()) continue;
            Ref ref = new Ref(title, link.absUrl("href"));
            Element files = card.selectFirst("div.search-file");
            if (files != null) ref.files = files.text().trim();
            Element info = card.selectFirst("div.search-info");
            String meta = info == null ? "" : info.text();
            Matcher size = SIZE.matcher(meta);
            if (size.find()) ref.size = SearchCore.parseSize(size.group());
            Matcher date = DATE.matcher(meta);
            if (date.find()) ref.date = SearchCore.parseDateIso(date.group(1));
            Matcher clicks = PAT_HOISTED_1.matcher(meta);
            if (clicks.find()) {
                int parsed = SearchCore.parseInt(clicks.group(1));
                if (parsed >= 0) ref.seeders = parsed;
            }
            out.add(ref);
        }
        return out;
    }

    static SearchCore.Result parseDetail(String html, Ref ref) {
        Document doc = Jsoup.parse(html);
        String magnet = null;
        for (Element a : doc.select("a[href]")) {
            String href = a.attr("href");
            if (href.regionMatches(true, 0, "magnet:?xt=urn:btih:", 0, 19)) { magnet = href; break; }
        }
        if (magnet == null) return null;
        Matcher hash = HASH.matcher(magnet);
        if (!hash.find()) return null;
        String title = doc.selectFirst("h1.bt-title") == null ? ref.title : doc.selectFirst("h1.bt-title").text().trim();
        if (title.isEmpty()) title = ref.title;
        SearchCore.Result r = new SearchCore.Result(title,
            "magnet:?xt=urn:btih:" + hash.group(1).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
            ref.detail, LABEL, "BTIH 来自种子吧详情页公开磁链 · 大小、日期与文件列表来自搜索页 · 未测做种状态");
        if (ref.size > 0) r.sizeBytes = ref.size;
        if (ref.date > 0) r.dateMs = ref.date;
        if (ref.seeders >= 0) r.note = r.note + " · 站点点击量 " + ref.seeders;
        for (String name : ref.files.split(";")) {
            String clean = name.trim();
            if (!clean.isEmpty()) r.addFileName(clean);
            if (r.sourceFileNames.size() >= 12) break;
        }
        return r;
    }

    static final class Ref {
        final String title, detail;
        String files = "";
        long size = -1, date = -1;
        int seeders = -1;
        Ref(String title, String detail) { this.title = title; this.detail = detail; }
    }
}
