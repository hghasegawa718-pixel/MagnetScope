package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * S1216 torrentela.com. The search response is an SEO-style result page with detail links;
 * each detail page publishes the real BTIH, title, size, swarm counts and a .torrent URL.
 * Search pages alone have no BTIH, so earlier static-page screening missed this source.
 */
public final class TorrentelaSource implements SearchCore.Source {
    public interface Fetcher { byte[] get(String url, Map<String, String> headers) throws IOException; }
    private static final String ORIGIN = "https://torrentela.com";
    private static final String LABEL = "Torrentela";
    private static final int DETAIL_LIMIT = 24;
    private static final Pattern LINK = Pattern.compile("(?is)href=[\"'](/(?:[a-z]{2}/)?torrent/[^\"']+\\.html)[\"']");
    private static final Pattern MAGNET = Pattern.compile("(?is)href=[\"'](magnet:\\?xt=urn:btih:[^\"']+)[\"']");
    private static final Pattern BTIH = Pattern.compile("(?i)(?<![a-f0-9])[a-f0-9]{40}(?![a-f0-9])");
    private static final Pattern TITLE = Pattern.compile("(?is)<h1 class=tx-title[^>]*>(.*?)</h1>");
    private static final Pattern SIZE = Pattern.compile("(?is)<ul class=tx-facts>.*?<b>([^<]*(?:GB|MB|KB|GiB|MiB|KiB)[^<]*)</b>");
    private static final Pattern DATE = Pattern.compile("(?is)itemprop=[\"']datePublished[\"'][^>]*>\\s*(\\d{1,2})-(\\d{1,2})-(\\d{4})");
    private static final Pattern SEEDS = Pattern.compile("(?is)tx-swarm-n tx-seeds[^>]*>\\s*<b>([0-9,]+)</b>");
    private static final Pattern PEERS = Pattern.compile("(?is)tx-swarm-n tx-peers[^>]*>\\s*<b>([0-9,]+)</b>");
    private static final Pattern TORRENT = Pattern.compile("(?is)href=[\"']?([^\"'> ]+\\.torrent[^\"'> ]*)[\"']?");
    private static final Pattern FILES = Pattern.compile("(?is)<ul class=tx-files>(.*?)</ul>");
    private static final Pattern FILE_NAME = Pattern.compile("(?is)<span class=tx-fn[^>]*>(.*?)</span>");

    private final Fetcher fetcher;
    public TorrentelaSource() { this(TorrentelaSource::defaultFetch); }
    TorrentelaSource(Fetcher fetcher) { this.fetcher = fetcher; }
    private static byte[] defaultFetch(String url, Map<String, String> headers) throws IOException {
        return SearchCore.getWithHeaders(url, headers);
    }

    @Override public String id() { return "torrentela"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }
    @Override public int timeoutMs() { return 9000; }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new IOException("搜索词不能为空");
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("Accept-Language", "en-US,en;q=0.9");
        String searchUrl = ORIGIN + "/?q=" + SearchCore.enc(q);
        if (page > 1) searchUrl += "&page=" + page;
        String html = new String(fetcher.get(searchUrl, headers), StandardCharsets.UTF_8);
        if (html.trim().isEmpty()) throw new IOException("Torrentela 搜索页为空");
        LinkedHashMap<String, String> paths = new LinkedHashMap<String, String>();
        Matcher links = LINK.matcher(html);
        while (links.find() && paths.size() < DETAIL_LIMIT) {
            String path = links.group(1);
            if (!path.startsWith("/")) path = "/" + path;
            paths.put(path, path);
        }
        if (paths.isEmpty()) return new ArrayList<SearchCore.Result>();
        final String referer = searchUrl;
        final List<String> detailPaths = new ArrayList<String>(paths.keySet());
        List<ParallelFetch.Attempt<SearchCore.Result>> attempts = ParallelFetch.map(detailPaths.size(), 6, new ParallelFetch.Work<SearchCore.Result>() {
            @Override public SearchCore.Result run(int index) throws IOException {
                String path = detailPaths.get(index);
                Map<String, String> detailHeaders = new LinkedHashMap<String, String>(headers);
                detailHeaders.put("Referer", referer);
                String detail = new String(fetcher.get(ORIGIN + path, detailHeaders), StandardCharsets.UTF_8);
                return parseDetail(detail, ORIGIN + path);
            }
        });
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<String, SearchCore.Result>();
        int failures = 0;
        for (ParallelFetch.Attempt<SearchCore.Result> attempt : attempts) {
            if (attempt.value == null) { failures++; continue; }
            SearchCore.Result previous = rows.putIfAbsent(attempt.value.key, attempt.value);
            if (previous != null) previous.merge(attempt.value);
        }
        if (rows.isEmpty() && failures == detailPaths.size())
            throw new IOException("Torrentela 详情请求全部失败，搜索合同未能验证");
        return new ArrayList<SearchCore.Result>(rows.values());
    }

    static SearchCore.Result parseDetail(String html, String pageUrl) throws IOException {
        Matcher magnet = MAGNET.matcher(html);
        if (!magnet.find()) throw new IOException("Torrentela 详情缺少 magnet 链接");
        String raw = magnet.group(1).replace("&amp;", "&");
        Matcher hash = BTIH.matcher(raw);
        if (!hash.find()) throw new IOException("Torrentela magnet 缺少 BTIH");
        String title = group(TITLE, html, "标题");
        title = clean(title);
        if (title.isEmpty()) title = hash.group(0);
        String note = "标题、大小、做种与种子直链来自 Torrentela 详情页 · 站点报告，未测本机做种状态";
        SearchCore.Result row;
        try {
            row = new SearchCore.Result(title, raw, pageUrl, LABEL, note);
        } catch (IllegalArgumentException bad) {
            row = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash.group(0).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title), pageUrl, LABEL, note);
        }
        Matcher size = SIZE.matcher(html);
        if (size.find()) row.sizeBytes = SearchCore.parseSize(clean(size.group(1)));
        Matcher seeds = SEEDS.matcher(html);
        if (seeds.find()) row.seeders = SearchCore.parseInt(seeds.group(1));
        Matcher peers = PEERS.matcher(html);
        if (peers.find()) {
            int leech = SearchCore.parseInt(peers.group(1));
            if (leech >= 0) row.note += " · 站点报告 " + leech + " 个下载者";
        }
        Matcher date = DATE.matcher(html);
        if (date.find()) {
            try {
                SimpleDateFormat format = new SimpleDateFormat("dd-MM-yyyy", Locale.US);
                format.setTimeZone(TimeZone.getTimeZone("UTC"));
                row.dateMs = format.parse(date.group(1) + "-" + date.group(2) + "-" + date.group(3)).getTime();
            } catch (java.text.ParseException ignored) { }
        }
        Matcher torrent = TORRENT.matcher(html);
        if (torrent.find()) {
            String link = torrent.group(1).replace("&amp;", "&");
            if (link.startsWith("/")) link = ORIGIN + link;
            if (link.startsWith("http")) row.torrentUrl = link;
        }
        Matcher files = FILES.matcher(html);
        if (files.find()) {
            Matcher name = FILE_NAME.matcher(files.group(1));
            while (name.find()) {
                String value = clean(name.group(1));
                if (!value.isEmpty()) row.addFileName(value);
            }
        }
        return row;
    }

    private static String group(Pattern pattern, String text, String label) throws IOException {
        Matcher matcher = pattern.matcher(text);
        if (!matcher.find()) throw new IOException("Torrentela 详情缺少" + label);
        return matcher.group(1);
    }
    private static String clean(String text) {
        if (text == null) return "";
        return text.replaceAll("<[^>]+>", " ").replace("&amp;", "&")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")
            .replaceAll("\\s+", " ").trim();
    }
}
