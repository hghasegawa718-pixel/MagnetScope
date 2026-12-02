package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/** NoNameClub search rows publish the site's own .torrent download URLs. */
public final class NnmclubSource implements SearchCore.Source {
    private static final String ORIGIN = "https://nnmclub.to";
    private static final String LABEL = "NoNameClub";
    private static final Charset WINDOWS_1251 = Charset.forName("windows-1251");
    private static final int PAGE_SIZE = 50;
    private static final Pattern DETAIL_MAGNET = Pattern.compile("magnet:\\?xt=urn:btih:[a-fA-F0-9]{40}");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public NnmclubSource() { this(SearchCore::get); }
    NnmclubSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "nnmclub"; }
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
        List<Row> parsedRows = parse(new String(fetcher.get(url), WINDOWS_1251), url);
        if (parsedRows.isEmpty()) return;
        final List<Row> rows = parsedRows.size() <= 20 ? parsedRows : parsedRows.subList(0, 20);

        List<ParallelFetch.Attempt<SearchCore.Result>> resolved = ParallelFetch.map(rows.size(), 4, index -> {
            Row row = rows.get(index);
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            String detail = new String(fetcher.get(row.page), WINDOWS_1251);
            Matcher magnet = DETAIL_MAGNET.matcher(detail);
            String link = magnet.find() ? magnet.group() : null;
            SearchCore.Result result;
            if (link != null) {
                result = new SearchCore.Result(row.title, SearchCore.normalizeMagnet(link), row.page, LABEL,
                    "信息哈希来自站点详情磁链 · 站点提供种子直链 · 未测做种状态");
            } else {
                byte[] bytes = fetcher.get(row.torrentUrl);
                SearchCore.Result parsed;
                try { parsed = SearchCore.torrent(bytes, LABEL); }
                catch (Exception invalid) { throw new IOException("站点种子元数据无法读取：" + invalid.getMessage(), invalid); }
                result = new SearchCore.Result(row.title, parsed.magnet, row.page, LABEL,
                    "信息哈希由站点发布的 .torrent 计算 · 站点提供种子直链 · 未测做种状态");
                for (String name : parsed.fileNames) result.addFileName(name);
                for (String name : parsed.sourceFileNames) result.addFileName(name);
                result.sourceFileSizes.putAll(parsed.sourceFileSizes);
            }
            result.sizeBytes = row.sizeBytes;
            result.seeders = (int) Math.max(-1, Math.min(Integer.MAX_VALUE, row.seeders));
            result.dateMs = row.dateMs;
            result.torrentUrl = row.torrentUrl;
            return result;
        }, target::add);
        int delivered=0;
        for (ParallelFetch.Attempt<SearchCore.Result> attempt : resolved) if (attempt.failure == null) delivered++;
        if (delivered == 0) throw new IOException("NoNameClub 种子文件未提供有效结果");
    }

    static String searchUrl(String query, int page) {
        SearchCore.requirePage(page);
        return ORIGIN + "/forum/tracker.php?nm=" + encodeWin1251(query)
            + "&o=1&s=2&tm=-1" + (page > 1 ? "&start=" + ((page - 1) * PAGE_SIZE) : "");
    }

    private static String encodeWin1251(String text) {
        boolean ascii = true;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > 127) { ascii = false; break; }
        }
        if (ascii) return SearchCore.enc(text);
        byte[] bytes = text.getBytes(WINDOWS_1251);
        char[] hex = "0123456789ABCDEF".toCharArray();
        StringBuilder sb = new StringBuilder(bytes.length * 3);
        for (byte b : bytes) {
            int u = b & 0xFF;
            if ((u >= 'a' && u <= 'z') || (u >= 'A' && u <= 'Z') || (u >= '0' && u <= '9')
                    || u == '-' || u == '_' || u == '.' || u == '*') {
                sb.append((char) u);
            } else if (u == ' ') {
                sb.append("%20");
            } else {
                sb.append('%').append(hex[u >>> 4]).append(hex[u & 0x0F]);
            }
        }
        return sb.toString();
    }

    static List<Row> parse(String body, String requestUrl) throws IOException {
        if (body == null) throw new IOException("NoNameClub 响应为空");
        Document doc = Jsoup.parse(body, requestUrl);
        List<Row> rows = new ArrayList<>();
        for (Element tr : doc.select("tr")) {
            Element title = tr.selectFirst("a.topictitle[href^=\"viewtopic.php?t=\"]");
            Element download = tr.selectFirst("a[href^=\"download.php?id=\"]");
            if (title == null || download == null) continue;
            String name = title.text().replace('\u00a0', ' ').trim();
            if (name.isEmpty()) continue;
            String page = title.absUrl("href");
            String torrentUrl = download.absUrl("href");
            if (page.isEmpty()) page = ORIGIN + "/forum/" + title.attr("href");
            if (torrentUrl.isEmpty()) torrentUrl = ORIGIN + "/forum/" + download.attr("href");
            if (!page.startsWith(ORIGIN + "/forum/viewtopic.php?t=")
                || !torrentUrl.startsWith(ORIGIN + "/forum/download.php?id=")) continue;
            Elements stamps = tr.select("u");
            Row row = new Row();
            row.title = name;
            row.page = page;
            row.torrentUrl = torrentUrl;
            long rawSize = stamps.size() > 0 ? number(stamps.get(0).text()) : -1;
            row.sizeBytes = rawSize > 0 ? rawSize : -1;
            long rawStamp = stamps.size() > 1 ? number(stamps.get(1).text()) : -1;
            row.dateMs = rawStamp > 0 ? rawStamp * 1000L : -1;
            Element seeds = tr.selectFirst("td.seedmed b");
            Element leeches = tr.selectFirst("td.leechmed b");
            row.seeders = seeds == null ? -1 : number(seeds.text());
            row.leechers = leeches == null ? -1 : number(leeches.text());
            rows.add(row);
        }
        return rows;
    }

    private static long number(String text) {
        try { return Long.parseLong(text.replaceAll("[^0-9]", "")); }
        catch (RuntimeException ignored) { return -1; }
    }

    static final class Row {
        String title, page, torrentUrl;
        long sizeBytes = -1, dateMs = -1, seeders = -1, leechers = -1;
    }
}
