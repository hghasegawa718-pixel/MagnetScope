package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** BigFANGroup search rows link to detail pages that publish the publisher's .torrent file. */
public final class BigfangroupSource implements SearchCore.Source {
    private static final String ORIGIN = "https://bigfangroup.org";
    private static final String LABEL = "BigFANGroup";
    private static final Charset WINDOWS_1251 = Charset.forName("windows-1251");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    private final boolean enrichFromTorrent;

    public BigfangroupSource() { this(SearchCore::get); }
    BigfangroupSource(Fetcher fetcher) { this(fetcher, false); }
    BigfangroupSource(Fetcher fetcher, boolean enrichFromTorrent) {
        this.fetcher = fetcher;
        this.enrichFromTorrent = enrichFromTorrent;
    }

    @Override public String id() { return "bigfangroup"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        List<SearchCore.Result> sink=new ArrayList<>();
        search(query,page,sink);
        return sink;
    }

    @Override public void search(String query, int page, List<SearchCore.Result> sink) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return;
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        final List<SearchCore.Result> target=sink==null?new ArrayList<>():sink;
        String url = ORIGIN + "/browse.php?ajax=1&search=" + SearchCore.enc(query.trim())
            + "&cat=0&incldead=1&year=0&format=0";
        List<Row> rows = parse(new String(fetcher.get(url), WINDOWS_1251), url);
        if (rows.isEmpty()) return;
        final int limit = Math.min(rows.size(), 25);
        List<ParallelFetch.Attempt<SearchCore.Result>> attempts = ParallelFetch.map(limit, 6, index -> {
            Row row = rows.get(index);
            String detailBody = new String(fetcher.get(row.page), WINDOWS_1251);
            String hash = detailHash(detailBody);
            if (hash == null) throw new IOException("详情页没有公布信息哈希");
            String torrentUrl = ORIGIN + "/download.php?id=" + row.id;
            SearchCore.Result result = new SearchCore.Result(row.title,
                "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(row.title), row.page, LABEL,
                "信息哈希来自站点详情页 · 站点提供种子直链 · 未测做种状态");
            result.torrentUrl = torrentUrl;
            if (enrichFromTorrent) {
                try {
                    SearchCore.Result parsed = SearchCore.torrent(fetcher.get(torrentUrl), LABEL);
                    result.sizeBytes = parsed.sizeBytes;
                    for (String name : parsed.fileNames) result.addFileName(name);
                    for (String name : parsed.sourceFileNames) result.addFileName(name);
                    result.sourceFileSizes.putAll(parsed.sourceFileSizes);
                } catch (Exception enrich) {
                    if (SearchCore.isCancellation(enrich)) throw new java.io.InterruptedIOException("已取消");
                    result.note += " · 种子直链不可用，哈希来自详情页";
                }
            }
            return result;
        });
        List<SearchCore.Result> batch = new ArrayList<>();
        int failed = 0;
        for (ParallelFetch.Attempt<SearchCore.Result> att : attempts) {
            if (att == null || att.value == null) { failed++; continue; }
            batch.add(att.value);
        }
        if (batch.isEmpty()) throw new IOException("BigFANGroup 未取得有效种子");
        if (failed > 0) for (SearchCore.Result row : batch) row.note += " · " + failed + " 项详情或种子读取失败";
        target.addAll(batch);
    }

    static List<Row> parse(String body, String requestUrl) throws IOException {
        if (body == null) throw new IOException("BigFANGroup 响应为空");
        Document doc = Jsoup.parse(body, requestUrl);
        List<Row> rows = new ArrayList<>();
        for (Element link : doc.select("a[href^=\"details.php?id=\"]")) {
            if (link.attr("href").contains("todlers=")) continue;
            String title = link.text().replace('\u00a0', ' ').trim();
            if (title.isEmpty()) continue;
            String page = link.absUrl("href");
            if (page.isEmpty()) page = ORIGIN + "/" + link.attr("href");
            if (!page.startsWith(ORIGIN + "/details.php?id=")) continue;
            String id = link.attr("href").replaceFirst(".*id=([0-9]+).*", "$1");
            if (!id.matches("[0-9]+")) continue;
            Row row = new Row();
            row.title = title;
            row.page = page;
            row.id = id;
            rows.add(row);
        }
        return rows;
    }

    /** The detail page publishes the official info hash in a plain table cell. */
    static String detailHash(String body) {
        if (body == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("(?is)<td[^>]*>\\s*([a-f0-9]{40})\\s*</td>").matcher(body);
        return m.find() ? m.group(1).toLowerCase(java.util.Locale.ROOT) : null;
    }

    static final class Row {
        String title, page, id;
    }
}
