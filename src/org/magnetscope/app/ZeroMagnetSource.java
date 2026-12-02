package org.magnetscope.app;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/** 0Magnet lists titles on the search page and publishes the full magnet on each detail page. */
public final class ZeroMagnetSource implements SearchCore.Source {
    private static final String ORIGIN = "https://16mag.net";
    private static final String LABEL = "0Magnet（成人）";
    private static final Pattern DATE_ONLY = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern PAGE_NUMBER = Pattern.compile("page=(\\d+)");
    private static final Pattern FULL_DATE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}$");
    private static final int MAX_PAGES = 1000;

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;

    public ZeroMagnetSource() { this(SearchCore::get); }
    ZeroMagnetSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "zeromagnet"; }
    @Override public String label() { return LABEL; }
    @Override public boolean enabledByDefault() { return false; }
    @Override public boolean supportsPagination() { return true; }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = ORIGIN + "/search?q=" + SearchCore.enc(query.trim()) + (page > 1 ? "&page=" + page : "");
        String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
        PageInfo found = parse(body, url);
        List<Row> listed = found.rows;
        if (listed.isEmpty() || page > found.maxPage) return new ArrayList<>();

        List<SearchCore.Result> rows = new ArrayList<>();
        int failed = 0;
        ExecutorService pool = ParallelFetch.scopedPool(Math.min(12, listed.size()));
        List<Future<Detail>> pending = new ArrayList<>();
        for (Row row : listed) {
            final String detailPage = row.page;
            pending.add(pool.submit((Callable<Detail>) () -> {
                try { return parseDetail(new String(fetcher.get(detailPage), StandardCharsets.UTF_8)); }
                catch (IOException unavailable) { return null; }
            }));
        }
        try {
            for (int i = 0; i < listed.size(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                Row row = listed.get(i);
                Detail detail;
                try { detail = pending.get(i).get(45, TimeUnit.SECONDS); }
                catch (TimeoutException expired) { pending.get(i).cancel(true); failed++; continue; }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new java.io.InterruptedIOException("已取消");
                } catch (Exception unavailable) { failed++; continue; }
                if (detail == null) {
                    failed++;
                    continue;
                }
                SearchCore.Result result = new SearchCore.Result(row.title, detail.magnet, row.page, LABEL,
                    "完整磁链来自站点详情页，大小来自搜索行 · 未测做种状态");
                result.sizeBytes = row.sizeBytes;
                result.dateMs = detail.dateMs > 0 ? detail.dateMs : row.dateMs;
                for (String fileName : detail.fileNames) result.addFileName(fileName);
                rows.add(result);
            }
        } finally { pool.shutdownNow(); }
        if (rows.isEmpty()) throw new IOException("0Magnet 详情页未找到有效磁链");
        if (failed > 0) throw new ArchiveSource.PartialResults(rows,
                failed + " 个详情页未提供有效磁链；其余结果已保留");
        return rows;
    }

    static PageInfo parse(String body, String requestUrl) {
        List<Row> rows = new ArrayList<>();
        for (Element cell : Jsoup.parse(body, requestUrl).select("td.result-title")) {
            Element link = cell.selectFirst("a[href^=\"/!\"]");
            if (link == null) continue;
            Element row = cell.parent();
            Element meta = row == null ? null : row.selectFirst("td.result-meta");
            if (meta == null) continue;
            String title = link.text().trim();
            if (title.isEmpty()) continue;
            Row item = new Row();
            item.title = title;
            item.page = link.absUrl("href").isEmpty() ? ORIGIN + link.attr("href") : link.absUrl("href");
            if (!item.page.startsWith(ORIGIN + "/!")) continue;
            List<Element> values = meta.select("div");
            if (!values.isEmpty()) item.sizeBytes = SearchCore.parseSize(values.get(0).text());
            Element date = meta.selectFirst("div.result-date");
            item.dateMs = date == null ? -1 : parseDate(date.text().trim());
            rows.add(item);
        }
        int maxPage = 1;
        for (Element link : Jsoup.parse(body, requestUrl).select("a[href*='page=']")) {
            Matcher matcher = PAGE_NUMBER.matcher(link.attr("href"));
            if (!matcher.find()) continue;
            try { maxPage = Math.max(maxPage, Integer.parseInt(matcher.group(1))); }
            catch (NumberFormatException ignored) { }
        }
        return new PageInfo(rows, Math.min(MAX_PAGES, maxPage));
    }

    static String normalize(String detailBody) {
        Detail detail = parseDetail(detailBody);
        return detail == null ? null : detail.magnet;
    }

    static Detail parseDetail(String detailBody) {
        org.jsoup.nodes.Document doc = Jsoup.parse(detailBody);
        Element input = doc.selectFirst("#input-magnet");
        if (input == null) return null;
        String magnet;
        try {
            magnet = SearchCore.normalizeMagnet(input.attr("value"));
            if (!SearchCore.identity(magnet).startsWith("urn:btih:")) return null;
        } catch (IllegalArgumentException invalid) { return null; }
        long dateMs = -1;
        for (Element term : doc.select("dl.dl-horizontal dt")) {
            Element value = term.nextElementSibling();
            if (value == null || !term.text().trim().startsWith("Date")) continue;
            dateMs = parseFullDate(value.text().trim());
            break;
        }
        List<String> fileNames = new ArrayList<>();
        for (Element cell : doc.select("table.file-list tbody tr td:first-child")) {
            String name = cell.text().trim();
            if (!name.isEmpty()) fileNames.add(name);
            if (fileNames.size() >= 64) break;
        }
        return new Detail(magnet, dateMs, fileNames);
    }

    private static long parseFullDate(String text) {
        if (!FULL_DATE.matcher(text).matches()) return -1;
        try {
            SimpleDateFormat formatter = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
            formatter.setLenient(false);
            formatter.setTimeZone(TimeZone.getTimeZone("UTC"));
            ParsePosition position = new ParsePosition(0);
            Date parsed = formatter.parse(text, position);
            return parsed != null && position.getIndex() == text.length() ? parsed.getTime() : -1;
        } catch (RuntimeException failure) { return -1; }
    }

    private static long parseDate(String text) {
        if (!DATE_ONLY.matcher(text).matches()) return -1;
        try {
            SimpleDateFormat formatter = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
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
    static final class PageInfo {
        final List<Row> rows;
        final int maxPage;
        PageInfo(List<Row> rows, int maxPage) { this.rows = rows; this.maxPage = maxPage; }
    }
    static final class Detail {
        final String magnet;
        final long dateMs;
        final List<String> fileNames;
        Detail(String magnet, long dateMs, List<String> fileNames) {
            this.magnet = magnet; this.dateMs = dateMs; this.fileNames = fileNames;
        }
    }
}
