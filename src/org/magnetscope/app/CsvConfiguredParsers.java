package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.json.JSONArray;
import org.json.JSONObject;

/** Shared parsers for confirmed CSV sites whose result page already carries magnets. */
final class CsvConfiguredParsers {
    private static final Pattern HASH = Pattern.compile("(?i)^[a-f0-9]{40}$");
    private static final Pattern ANY_HASH = Pattern.compile("(?i)(?<![a-f0-9])[a-f0-9]{40}(?![a-f0-9])");
    private static final Pattern ZSKY_LINK = Pattern.compile("(?i)/hash/([a-f0-9]{40})\\.html");
    private static final Pattern DATA_MAGNET_BTIH = Pattern.compile("(?i)xt=urn:btih:([a-f0-9]{40})");
    private static final Pattern TORRENTSTORE_HREF = Pattern.compile("(?i).*\\d{6,}\\.html");
    private static final Pattern RINTOR_DETAIL_HREF = Pattern.compile("(?i)/\\d+-[^/]+\\.html(?:\\?.*)?$");
    private static final Pattern HASHDETAIL_HREF = Pattern.compile("(?i).*/(?:bt|information)/[a-f0-9]{40}");
    private static final Pattern HASHPATH_HREF = Pattern.compile("(?i)/(?:magnet/)?([a-f0-9]{40})(?:$|\\.html|\\?)");
    private static final Pattern FILE_PARAM_MAGNET = Pattern.compile("file=(magnet[^\"'&\\s]+)");
    private static final Pattern ENCODED_DATA_LINK = Pattern.compile("data-link=\"([A-Za-z0-9+/=_-]{40,})\"");
    private static final Pattern MAGNET_BTIH = Pattern.compile("(?i)magnet:\\?xt=urn:btih:([a-f0-9]{40})");
    private static final Pattern MAGNET_XT = Pattern.compile("(?i)magnet:\\?xt=(?:urn:)?([a-f0-9]{40})");
    private static final Pattern LEGACY_URN_MAGNET = Pattern.compile("(?i)magnet:\\?xt=urn:([a-f0-9]{40})");
    private static final Pattern BARE_HASH = Pattern.compile("(?i)(?:hash:\\s*|xt=urn:btih:)([a-f0-9]{40})");
    private static final Pattern INFO_HASH_TD = Pattern.compile("(?i)Info\\s*Hash:\\s*</td>\\s*<td>\\s*([a-f0-9]{40})");
    private static final java.util.Set<String> DIRECT_ADAPTERS = new java.util.HashSet<>(java.util.Arrays.asList(
        "magnet", "html", "zsky", "hashpath", "dmhy", "json", "jsonmagnet", "btsearch"
    ));
    private static final java.util.Set<String> DETAIL_KINDS = new java.util.HashSet<>(java.util.Arrays.asList(
        "sharkibox", "xxxclub", "ultradox", "selezen", "rintor", "magnetq", "torrenttop",
        "apache", "some274", "torrenttip", "btfox", "ytsmirror", "pornotorrent", "ebb",
        "torrentstore", "hashdetail", "wpdetail", "blueroms", "hashpath", "torrentdetail"
    ));
    private CsvConfiguredParsers() {}

    /** True only when CsvSiteRegistry.RegisteredSource + CsvConfiguredParsers actually implement this adapter. */
    static boolean isSupportedAdapter(String adapter) {
        if (adapter == null) return false;
        String a = adapter.trim();
        if (DIRECT_ADAPTERS.contains(a)) return true;
        if (a.startsWith("detail:")) return DETAIL_KINDS.contains(a.substring(7));
        if (a.startsWith("postdetail:")) return DETAIL_KINDS.contains(a.substring(11));
        return false;
    }

    static List<SearchCore.Result> magnet(String body, String url, String label) throws IOException {
        return SearchCore.parseMagnetPage(body, url, label, false);
    }

    /**
     * btsearch.top streams one JSON record per SSE line, e.g.
     * {@code data: {"source":"…","engine_id":"piratebay","name":"Dune Part Two (2024) …","size":2968337547,
     * "seeds":1751,"leech":548,"epoch":"1712378383","download_url":"magnet:?xt=urn:btih:…"}}.
     *
     * <p>The generic {@link SearchCore#parseMagnetPage} cannot read this: it walks {@code a[href]} anchors,
     * and there are none — the magnet lives in a JSON field. That mismatch is why the source reported
     * "未取得可识别磁链" in R265 while the same URL measured 200 / 71,879 B / 100 magnets at the bridge.
     */
    static List<SearchCore.Result> btsearch(String body, String url, String label) throws IOException {
        LinkedHashMap<String, SearchCore.Result> out = new LinkedHashMap<>();
        for (String line : body.split("\n")) {
            String s = line.trim();
            if (!s.startsWith("data:")) continue;
            String json = s.substring(5).trim();
            if (!json.startsWith("{")) continue;
            try {
                org.json.JSONObject row = new org.json.JSONObject(json);
                String magnet = row.optString("download_url", "");
                if (magnet.length() < 12 || !magnet.regionMatches(true, 0, "magnet:?", 0, 8)) continue;
                String name = row.optString("name", "").trim();
                if (name.isEmpty()) name = magnet;
                SearchCore.Result result = new SearchCore.Result(name, magnet, url, label,
                    "btsearch SSE 记录 · 做种数由站点报告");
                long size = row.optLong("size", -1L);
                if (size > 0L) result.sizeBytes = size;
                int seeds = row.optInt("seeds", -1);
                if (seeds >= 0) result.seeders = seeds;
                long epoch = row.optLong("epoch", -1L);
                if (epoch > 0L) result.dateMs = epoch * 1000L;
                out.putIfAbsent(result.key, result);
            } catch (Exception ignored) {
                // a partial line, the trailing "event: success" block, or a malformed record:
                // android.jar declares JSONException extends Exception while json-20240303.jar
                // declares it extends RuntimeException, so catching Exception covers both without
                // the unreachable-catch error a multi-catch would raise.
            }
        }
        if (out.isEmpty()) throw new IOException("btsearch 未返回可用记录");
        return new ArrayList<>(out.values());
    }

    /** zSky-family boards: /hash/<btih>.html links; the card heading is the release title. */
    static List<SearchCore.Result> zsky(String body, String url, String label) throws IOException {
        Document doc = Jsoup.parse(body, url);
        LinkedHashMap<String, SearchCore.Result> out = new LinkedHashMap<>();
        for (Element a : doc.select("a[href*=/hash/]")) {
            Matcher m = ZSKY_LINK.matcher(a.attr("href"));
            if (!m.find()) continue;
            String hash = m.group(1).toLowerCase(Locale.ROOT);
            if (isAllSameHex(hash)) continue;
            String title = "";
            Element card = a.closest("article, .resource, .search-item, li, tr");
            if (card == null) card = a.parent();
            if (card != null) {
                Element heading = card.selectFirst("h2, h3, .resource-title, .title");
                if (heading != null) title = heading.text();
                if (title.isEmpty()) title = a.text();
            }
            if (title.isEmpty()) title = a.text();
            if (title.isEmpty()) title = hash;
            SearchCore.Result r = add(out, title, hash, url, label);
            if (r != null && card != null && r.sizeBytes < 0) {
                for (Element metaEl : card.select(".resource-meta span, .zsky-result-meta span, .sbar span, small, span")) {
                    long sz = SearchCore.parseSize(metaEl.text().trim());
                    if (sz > 0L) { r.sizeBytes = sz; break; }
                }
                if (r.sizeBytes < 0) {
                    long sz = SearchCore.parseSize(card.text());
                    if (sz > 0L) r.sizeBytes = sz;
                }
            }
        }
        if (out.isEmpty()) {
            if (body != null && (body.contains("共 0 条") || body.contains("共0条") || body.contains("没有找到"))) {
                return new ArrayList<>();
            }
            throw new IOException("zSky 页面未取得 /hash/ 详情链接");
        }
        return new ArrayList<>(out.values());
    }

    /** Boards that publish <a data-magnet="magnet:?..."> beside the release title. */
    static List<SearchCore.Result> dataMagnet(String body, String url, String label) throws IOException {
        Document doc = Jsoup.parse(body, url);
        LinkedHashMap<String, SearchCore.Result> out = new LinkedHashMap<>();
        for (Element a : doc.select("[data-magnet]")) {
            String magnet = a.attr("data-magnet");
            Matcher m = DATA_MAGNET_BTIH.matcher(magnet);
            if (!m.find()) continue;
            String hash = m.group(1).toLowerCase(Locale.ROOT);
            if (isAllSameHex(hash)) continue;
            String title = "";
            Element row = a.closest("tr, li, .topic, .resource, div");
            if (row != null) {
                Element named = row.selectFirst("a[title], .topic-title, .title, h2, h3");
                if (named != null) title = named.hasAttr("title") ? named.attr("title") : named.text();
            }
            if (title.isEmpty()) title = a.text();
            SearchCore.Result r = add(out, title, hash, url, label);
            if (r != null && row != null) {
                for (Element td : row.select("td")) {
                    String t = td.text().trim();
                    if (r.sizeBytes < 0) {
                        long sz = SearchCore.parseSize(t);
                        if (sz > 0L) { r.sizeBytes = sz; continue; }
                    }
                    if (r.dateMs < 0 && t.length() >= 8 && t.indexOf('/') > 0) {
                        long dm = SearchCore.parseDateSlash(t.split("\\s+")[0]);
                        if (dm > 0L) r.dateMs = dm;
                    }
                }
            }
        }
        if (out.isEmpty()) {
            if (body != null && (body.contains("沒有找到") || body.contains("没有找到"))) {
                return new ArrayList<>();
            }
            throw new IOException("页面未取得 data-magnet 磁链");
        }
        return new ArrayList<>(out.values());
    }

    private static boolean isAllSameHex(String h) {
        if (h == null || h.isEmpty()) return true;
        char c0 = Character.toLowerCase(h.charAt(0));
        for (int i = 1; i < h.length(); i++) {
            if (Character.toLowerCase(h.charAt(i)) != c0) return false;
        }
        return true;
    }

    /** Public JSON endpoints: one object per torrent, hash in info_hash/infohash/hash/btih. */
    static List<SearchCore.Result> json(String body, String url, String label) throws IOException {
        Object parsed;
        try {
            String trimmed = body.trim();
            parsed = trimmed.startsWith("[") ? new JSONArray(trimmed) : new JSONObject(trimmed);
        } catch (Exception e) { throw new IOException("响应不是可解析 JSON", e); }
        LinkedHashMap<String, SearchCore.Result> out = new LinkedHashMap<>();
        boolean[] sawZeroSentinel = {false};
        collect(parsed, out, url, label, "", 0, sawZeroSentinel);
        if (out.isEmpty()) {
            if (sawZeroSentinel[0]) return new ArrayList<>();
            if (parsed instanceof JSONArray && ((JSONArray) parsed).length() == 0) return new ArrayList<>();
            if (parsed instanceof JSONObject) {
                JSONObject ro = (JSONObject) parsed;
                JSONObject data = ro.optJSONObject("data");
                if ((data != null && (data.optInt("movie_count", -1) == 0 || (data.has("movie_count") && !data.has("movies"))))
                        || ro.optInt("total", -1) == 0 || ro.optInt("count", -1) == 0) {
                    return new ArrayList<>();
                }
                for (String arrKey : new String[]{"results", "data", "items", "torrents", "movies", "list"}) {
                    JSONArray arr = ro.optJSONArray(arrKey);
                    if (arr != null && arr.length() == 0) return new ArrayList<>();
                    if (data != null) {
                        JSONArray nested = data.optJSONArray(arrKey);
                        if (nested != null && nested.length() == 0) return new ArrayList<>();
                    }
                }
            }
            throw new IOException("JSON 响应未取得 BTIH 字段");
        }
        return new ArrayList<>(out.values());
    }

    /** JSON endpoint whose nested torrent objects publish full magnetUrl strings. */
    static List<SearchCore.Result> jsonMagnet(String body, String url, String label) throws IOException {
        Object parsed;
        try {
            String trimmed = body.trim();
            parsed = trimmed.startsWith("[") ? new JSONArray(trimmed) : new JSONObject(trimmed);
        } catch (Exception e) { throw new IOException("响应不是可解析 JSON", e); }
        LinkedHashMap<String, SearchCore.Result> out = new LinkedHashMap<>();
        collectMagnets(parsed, out, url, label, "", 0);
        if (out.isEmpty()) {
            if (parsed instanceof JSONArray && ((JSONArray) parsed).length() == 0) return new ArrayList<>();
            if (parsed instanceof JSONObject) {
                JSONObject ro = (JSONObject) parsed;
                if (ro.optInt("total", -1) == 0 || ro.optInt("count", -1) == 0) return new ArrayList<>();
                for (String arrKey : new String[]{"results", "data", "items", "torrents"}) {
                    JSONArray arr = ro.optJSONArray(arrKey);
                    if (arr != null && arr.length() == 0) return new ArrayList<>();
                }
            }
            throw new IOException("JSON 响应未取得 magnetUrl");
        }
        return new ArrayList<>(out.values());
    }

    private static void populateJsonMeta(JSONObject o, SearchCore.Result r) {
        if (o == null || r == null) return;
        if (r.sizeBytes < 0) {
            for (String sk : new String[]{"size_bytes", "sizeBytes", "fileSize", "filesize", "size", "length"}) {
                if (!o.has(sk)) continue;
                Object sv = o.opt(sk);
                if (sv instanceof Number) {
                    long b = ((Number) sv).longValue();
                    if (b > 0L) { r.sizeBytes = b; break; }
                } else if (sv instanceof String) {
                    String s = ((String) sv).trim();
                    if (s.matches("\\d+")) {
                        try { long b = Long.parseLong(s); if (b > 0L) { r.sizeBytes = b; break; } }
                        catch (NumberFormatException ignored) { }
                    } else {
                        long b = SearchCore.parseSize(s);
                        if (b > 0L) { r.sizeBytes = b; break; }
                    }
                }
            }
        }
        if (r.seeders < 0) {
            for (String sdk : new String[]{"seeders", "seeds", "seeder"}) {
                if (!o.has(sdk)) continue;
                int sd = SearchCore.parseInt(String.valueOf(o.opt(sdk)));
                if (sd >= 0) { r.seeders = sd; break; }
            }
        }
        if (r.dateMs < 0) {
            for (String dk : new String[]{"date_uploaded_unix", "added", "created_unix", "uploadDate", "upload_date", "created_at", "date"}) {
                if (!o.has(dk)) continue;
                Object dv = o.opt(dk);
                if (dv instanceof Number) {
                    long ts = ((Number) dv).longValue();
                    if (ts > 100_000_000L && ts < 100_000_000_000L) { r.dateMs = ts * 1000L; break; }
                    if (ts >= 100_000_000_000L) { r.dateMs = ts; break; }
                } else if (dv instanceof String) {
                    String ds = ((String) dv).trim();
                    if (ds.matches("\\d{9,10}")) {
                        r.dateMs = Long.parseLong(ds) * 1000L; break;
                    }
                    long iso = SearchCore.parseDateIsoTimestamp(ds);
                    if (iso > 0L) { r.dateMs = iso; break; }
                }
            }
        }
    }

    private static void collectMagnets(Object node, LinkedHashMap<String, SearchCore.Result> out,
                                       String url, String label, String parentTitle, int depth) {
        if (depth > 8) return;
        if (node instanceof JSONArray) {
            for (int i = 0; i < ((JSONArray) node).length(); i++)
                collectMagnets(((JSONArray) node).opt(i), out, url, label, parentTitle, depth + 1);
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject o = (JSONObject) node;
        String ownTitle = "";
        for (String k : new String[]{"fileName", "filename", "name", "title"}) {
            String v = o.optString(k, "");
            if (!v.trim().isEmpty()) { ownTitle = v.trim(); break; }
        }
        String context = ownTitle.isEmpty() ? parentTitle : ownTitle;
        String magnet = o.optString("magnetUrl", "").trim();
        if (magnet.length() >= 12 && magnet.regionMatches(true, 0, "magnet:?", 0, 8)) {
            try {
                String title = context.isEmpty() ? magnet : context;
                SearchCore.Result r = new SearchCore.Result(title, magnet, url, label, "JSON 接口磁链 · 未测做种状态");
                populateJsonMeta(o, r);
                SearchCore.Result prev = out.putIfAbsent(r.key, r);
                if (prev != null) prev.merge(r);
            } catch (IllegalArgumentException ignored) { }
        }
        Iterator<String> iter = o.keys();
        while (iter.hasNext()) {
            Object child = o.opt(iter.next());
            if (child instanceof JSONObject || child instanceof JSONArray)
                collectMagnets(child, out, url, label, context.isEmpty() ? parentTitle : context, depth + 1);
        }
    }

    private static void collect(Object node, LinkedHashMap<String, SearchCore.Result> out,
                                String url, String label, String parentTitle, int depth, boolean[] sawZeroSentinel) {
        if (depth > 8) return;
        if (node instanceof JSONArray) {
            for (int i = 0; i < ((JSONArray) node).length(); i++)
                collect(((JSONArray) node).opt(i), out, url, label, parentTitle, depth + 1, sawZeroSentinel);
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject o = (JSONObject) node;
        String ownTitle = "";
        for (String k : new String[]{"title_long", "name", "title", "filename", "file_name", "torrent_name", "release"}) {
            String v = o.optString(k, "");
            if (!v.trim().isEmpty()) { ownTitle = v.trim(); break; }
        }
        String contextTitle = ownTitle.isEmpty() ? parentTitle : ownTitle;
        String hash = "";
        String[] keys = {"info_hash", "infohash", "infoHash", "btih", "hash", "infohash_hex", "hash_hex"};
        for (String k : keys) {
            String v = o.optString(k, "");
            if (HASH.matcher(v).matches()) {
                if (isAllSameHex(v)) {
                    sawZeroSentinel[0] = true;
                } else {
                    hash = v.toLowerCase(Locale.ROOT);
                }
                break;
            }
        }
        if (!hash.isEmpty()) {
            String title = ownTitle;
            if (title.isEmpty() && !parentTitle.isEmpty()) {
                String qual = o.optString("quality", "").trim();
                String typ = o.optString("type", "").trim();
                if (!qual.isEmpty()) {
                    title = parentTitle + " [" + qual + (typ.isEmpty() ? "" : " " + typ) + "]";
                } else {
                    title = parentTitle;
                }
            }
            if (title.isEmpty()) title = hash;
            SearchCore.Result r = add(out, title, hash, url, label);
            populateJsonMeta(o, r);
        }
        Iterator<String> iter = o.keys();
        while (iter.hasNext()) {
            String k = iter.next();
            Object child = o.opt(k);
            if (child instanceof JSONObject || child instanceof JSONArray)
                collect(child, out, url, label, contextTitle, depth + 1, sawZeroSentinel);
        }
    }

    private static SearchCore.Result add(LinkedHashMap<String, SearchCore.Result> out, String title,
                            String hash, String url, String label) {
        String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title);
        SearchCore.Result r = new SearchCore.Result(title, magnet, url, label, "CSV 确认站 · 未测做种状态");
        SearchCore.Result prev = out.putIfAbsent(r.key, r);
        if (prev != null) { prev.merge(r); return prev; }
        return r;
    }


    /** A detail-page reference harvested from a result page. */
    static final class Ref {
        final String url, title;
        Ref(String url, String title) { this.url = url; this.title = title; }
    }

    /** Harvest detail links from the two confirmed card layouts. */
    static List<Ref> detailLinks(String kind, String body, String baseUrl) throws IOException {
        Document doc = Jsoup.parse(body, baseUrl);
        List<Ref> out = new ArrayList<>();
        if ("sharkibox".equals(kind)) {
            for (Element a : doc.select("a[href^=/detail/]")) {
                Element img = a.selectFirst("img[title]");
                String title = img == null ? a.text() : img.attr("title");
                if (title.trim().isEmpty()) title = a.text();
                if (title.trim().isEmpty()) continue;
                out.add(new Ref(abs(baseUrl, a.attr("href")), title.trim()));
            }
        } else if ("xxxclub".equals(kind)) {
            for (Element a : doc.select("a[href*=/torrents/details/]")) {
                String title = a.text().trim();
                if (title.isEmpty() && a.hasAttr("title")) title = a.attr("title").trim();
                if (title.isEmpty()) continue;
                out.add(new Ref(abs(baseUrl, a.attr("href")), title));
            }
        } else if ("ultradox".equals(kind)) {
            for (Element card : doc.select(".top__slider_div__item")) {
                Element a = card.selectFirst("a[href]");
                if (a == null) continue;
                Element img = card.selectFirst("img[title], img[alt]");
                String title = img == null ? a.text() : (img.hasAttr("title") ? img.attr("title") : img.attr("alt"));
                if (title.trim().isEmpty()) title = a.text();
                out.add(new Ref(abs(baseUrl, a.attr("href")), title.trim()));
            }
        } else if ("selezen".equals(kind)) {
            for (Element a : doc.select(".card-body a[href]")) {
                String title = a.text().trim();
                if (title.isEmpty()) continue;
                out.add(new Ref(abs(baseUrl, a.attr("href")), title));
            }
        } else if ("rintor".equals(kind)) {
            for (Element a : doc.select(".post .entry__title a[href]")) {
                String title = a.text().trim();
                if (title.isEmpty()) continue;
                out.add(new Ref(abs(baseUrl, a.attr("href")), title));
            }
            if (out.isEmpty()) {
                for (Element a : doc.select("a[href]")) {
                    String href = a.attr("href");
                    if (!RINTOR_DETAIL_HREF.matcher(href).find()) continue;
                    String title = a.text().trim();
                    if (title.isEmpty() && a.hasAttr("title")) title = a.attr("title").trim();
                    if (title.length() < 4) continue;
                    out.add(new Ref(abs(baseUrl, href), title.split("\\n", 2)[0].trim()));
                }
            }
        } else if ("magnetq".equals(kind)) {
            for (Element card : doc.select("article.result")) {
                Element a = card.selectFirst("a[href^=/download/]");
                Element title = card.selectFirst("h2");
                if (a == null || title == null) continue;
                out.add(new Ref(abs(baseUrl, a.attr("href")), title.text().trim()));
            }
        } else if ("torrenttop".equals(kind)) {
            for (Element card : doc.select(".topic-item")) {
                Element a = card.selectFirst("a[href^=/torrent/]");
                if (a == null) continue;
                String title = a.text().trim();
                if (title.isEmpty()) title = card.text().trim();
                if (title.isEmpty()) continue;
                out.add(new Ref(abs(baseUrl, a.attr("href")), title));
            }
        } else if ("apache".equals(kind)) {
            for (Element a : doc.select("a[href]")) {
                if (!a.attr("href").contains("baixar-torrent")) continue;
                String title = a.text().trim();
                if (title.isEmpty()) continue;
                out.add(new Ref(abs(baseUrl, a.attr("href")), title));
            }
        } else if ("some274".equals(kind) || "torrenttip".equals(kind)) {
            String prefix = "some274".equals(kind) ? "/v/" : "/t/";
            for (Element a : doc.select("a[href]")) {
                String href = a.attr("href");
                if (!href.startsWith(prefix) && !href.contains(prefix)) continue;
                String title = a.text().trim();
                if (title.isEmpty()) continue;
                out.add(new Ref(abs(baseUrl, a.attr("href")), title));
            }
        } else if ("btfox".equals(kind)) {
            for (Element a : doc.select("a[href^=/info/]")) {
                String title = a.text().trim();
                if (title.isEmpty() && a.hasAttr("title")) title = a.attr("title").trim();
                if (title.isEmpty()) continue;
                out.add(new Ref(abs(baseUrl, a.attr("href")), title));
            }
        } else if ("ytsmirror".equals(kind)) {
            for (Element a : doc.select("a[href]")) {
                String href = a.attr("href");
                if (!href.contains("/movie/") && !href.contains("/movies/")) continue;
                if (href.endsWith("#watch")) continue;
                String title = a.text().trim();
                if (title.length() < 4) continue;
                out.add(new Ref(abs(baseUrl, href), title.split("\\n", 2)[0].trim()));
            }
        } else if ("pornotorrent".equals(kind)) {
            // 0.1.1013: the site's result grid is <article class="cp-card"><a class="cp-card__link"
            // href="…"> — the old `h3 a[href]` selector matched nothing, so the source parsed zero
            // detail links and therefore reported zero magnets even once the page was rendered
            // properly. Keep the h3 form as a fallback for the older markup.
            for (Element a : doc.select("a.cp-card__link[href], h3 a[href]")) {
                String title = a.text().trim();
                if (title.isEmpty() && a.hasAttr("aria-label")) title = a.attr("aria-label").trim();
                if (title.isEmpty() && a.hasAttr("title")) title = a.attr("title").trim();
                if (title.length() < 4) continue;
                out.add(new Ref(abs(baseUrl, a.attr("href")), title));
            }
        } else if ("ebb".equals(kind)) {
            for (Element a : doc.select(".entry a[href]")) {
                String full = abs(baseUrl, a.attr("href"));
                if (!full.startsWith("http://ebb.la/") && !full.startsWith("https://ebb.la/")) continue;
                if (full.contains("/member/") || full.contains("/feed") || full.contains("/category/")
                        || full.contains("/tag/") || full.contains("/author/")) continue;
                String title = a.text().trim();
                if (title.isEmpty()) title = a.closest(".entry") == null ? "" : a.closest(".entry").text().trim();
                if (title.isEmpty()) continue;
                out.add(new Ref(full, title.split("\\n", 2)[0].trim()));
            }
        } else if ("torrentstore".equals(kind)) {
            for (Element a : doc.select("a[href]")) {
                String href = a.attr("href");
                if (!TORRENTSTORE_HREF.matcher(href).matches()) continue;
                String title = a.text().trim();
                if (title.isEmpty() && a.hasAttr("title")) title = a.attr("title").trim();
                if (title.isEmpty()) continue;
                out.add(new Ref(abs(baseUrl, href), title));
            }
        } else if ("hashdetail".equals(kind)) {
            for (Element a : doc.select("a[href]")) {
                String href = a.attr("href");
                if (!HASHDETAIL_HREF.matcher(href).matches()) continue;
                String title = a.text().trim();
                if (title.isEmpty() && a.hasAttr("title")) title = a.attr("title").trim();
                if (title.isEmpty()) continue;
                out.add(new Ref(abs(baseUrl, href), title));
            }
        } else if ("wpdetail".equals(kind)) {
            for (Element a : doc.select("h2 a[href], h3 a[href]")) {
                String title = a.text().trim();
                if (title.length() < 4) continue;
                out.add(new Ref(abs(baseUrl, a.attr("href")), title));
            }
        } else if ("blueroms".equals(kind)) {
            for (Element a : doc.select("a[href^=/download/]")) {
                Element card = a.closest(".card");
                String title = card == null ? "" : card.text().trim();
                int cut = title.indexOf("Platform:");
                if (cut > 0) title = title.substring(0, cut).trim();
                if (title.isEmpty()) title = a.text().trim();
                if (title.length() < 3) continue;
                out.add(new Ref(abs(baseUrl, a.attr("href")), title));
            }
        } else if ("hashpath".equals(kind)) {
            for (Element a : doc.select("a[href]")) {
                Matcher hm = HASHPATH_HREF.matcher(a.attr("href"));
                if (!hm.find() || isAllSameHex(hm.group(1))) continue;
                String title = a.text().trim();
                if (title.isEmpty() && a.hasAttr("title")) title = a.attr("title").trim();
                if (title.length() < 3) continue;
                out.add(new Ref(abs(baseUrl, a.attr("href")), title));
            }
            if (out.isEmpty()) {
                if (body != null && (body.contains("0 results") || body.contains("没有找到") || body.contains("未找到"))) {
                    return out;
                }
                throw new IOException("散列路径搜索页未取得详情链接");
            }
        } else if ("torrentdetail".equals(kind)) {
            for (Element a : doc.select("a[href^=/torrent/]")) {
                String title = a.text().trim();
                if (title.length() < 4) continue;
                out.add(new Ref(abs(baseUrl, a.attr("href")), title));
            }
            if (out.isEmpty()) {
                if (body != null && (body.contains("Ничего не найдено") || body.contains("0 раздач")
                        || body.contains("No torrents") || body.contains("Aucun résultat")
                        || body.contains("aucun résultat") || body.contains("0 torrent"))) {
                    return out;
                }
                throw new IOException("torrent 搜索页未取得详情链接");
            }
        } else throw new IOException("未知详情合同：" + kind);
        final boolean enforceSameDomain = "wpdetail".equals(kind) || "pornotorrent".equals(kind)
            || "ultradox".equals(kind) || "selezen".equals(kind) || "rintor".equals(kind)
            || "some274".equals(kind) || "torrenttip".equals(kind) || "torrentstore".equals(kind)
            || "apache".equals(kind);
        LinkedHashMap<String, Ref> dedup = new LinkedHashMap<>();
        for (Ref ref : out) {
            if (ref == null || !SearchCore.canFetchUrl(ref.url)) continue;
            if (enforceSameDomain && !sameRegistrableDomain(baseUrl, ref.url)
                    && !("torrenttip".equals(kind) && sameMirrorBrand(baseUrl, ref.url))) continue;
            Ref prev = dedup.get(ref.url);
            if (prev == null || (prev.title.isEmpty() && !ref.title.isEmpty())) {
                dedup.put(ref.url, ref);
            }
        }
        return new ArrayList<>(dedup.values());
    }

    /** Numeric mirrors such as torrentbam258.top -> torrentbam259.top keep the same brand. */
    static boolean sameMirrorBrand(String baseUrl, String candidateUrl) {
        if (baseUrl == null || candidateUrl == null) return false;
        try {
            String a = new java.net.URL(baseUrl).getHost().toLowerCase(Locale.ROOT);
            String b = new java.net.URL(candidateUrl).getHost().toLowerCase(Locale.ROOT);
            if (a.isEmpty() || b.isEmpty() || SearchCore.isBlockedHost(b)) return false;
            return a.replaceAll("[0-9]+", "").equals(b.replaceAll("[0-9]+", ""));
        } catch (Exception e) {
            return false;
        }
    }

    static boolean sameRegistrableDomain(String baseUrl, String candidateUrl) {
        if (baseUrl == null || candidateUrl == null) return false;
        try {
            String baseHost = new java.net.URL(baseUrl).getHost();
            String candHost = new java.net.URL(candidateUrl).getHost();
            if (baseHost == null || candHost == null || candHost.isEmpty() || SearchCore.isBlockedHost(candHost)) return false;
            return registrableRoot(baseHost).equals(registrableRoot(candHost));
        } catch (Exception e) {
            return false;
        }
    }

    private static String registrableRoot(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        while (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        String[] labels = h.split("\\.");
        if (labels.length <= 2) return h;
        String tld = labels[labels.length - 1];
        String sld = labels[labels.length - 2];
        boolean twoPartTld = (tld.length() == 2 && (sld.equals("com") || sld.equals("co") || sld.equals("org") || sld.equals("net")))
            || ("eu".equals(sld) && "org".equals(tld));
        int keep = twoPartTld ? 3 : 2;
        if (labels.length <= keep) return h;
        StringBuilder sb = new StringBuilder();
        for (int i = labels.length - keep; i < labels.length; i++) {
            if (sb.length() > 0) sb.append('.');
            sb.append(labels[i]);
        }
        return sb.toString();
    }

    /** Some torrent engines emit urn:<hash> and forget the btih URN type; repair only that exact form. */
    private static String repairLegacyUrnMagnet(String raw) {
        if (raw == null) return raw;
        Matcher m = LEGACY_URN_MAGNET.matcher(raw);
        if (!m.find()) return raw;
        return new StringBuilder(raw.length() + 5)
            .append(raw, 0, m.start())
            .append("magnet:?xt=urn:btih:")
            .append(m.group(1).toLowerCase(Locale.ROOT))
            .append(raw, m.end(), raw.length()).toString();
    }

    private static boolean isPublisherTorrentLink(String href) {
        return href != null && href.regionMatches(true, 0, "https://dc.filesbest.xyz/download/", 0, 34);
    }

    /** Attach a publisher .torrent link only when its page-to-result pairing is unambiguous. */
    private static void attachPublisherTorrentLinks(List<SearchCore.Result> rows, Document doc, String pageUrl) {
        if (rows == null || rows.isEmpty() || doc == null) return;
        Element scope = doc.selectFirst("main, article, #content, .content, .entry-content, .torrent-detail, .post, .download, .movie-info");
        if (scope == null) scope = doc;
        List<String> links = new ArrayList<>();
        for (Element a : scope.select("a[href]")) {
            String href = a.attr("href").trim();
            if (!isPublisherTorrentLink(href)) continue;
            String full = abs(pageUrl, href);
            if (!links.contains(full)) links.add(full);
        }
        if (links.isEmpty()) return;
        if (rows.size() == 1) {
            rows.get(0).torrentUrl = links.get(0);
        } else if (rows.size() == links.size()) {
            for (int i = 0; i < rows.size(); i++) rows.get(i).torrentUrl = links.get(i);
        }
    }

    private static String abs(String base, String href) {
        if (href.startsWith("http://")) {
            try {
                java.net.URL target = new java.net.URL(href);
                java.net.URL origin = new java.net.URL(base);
                if (target.getHost().equalsIgnoreCase(origin.getHost()) && "https".equals(origin.getProtocol()))
                    return "https://" + href.substring("http://".length());
            } catch (Exception ignored) { }
            return href;
        }
        if (href.startsWith("https://")) return href;
        try { return new java.net.URL(new java.net.URL(base), href).toString(); }
        catch (Exception e) { return href; }
    }

    private static final Pattern FULL_MAGNET_SCAN = Pattern.compile("(?i)magnet:\\?[^\\s\"'<>\\]\\)]+");

    /** Extract the first real BTIH and a readable title from one detail page. */
    static SearchCore.Result detailMagnet(String body, String url, String fallback) throws IOException {
        return detailMagnet(body, url, fallback, "CSV 详情确认站");
    }

    static SearchCore.Result detailMagnet(String body, String url, String fallback, String sourceLabel) throws IOException {
        List<SearchCore.Result> all = detailMagnets(body, url, fallback, sourceLabel);
        return all.get(0);
    }

    /**
     * Extract all valid magnets from a detail page (preserving original trackers and multi-resolution
     * variants on one movie page), preferring the main content container so header/sidebar ad magnets
     * cannot hijack and collapse distinct torrents.
     */
    static List<SearchCore.Result> detailMagnets(String body, String url, String fallback, String sourceLabel) throws IOException {
        String label = (sourceLabel == null || sourceLabel.trim().isEmpty()) ? "CSV 详情确认站" : sourceLabel.trim();
        String expanded = body == null ? "" : body;
        StringBuilder prepended = new StringBuilder();
        Matcher fileParam = FILE_PARAM_MAGNET.matcher(expanded);
        int fpCount = 0;
        while (fileParam.find() && fpCount++ < 20) {
            String decoded = fileParam.group(1);
            try {
                for (int i = 0; i < 3 && decoded.contains("%"); i++)
                    decoded = java.net.URLDecoder.decode(decoded, "UTF-8");
                if (decoded.regionMatches(true, 0, "magnet:", 0, 7)) prepended.append(decoded).append('\n');
            } catch (IllegalArgumentException ignored) { }
        }
        Matcher encoded = ENCODED_DATA_LINK.matcher(expanded);
        int encCount = 0;
        while (encoded.find() && encCount++ < 20) {
            try {
                String decoded = new String(B64.decode(encoded.group(1)), StandardCharsets.UTF_8);
                if (decoded.regionMatches(true, 0, "magnet:", 0, 7)) prepended.append(decoded).append('\n');
            } catch (IllegalArgumentException ignored) { }
        }
        if (prepended.length() > 0) expanded = prepended.append(expanded).toString();

        Document doc = Jsoup.parse(expanded, url);
        String baseTitle = fallback == null ? "" : fallback.trim();
        if (baseTitle.isEmpty()) {
            Element t = doc.selectFirst("h1, .torrent-title, .title");
            if (t != null) baseTitle = t.text().trim();
            if (baseTitle.isEmpty()) baseTitle = doc.title().replace(" - XXXClub", "").trim();
        }

        LinkedHashMap<String, SearchCore.Result> unique = new LinkedHashMap<>();
        // First scan main content area anchors to avoid header/footer/sidebar promotional magnets.
        Element mainScope = doc.selectFirst("main, article, #content, .content, .entry-content, .torrent-detail, .post, .download, .movie-info");
        if (mainScope != null) {
            collectDetailAnchors(mainScope, url, baseTitle, label, unique);
        }
        if (unique.isEmpty()) {
            collectDetailAnchors(doc, url, baseTitle, label, unique);
        }
        if (unique.isEmpty()) {
            Matcher full = FULL_MAGNET_SCAN.matcher(expanded);
            while (full.find() && unique.size() < 20) {
                String cand = full.group().replace("&amp;", "&");
                addDetailCandidate(unique, cand, baseTitle, url, label);
            }
        }
        if (unique.isEmpty()) {
            Matcher m = MAGNET_BTIH.matcher(expanded);
            boolean found = m.find();
            if (!found) { m = MAGNET_XT.matcher(expanded); found = m.find(); }
            if (!found) {
                Matcher bare = BARE_HASH.matcher(expanded);
                boolean bareFound = bare.find();
                if (!bareFound) { bare = INFO_HASH_TD.matcher(expanded); bareFound = bare.find(); }
                if (!bareFound) throw new IOException("详情页没有可识别磁链");
                String hash = bare.group(1).toLowerCase(Locale.ROOT);
                if (isAllSameHex(hash)) throw new IOException("详情页全零哈希无效");
                String title = baseTitle.isEmpty() ? hash : baseTitle;
                List<SearchCore.Result> bareRows = java.util.Collections.singletonList(new SearchCore.Result(
                    title, "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title),
                    url, label, "详情页散列规范化的磁链 · 未测做种状态"));
                attachPublisherTorrentLinks(bareRows, doc, url);
                return bareRows;
            }
            String hash = m.group(1).toLowerCase(Locale.ROOT);
            if (isAllSameHex(hash)) throw new IOException("详情页全零哈希无效");
            String title = baseTitle.isEmpty() ? hash : baseTitle;
            List<SearchCore.Result> urnRows = java.util.Collections.singletonList(new SearchCore.Result(
                title, "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title),
                url, label, "详情页磁链 · 未测做种状态"));
            attachPublisherTorrentLinks(urnRows, doc, url);
            return urnRows;
        }
        List<SearchCore.Result> collected = new ArrayList<>(unique.values());
        attachPublisherTorrentLinks(collected, doc, url);
        return collected;
    }

    private static void collectDetailAnchors(Element scope, String url, String baseTitle, String label,
                                             LinkedHashMap<String, SearchCore.Result> unique) {
        for (Element a : scope.select("a[href]")) {
            if (unique.size() >= 20) break;
            String href = a.attr("href").trim();
            if (href.length() < 12 || !href.regionMatches(true, 0, "magnet:?", 0, 8)) continue;
            // Skip obvious sidebar/recommended/related blocks when scanning whole document.
            if (a.closest("aside, nav, footer, .sidebar, .related, .recommended") != null) continue;
            String anchorTitle = a.attr("title").trim();
            String labelText = a.text().trim();
            String pickedTitle = baseTitle;
            if (!anchorTitle.isEmpty() && anchorTitle.length() > baseTitle.length() && !anchorTitle.toLowerCase(Locale.ROOT).contains("magnet")) {
                pickedTitle = anchorTitle;
            } else if (!baseTitle.isEmpty() && (labelText.contains("720p") || labelText.contains("1080p") || labelText.contains("2160p") || labelText.contains("4K"))
                    && !baseTitle.contains(labelText)) {
                pickedTitle = baseTitle + " [" + labelText + "]";
            }
            addDetailCandidate(unique, href, pickedTitle, url, label);
        }
    }

    private static void addDetailCandidate(LinkedHashMap<String, SearchCore.Result> unique, String rawMagnet,
                                           String fallbackTitle, String url, String label) {
        try {
            String norm = SearchCore.normalizeMagnet(repairLegacyUrnMagnet(rawMagnet));
            String title = fallbackTitle == null ? "" : fallbackTitle.trim();
            if (title.isEmpty()) {
                String hash = MagnetToolkit.extractInfoHash(norm);
                title = hash.isEmpty() ? norm : hash;
            }
            if (!norm.contains("&dn=") && !norm.startsWith("magnet:?dn=") && !title.isEmpty()) {
                norm = norm + "&dn=" + SearchCore.enc(title);
            }
            SearchCore.Result r = new SearchCore.Result(title, norm, url, label, "详情页磁链 · 未测做种状态");
            SearchCore.Result prev = unique.putIfAbsent(r.key, r);
            if (prev != null) prev.merge(r);
        } catch (IllegalArgumentException ignored) { }
    }

    static List<SearchCore.Result> parse(String kind, String body, String url, String label) throws IOException {
        if ("zsky".equals(kind)) return zsky(body, url, label);
        if ("hashpath".equals(kind)) {
            List<Ref> refs = detailLinks("hashpath", body, url);
            LinkedHashMap<String, SearchCore.Result> hp = new LinkedHashMap<String, SearchCore.Result>();
            for (Ref ref : refs) {
                Matcher hm = HASHPATH_HREF.matcher(ref.url);
                if (hm.find()) add(hp, ref.title, hm.group(1), url, label);
            }
            return new ArrayList<SearchCore.Result>(hp.values());
        }
        if ("btsearch".equals(kind)) return btsearch(body, url, label);
        if ("dmhy".equals(kind)) return dataMagnet(body, url, label);
        if ("json".equals(kind)) return json(body, url, label);
        if ("jsonmagnet".equals(kind)) return jsonMagnet(body, url, label);
        return magnet(body, url, label);
    }
}
