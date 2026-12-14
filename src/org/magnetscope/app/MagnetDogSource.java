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
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** 磁力狗 / clg38.xyz: base64url keyword search plus one real magnet link per detail page. */
public final class MagnetDogSource implements SearchCore.Source {
    /** clg38.xyz is a retired mirror (HTTP 403); clg34.cc is the live search contract. */
    private static final String ORIGIN = "https://clg38.xyz";
    private static final String LABEL = "磁力狗(clg38)";
    private String origin, sourceId, sourceLabel;
    private static final int ROW_LIMIT = 24;
    private static final Pattern ATOB = Pattern.compile("(?is)window\\.atob\\(\\s*[\"']([^\"']+)[\"']");
    private static final Pattern BTIH = Pattern.compile("(?i)[a-f0-9]{40}");
    private static final Pattern SIZE = Pattern.compile("文件大小：\\s*([0-9.]+\\s*[KMGTPE]?B?)");
    private static final Pattern CREATED = Pattern.compile("创建时间：\\s*(\\d{4}-\\d{2}-\\d{2})");
    private static final Pattern FORMAT = Pattern.compile("文件格式：\\s*(\\S+)");

    interface Fetcher { byte[] get(String url) throws IOException; }
    interface CompactFetcher { List<SolverBridge.MagnetHit> get(List<String> urls) throws IOException; }
    interface RelayFetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;
    private final CompactFetcher compactFetcher;
    private final RelayFetcher relayFetcher;
    private final boolean preferRelay;

    public MagnetDogSource() { this(SearchCore::get, null, SearchCore::relayOnly, true); }
    /** Live mirror with the same /search + /information contract, served without a bridge. */
    public MagnetDogSource(String origin, String sourceId, String sourceLabel) {
        this(origin, sourceId, sourceLabel, SearchCore::get);
    }
    MagnetDogSource(String origin, String sourceId, String sourceLabel, Fetcher fetcher) {
        this(fetcher, null, null, false);
        this.origin = origin; this.sourceId = sourceId; this.sourceLabel = sourceLabel;
    }
    MagnetDogSource(Fetcher fetcher) { this(fetcher, null, null, false); }
    MagnetDogSource(Fetcher fetcher, CompactFetcher compactFetcher) { this(fetcher, compactFetcher, null, false); }
    MagnetDogSource(Fetcher fetcher, CompactFetcher compactFetcher, RelayFetcher relayFetcher, boolean preferRelay) {
        this.fetcher = fetcher;
        this.compactFetcher = compactFetcher;
        this.relayFetcher = relayFetcher;
        this.preferRelay = preferRelay;
        this.origin = ORIGIN; this.sourceId = "magnetdog_clg38"; this.sourceLabel = LABEL;
    }

    public static MagnetDogSource withBridge(String solver) {
        // The search page and detail pages must use the same solved browser
        // session as the compact magnet fetch; a body relay is optional.
        // clg38.xyz is WAF-blocked (403); clg34.cc is the verified live mirror.
        MagnetDogSource source = new MagnetDogSource(url -> SolverBridge.getBatched(solver, url),
            urls -> SolverBridge.getMagnets(solver, urls, 60000L), SearchCore::relayOnly, false);
        source.origin = "https://clg34.cc";
        source.sourceLabel = "磁力狗(clg34)";
        return source;
    }

    private byte[] fetch(String url) throws IOException {
        if (preferRelay && relayFetcher != null) {
            try {
                byte[] relayed = relayFetcher.get(url);
                if (relayed != null && relayed.length > 0) return relayed;
            } catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                if (fetcher == null) throw new IOException("磁力狗正文代理失败：" + failure.getMessage(), failure);
            }
        }
        return fetcher.get(url);
    }

    @Override public String id() { return sourceId; }
    @Override public String label() { return sourceLabel; }
    @Override public boolean supportsPagination() { return true; }
    @Override public int timeoutMs() { return 60000; }

    private static final class Row {
        String url, title, size, created, format;
        long dateMs = -1;
    }

    private static final class Detail {
        String hash, title;
        final List<String> fileNames = new ArrayList<>();
    }

    static String encodeWord(String query) {
        return B64.urlEncodeNoPad(query.trim().getBytes(StandardCharsets.UTF_8));
    }

    private static String decodeBody(String html) throws IOException {
        Matcher match = ATOB.matcher(html == null ? "" : html);
        if (!match.find()) return html == null ? "" : html;
        try {
            return new String(B64.decode(match.group(1)), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException bad) {
            throw new IOException("磁力狗加密正文无法解码", bad);
        }
    }

    List<Row> parseRows(String html) throws IOException {
        Document doc = Jsoup.parse(decodeBody(html));
        Element list = doc.selectFirst("ul#Search_list_wrapper");
        if (list == null) throw new IOException("磁力狗搜索页格式无法识别");
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        List<Row> rows = new ArrayList<>();
        for (Element li : list.select("> li")) {
            if (rows.size() >= ROW_LIMIT) break;
            if (Thread.currentThread().isInterrupted()) throw new IOException("已取消");
            Element link = li.selectFirst("a.SearchListTitle_result_title");
            if (link == null || link.attr("href").isEmpty()) continue;
            Row row = new Row();
            row.title = link.text().trim();
            if (row.title.isEmpty()) continue;
            row.url = link.absUrl("href");
            if (row.url.isEmpty()) row.url = origin + link.attr("href");
            Element info = li.selectFirst("div.Search_list_info");
            String text = info == null ? "" : info.text();
            Matcher size = SIZE.matcher(text);
            if (size.find()) row.size = size.group(1).trim();
            Matcher created = CREATED.matcher(text);
            if (created.find()) {
                row.created = created.group(1);
                try { row.dateMs = format.parse(row.created).getTime(); } catch (Exception ignored) { }
            }
            Matcher extension = FORMAT.matcher(text);
            if (extension.find()) row.format = extension.group(1);
            rows.add(row);
        }
        return rows;
    }

    static Detail parseDetail(String html) throws IOException {
        Document doc = Jsoup.parse(decodeBody(html));
        Element link = doc.selectFirst("a.Information_magnet[href]");
        if (link == null) return null;
        Matcher hash = BTIH.matcher(link.attr("href"));
        if (!hash.find()) return null;
        Detail detail = new Detail();
        detail.hash = hash.group().toLowerCase(Locale.ROOT);
        Element title = doc.selectFirst("h1.Information_title");
        detail.title = title == null ? "" : title.text().trim();
        for (Element file : doc.select("ul.File_list li div.File_list_info")) {
            String name = file.ownText().trim();
            if (!name.isEmpty()) detail.fileNames.add(name);
        }
        return detail;
    }

    private SearchCore.Result result(Row row, String hash, String title, String note) {
        if (title == null || title.trim().isEmpty()) title = row.title;
        SearchCore.Result value = new SearchCore.Result(title,
            "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title),
            row.url, sourceLabel, note);
        if (row.size != null && !row.size.isEmpty()) {
            long parsed = SearchCore.parseSize(row.size);
            if (parsed > 0) value.sizeBytes = parsed;
        }
        if (row.dateMs > 0) value.dateMs = row.dateMs;
        return value;
    }

    @Override public void search(String query, int page, List<SearchCore.Result> sink) throws Exception {
        List<SearchCore.Result> rows = search(query, page);
        if (sink != null && rows != null) sink.addAll(rows);
    }

    @Override public void search(String query, int page, List<SearchCore.Result> sink,
                                 java.util.function.Consumer<SearchCore.Result> live) throws Exception {
        List<SearchCore.Result> rows = search(query, page);
        if (sink != null && rows != null) sink.addAll(rows);
        if (live != null && rows != null) for (SearchCore.Result row : rows) live.accept(row);
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = origin + "/search?word=" + encodeWord(query) + "&sort=rele&p=" + page;
        String body = new String(fetch(url), StandardCharsets.UTF_8);
        List<Row> rows = parseRows(body);
        if (rows.isEmpty()) {
            if (!SolverBridge.isChallenge(body) && (body.contains("Search_list_wrapper") || body.contains("没有找到") || body.contains("未找到"))) {
                return new ArrayList<>();
            }
            throw new IOException("磁力狗搜索页未给出结果行");
        }
        LinkedHashMap<String, SearchCore.Result> unique = new LinkedHashMap<>();
        if (compactFetcher != null) {
            List<String> detailUrls = new ArrayList<>();
            for (Row row : rows) detailUrls.add(row.url);
            List<SolverBridge.MagnetHit> hits = compactFetcher.get(detailUrls);
            for (int hitIdx = 0; hitIdx < hits.size(); hitIdx++) {
                SolverBridge.MagnetHit hit = hits.get(hitIdx);
                if (hit == null || hit.magnet == null) continue;
                Matcher hash = BTIH.matcher(hit.magnet);
                if (!hash.find()) continue;
                String title = hit.title == null ? "" : hit.title.trim();
                Row row = null;
                if (!title.isEmpty()) {
                    for (Row candidate : rows) {
                        if (candidate.title.equals(title)) { row = candidate; break; }
                    }
                    if (row == null) {
                        for (Row candidate : rows) {
                            if (candidate.title.contains(title) || title.contains(candidate.title)) {
                                row = candidate; break;
                            }
                        }
                    }
                }
                if (row == null) row = rows.get(Math.min(hitIdx, rows.size() - 1));
                SearchCore.Result value = result(row, hash.group().toLowerCase(Locale.ROOT), title,
                    "BTIH 来自磁力狗详情页（求解桥） · 未测做种状态");
                SearchCore.Result previous = unique.putIfAbsent(value.key, value);
                if (previous != null) previous.merge(value);
            }
        } else {
            ExecutorService pool = ParallelFetch.scopedPool(Math.min(6, rows.size()));
            List<Future<Detail>> pending = new ArrayList<>();
            try {
                for (final Row row : rows) {
                    pending.add(pool.submit(new Callable<Detail>() {
                        @Override public Detail call() throws IOException {
                            if (Thread.currentThread().isInterrupted()) throw new IOException("已取消");
                            return parseDetail(new String(fetch(row.url), StandardCharsets.UTF_8));
                        }
                    }));
                }
                pool.shutdown();
                for (int i = 0; i < pending.size(); i++) {
                    Detail detail = null;
                    try { detail = pending.get(i).get(); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException("已取消", interrupted);
                    } catch (ExecutionException ignored) { }
                    if (detail == null || detail.hash == null) continue;
                    Row row = rows.get(i);
                    SearchCore.Result value = result(row, detail.hash,
                        detail.title.isEmpty() ? row.title : detail.title,
                        "BTIH 来自磁力狗详情页 · 站点报告大小 " + (row.size == null ? "未知" : row.size)
                            + " · 收录 " + (row.created == null ? "未知" : row.created) + " · 未测做种状态");
                    for (String name : detail.fileNames) value.addFileName(name);
                    SearchCore.Result previous = unique.putIfAbsent(value.key, value);
                    if (previous != null) previous.merge(value);
                }
            } finally {
                pool.shutdownNow();
            }
        }
        if (unique.isEmpty()) throw new IOException("磁力狗详情页未给出有效 BTIH");
        return new ArrayList<>(unique.values());
    }
}
