package org.magnetscope.app;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/** Mole (avbase.org) server-renders full magnet links with trackers on its search page. */
public final class MoleHtmlSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("(?i)(?<![a-f0-9])[a-f0-9]{40}(?![a-f0-9])");
    public interface Fetcher { byte[] get(String url) throws IOException; }
    private static final Pattern HASH = Pattern.compile("(?i)^[a-f0-9]{40}$");
    private static final Pattern SIZE = Pattern.compile("(?i)(\\d+(?:\\.\\d+)?)\\s*(B|KiB|MiB|GiB|TiB|KB|MB|GB|TB)\\b");
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}");
    private final Fetcher fetcher;

    public MoleHtmlSource() { this(SearchCore::get); }
    MoleHtmlSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "mole"; }
    @Override public String label() { return "Mole（AVBase）"; }
    @Override public boolean supportsPagination() { return true; }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new IOException("关键词不能为空");
        String url = "https://avbase.org/?q=" + SearchCore.enc(q) + (page > 1 ? "&p=" + page : "");
        Document doc = Jsoup.parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
        Elements links = doc.select("a[href^=magnet:?xt=urn:btih:]");
        if (links.isEmpty()) return new ArrayList<SearchCore.Result>();
        List<SearchCore.Result> rows = new ArrayList<SearchCore.Result>();
        Set<String> seen = new LinkedHashSet<String>();
        for (Element link : links) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            String magnet = link.attr("href");
            Matcher hashMatch = PAT_HOISTED_1.matcher(magnet);
            if (!hashMatch.find()) continue;
            String hash = hashMatch.group().toLowerCase(Locale.ROOT);
            if (!HASH.matcher(hash).matches() || !seen.add(hash)) continue;
            String title = displayName(magnet, hash);
            String note = "BTIH 与 tracker 来自站点原始 magnet；大小与索引时间来自同一结果行 · 未测做种状态";
            SearchCore.Result result;
            try {
                result = new SearchCore.Result(title, magnet, url, label(), note);
            } catch (IllegalArgumentException bad) {
                result = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title), url, label(), note);
            }
            String context = contextText(link);
            Matcher size = SIZE.matcher(context);
            if (size.find()) result.sizeBytes = SearchCore.parseSize(size.group(1) + size.group(2));
            Matcher date = DATE.matcher(context);
            if (date.find()) result.dateMs = SearchCore.parseDateIso(date.group().substring(0, 10));
            rows.add(result);
        }
        return rows;
    }

    private static String displayName(String magnet, String hash) {
        int start = magnet.indexOf("&dn=");
        if (start < 0) return hash;
        start += 4;
        int end = magnet.indexOf('&', start);
        String value = end < 0 ? magnet.substring(start) : magnet.substring(start, end);
        try { value = URLDecoder.decode(value, "UTF-8"); }
        catch (Exception ignored) { }
        return value.trim().isEmpty() ? hash : value.trim();
    }

    private static String contextText(Element link) {
        Element node = link;
        for (int i = 0; i < 6 && node != null; i++) {
            String text = node.text();
            if (SIZE.matcher(text).find() && DATE.matcher(text).find()) return text;
            node = node.parent();
        }
        return link.text();
    }
}
