package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Three separately analysed sites from the full 283-row sweep, each with its own verified contract. */
public final class VerifiedSweepSource implements SearchCore.Source {
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final String id, label, origin, note, path;
    private final boolean pageInPath, useNuxtData;
    private final Fetcher fetcher;

    private VerifiedSweepSource(String id, String label, String origin, String note, String path,
                                boolean pageInPath, boolean useNuxtData, Fetcher fetcher) {
        this.id=id; this.label=label; this.origin=origin; this.note=note; this.path=path;
        this.pageInPath=pageInPath; this.useNuxtData=useNuxtData; this.fetcher=fetcher;
    }

    public static VerifiedSweepSource ciligegeCom(Fetcher fetcher) {
        return new VerifiedSweepSource("ciligege-com", "CiLiGeGe（主域）", "https://ciligege.com",
            "BTIH、名称、大小与磁链来自 CiLiGeGe 搜索页内嵌数据 · 未测做种状态", "/search/", true, true, fetcher);
    }
    public static VerifiedSweepSource troveSearch(Fetcher fetcher) {
        return new VerifiedSweepSource("trovesearch", "Trove Search", "https://trovesearch.org",
            "BTIH 与磁链来自 Trove Search 结果正文 · 单页索引 · 未测做种状态", "/search?q=", false, false, fetcher);
    }
    public static VerifiedSweepSource tpb10(Fetcher fetcher) {
        return new VerifiedSweepSource("tpb10", "The Pirate Bay（10 镜像）", "https://thepiratebay10.info",
            "BTIH、大小与做种数来自镜像搜索页 · 未测做种状态", "/s/?q=", false, false, fetcher);
    }

    @Override public String id() { return id; }
    @Override public String label() { return label; }
    @Override public boolean supportsPagination() { return pageInPath; }

    String url(String query, int page) {
        if (pageInPath) return origin + path + SearchCore.encPathSegment(query.trim()) + "/" + page;
        return origin + path + SearchCore.enc(query.trim());
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (page > 1 && !pageInPath) return new ArrayList<>();
        String target = url(query, page);
        String html = new String(fetcher.get(target), StandardCharsets.UTF_8);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        if (useNuxtData) parseNuxt(html, target, rows);
        else if ("trovesearch".equals(id)) parseTrove(html, target, rows);
        else parseHtml(html, target, rows);
        return new ArrayList<>(rows.values());
    }
    private static final Pattern NUXT_SCRIPT = Pattern.compile("(?s)<script[^>]*id=\"__NUXT_DATA__\"[^>]*>(.*?)</script>");
    private static final Pattern QUOTED_HEX40 = Pattern.compile("\"([a-fA-F0-9]{40})\"");
    private static final Pattern QUOTED_MAGNET = Pattern.compile("\"(magnet:\\?xt=urn:btih:[^\"\\s]+)\"");
    private static final Pattern NUXT_RECORD = Pattern.compile("\"hash\":(\\d+),\"name\":(\\d+),\"size\":(\\d+),\"files\":(\\d+),\"addedAt\":(\\d+)");
    private static final Pattern TROVE_MAGNET = Pattern.compile("magnet:\\?xt=urn:btih:[a-fA-F0-9]{40}[^\"\\s]*");
    private static final Pattern TROVE_TITLE = Pattern.compile("\"title\":\"([^\"]{1,250})\"");
    private static final Pattern TROVE_SIZE = Pattern.compile("\"total_size_bytes\":(\\d+)");
    private static final Pattern TROVE_TIME = Pattern.compile("\"create_time\":(\\d+)");
    private static final Pattern TROVE_SEED = Pattern.compile("\"seed\":(\\d+)");
    private static final Pattern HTML_MAGNET = Pattern.compile("(?is)magnet:\\?xt=urn:btih:([a-fA-F0-9]{40})[^\"'<>\\s]*");
    private static final Pattern HTML_TITLE = Pattern.compile("(?is)title=\"([^\"]{4,220})\"");
    private static final Pattern HTML_ANCHOR = Pattern.compile("(?is)>([^<>]{6,220})</a>");
    private static final Pattern HTML_SIZE = Pattern.compile("(?i)(?<![a-z0-9])([0-9]+(?:\\.[0-9]+)?)[\\s\\u00a0]+([KMGT]i?B)(?![a-z0-9])");

    /**
     * Nuxt 3 __NUXT_DATA__ is a flat JSONArray of values where each item object holds integer slot indices.
     * Resolving slot indices directly against JSONArray recovers exact titles, byte sizes, and unix timestamps.
     */
    private void parseNuxt(String html, String url, LinkedHashMap<String,SearchCore.Result> rows) {
        Matcher payload = NUXT_SCRIPT.matcher(html);
        if (payload.find()) {
            String json = payload.group(1);
            try {
                org.json.JSONArray arr = new org.json.JSONArray(json);
                for (int idx = 0; idx < arr.length(); idx++) {
                    org.json.JSONObject obj = arr.optJSONObject(idx);
                    if (obj == null || !obj.has("hash") || !obj.has("name")) continue;
                    int hashRef = obj.optInt("hash", -1);
                    int nameRef = obj.optInt("name", -1);
                    int sizeRef = obj.optInt("size", -1);
                    int addedRef = obj.optInt("addedAt", -1);
                    int magRef = obj.optInt("magnet", -1);
                    if (hashRef < 0 || hashRef >= arr.length() || nameRef < 0 || nameRef >= arr.length()) continue;
                    String hash = arr.optString(hashRef, "").trim().toLowerCase(Locale.ROOT);
                    if (!SearchCore.isHex40(hash)) continue;
                    String title = org.jsoup.Jsoup.parse(arr.optString(nameRef, "")).text().trim();
                    if (title.isEmpty() || title.length() > 300) title = hash;
                    String magnet = (magRef >= 0 && magRef < arr.length()) ? arr.optString(magRef, "").trim() : "";
                    SearchCore.Result r;
                    try {
                        if (magnet.startsWith("magnet:?")) {
                            r = new SearchCore.Result(title, magnet, url, label, note);
                        } else {
                            r = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title), url, label, note);
                        }
                    } catch (IllegalArgumentException badMag) {
                        try {
                            r = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title), url, label, note);
                        } catch (IllegalArgumentException ignored) { continue; }
                    }
                    if (sizeRef >= 0 && sizeRef < arr.length()) {
                        Object rawSz = arr.opt(sizeRef);
                        if (rawSz instanceof Number) {
                            long b = ((Number) rawSz).longValue();
                            if (b > 0L) r.sizeBytes = b;
                        } else if (rawSz instanceof String) {
                            long parsed = SearchCore.parseSize((String) rawSz);
                            if (parsed > 0L) r.sizeBytes = parsed;
                        }
                    }
                    if (addedRef >= 0 && addedRef < arr.length()) {
                        long ts = arr.optLong(addedRef, -1L);
                        if (ts > 100_000_000L && ts < 100_000_000_000L) r.dateMs = ts * 1000L;
                        else if (ts >= 100_000_000_000L) r.dateMs = ts;
                    }
                    SearchCore.Result previous = rows.putIfAbsent(r.key, r);
                    if (previous != null) previous.merge(r);
                }
                if (!rows.isEmpty()) return;
            } catch (Exception fallbackToDom) { }
        }
        // Fallback: parse SSR .bt-card elements directly if __NUXT_DATA__ was absent or altered
        org.jsoup.nodes.Document doc = org.jsoup.Jsoup.parse(html, url);
        for (org.jsoup.nodes.Element card : doc.select(".bt-card")) {
            org.jsoup.nodes.Element magA = card.selectFirst("a[href^=magnet:?]");
            if (magA == null) continue;
            org.jsoup.nodes.Element h = card.selectFirst("h2, h3, .title, a[href*=/detail/]");
            String title = h == null ? "" : h.text().trim();
            try {
                SearchCore.Result r = new SearchCore.Result(title, magA.attr("href"), url, label, note);
                long sz = SearchCore.parseSize(card.text());
                if (sz > 0L) r.sizeBytes = sz;
                SearchCore.Result prev = rows.putIfAbsent(r.key, r);
                if (prev != null) prev.merge(r);
            } catch (IllegalArgumentException ignored) { }
        }
    }

    /** Quoted string literals in document order (the flat Nuxt array). */
    private static List<String> stringLiterals(String json) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < json.length()) {
            if (json.charAt(i) != '"') { i++; continue; }
            StringBuilder sb = new StringBuilder();
            i++;
            while (i < json.length()) {
                char c = json.charAt(i++);
                if (c == '\\' && i < json.length()) { sb.append(c).append(json.charAt(i++)); continue; }
                if (c == '"') break;
                sb.append(c);
            }
            out.add(sb.toString());
        }
        return out;
    }

    private static String unescape(String s) {
        return s.replace("\\\"", "\"").replace("\\\\", "\\").replace("\\n", "\n").replace("\\/", "/");
    }

    /** Trove embeds JSON records with escaped quotes and full metadata (keys may be alphabetical or title-first). */
    static void parseTroveRecordWindow(String d, String url, String label, String note, LinkedHashMap<String,SearchCore.Result> rows) {
        Matcher mag = TROVE_MAGNET.matcher(d);
        int prevObjEnd = 0;
        String[] recordStarts = {"{\"create_time\":", "{\"title\":", "{\"description\":"};
        while (mag.find()) {
            String magnet = mag.group().replace("&amp;", "&");
            int objStart = Math.max(prevObjEnd, mag.start() - 2400);
            int bestStart = -1;
            for (String marker : recordStarts) {
                int pos = d.lastIndexOf(marker, mag.start());
                if (pos >= prevObjEnd && pos > bestStart) bestStart = pos;
            }
            if (bestStart >= 0) objStart = bestStart;

            int objEnd = Math.min(d.length(), mag.end() + 1600);
            for (String marker : recordStarts) {
                int pos = d.indexOf(marker, mag.end());
                if (pos >= 0 && pos < objEnd) objEnd = pos;
            }
            int nextRes = d.indexOf("\"resource_url\":", mag.end());
            if (nextRes >= 0 && nextRes < objEnd) objEnd = nextRes;
            prevObjEnd = mag.end();

            String after = d.substring(mag.end(), objEnd);
            String before = d.substring(objStart, mag.start());

            String title = "";
            Matcher tmAfter = TROVE_TITLE.matcher(after);
            if (tmAfter.find()) {
                title = tmAfter.group(1);
            } else {
                Matcher tmBefore = TROVE_TITLE.matcher(before);
                while (tmBefore.find()) title = tmBefore.group(1);
            }
            if (title.isEmpty()) continue;

            SearchCore.Result r;
            try { r = new SearchCore.Result(title, magnet, url, label, note); }
            catch (RuntimeException invalidMagnet) { continue; }
            Matcher sm = TROVE_SIZE.matcher(after);
            if (sm.find()) {
                try { r.sizeBytes = Long.parseLong(sm.group(1)); } catch (NumberFormatException ignored) { }
            } else {
                Matcher smBefore = TROVE_SIZE.matcher(before);
                String szVal = null;
                while (smBefore.find()) szVal = smBefore.group(1);
                if (szVal != null) { try { r.sizeBytes = Long.parseLong(szVal); } catch (NumberFormatException ignored) { } }
            }
            Matcher cm = TROVE_TIME.matcher(after);
            if (cm.find()) {
                try { r.dateMs = Long.parseLong(cm.group(1)) * 1000L; } catch (NumberFormatException ignored) { }
            } else {
                Matcher cmBefore = TROVE_TIME.matcher(before);
                String tsVal = null;
                while (cmBefore.find()) tsVal = cmBefore.group(1);
                if (tsVal != null) { try { r.dateMs = Long.parseLong(tsVal) * 1000L; } catch (NumberFormatException ignored) { } }
            }
            Matcher seed = TROVE_SEED.matcher(after);
            if (seed.find()) {
                r.seeders = SearchCore.parseInt(seed.group(1));
            } else {
                Matcher seedBefore = TROVE_SEED.matcher(before);
                String seedVal = null;
                while (seedBefore.find()) seedVal = seedBefore.group(1);
                if (seedVal != null) r.seeders = SearchCore.parseInt(seedVal);
            }
            SearchCore.Result previous = rows.putIfAbsent(r.key, r);
            if (previous != null) previous.merge(r);
        }
    }

    private void parseTrove(String html, String url, LinkedHashMap<String,SearchCore.Result> rows) {
        parseTroveRecordWindow(html.replace("\\\"", "\""), url, label, note, rows);
    }

    private void parseHtml(String html, String url, LinkedHashMap<String,SearchCore.Result> rows) {
        org.jsoup.nodes.Document doc = org.jsoup.Jsoup.parse(html, url);
        for (org.jsoup.nodes.Element a : doc.select("a[href]")) {
            String href = a.attr("href").trim();
            if (href.length() < 12 || !href.regionMatches(true, 0, "magnet:?", 0, 8)) continue;
            org.jsoup.nodes.Element row = a.closest("tr, li, article, .detName, div");
            String title = "";
            if (row != null) {
                org.jsoup.nodes.Element tEl = row.selectFirst("a.detLink, td.vertTh + td a, .detName a, h2, h3, .title, a[href*=/torrent/], a[href*=/description]");
                if (tEl != null) title = tEl.text().trim();
            }
            if (title.isEmpty()) {
                String dn = MagnetToolkit.extractDisplayName(href);
                if (!dn.isEmpty()) title = dn;
            }
            SearchCore.Result r;
            try { r = new SearchCore.Result(title.isEmpty() ? label : title, href, url, label, note); }
            catch (RuntimeException invalidMagnet) { continue; }
            if (row != null) {
                String rowText = row.text();
                Matcher sm = HTML_SIZE.matcher(rowText);
                if (sm.find()) r.sizeBytes = SearchCore.parseSize(sm.group(1) + " " + sm.group(2));
                org.jsoup.select.Elements tds = row.select("td[align=right]");
                if (!tds.isEmpty()) {
                    int sd = SearchCore.parseInt(tds.get(0).text());
                    if (sd >= 0) r.seeders = sd;
                }
            }
            SearchCore.Result previous = rows.putIfAbsent(r.key, r);
            if (previous != null) previous.merge(r);
        }
        if (!rows.isEmpty()) return;
        Matcher m = HTML_MAGNET.matcher(html);
        while (m.find()) {
            String hash = m.group(1).toLowerCase(Locale.ROOT);
            String href = m.group();
            int start = Math.max(0, m.start() - 400);
            String ctx = html.substring(start, m.start());
            String title = "";
            Matcher tm = HTML_TITLE.matcher(ctx);
            while (tm.find()) title = tm.group(1).trim();
            if (title.isEmpty()) {
                Matcher am = HTML_ANCHOR.matcher(ctx);
                while (am.find()) title = am.group(1).trim();
            }
            if (title.isEmpty()) title = label + " " + hash.substring(0, 8);
            SearchCore.Result r;
            try { r = new SearchCore.Result(title, href.replace("&amp;", "&"), url, label, note); }
            catch (RuntimeException invalidMagnet) { continue; }
            Matcher sm = HTML_SIZE.matcher(ctx);
            if (sm.find()) r.sizeBytes = SearchCore.parseSize(sm.group(1) + " " + sm.group(2));
            SearchCore.Result previous = rows.putIfAbsent(r.key, r);
            if (previous != null) previous.merge(r);
        }
    }
}