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

/** rarbggo.to search rows link to detail pages whose magnet link carries the real BTIH. */
public final class RarbgGoSource implements SearchCore.Source {
    private static final String ORIGIN = "https://rarbggo.to";
    private static final String LABEL = "RARBG-GO";
    private static final Pattern HASH = Pattern.compile("(?i)magnet:\\?xt=urn:btih:([a-f0-9]{40})");
    private static final Pattern DATE = Pattern.compile("(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2})");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher, fallback, last;
    public RarbgGoSource() { this(SearchCore::get, null, null); }
    public RarbgGoSource(Fetcher fetcher) { this(fetcher, null, null); }
    RarbgGoSource(Fetcher fetcher, Fetcher fallback) { this(fetcher, fallback, null); }
    RarbgGoSource(Fetcher fetcher, Fetcher fallback, Fetcher last) { this.fetcher = fetcher; this.fallback = fallback; this.last = last; }
    public static RarbgGoSource withFallback(Fetcher direct, Fetcher fallback) { return new RarbgGoSource(direct, fallback, null); }
    public static RarbgGoSource withFallback(Fetcher direct, Fetcher fallback, Fetcher last) { return new RarbgGoSource(direct, fallback, last); }
    /** A configured body relay already holds the public page; use it before a slow direct retry. */
    public static RarbgGoSource withRelayFirst(Fetcher relay, Fetcher direct, Fetcher last) { return new RarbgGoSource(relay, direct, last); }

    @Override public String id() { return "rarbggo"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    static String searchUrl(String query, int page) {
        String base = page <= 1 ? "/search/" : "/search/" + page + "/";
        return ORIGIN + base + "?search=" + SearchCore.enc(query.trim());
    }

    private String get(String url) throws IOException {
        IOException first = null;
        if (fetcher != null) {
            try { return new String(fetcher.get(url), StandardCharsets.UTF_8); }
            catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                first = failure;
            }
        }
        if (fallback != null) {
            try { return new String(fallback.get(url), StandardCharsets.UTF_8); }
            catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                if (first == null) first = failure;
            }
        }
        if (last != null) {
            byte[] body = last.get(url);
            if (body == null) throw new IOException("RARBG-GO 正文代理未配置");
            return new String(body, StandardCharsets.UTF_8);
        }
        throw first != null ? first : new IOException("RARBG-GO 没有可用正文入口");
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = searchUrl(query, page);
        List<Ref> refs = parseSearch(get(url), url);
        if (refs.isEmpty()) return new ArrayList<>();
        int limit = Math.min(refs.size(), 8);
        List<ParallelFetch.Attempt<SearchCore.Result>> magnets = ParallelFetch.map(limit, 8, index -> {
            Ref ref = refs.get(index);
            String body = get(ref.detail);
            Matcher m = HASH.matcher(body);
            if (!m.find()) throw new IOException("RARBG-GO 详情页没有磁链");
            Detail detail = new Detail(m.group(1).toLowerCase(Locale.ROOT));
            addFiles(detail, body);
            String magnet = "magnet:?xt=urn:btih:" + detail.hash + "&dn=" + SearchCore.enc(ref.title);
            SearchCore.Result r = new SearchCore.Result(ref.title, magnet, ref.detail, LABEL,
                "BTIH 来自公开详情页，标题、大小、日期与站点报告的做种数来自搜索页 · 未测本机做种状态");
            if (ref.size > 0) r.sizeBytes = ref.size;
            if (ref.date > 0) r.dateMs = ref.date;
            if (ref.seeders >= 0) r.seeders = ref.seeders;
            for (String fn : ref.files) r.addFileName(fn);
            for (String fn : detail.files) r.addFileName(fn);
            return r;
        });
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (int i = 0; i < limit; i++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            ParallelFetch.Attempt<SearchCore.Result> attempt = magnets.get(i);
            if (attempt == null || attempt.value == null) continue;
            SearchCore.Result r = attempt.value;
            SearchCore.Result prev = rows.putIfAbsent(r.key, r);
            if (prev != null) prev.merge(r);
        }
        return new ArrayList<>(rows.values());
    }

    static List<Ref> parseSearch(String html, String requestUrl) {
        Document doc = Jsoup.parse(html, requestUrl);
        List<Ref> out = new ArrayList<>();
        for (Element tr : doc.select("tr.table2ta")) {
            if (Thread.currentThread().isInterrupted()) return out;
            Element a = tr.selectFirst("td.tlista a[href^=\"/torrent/\"]");
            if (a == null) continue;
            String title = a.text().trim();
            if (title.isEmpty()) continue;
            java.util.List<Element> tds = tr.children();
            Ref ref = new Ref(title, a.absUrl("href"));
            if (tds.size() >= 6) {
                ref.size = SearchCore.parseSize(tds.get(4).text());
                Matcher date = DATE.matcher(tds.get(3).text());
                if (date.find()) {
                    try {
                        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
                        fmt.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                        ref.date = fmt.parse(date.group(1)).getTime();
                    } catch (Exception ignored) { }
                }
                ref.seeders = SearchCore.parseInt(tds.get(5).text());
                if (tds.size() >= 7) ref.leechers = SearchCore.parseInt(tds.get(6).text());
            }
            out.add(ref);
            if (out.size() >= 8) break;
        }
        return out;
    }

    static void addFiles(Detail detail, String detailHtml) {
        Document doc = Jsoup.parse(detailHtml);
        for (Element li : doc.select("li")) {
            if (!li.parents().select("nav, header, footer, .nav, .navbar, .menu").isEmpty()) continue;
            String text = li.text().trim();
            if (text.isEmpty() || text.length() > 160 || text.contains(" torrents")) continue;
            detail.files.add(text.replaceAll("\\s*\\([0-9.]+ [A-Za-z]+\\)\\s*$", ""));
            if (detail.files.size() >= 8) break;
        }
    }

    private static final class Detail {
        final String hash;
        final List<String> files = new ArrayList<>();
        Detail(String hash) { this.hash = hash; }
    }

    private static final class Ref {
        final String title, detail;
        final List<String> files = new ArrayList<>();
        long size = -1, date = -1;
        int seeders = -1, leechers = -1;
        Ref(String title, String detail) { this.title = title; this.detail = detail; }
    }
}

