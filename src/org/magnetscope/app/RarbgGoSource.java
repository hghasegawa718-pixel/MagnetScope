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
    // VERIFIED DEAD upstream — 2026-12-17. Not a client bug; do not re-investigate without
    // re-probing first. Evidence gathered across R217/R219/R220/R221/R222:
    //   rarbggo.to/search/?search=ubuntu (the URL this class builds) -> Cloudflare 522
    //       "Connection timed out / Host Error" (CF edge fine, origin not answering)
    //   rarbggo.to/ , /torrents/?search=ubuntu , /search/?q=ubuntu   -> 502
    //   rarbggo.to/search/ubuntu/                                    -> 200 but a 404 page
    //   a separate cloak instance with MS_CLOAK_WAIT_MS=45000 cleared the challenge
    //       (challenge=False) and still returned the same 6,940 B CF 522 page
    //   clone candidates rarbg.to / rarbgaccess.org / rarbgmirror.com / rarbgunblock.com /
    //       rarbgproxy.org / rarbgtorrents.com / rarbg.is / rarbg.unblockall.xyz /
    //       rarbg2020.org / rarbg2019.org / rarbgproxy.to / rargb.to
    //       -> parked pages (title == domain), "Loading..." shells, HTTPError or 502; none
    //          yielded a single urn:btih
    //   therarbg.to is alive but incompatible: /search/?search= -> 404, torrents.php -> 410,
    //       and its markup does not match this class's tr.table2ta / magnet-anchor parsing.
    //       The separate therarbg source already covers that family.
    // When the origin returns, this source works again with no code change.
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

    /** therarbg.com, the one live member of the family (see the note in search()). */
    static final String THERARBG = "https://therarbg.com";
    private static final Pattern THERARBG_REF =
        Pattern.compile("(?is)<a[^>]+href=\"(/post-detail/[0-9a-f]{4,10}/[^\"]*)\"[^>]*>(.*?)</a>");
    private static final Pattern THERARBG_PAGE =
        Pattern.compile("(?is)href=\"(/get-posts/keywords:[^\"]*:page:(\\d+)[^\"]*)\"");

    static String therarbgUrl(String query, int page) {
        String q = SearchCore.enc(query.trim());
        return THERARBG + "/get-posts/keywords:" + q + (page > 1 ? ":page:" + page : "") + "/";
    }

    List<SearchCore.Result> searchTherarbg(String query, int page) throws IOException {
        String url = therarbgUrl(query, page);
        String body = new String(fetcher == null ? SearchCore.get(url) : fetcher.get(url), StandardCharsets.UTF_8);
        LinkedHashMap<String, String> pages = new LinkedHashMap<String, String>();
        Matcher refs = THERARBG_REF.matcher(body);
        while (refs.find() && pages.size() < 16) {
            String title = refs.group(2).replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
            if (title.length() < 4) continue;
            pages.putIfAbsent(THERARBG + refs.group(1), title);
        }
        if (pages.isEmpty()) throw new IOException("therarbg 搜索页没有结果链接");
        final java.util.List<String> urls = new ArrayList<String>(pages.keySet());
        List<ParallelFetch.Attempt<String>> magnets = ParallelFetch.map(urls.size(), 6, index -> {
            String detailUrl = urls.get(index);
            String detail = new String(fetcher == null ? SearchCore.get(detailUrl) : fetcher.get(detailUrl),
                StandardCharsets.UTF_8);
            Matcher m = HASH.matcher(detail);
            if (!m.find()) throw new IOException("therarbg 详情页没有磁链");
            return m.group(1).toLowerCase(Locale.ROOT);
        });
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<String, SearchCore.Result>();
        for (int i = 0; i < urls.size(); i++) {
            ParallelFetch.Attempt<String> attempt = magnets.get(i);
            if (attempt == null || attempt.value == null) continue;
            String detailUrl = urls.get(i);
            try {
                SearchCore.Result row = new SearchCore.Result(pages.get(detailUrl),
                    "magnet:?xt=urn:btih:" + attempt.value + "&dn=" + SearchCore.enc(pages.get(detailUrl)),
                    detailUrl, LABEL, "BTIH 来自 therarbg 详情页 · 未测做种状态");
                rows.putIfAbsent(row.key, row);
            } catch (IllegalArgumentException ignored) { }
        }
        if (rows.isEmpty()) throw new IOException("therarbg 详情页未找到有效磁链");
        return new ArrayList<SearchCore.Result>(rows.values());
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
        // 0.2.0: rarbggo.to answers CF 522 (origin down) and every rarbg clone probed on
        // 2026-12-18 is a parked page whose <title> is just its own domain (rarbggo.org/.com,
        // rarbgaccessed.org, rarbg.is, rarbgprx.org, rarbgproxy.org), except therarbg.com, which
        // serves the real index:
        //   /get-posts/keywords:ubuntu/           200  103,802 B  41 /post-detail/ links
        //   /get-posts/keywords:ubuntu:page:2/    200  103,816 B  41 links
        //   /post-detail/8a6ee9/…                200   64,950 B   2 magnet anchors
        // The old origin stays as the fallback path below for the day it comes back.
        try {
            List<SearchCore.Result> live = searchTherarbg(query.trim(), page);
            if (!live.isEmpty()) return live;
            return new ArrayList<>();
        } catch (IOException therarbgFailed) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
        }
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

