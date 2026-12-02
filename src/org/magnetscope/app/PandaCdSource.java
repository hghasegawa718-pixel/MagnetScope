package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;

/** PandaCD's public Torznab search publishes BTIH, size, seeders and a .torrent enclosure. */
public final class PandaCdSource implements SearchCore.Source {
    interface Fetcher { byte[] get(String url) throws IOException; }
    private static final String BASE = "https://pandacd.io";
    private static final String LABEL = "PandaCD";
    private static final Pattern HASH = Pattern.compile("[a-fA-F0-9]{40}");
    private static final int LIMIT = 100;
    private final Fetcher fetcher;
    private final Fetcher fallback;

    public PandaCdSource() { this(SearchCore::get, null); }
    PandaCdSource(Fetcher fetcher) { this(fetcher, null); }
    PandaCdSource(Fetcher fetcher, Fetcher fallback) {
        this.fetcher = fetcher;
        this.fallback = fallback;
    }

    /** Prefer the direct public Torznab endpoint; use the browser bridge only if direct fails. */
    public static PandaCdSource withFallback(Fetcher direct, Fetcher fallback) {
        return new PandaCdSource(direct, fallback);
    }

    @Override public String id() { return "pandacd"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    /** The public Torznab response carries offset/total; offset 100 starts a disjoint BTIH page. */
    static String searchUrl(String query, int page) {
        SearchCore.requirePage(page);
        int offset = (page - 1) * LIMIT;
        return BASE + "/api/torznab?t=search&q=" + SearchCore.enc(query) + "&limit=" + LIMIT + "&offset=" + offset;
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = searchUrl(query.trim(), page);
        String body;
        try {
            body = new String(fetcher.get(url), StandardCharsets.UTF_8);
        } catch (IOException directFailure) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            if (fallback == null) throw directFailure;
            body = new String(fallback.get(url), StandardCharsets.UTF_8);
        }
        return parse(body, url);
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (Element item : Jsoup.parse(body, requestUrl, Parser.xmlParser()).select("rss > channel > item")) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element enclosure = item.selectFirst("enclosure[url]");
            if (enclosure == null || !"application/x-bittorrent".equals(enclosure.attr("type"))) continue;
            String title = item.selectFirst("title") == null ? "" : item.selectFirst("title").text();
            String hash = "";
            long size = -1;
            int seeders = -1;
            for (Element attribute : item.select("torznab|attr")) {
                String name = attribute.attr("name");
                String value = attribute.attr("value");
                if (name.equals("infohash") && HASH.matcher(value).matches()) hash = value.toLowerCase(Locale.ROOT);
                else if (name.equals("size")) {
                    try { size = Long.parseLong(value); } catch (NumberFormatException ignored) { }
                } else if (name.equals("seeders")) seeders = SearchCore.parseInt(value);
            }
            if (hash.isEmpty() || title.isEmpty()) continue;
            String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title);
            Element link = item.selectFirst("link");
            String detail = link == null ? requestUrl : link.text();
            SearchCore.Result result = new SearchCore.Result(title, magnet, detail, LABEL,
                "公开 Torznab 目录给出 BTIH、大小与做种数；站点提供种子直链 · 未测做种状态");
            result.torrentUrl = enclosure.attr("url");
            result.sizeBytes = size;
            result.seeders = seeders;
            String date = item.selectFirst("pubDate") == null ? "" : item.selectFirst("pubDate").text();
            result.dateMs = SearchCore.parseDateRFC822(date);
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        if (rows.isEmpty() && body.contains("<item>")) throw new IOException("PandaCD 条目缺少公开 BTIH");
        return new ArrayList<>(rows.values());
    }
}