package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Cisoux public catalog: search rows publish BTIH paths, detail pages publish the real magnet. */
public final class CisouxSource implements SearchCore.Source {
    private static final java.util.regex.Pattern PAT_HOISTED_1 = java.util.regex.Pattern.compile("([0-9.]+)\\s*([KMGTP]?B)");
    private static final java.util.regex.Pattern PAT_HOISTED_2 = java.util.regex.Pattern.compile("magnet:\\?xt=urn:btih:[^\"'<\\s]+");
    private static final String PRIMARY = "https://torrent.cisoux.com";
    private static final String MIRROR = "https://xso.cisoux.com";
    private static final String LABEL = "Cisoux 资源目录";

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final java.util.List<String> origins;
    private final Fetcher fetcher;

    public CisouxSource() { this(SearchCore::get); }
    public CisouxSource(Fetcher fetcher) { this(java.util.Arrays.asList(PRIMARY, MIRROR), fetcher); }
    CisouxSource(java.util.List<String> origins, Fetcher fetcher) { this.origins = origins; this.fetcher = fetcher; }

    @Override public String id() { return "cisoux"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    static String searchUrl(String origin, String query, int page) {
        return origin + "/search?q=" + SearchCore.enc(query.trim()) + (page > 1 ? "&page=" + page : "");
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        IOException last = null;
        for (String origin : origins) {
            String url = searchUrl(origin, query, page);
            try {
                List<Row> rows = parseSearch(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
                if (rows.isEmpty()) continue;
                final java.util.List<Row> detailRows = rows.size() <= 24 ? rows : rows.subList(0, 24);
                java.util.List<ParallelFetch.Attempt<SearchCore.Result>> magnets = ParallelFetch.map(
                    detailRows.size(), 8, index -> {
                        Row row = detailRows.get(index);
                        String detail = origin + "/" + row.hash;
                        String body = new String(fetcher.get(detail), StandardCharsets.UTF_8);
                        String magnet = detailMagnet(body);
                        if (magnet == null || !magnet.contains("xt=urn:btih:"))
                            throw new IOException("Cisoux 详情页未给出磁链");
                        SearchCore.Result result = new SearchCore.Result(row.title, magnet, detail, LABEL,
                            "BTIH 与磁链来自 Cisoux 详情页 · 大小与时间来自搜索页 · 未测做种状态");
                        if (row.sizeBytes > 0) result.sizeBytes = row.sizeBytes;
                        if (row.dateMs > 0) result.dateMs = row.dateMs;
                        return result;
                    });
                LinkedHashMap<String, SearchCore.Result> out = new LinkedHashMap<>();
                for (int i = 0; i < detailRows.size(); i++) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                    ParallelFetch.Attempt<SearchCore.Result> attempt = magnets.get(i);
                    if (attempt == null || attempt.value == null) continue;
                    SearchCore.Result result = attempt.value;
                    SearchCore.Result previous = out.putIfAbsent(result.key, result);
                    if (previous != null) previous.merge(result);
                }
                if (!out.isEmpty()) return new ArrayList<>(out.values());
            } catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                last = failure;
            }
        }
        if (last != null) throw last;
        return new ArrayList<>();
    }

    static List<Row> parseSearch(String body, String url) {
        Document doc = Jsoup.parse(body, url);
        List<Row> rows = new ArrayList<>();
        for (Element article : doc.select("article.result-item")) {
            Element link = article.selectFirst("h2 a[href]");
            if (link == null) continue;
            String hash = link.attr("href").replaceAll("^.*/", "").replace(".html", "").toLowerCase(Locale.ROOT);
            if (!hash.matches("[a-f0-9]{40}")) continue;
            String title = link.text().trim();
            if (title.isEmpty()) title = link.attr("title").trim();
            if (title.isEmpty()) title = "Cisoux " + hash.substring(0, 8);
            Row row = new Row(title, hash);
            String meta = article.selectFirst("span.meta-accent") != null
                ? article.selectFirst("span.meta-accent").attr("title") : "";
            java.util.regex.Matcher m = PAT_HOISTED_1.matcher(meta);
            if (m.find()) row.sizeBytes = SearchCore.parseSize(m.group(1) + " " + m.group(2));
            for (Element span : article.select("span.meta-value")) {
                String text = span.text().trim();
                if (text.matches("\\d{4}-\\d{2}-\\d{2}")) {
                    long parsed = parseDay(text);
                    if (row.dateMs <= 0 || parsed > row.dateMs) row.dateMs = parsed;
                }
            }
            rows.add(row);
        }
        return rows;
    }

    static String detailMagnet(String body) {
        java.util.regex.Matcher m = PAT_HOISTED_2.matcher(body);
        if (!m.find()) return null;
        return m.group().replace("&amp;", "&");
    }

    private static long parseDay(String text) {
        try {
            java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US);
            format.setLenient(false);
            return format.parse(text).getTime();
        } catch (java.text.ParseException failure) { return -1; }
    }

    static final class Row {
        final String title, hash;
        long sizeBytes = -1, dateMs = -1;
        Row(String title, String hash) { this.title = title; this.hash = hash; }
    }
}
