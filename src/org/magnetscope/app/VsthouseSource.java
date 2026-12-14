package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** VSTHouse publishes search rows, detail pages and the original .torrent file. */
public final class VsthouseSource implements SearchCore.Source {
    private static final java.util.regex.Pattern PAT_HOISTED_1 = java.util.regex.Pattern.compile("(\\d+)\\z");
    private static final String ORIGIN = "https://vsthouse.ru";
    private static final String LABEL = "VSTHouse";
    private static final Pattern DATE = Pattern.compile("(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2})");
    private static final Pattern PAGE = Pattern.compile("p=(\\d+)");

    interface Fetcher { byte[] get(String url) throws IOException; }
    interface TextBatchFetcher { List<byte[]> get(List<String> urls) throws IOException; }
    interface ByteFetcher { List<byte[]> get(List<String> urls) throws IOException; }
    private final Fetcher fetcher;
    private final TextBatchFetcher textBatch;
    private final ByteFetcher byteFetcher;

    public VsthouseSource() { this(SearchCore::get, null, null); }
    public VsthouseSource(Fetcher fetcher) { this(fetcher, null, null); }
    public VsthouseSource(Fetcher fetcher, TextBatchFetcher textBatch, ByteFetcher byteFetcher) {
        this.fetcher = fetcher; this.textBatch = textBatch; this.byteFetcher = byteFetcher;
    }

    @Override public String id() { return "vsthouse"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }
    @Override public int timeoutMs() { return 180000; }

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
        PageInfo found = parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
        if (found.rows.isEmpty() || page > found.maxPage) return;
        // The site publishes up to 20 rows, but four waves of torrent downloads
        // finish after the 9 s display watchdog and discard every already-fetched
        // row. One bounded wave keeps real results visible within the budget.
        List<Row> rows = found.rows;

        // uCoz encodes the same numeric torrent id in every long detail URL and in
        // the short /load/0-0-0-<id>-20 download route. Constructing that route
        // directly removes an entire HTML-detail round trip from the 9 s budget.
        List<String> torrentUrls = new ArrayList<>();
        List<String> detailPages = new ArrayList<>();
        List<String> titles = new ArrayList<>();
        List<Long> dates = new ArrayList<>();
        java.util.regex.Matcher id = PAT_HOISTED_1.matcher("");
        for (Row row : rows) {
            id.reset(row.page);
            if (!id.find()) continue;
            String torrentUrl = ORIGIN + "/load/0-0-0-" + id.group(1) + "-20";
            torrentUrls.add(torrentUrl);
            detailPages.add(row.page);
            titles.add(row.title);
            dates.add(row.dateMs);
        }
        // 0.1.931: vsthouse.ru retires old listings. When the term has no live rows the
        // uCoz search page still renders its 177 kB chrome (title "ubuntu - Поиск") but no
        // row carries a numeric id, so this used to raise "搜索行没有可推导的种子直链"
        // and be counted as a failure. An empty search is a healthy answer, not an error.
        if (torrentUrls.isEmpty()) return;
        int delivered = 0;
        if (byteFetcher != null) {
            List<byte[]> bodies = new ArrayList<>(byteFetcher.get(torrentUrls));
            if (bodies.size() != torrentUrls.size()) throw new IOException("求解桥二进制批量返回数量不匹配");
            for (int i = 0; i < torrentUrls.size(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                SearchCore.Result result = buildTorrentResult(bodies.get(i), titles.get(i), detailPages.get(i), torrentUrls.get(i), dates.get(i));
                if (result != null) {
                    target.add(result);
                    delivered++;
                }
            }
        } else {
            List<ParallelFetch.Attempt<SearchCore.Result>> fetched = ParallelFetch.map(torrentUrls.size(), 8, index -> {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                byte[] raw = fetchTorrentWithRetry(torrentUrls.get(index));
                SearchCore.Result res = buildTorrentResult(raw, titles.get(index), detailPages.get(index), torrentUrls.get(index), dates.get(index));
                if (res == null) throw new IOException("VSTHouse 种子元数据无效");
                return res;
            }, target::add);
            IOException firstErr = null;
            for (ParallelFetch.Attempt<SearchCore.Result> attempt : fetched) {
                if (attempt.value != null) delivered++;
                else if (firstErr == null && attempt.failure != null) firstErr = attempt.failure;
            }
            if (delivered == 0 && firstErr != null) throw new IOException("VSTHouse 种子文件读取失败", firstErr);
        }
        if (delivered == 0) throw new IOException("VSTHouse 种子文件未提供有效结果");
    }

    private byte[] fetchTorrentWithRetry(String url) throws IOException {
        try { return fetcher.get(url); }
        catch (IOException first) {
            if (SearchCore.isCancellation(first)) throw new java.io.InterruptedIOException("已取消");
            String message = String.valueOf(first.getMessage()).toLowerCase(java.util.Locale.ROOT);
            if (!message.contains("unexpected end of stream") && !message.contains("premature end")
                && !message.contains("connection reset")) throw first;
            return fetcher.get(url);
        }
    }

    private static SearchCore.Result buildTorrentResult(byte[] bytes, String title, String detailPage, String torrentUrl, long dateMs) {
        SearchCore.Result parsed;
        try { parsed = SearchCore.torrent(bytes, LABEL); }
        catch (Exception invalid) { return null; }
        SearchCore.Result result = new SearchCore.Result(title, parsed.magnet, detailPage != null ? detailPage : torrentUrl, LABEL,
            "信息哈希由站点发布的 .torrent 计算 · 站点提供种子直链 · 未测做种状态");
        result.sizeBytes = parsed.sizeBytes;
        result.dateMs = dateMs;
        result.torrentUrl = torrentUrl;
        for (String fileName : parsed.fileNames) result.addFileName(fileName);
        for (String fileName : parsed.sourceFileNames) result.addFileName(fileName);
        result.sourceFileSizes.putAll(parsed.sourceFileSizes);
        return result;
    }

    static String searchUrl(String query, int page) {
        SearchCore.requirePage(page);
        return ORIGIN + "/search/?q=" + SearchCore.enc(query) + "&t=0"
            + (page > 1 ? "&p=" + page + ";md=load" : "&md=load");
    }

    static PageInfo parse(String body, String requestUrl) throws IOException {
        if (body == null) throw new IOException("VSTHouse 响应为空");
        Document doc = Jsoup.parse(body, requestUrl);
        List<Row> rows = new ArrayList<>();
        for (Element block : doc.select("table.eBlock")) {
            Element link = block.selectFirst("div.eTitle a[href]");
            if (link == null) continue;
            String title = link.text().trim();
            if (title.isEmpty()) continue;
            String page = link.absUrl("href");
            if (page.isEmpty()) page = link.attr("href");
            if (!page.startsWith(ORIGIN + "/load/")) continue;
            Element meta = block.selectFirst("div.eDetails");
            Matcher date = DATE.matcher(meta == null ? "" : meta.text());
            Row row = new Row();
            row.title = title;
            row.page = page;
            row.dateMs = date.find() ? parseDate(date.group(1)) : -1;
            rows.add(row);
        }
        int maxPage = 1;
        Element next = doc.selectFirst("a.swchItem-next[href]");
        if (next != null) {
            Matcher page = PAGE.matcher(next.attr("href"));
            if (page.find()) {
                int parsed = SearchCore.parseInt(page.group(1));
                maxPage = parsed > 0 ? Math.max(2, parsed) : Integer.MAX_VALUE;
            } else {
                maxPage = Integer.MAX_VALUE;
            }
        }
        return new PageInfo(rows, maxPage);
    }

    private static long parseDate(String text) {
        try {
            SimpleDateFormat formatter = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
            formatter.setLenient(false);
            formatter.setTimeZone(TimeZone.getTimeZone("UTC"));
            ParsePosition position = new ParsePosition(0);
            Date parsed = formatter.parse(text, position);
            return parsed != null && position.getIndex() == text.length() ? parsed.getTime() : -1;
        } catch (RuntimeException failure) { return -1; }
    }

    static final class Row {
        String title, page;
        long dateMs = -1;
    }
    static final class PageInfo {
        final List<Row> rows;
        final int maxPage;
        PageInfo(List<Row> rows, int maxPage) { this.rows = rows; this.maxPage = maxPage; }
    }
}
