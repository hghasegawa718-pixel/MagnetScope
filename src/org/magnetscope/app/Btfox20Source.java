package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** btfox20.vip: POST / wd=<q> results link to /info/<id> pages with real BTIH magnets. */
public final class Btfox20Source implements SearchCore.Source {
    private static final String ORIGIN = "https://btfox20.vip";
    private static final String LABEL = "btfox";
    private static final Pattern INFO_CARD = Pattern.compile("(?is)<a[^>]*href=\"(/info/[A-Za-z0-9]+)\"[^>]*>(.*?)</a>");
    private static final Pattern HTML_TAG = Pattern.compile("(?is)<[^>]+>");
    private static final Pattern DETAIL_MAGNET = Pattern.compile("(?i)magnet:\\?xt=urn:btih:([a-f0-9]{40})[^\"'<>\\s]*");
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    public Btfox20Source() { this(SearchCore::get); }
    public Btfox20Source(Fetcher fetcher) { this.fetcher = fetcher; }

    private static String b64(String s) {
        final String T = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < b.length; i += 3) {
            int v = (b[i] & 0xFF) << 16;
            if (i + 1 < b.length) v |= (b[i + 1] & 0xFF) << 8;
            if (i + 2 < b.length) v |= b[i + 2] & 0xFF;
            out.append(T.charAt((v >> 18) & 63)).append(T.charAt((v >> 12) & 63));
            out.append(i + 1 < b.length ? T.charAt((v >> 6) & 63) : '=');
            out.append(i + 2 < b.length ? T.charAt(v & 63) : '=');
        }
        return out.toString();
    }

    @Override public String id() { return "btfox20"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String b64 = b64(query.trim()).replace("+", "%2B").replace("/", "%2F");
        String searchUrl = ORIGIN + "/s?wd=" + b64 + "&sort=rele&page=1";
        String html = new String(fetcher.get(searchUrl), StandardCharsets.UTF_8);
        LinkedHashMap<String, String> links = new LinkedHashMap<>();
        Matcher card = INFO_CARD.matcher(html);
        while (card.find()) {
            String title = HTML_TAG.matcher(card.group(2)).replaceAll("").trim();
            if (title.isEmpty()) title = LABEL;
            links.putIfAbsent(card.group(1), title);
        }
        List<SearchCore.Result> rows = new ArrayList<>();
        int used = 0;
        for (java.util.Map.Entry<String, String> e : links.entrySet()) {
            if (used >= 3) break;
            used++;
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            String detail = new String(fetcher.get(ORIGIN + e.getKey()), StandardCharsets.UTF_8);
            Matcher m = DETAIL_MAGNET.matcher(detail);
            if (!m.find()) continue;
            String magnet = m.group().replace("&amp;", "&");
            SearchCore.Result r;
            try { r = new SearchCore.Result(e.getValue(), magnet, ORIGIN + e.getKey(), LABEL,
                    "BTIH 来自 btfox20.vip 详情页 · 未测做种状态"); }
            catch (RuntimeException bad) { continue; }
            rows.add(r);
        }
        return rows;
    }
}
