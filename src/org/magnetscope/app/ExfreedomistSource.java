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

/** search.exfreedomist.com: POST / with query+offset+d; BTIH on short-lived /magnet detail links. */
public final class ExfreedomistSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("S\\.:\\s*(\\d+)");
    private static final Pattern PAT_HOISTED_2 = Pattern.compile("magnet:\\?xt=urn:btih:[a-fA-F0-9]{40}");
    private static final String ORIGIN = "https://search.exfreedomist.com";
    private static final String LABEL = "ExFreedomist";
    private static final Pattern HASH = Pattern.compile("(?i)urn:btih:([a-f0-9]{40})");
    private static final Pattern DATE = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})");
    private static final Pattern SIZE = Pattern.compile("([0-9][0-9.,]*\\s*(?:[KMGTPE]i?B|B))(?![a-zA-Z0-9])", Pattern.CASE_INSENSITIVE);

    public interface Poster { byte[] post(String url, String body) throws IOException; }
    public interface Getter { byte[] get(String url) throws IOException; }
    interface PageFetcher { String get(String query, int page) throws IOException; }
    private final Poster poster;
    private final Getter getter;
    private final PageFetcher pageFetcher;
    public ExfreedomistSource() { this(SearchCore::post, SearchCore::get, null); }
    public ExfreedomistSource(Poster poster, Getter getter) { this(poster, getter, null); }
    private ExfreedomistSource(Poster poster, Getter getter, PageFetcher pageFetcher) {
        this.poster = poster; this.getter = getter; this.pageFetcher = pageFetcher;
    }
    public static ExfreedomistSource withBridge(String bridge) {
        return new ExfreedomistSource(SearchCore::post, SearchCore::get, (q, p) -> SolverBridge.getExfreedomistHits(bridge, q, p));
    }

    @Override public String id() { return "exfreedomist"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    static String formBody(String query, int page) {
        return "query=" + SearchCore.enc(query.trim()) + "&offset=" + ((page - 1) * 20) + "&order_by=d";
    }
    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (pageFetcher != null) {
            try {
                return parseCompact(pageFetcher.get(query.trim(), page));
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
                if (poster == null || getter == null) throw bridgeErr;
            }
        }
        String body = formBody(query, page);
        String html = new String(poster.post(ORIGIN + "/", body), StandardCharsets.UTF_8);
        if (SolverBridge.isChallenge(html)) throw new IOException("ExFreedomist 返回安全验证页");
        List<Ref> refs = parseSearch(html, ORIGIN + "/");
        if (refs.isEmpty()) {
            if (html.contains("Freedomist") || html.contains("exfreedomist") || html.contains("order_by")) {
                return new ArrayList<>();
            }
            throw new IOException("ExFreedomist 搜索页没有可解析条目");
        }
        int limit = Math.min(refs.size(), 8);
        List<ParallelFetch.Attempt<SearchCore.Result>> details = ParallelFetch.map(limit, 8, index -> {
            String detail = new String(getter.get(refs.get(index).detail), StandardCharsets.UTF_8);
            SearchCore.Result r = parseDetail(detail, refs.get(index));
            if (r == null) throw new IOException("ExFreedomist 详情页没有可用磁链");
            return r;
        });
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (int i = 0; i < limit; i++) {
            if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled()) throw new java.io.InterruptedIOException("已取消");
            if (details.get(i) == null || details.get(i).value == null) continue;
            SearchCore.Result r = details.get(i).value;
            SearchCore.Result prev = rows.putIfAbsent(r.key, r);
            if (prev != null) prev.merge(r);
        }
        if (rows.isEmpty()) throw new IOException("ExFreedomist 详情页没有可用真实 BTIH");
        return new ArrayList<>(rows.values());
    }

    static List<SearchCore.Result> parseCompact(String body) throws IOException {
        org.json.JSONObject root;
        try { root = new org.json.JSONObject(body); }
        catch (Exception bad) { throw new IOException("ExFreedomist 桥结果无法识别", bad); }
        org.json.JSONArray hits = root.optJSONArray("hits");
        if (hits == null) throw new IOException("ExFreedomist 桥结果缺少 hits");
        LinkedHashMap<String, SearchCore.Result> out = new LinkedHashMap<String, SearchCore.Result>();
        for (int i=0;i<hits.length();i++) {
            org.json.JSONObject item = hits.optJSONObject(i);
            if (item == null) continue;
            String h = item.optString("hash", "").trim();
            if (!h.matches("(?i)[0-9a-f]{40}") || SearchCore.isAllSameHex(h)) continue;
            String lowerHash = h.toLowerCase(Locale.ROOT);
            String title = item.optString("title", lowerHash);
            String details = item.optString("details", ORIGIN + "/");
            if (!SearchCore.canFetchUrl(details)) details = ORIGIN + "/";
            try {
                SearchCore.Result r = new SearchCore.Result(title,
                    "magnet:?xt=urn:btih:" + lowerHash + "&dn=" + SearchCore.enc(title),
                    details, LABEL,
                    "BTIH 来自 ExFreedomist 一次性详情磁链，标题来自搜索页 · 未测做种状态");
                long sz = SearchCore.parseSize(item.optString("size", ""));
                if (sz > 0) r.sizeBytes = sz;
                int sd = SearchCore.parseInt(item.optString("seeders", ""));
                if (sd >= 0) r.seeders = sd;
                String dt = item.optString("date", "");
                if (dt.length() >= 10) r.dateMs = SearchCore.parseDateIso(dt.substring(0, 10));
                SearchCore.Result prev = out.putIfAbsent(r.key, r);
                if (prev != null) prev.merge(r);
            } catch (IllegalArgumentException ignored) { }
        }
        return new ArrayList<SearchCore.Result>(out.values());
    }

    static List<Ref> parseSearch(String html, String requestUrl) {
        Document doc = Jsoup.parse(html, requestUrl);
        List<Ref> out = new ArrayList<>();
        for (Element link : doc.select("a.magnet[href^=/magnet?]")) {
            String title = link.text().trim();
            if (title.isEmpty()) continue;
            String href = link.attr("href").replace("&amp;", "&").trim();
            if (!href.startsWith("/magnet?")) continue;
            Ref ref = new Ref(title, ORIGIN + href);
            Element p = link.closest("p");
            String meta = p == null ? "" : p.text();
            Matcher size = SIZE.matcher(meta);
            if (size.find()) ref.size = SearchCore.parseSize(size.group());
            Matcher date = DATE.matcher(meta);
            if (date.find()) ref.date = SearchCore.parseDateIso(date.group(1));
            Matcher seeders = PAT_HOISTED_1.matcher(meta);
            if (seeders.find()) {
                int parsed = SearchCore.parseInt(seeders.group(1));
                if (parsed >= 0) ref.seeders = parsed;
            }
            out.add(ref);
        }
        return out;
    }

    static SearchCore.Result parseDetail(String html, Ref ref) {
        Document doc = Jsoup.parse(html);
        String magnet = null;
        for (Element a : doc.select("a[href]")) {
            if (a.attr("href").regionMatches(true, 0, "magnet:?xt=urn:btih:", 0, 19)) { magnet = a.attr("href"); break; }
        }
        if (magnet == null) {
            for (Element input : doc.select("input[value]")) {
                if (input.attr("value").contains("magnet:?")) { magnet = input.attr("value"); break; }
            }
        }
        if (magnet == null) {
            Element code = doc.selectFirst("code#magnet-link");
            if (code != null && code.text().contains("magnet:?")) magnet = code.text().trim();
        }
        if (magnet == null) {
            java.util.regex.Matcher inline = PAT_HOISTED_2.matcher(doc.text());
            if (inline.find()) magnet = inline.group();
        }
        if (magnet == null) return null;
        Matcher hash = HASH.matcher(magnet);
        if (!hash.find()) return null;
        SearchCore.Result r = new SearchCore.Result(ref.title,
            "magnet:?xt=urn:btih:" + hash.group(1).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(ref.title),
            ref.detail, LABEL, "BTIH 来自 ExFreedomist 一次性详情磁链，标题/大小/日期来自搜索页 · 未测做种状态");
        if (ref.size > 0) r.sizeBytes = ref.size;
        if (ref.date > 0) r.dateMs = ref.date;
        if (ref.seeders >= 0) r.seeders = ref.seeders;
        return r;
    }

    static final class Ref {
        final String title, detail;
        long size = -1, date = -1;
        int seeders = -1;
        Ref(String title, String detail) { this.title = title; this.detail = detail; }
    }
}
