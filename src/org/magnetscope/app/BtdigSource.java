package org.magnetscope.app;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * BTDigg (btdig.com) public DHT search.
 * Contract: GET /search?q=<term>&p=<page starting at 0>&order=<0 relevance|2 date|3 size|4 files>.
 * Each result row carries a 40-hex BTIH in its magnet link and detail path.
 */
public final class BtdigSource implements SearchCore.Source {
    static final String ORIGIN = "https://btdig.com";
    private static final String LABEL = "BTDig";
    private static final Pattern HEX40 = Pattern.compile("(?i)\\b[a-f0-9]{40}\\b");
    private static final Pattern DIGITS = Pattern.compile("\\d+");
    private static final Pattern SIZE_PATTERN = Pattern.compile("(?i)([0-9]+(?:\\.[0-9]+)?)\\s*(B|KB|MB|GB|TB)?");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public BtdigSource() { this(SearchCore::get); }
    BtdigSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "btdig"; }
    @Override public String label() { return LABEL; }
    @Override public boolean enabledByDefault() { return true; }
    @Override public boolean supportsPagination() { return true; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = ORIGIN + "/search?q=" + SearchCore.enc(query.trim()) + "&p=" + (page - 1) + "&order=0";
        // 0.1.951: same single-attempt hazard as clmm (ADDENDUM 78) and yourbittorrent (82).
        // btdig normally pages to 102, but in Round 143 it stopped at page 17 with an
        // "格式无法识别" failure — one bad response ended the whole 85-page tail (-615 unique).
        // One short retry on the transient shape/challenge errors turns that into a recoverable blip.
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                String html = new String(fetcher.get(url), StandardCharsets.UTF_8);
                List<SearchCore.Result> rows = parse(html, url);
                // Any response with a BTDig search form is plausible. A challenge or a
                // parked page has neither the form nor result rows.
                boolean plausible = (html.contains("/search") && (html.contains("name=\"q\"") || html.contains("one_result")))
                        || html.contains("결과가 없습니다");
                if (!plausible) throw new IOException("BTDig 搜索结果格式无法识别");
                if (html.contains("one_result") && rows.isEmpty() && !html.contains("결과가 없습니다")) {
                    throw new IOException("BTDig 搜索结果格式无法识别");
                }
                return rows;
            } catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                last = failure;
                if (attempt == 0) {
                    try {
                        Thread.sleep(1200L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new java.io.InterruptedIOException("已取消");
                    }
                }
            }
        }
        throw last != null ? last : new IOException("BTDig 未返回可用结果");
    }

    static List<SearchCore.Result> parse(String html, String sourceUrl) {
        Document doc = Jsoup.parse(html, sourceUrl);
        Elements items = doc.select("div.one_result");
        Map<String, SearchCore.Result> unique = new LinkedHashMap<>();
        for (Element item : items) {
            Element magnet = item.selectFirst("div.torrent_magnet a[href^=magnet:?]");
            if (magnet == null) continue;
            String link = magnet.attr("href").replace("&amp;", "&");
            Matcher m = HEX40.matcher(link);
            if (!m.find()) continue;
            String hash = m.group().toLowerCase(java.util.Locale.ROOT);
            Element name = item.selectFirst("div.torrent_name a");
            String title = name == null ? "" : name.text().trim();
            if (title.isEmpty()) {
                Element dn = item.selectFirst("div.torrent_excerpt");
                title = dn == null ? "" : dn.text().trim().split("\\s{2,}")[0];
            }
            if (title.isEmpty()) title = hash;
            String detail = name == null ? sourceUrl : name.absUrl("href");
            SearchCore.Result row;
            try {
                row = new SearchCore.Result(title, link, detail, LABEL,
                    "BTDig 公开 DHT 索引 · 未测做种状态");
            } catch (IllegalArgumentException bad) {
                row = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title),
                    detail, LABEL, "BTDig 公开 DHT 索引 · 未测做种状态");
            }
            String size = text(item, "span.torrent_size");
            long bytes = parseSize(size);
            if (bytes > 0) row.sizeBytes = bytes;
            String files = text(item, "span.torrent_files");
            if (DIGITS.matcher(files).matches()) {
                String note = row.note + " · 站点报告 " + files + " 个文件";
                row.note = note;
            }
            unique.putIfAbsent("urn:btih:" + hash, row);
        }
        return new ArrayList<>(unique.values());
    }

    private static String text(Element item, String selector) {
        Element e = item.selectFirst(selector);
        return e == null ? "" : e.text().trim();
    }

    /** Parses site-reported sizes such as "181.26 GB", "806.00 MB", "78" (bytes). */
    static long parseSize(String raw) {
        if (raw == null || raw.trim().isEmpty()) return -1;
        String s = raw.trim().replace("\u00a0", " ").replace(",", "");
        Matcher m = SIZE_PATTERN.matcher(s);
        if (!m.find()) return -1;
        double value;
        try { value = Double.parseDouble(m.group(1)); } catch (NumberFormatException e) { return -1; }
        String unit = m.group(2) == null ? "B" : m.group(2).toUpperCase(java.util.Locale.ROOT);
        long factor;
        switch (unit) {
            case "KB": factor = 1024L; break;
            case "MB": factor = 1024L * 1024L; break;
            case "GB": factor = 1024L * 1024L * 1024L; break;
            case "TB": factor = 1024L * 1024L * 1024L * 1024L; break;
            default: factor = 1L;
        }
        long result = (long) (value * factor);
        return result > 0 ? result : -1;
    }
}
