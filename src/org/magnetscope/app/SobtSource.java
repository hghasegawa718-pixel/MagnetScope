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

/** sobt.vip family encodes the query as base64url in /q/{token} and keeps BTIH on detail pages. */
public final class SobtSource implements SearchCore.Source {
    private static final List<String> ORIGINS = java.util.Arrays.asList(
        "https://sobt11.vip", "https://sobt22.top", "https://sobt.app", "https://sobt.me");
    private static final String LABEL = "Sobt（BT搜索）";
    private static final Pattern HASH = Pattern.compile("(?i)urn:btih:([a-f0-9]{40})");
    private static final Pattern DATE = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})");
    private static final Pattern SIZE = Pattern.compile("([0-9][0-9.,]*\\s*(?:[KMGTPE]i?B|B))(?![a-zA-Z0-9])", Pattern.CASE_INSENSITIVE);

    public interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    public SobtSource() { this(SearchCore::get); }
    public SobtSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "sobt"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    static String token(String query) {
        return B64.urlEncodeNoPad(query.trim().getBytes(StandardCharsets.UTF_8));
    }
    static String searchUrl(String origin, String query, int page) {
        return origin + "/q/" + token(query) + "?sort=rel&page=" + page;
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
                if (refs.isEmpty()) throw new IOException("Sobt 搜索页没有可解析条目");
                int limit = Math.min(refs.size(), 8);
                List<ParallelFetch.Attempt<SearchCore.Result>> details = ParallelFetch.map(limit, 8, index -> {
                    SearchCore.Result r = parseDetail(get(refs.get(index).detail), refs.get(index));
                    if (r == null) throw new IOException("Sobt 详情页没有可用磁链");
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
                if (rows.isEmpty()) throw new IOException("Sobt 详情页没有可用真实 BTIH");
                return new ArrayList<>(rows.values());
            } catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                last = failure;
            }
        }
        throw last != null ? last : new IOException("Sobt 没有可用入口");
    }

    static List<Ref> parseSearch(String html, String requestUrl) {
        Document doc = Jsoup.parse(html, requestUrl);
        List<Ref> out = new ArrayList<>();
        for (Element card : doc.select("div.search-item")) {
            Element link = card.selectFirst("h3 a[href^=/doc/]");
            if (link == null) continue;
            String title = link.text().trim();
            if (title.isEmpty()) continue;
            Ref ref = new Ref(title, link.absUrl("href"));
            ref.files = card.selectFirst("div.item-list") == null ? "" : card.selectFirst("div.item-list").text().trim();
            String meta = card.selectFirst("div.item-bar") == null ? "" : card.selectFirst("div.item-bar").text();
            Matcher size = SIZE.matcher(meta);
            if (size.find()) ref.size = SearchCore.parseSize(size.group());
            Matcher date = DATE.matcher(meta);
            if (date.find()) ref.date = SearchCore.parseDateIso(date.group(1));
            int heatPos = meta.lastIndexOf("热度");
            if (heatPos >= 0) {
                int parsed = SearchCore.parseInt(meta.substring(heatPos + 2));
                if (parsed >= 0) ref.seeders = parsed;
            }
            out.add(ref);
        }
        return out;
    }
    static SearchCore.Result parseDetail(String html, Ref ref) {
        Document doc = Jsoup.parse(html);
        Element magnet = null;
        for (Element a : doc.select("a[href]")) {
            String href = a.attr("href");
            if (href.regionMatches(true, 0, "magnet:?xt=urn:btih:", 0, 19)) { magnet = a; break; }
        }
        if (magnet == null) return null;
        Matcher hash = HASH.matcher(magnet.attr("href"));
        if (!hash.find()) return null;
        String title = doc.selectFirst("h1") == null ? ref.title : doc.selectFirst("h1").text().trim();
        if (title.isEmpty()) title = ref.title;
        SearchCore.Result r = new SearchCore.Result(title,
            "magnet:?xt=urn:btih:" + hash.group(1).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
            ref.detail, LABEL, "BTIH 来自 Sobt 详情页公开磁链，大小、日期与文件列表来自同页 · 未测做种状态");
        String body = doc.text();
        Matcher size = SIZE.matcher(body);
        if (size.find()) r.sizeBytes = SearchCore.parseSize(size.group());
        else if (ref.size > 0) r.sizeBytes = ref.size;
        Matcher date = DATE.matcher(body);
        if (date.find()) r.dateMs = SearchCore.parseDateIso(date.group(1));
        else if (ref.date > 0) r.dateMs = ref.date;
        if (ref.seeders >= 0) r.note = r.note + " · 站点热度 " + ref.seeders;
        for (Element li : doc.select("li")) {
            if (!li.parents().select("nav, header, footer, .nav, .navbar, .menu").isEmpty()) continue;
            Element liClean = li.clone();
            org.jsoup.select.Elements pills = liClean.select(".cpill");
            long fBytes = pills.isEmpty() ? -1L : SearchCore.parseSize(pills.text());
            pills.remove();
            String name = liClean.text().trim();
            if (name.isEmpty() || "首页".equals(name) || "收藏".equals(name)) continue;
            r.addFileName(name, fBytes);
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
