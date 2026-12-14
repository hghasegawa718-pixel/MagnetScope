package org.magnetscope.app;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.jsoup.parser.Parser;

/** AniRena public RSS search; each item's detail page publishes SHA-1. */
public final class AniRenaSource implements SearchCore.Source {
    interface Fetcher { byte[] get(String url) throws IOException; }
    interface DetailBatch { List<byte[]> get(List<String> urls) throws IOException; }
    public static final class CompactDetail {
        public final String hash, direct;
        public CompactDetail(String hash, String direct) { this.hash = hash; this.direct = direct; }
    }
    interface CompactBatch { List<CompactDetail> get(List<String> urls) throws IOException; }
    private static final String ORIGIN = "https://www.anirena.com";
    private static final String READER = "https://r.jinaai.cn/";
    private static final String READER_LEGACY = "https://r.jina.ai/";
    private static final int DETAIL_LIMIT = 24;
    private static final Pattern MD_ROW = Pattern.compile(
        "(?m)^### \\[(.+)\\]\\((https://www\\.anirena\\.com/torrent/[0-9a-f-]{36})\\)");
    private static final Pattern MD_HASH = Pattern.compile("`([a-fA-F0-9]{40})`[^`]{0,80}Info Hash");
    private static final Pattern MD_SEEDS = Pattern.compile("(\\d+)\\(\\d+\\)\\s*\\|\\s*Seeders");
    private static final Pattern MD_SIZE = Pattern.compile("([0-9]+(?:[.,][0-9]+)?\\s*[KMGT]?B)\\s*\\|\\s*Size");
    private static final Pattern MD_DATE = Pattern.compile("(\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2})");
    private final Fetcher fetcher;
    private final DetailBatch batch;
    private final CompactBatch compact;
    public AniRenaSource(Fetcher fetcher) { this(fetcher, (DetailBatch) null); }
    public AniRenaSource(Fetcher fetcher, DetailBatch batch) { this(fetcher, batch, null); }
    public AniRenaSource(Fetcher fetcher, CompactBatch compact) { this(fetcher, null, compact); }
    private AniRenaSource(Fetcher fetcher, DetailBatch batch, CompactBatch compact) {
        this.fetcher = fetcher; this.batch = batch; this.compact = compact;
    }
    public String id() { return "anirena"; }
    public String label() { return "AniRena"; }
    @Override public boolean supportsPagination() { return true; }
    @Override public int timeoutMs() { return 210000; }

    static String searchUrl(String query, int page) {
        SearchCore.requirePage(page);
        // Prowlarr/Jackett definitions use the HTML search route at /?q=&page=.
        // The RSS route is retained only as a fallback parser for archived responses.
        return ORIGIN + "/?q=" + SearchCore.enc(query) + "&page=" + page;
    }
    static String absolute(String href) {
        if (href == null) return "";
        if (href.startsWith("http://") || href.startsWith("https://")) return href;
        return ORIGIN + (href.startsWith("/") ? href : "/" + href);
    }

    /** The origin times out from this egress; the official Jina Reader mirror returns the same public page. */
    private String fetch(String target) throws IOException { return fetch(target, false); }

    private String fetch(String target, boolean preferReader) throws IOException {
        IOException directFailure = null;
        if (!preferReader) {
            try { return new String(fetcher.get(target), StandardCharsets.UTF_8); }
            catch (IOException direct) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
                directFailure = direct;
            }
        }
        IOException readerFailure = null;
        for (String reader : new String[] { READER, READER_LEGACY }) {
            try {
                String text = new String(fetcher.get(reader + target), StandardCharsets.UTF_8);
                String lower = text.toLowerCase(Locale.ROOT);
                if (!text.trim().isEmpty() && !lower.contains("just a moment")
                    && !lower.contains("security verification")) return text;
                readerFailure = new IOException("AniRena Reader 返回挑战页");
            } catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
                readerFailure = failure;
            }
        }
        if (directFailure != null) throw directFailure;
        throw readerFailure != null ? readerFailure : new IOException("AniRena Reader 不可用");
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String target = searchUrl(query.trim(), page);
        boolean[] searchReader = new boolean[1];
        String body = fetch(target, false);
        List<Row> rows;
        if (body.contains("tl-table")) rows = parseHtmlRows(body, target);
        else if (body.contains("<item>") || body.contains("<rss")) rows = parseRssXmlRows(body);
        else { rows = parseRssRows(body); searchReader[0] = !rows.isEmpty(); }
        if (rows.isEmpty()) return Collections.emptyList();
        if (compact != null) {
            List<String> details = new ArrayList<>();
            for (Row row : rows) details.add(row.detail);
            try {
                List<CompactDetail> infos = compact.get(details);
                LinkedHashMap<String, SearchCore.Result> results = new LinkedHashMap<>();
                for (int i = 0; i < rows.size() && i < infos.size(); i++) {
                    Row row = rows.get(i);
                    CompactDetail info = infos.get(i);
                    if (info == null || !info.hash.matches("(?i)[a-f0-9]{40}")) continue;
                    SearchCore.Result result = new SearchCore.Result(row.title,
                        "magnet:?xt=urn:btih:" + info.hash.toLowerCase(Locale.ROOT)
                            + "&dn=" + SearchCore.enc(row.title),
                        row.detail, "AniRena", "SHA-1 与站点快照来自 AniRena · 未测做种状态");
                    if (info.direct != null && info.direct.startsWith("https://") && info.direct.endsWith(".torrent"))
                        result.torrentUrl = info.direct;
                    else if (row.direct != null && row.direct.startsWith("https://") && row.direct.endsWith(".torrent"))
                        result.torrentUrl = row.direct;
                    result.sizeBytes = SearchCore.parseSize(row.size);
                    result.seeders = SearchCore.parseInt(row.seeders);
                    result.dateMs = parseDate(row.date);
                    SearchCore.Result previous = results.putIfAbsent(result.key, result);
                    if (previous != null) previous.merge(result);
                }
                if (!results.isEmpty()) return new ArrayList<>(results.values());
            } catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
            }
        }
        if (batch != null) {
            List<String> details = new ArrayList<>();
            for (Row row : rows) details.add(row.detail);
            try {
                List<byte[]> bodies = new ArrayList<>();
                for (int from = 0; from < details.size(); from += 8) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
                    List<String> chunk = details.subList(from, Math.min(details.size(), from + 8));
                    IOException chunkFailure = null;
                    for (int attempt = 0; attempt < 2; attempt++) {
                        try { bodies.addAll(batch.get(chunk)); chunkFailure = null; break; }
                        catch (IOException failure) {
                            chunkFailure = failure;
                            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
                        }
                    }
                    if (chunkFailure != null) throw chunkFailure;
                }
                LinkedHashMap<String, SearchCore.Result> results = new LinkedHashMap<>();
                for (int i = 0; i < rows.size() && i < bodies.size(); i++) {
                    try {
                        SearchCore.Result result = resolve(new String(bodies.get(i), StandardCharsets.UTF_8),
                            rows.get(i), searchReader[0]);
                        SearchCore.Result previous = results.putIfAbsent(result.key, result);
                        if (previous != null) previous.merge(result);
                    } catch (IOException | RuntimeException singleFail) {
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
                    }
                }
                if (!results.isEmpty()) return new ArrayList<>(results.values());
            } catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
            }
        }
        List<ParallelFetch.Attempt<SearchCore.Result>> attempts = ParallelFetch.map(rows.size(), 8,
            idx -> resolve(rows.get(idx), searchReader[0]));
        LinkedHashMap<String, SearchCore.Result> results = new LinkedHashMap<>();
        IOException firstError = null;
        for (ParallelFetch.Attempt<SearchCore.Result> att : attempts) {
            if (att.failure != null && firstError == null) firstError = att.failure;
            if (att.value == null) continue;
            SearchCore.Result previous = results.putIfAbsent(att.value.key, att.value);
            if (previous != null) previous.merge(att.value);
        }
        if (results.isEmpty() && firstError != null) throw firstError;
        return new ArrayList<>(results.values());
    }

    static List<Row> parseHtmlRows(String body, String requestUrl) {
        Document doc = Jsoup.parse(body, requestUrl);
        List<Row> rows = new ArrayList<>();
        for (Element element : doc.select("table.tl-table tbody tr")) {
            Element name = element.selectFirst("a.tl-torrent-name");
            if (name == null) continue;
            String detail = absolute(name.attr("href"));
            if (!detail.startsWith(ORIGIN + "/torrent/")) continue;
            Element date = element.selectFirst("[data-utc]");
            Element size = element.selectFirst(".tl-meta-size");
            Element seeds = element.selectFirst(".tl-se");
            Element direct = element.selectFirst("a[href$=.torrent]");
            rows.add(new Row(name.text().trim(), detail, size == null ? null : size.text(),
                seeds == null ? null : seeds.text(), date == null ? "" : date.attr("data-utc"),
                direct == null ? "" : absolute(direct.attr("href"))));
            if (rows.size() >= DETAIL_LIMIT) break;
        }
        return rows;
    }

    private static final Pattern RSS_ITEM = Pattern.compile("(?s)<item>(.*?)</item>");
    private static final Pattern RSS_ENC = Pattern.compile("<enclosure[^>]*url=[\"']([^\"']+\\.torrent)");
    private static final Pattern RSS_SIZE = Pattern.compile("Size:\\s*([0-9]+(?:[.,][0-9]+)?\\s*[KMGT]?B)");
    private static final Pattern RSS_TITLE = Pattern.compile("(?s)<title(?:\\s[^>]*)?>(.*?)</title>");
    private static final Pattern RSS_LINK = Pattern.compile("(?s)<link(?:\\s[^>]*)?>(.*?)</link>");
    private static final Pattern RSS_DESC = Pattern.compile("(?s)<description(?:\\s[^>]*)?>(.*?)</description>");
    private static final Pattern RSS_PUBDATE = Pattern.compile("(?s)<pubDate(?:\\s[^>]*)?>(.*?)</pubDate>");

    /**
     * A browser solver renders application/rss+xml inside Chrome's XML viewer. The original
     * <item> elements stay in the body, and each enclosure is the publisher's .torrent URL.
     */
    static List<Row> parseRssXmlRows(String body) {
        Matcher items = RSS_ITEM.matcher(body);
        LinkedHashMap<String, Row> rows = new LinkedHashMap<>();
        while (items.find() && rows.size() < DETAIL_LIMIT) {
            if (Thread.currentThread().isInterrupted()) throw new java.lang.RuntimeException(new InterruptedIOException("已取消"));
            String item = items.group(1);
            String title = tagMatch(item, RSS_TITLE);
            String detail = tagMatch(item, RSS_LINK);
            if (title == null || detail == null || !detail.startsWith(ORIGIN + "/torrent/")) continue;
            String enclosure = "";
            Matcher enc = RSS_ENC.matcher(item);
            if (enc.find()) enclosure = absolute(Parser.unescapeEntities(enc.group(1), false));
            String rawDesc = tagMatch(item, RSS_DESC);
            String description = Parser.unescapeEntities(rawDesc == null ? "" : rawDesc, false);
            Matcher size = RSS_SIZE.matcher(description);
            String rawDate = tagMatch(item, RSS_PUBDATE);
            rows.putIfAbsent(detail, new Row(Parser.unescapeEntities(title, false).trim(), detail,
                size.find() ? size.group(1) : null, null, rawDate == null ? "" : rawDate,
                enclosure));
        }
        return new ArrayList<>(rows.values());
    }

    private static String tagMatch(String block, Pattern pattern) {
        Matcher m = pattern.matcher(block);
        return m.find() ? m.group(1).trim() : null;
    }

    /** Jina Reader turns the RSS channel into markdown headings with a detail URL each. */
    static List<Row> parseRssRows(String text) {
        Matcher m = MD_ROW.matcher(text);
        LinkedHashMap<String, Row> rows = new LinkedHashMap<>();
        while (m.find()) {
            if (Thread.currentThread().isInterrupted()) throw new java.lang.RuntimeException(new InterruptedIOException("已取消"));
            String title = Parser.unescapeEntities(m.group(1), false).trim();
            if (title.isEmpty()) continue;
            String detail = m.group(2);
            rows.putIfAbsent(detail, new Row(title, detail, null, null, "", ""));
            if (rows.size() >= DETAIL_LIMIT) break;
        }
        return new ArrayList<>(rows.values());
    }

    private SearchCore.Result resolve(Row row, boolean preferReader) throws IOException {
        return resolve(fetch(row.detail, preferReader), row, preferReader);
    }

    private SearchCore.Result resolve(String body, Row row, boolean preferReader) throws IOException {
        String value;
        String seeders = row.seeders, size = row.size, date = row.date;
        Matcher hash;
        if (body.contains("td-ov-stat-hash")) {
            Element detail = Jsoup.parse(body, row.detail).selectFirst("code.td-ov-stat-hash");
            value = detail == null ? "" : detail.text().trim();
        } else {
            hash = MD_HASH.matcher(body);
            value = hash.find() ? hash.group(1) : "";
            Matcher s = MD_SEEDS.matcher(body);
            if (s.find()) seeders = s.group(1);
            Matcher z = MD_SIZE.matcher(body);
            if (z.find()) size = z.group(1);
            Matcher d = MD_DATE.matcher(body);
            if (d.find()) date = d.group(1);
        }
        if (!value.matches("(?i)[a-f0-9]{40}"))
            throw new IOException("AniRena 详情页未提供 SHA-1 信息哈希");
        String note = (date.isEmpty() ? "" : "索引时间 " + date + " · ")
            + "SHA-1 与站点快照来自 AniRena · 未测做种状态";
        SearchCore.Result result = new SearchCore.Result(row.title,
            "magnet:?xt=urn:btih:" + value.toLowerCase(Locale.ROOT)
                + "&dn=" + SearchCore.enc(row.title),
            row.detail, "AniRena", note);
        if (row.direct.startsWith("https://") && row.direct.endsWith(".torrent")) result.torrentUrl = row.direct;
        result.sizeBytes = SearchCore.parseSize(size);
        int seeds = SearchCore.parseInt(seeders);
        if (seeds >= 0) result.seeders = seeds;
        result.dateMs = parseDate(date);
        return result;
    }

    private static long parseDate(String text) {
        if (text == null) return -1;
        try {
            return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).parse(text).getTime();
        } catch (Exception ignored) { }
        try {
            return new java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US).parse(text).getTime();
        } catch (Exception e) { return -1; }
    }

    private static final class Row {
        final String title, detail, size, seeders, date, direct;
        Row(String title, String detail, String size, String seeders, String date, String direct) {
            this.title = title; this.detail = detail; this.size = size;
            this.seeders = seeders; this.date = date; this.direct = direct;
        }
    }
}
