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
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/** CLB/CLM search pages publish detail links; BTIH is on the detail page in a magnet link. */
public final class CiliFamilySource implements SearchCore.Source {
    interface Fetcher { byte[] get(String url) throws IOException; }
    private static final Pattern HASH = Pattern.compile("(?i)magnet:\\?xt=urn:btih:([a-fA-F0-9]{40})");
    private static final Pattern ATOB = Pattern.compile("window\\.atob\\([\"']([A-Za-z0-9+/=]+)[\"']\\)");
    private static final Pattern DATE = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})");
    private static final Pattern SIZE_VALUE = Pattern.compile("([0-9]+(?:[.,][0-9]+)?\\s*[A-Za-z]{1,3})");

    static String extractDetailHash(String body) {
        if (body == null || body.isEmpty()) return "";
        Matcher direct = HASH.matcher(body);
        if (direct.find()) return direct.group(1).toLowerCase(Locale.ROOT);
        Matcher atob = ATOB.matcher(body);
        while (atob.find()) {
            try {
                String raw = new String(B64.decode(atob.group(1)), StandardCharsets.UTF_8);
                String decoded;
                try {
                    decoded = SearchCore.decode(raw.replace("+", "%2B"));
                } catch (RuntimeException badPercent) {
                    decoded = raw;
                }
                Matcher inner = HASH.matcher(decoded);
                if (inner.find()) return inner.group(1).toLowerCase(Locale.ROOT);
            } catch (RuntimeException ignored) { }
        }
        return "";
    }

    private final String id, label, origin, kind;
    private final Fetcher fetcher;

    private CiliFamilySource(String id, String label, String origin, String kind, Fetcher fetcher) {
        this.id = id; this.label = label; this.origin = origin; this.kind = kind; this.fetcher = fetcher;
    }
    public static CiliFamilySource clb(Fetcher fetcher) {
        return new CiliFamilySource("clb12", "磁力宝(CLB)", "https://clb12.xyz", "clb", fetcher);
    }
    public static CiliFamilySource clm(Fetcher fetcher) {
        return new CiliFamilySource("clm41", "磁力猫(CLM)", "https://clm41.top", "clm", fetcher);
    }

    @Override public String id() { return id; }
    @Override public String label() { return label; }
    @Override public boolean supportsPagination() { return true; }

    static String b64url(String query) {
        return B64.urlEncodeNoPad(query.trim().getBytes(StandardCharsets.UTF_8));
    }

    String searchUrl(String query, int page) {
        String q = b64url(query);
        if ("clb".equals(kind)) return origin + "/s/" + q + "?sort=rel&page=" + page;
        return origin + "/search?word=" + q + "&sort=time&p=" + page;
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = searchUrl(query, page);
        Document doc = Jsoup.parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
        List<Ref> refs = parseSearch(doc, url);
        if (refs.isEmpty()) return new ArrayList<>();
        final int limit = Math.min(refs.size(), 8);
        List<ParallelFetch.Attempt<SearchCore.Result>> magnets = ParallelFetch.map(limit, 8, index -> {
            Ref ref = refs.get(index);
            String body = new String(fetcher.get(ref.detail), StandardCharsets.UTF_8);
            String hash = extractDetailHash(body);
            if (hash.isEmpty()) throw new IOException(label + " 详情页未给出磁链");
            String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(ref.title);
            SearchCore.Result r = new SearchCore.Result(ref.title, magnet, ref.detail, label,
                "BTIH 来自公开详情页，标题、大小与日期来自搜索页 · 未测做种状态");
            if (ref.size > 0) r.sizeBytes = ref.size;
            if (ref.date > 0) r.dateMs = ref.date;
            for (String fn : ref.files) r.addFileName(fn);
            return r;
        });
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (int i = 0; i < limit; i++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            ParallelFetch.Attempt<SearchCore.Result> attempt = magnets.get(i);
            if (attempt == null || attempt.value == null) continue;
            SearchCore.Result r = attempt.value;
            SearchCore.Result prev = rows.putIfAbsent(r.key, r);
            if (prev != null) prev.merge(r);
        }
        return new ArrayList<>(rows.values());
    }

    private List<Ref> parseSearch(Document doc, String requestUrl) {
        Elements items = "clb".equals(kind) ? doc.select(".search-item") : doc.select("#Search_list_wrapper li");
        List<Ref> out = new ArrayList<>();
        for (Element item : items) {
            if (Thread.currentThread().isInterrupted()) return out;
            Element a = "clb".equals(kind) ? item.selectFirst(".item-title a[href^=\"/detail/\"]")
                    : item.selectFirst("a[href^=\"/information/\"]");
            if (a == null) continue;
            String title = a.text().trim();
            if (title.isEmpty()) continue;
            Ref ref = new Ref(title, a.absUrl("href"));
            String info = item.text();
            String sizeText = "clb".equals(kind)
                    ? (item.selectFirst(".item-bar span:nth-child(3) b") == null ? "" : item.selectFirst(".item-bar span:nth-child(3) b").text())
                    : (item.selectFirst(".Search_list_info") == null ? "" : item.selectFirst(".Search_list_info").ownText());
            Matcher size = SIZE_VALUE.matcher(sizeText);
            if (size.find()) {
                String raw = size.group(1).replaceAll("(?i)([KMGT])b", "$1B");
                ref.size = SearchCore.parseSize(raw);
            }
            Matcher date = DATE.matcher(info);
            if (date.find()) {
                try { ref.date = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).parse(date.group(1)).getTime(); }
                catch (Exception ignored) { }
            }
            String fileText = "clb".equals(kind)
                    ? (item.selectFirst(".item-list") == null ? "" : item.selectFirst(".item-list").text())
                    : info;
            for (String name : fileText.split(";")) {
                String trimmed = name.trim();
                if (!trimmed.isEmpty() && trimmed.length() < 160) ref.files.add(trimmed);
            }
            out.add(ref);
            if (out.size() >= 8) break;
        }
        return out;
    }

    private static final class Ref {
        final String title, detail;
        final List<String> files = new ArrayList<>();
        long size = -1, date = -1;
        Ref(String title, String detail) { this.title = title; this.detail = detail; }
    }
}
