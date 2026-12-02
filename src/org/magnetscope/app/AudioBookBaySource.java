package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** AudioBook Bay search rows list posts; each detail page publishes the BTIH and a torrent entry. */
public final class AudioBookBaySource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("File Size:\\s*([^\\n]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_HOISTED_2 = Pattern.compile("Posted:\\s*(\\d{1,2} [A-Za-z]{3} \\d{4})");
    private static final String ORIGIN = "https://audiobookbay.lu";
    private static final String LABEL = "AudioBook Bay";
    private static final Pattern HASH = Pattern.compile("(?i)^[a-f0-9]{40}$");
    private static final Pattern PAGE = Pattern.compile("/page/(\\d+)/");
    private static final String[] READERS = {"https://r.jinaai.cn/", "https://r.jina.ai/"};

    interface Fetcher {
        byte[] get(String url) throws IOException;
        default byte[] get(String url, Map<String,String> headers) throws IOException { return get(url); }
    }
    private final Fetcher fetcher;

    public AudioBookBaySource() { this(new Fetcher() {
        @Override public byte[] get(String url) throws IOException { return SearchCore.get(url); }
        @Override public byte[] get(String url, Map<String,String> headers) throws IOException {
            return SearchCore.getWithHeaders(url, headers);
        }
    }); }
    public AudioBookBaySource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "audiobookbay"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        List<SearchCore.Result> sink=new ArrayList<>();
        search(query,page,sink);
        return sink;
    }

    @Override public void search(String query, int page, List<SearchCore.Result> sink) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        final List<SearchCore.Result> target=sink==null?new ArrayList<>():sink;
        String url = searchUrl(query.trim(), page);
        final boolean[] searchReader = new boolean[1];
        PageInfo found = parse(new String(fetch(url, searchReader), StandardCharsets.UTF_8), url);
        if (found.rows.isEmpty() || page > found.maxPage) return;
        List<ParallelFetch.Attempt<SearchCore.Result>> details = ParallelFetch.map(found.rows.size(), 8, index -> {
            Row row = found.rows.get(index);
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("已取消");
            boolean[] itemReader = new boolean[1];
            String body = new String(fetch(row.page, itemReader), StandardCharsets.UTF_8);
            Detail detail = detail(body, row.page);
            if (detail == null) throw new IOException("详情页没有可验证的 Info Hash");
            SearchCore.Result result = new SearchCore.Result(row.title, detail.magnet, row.page, LABEL,
                "信息哈希来自站点详情页 · 站点提供种子下载入口 · 未测做种状态");
            result.sizeBytes = row.sizeBytes > 0 ? row.sizeBytes : detail.sizeBytes;
            result.dateMs = row.dateMs > 0 ? row.dateMs : detail.dateMs;
            result.torrentUrl = detail.torrentUrl;
            if (searchReader[0] || itemReader[0]) result.note += " · 直连失败，正文经公开 Reader 读取";
            return result;
        }, target::add);
        int delivered=0;
        for(ParallelFetch.Attempt<SearchCore.Result> attempt:details)if(attempt.failure==null)delivered++;
        if(delivered==0)throw new IOException("AudioBook Bay 详情页未找到有效信息哈希");
    }

    private byte[] fetch(String url, boolean[] usedReader) throws IOException {
        try { return fetcher.get(url); }
        catch (IOException direct) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Map<String,String> headers = new LinkedHashMap<>();
            headers.put("X-Return-Format", "html");
            for (String reader : READERS) {
                try {
                    byte[] body = fetcher.get(reader + url, headers);
                    if (usedReader != null) usedReader[0] = true;
                    return body;
                }
                catch (IOException ignored) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                }
            }
            throw direct;
        }
    }

    static String searchUrl(String query, int page) {
        String path = page > 1 ? "/page/" + page + "/" : "/";
        return ORIGIN + path + "?s=" + SearchCore.enc(query);
    }

    static PageInfo parse(String body, String requestUrl) throws IOException {
        if (body == null) throw new IOException("AudioBook Bay 响应为空");
        Document doc = Jsoup.parse(body, requestUrl);
        List<Row> rows = new ArrayList<>();
        for (Element post : doc.select("div.post")) {
            Element link = post.selectFirst("div.postTitle h2 a[href]");
            if (link == null) continue;
            String title = link.ownText().trim();
            if (title.isEmpty()) title = link.text().trim();
            if (title.isEmpty()) continue;
            String page = link.absUrl("href");
            if (page.isEmpty()) page = link.attr("href");
            if (!page.startsWith(ORIGIN + "/")) continue;
            Row row = new Row();
            row.title = title;
            row.page = page;
            String info = post.selectFirst("div.postContent") == null ? "" : post.selectFirst("div.postContent").wholeText();
            Matcher size = PAT_HOISTED_1.matcher(info);
            if (size.find()) row.sizeBytes = SearchCore.parseSize(size.group(1).trim().replaceAll("(?i)s$", ""));
            Matcher date = PAT_HOISTED_2.matcher(info);
            if (date.find()) row.dateMs = parseDate(date.group(1));
            rows.add(row);
        }
        int maxPage = 1;
        for (Element nav : doc.select("div.wp-pagenavi a[href]")) {
            Matcher page = PAGE.matcher(nav.attr("href"));
            if (!page.find()) continue;
            try { maxPage = Math.max(maxPage, Integer.parseInt(page.group(1))); }
            catch (NumberFormatException ignored) { }
        }
        for (Element cur : doc.select("div.wp-pagenavi span.current")) {
            try { maxPage = Math.max(maxPage, Integer.parseInt(cur.text().trim())); }
            catch (NumberFormatException ignored) { }
        }
        Matcher reqPage = PAGE.matcher(requestUrl == null ? "" : requestUrl);
        if (!rows.isEmpty() && reqPage.find()) {
            try { maxPage = Math.max(maxPage, Integer.parseInt(reqPage.group(1))); }
            catch (NumberFormatException ignored) { }
        }
        return new PageInfo(rows, maxPage);
    }

    static Detail detail(String body, String requestUrl) {
        if (body == null) return null;
        Document doc = Jsoup.parse(body, requestUrl);
        Element hashCell = doc.selectFirst("td:containsOwn(Info Hash:)");
        Element next = hashCell == null ? null : hashCell.nextElementSibling();
        String hash = next == null ? "" : next.ownText().trim();
        if (!HASH.matcher(hash).matches()) return null;
        String magnet = "magnet:?xt=urn:btih:" + hash.toLowerCase(Locale.ROOT);
        long sizeBytes = -1, dateMs = -1;
        Element sizeCell = doc.selectFirst("td:containsOwn(File Size:)");
        if (sizeCell == null) sizeCell = doc.selectFirst("td:containsOwn(Combined File Size:)");
        Element sizeValue = sizeCell == null ? null : sizeCell.nextElementSibling();
        if (sizeValue != null) sizeBytes = SearchCore.parseSize(sizeValue.text().trim().replaceAll("(?i)s$", ""));
        Element dateCell = doc.selectFirst("td:containsOwn(Creation Date:)");
        Element dateValue = dateCell == null ? null : dateCell.nextElementSibling();
        if (dateValue != null && !dateValue.ownText().trim().isEmpty()) dateMs = SearchCore.parseDateRFC822(dateValue.ownText().trim());
        String torrentUrl = null;
        for (Element link : doc.select("a[href^='/downld0']")) {
            torrentUrl = link.absUrl("href");
            if (torrentUrl.isEmpty()) torrentUrl = ORIGIN + link.attr("href");
            break;
        }
        return new Detail(magnet, sizeBytes, dateMs, torrentUrl);
    }

    private static long parseDate(String text) {
        try {
            SimpleDateFormat formatter = new SimpleDateFormat("d MMM yyyy", Locale.US);
            formatter.setLenient(false);
            formatter.setTimeZone(TimeZone.getTimeZone("UTC"));
            ParsePosition position = new ParsePosition(0);
            Date parsed = formatter.parse(text, position);
            return parsed != null && position.getIndex() == text.length() ? parsed.getTime() : -1;
        } catch (RuntimeException failure) { return -1; }
    }

    static final class Row {
        String title, page;
        long sizeBytes = -1, dateMs = -1;
    }
    static final class Detail {
        final String magnet, torrentUrl;
        final long sizeBytes, dateMs;
        Detail(String magnet, long sizeBytes, long dateMs, String torrentUrl) {
            this.magnet = magnet; this.sizeBytes = sizeBytes; this.dateMs = dateMs; this.torrentUrl = torrentUrl;
        }
    }
    static final class PageInfo {
        final List<Row> rows;
        final int maxPage;
        PageInfo(List<Row> rows, int maxPage) { this.rows = rows; this.maxPage = maxPage; }
    }
}
