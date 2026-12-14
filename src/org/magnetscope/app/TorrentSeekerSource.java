package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** S1053 torrentseeker.com: Google CSE meta search whose detail links publish BTIH. */
public final class TorrentSeekerSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("(?is)magnet:\\?xt=urn:btih:([^\"'<>\\s]+)");
    private static final Pattern PAT_HOISTED_2 = Pattern.compile("(?i)(?<![a-f0-9])[a-f0-9]{40}(?![a-f0-9])");
    private static final String ORIGIN = "https://torrentseeker.com";
    private static final String LABEL = "TorrentSeeker";
    private static final int LIMIT = 50;
    private static final int DETAIL_FETCH_LIMIT = 3;
    private static final Pattern LINK = Pattern.compile("(?is)<a class=\"gs-title\"[^>]*href=\"([^\"]+)\"");
    private static final Pattern HASH = Pattern.compile("(?i)(?<![a-f0-9])[a-f0-9]{40}(?![a-f0-9])");

    private final String solver;
    TorrentSeekerSource(String solver) { this.solver = solver; }
    @Override public String id() { return "torrentseeker"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    static boolean isPublicDetailUrl(String url) {
        if (url == null || !url.startsWith("https://")) return false;
        String host = "";
        try { host = new java.net.URL(url).getHost().toLowerCase(java.util.Locale.ROOT); }
        catch (java.net.MalformedURLException bad) { return false; }
        if (host.equals("thepiratebay.org") || host.endsWith(".thepiratebay.org"))
            return url.startsWith("https://thepiratebay.org/description.php?id=")
                || url.startsWith("https://www.thepiratebay.org/description.php?id=");
        return host.equals("1337x.st") || host.endsWith(".1337x.st")
            || host.equals("nyaa.si") || host.endsWith(".nyaa.si")
            || host.equals("eztvx.to") || host.endsWith(".eztvx.to")
            || host.equals("limetorrents.fun") || host.endsWith(".limetorrents.fun")
            || host.equals("torrentseeker.com") || host.endsWith(".torrentseeker.com");
    }

    static List<String> detailLinks(String html) {
        LinkedHashMap<String,String> links = new LinkedHashMap<String,String>();
        Matcher matcher = LINK.matcher(html == null ? "" : html);
        while (matcher.find() && links.size() < LIMIT) {
            String url = matcher.group(1).replace("http://", "https://").replace("&amp;", "&");
            if (!isPublicDetailUrl(url)) continue;
            links.put(url, url);
        }
        return new ArrayList<String>(links.keySet());
    }

    private static final Pattern DN_PARAM = Pattern.compile("(?i)(?:^|&|&amp;)dn=([^&\"'<>\\s]+)");
    private static final Pattern H1_TITLE = Pattern.compile("(?is)<div[^>]*id=\"title\"[^>]*>(.*?)</div>|<title[^>]*>(.*?)</title>");
    private static final Pattern TPB_DESC_ID = Pattern.compile("^https://(?:www\\.)?thepiratebay\\.org/description\\.php\\?id=(\\d+)(?:&.*)?$");

    static SearchCore.Result parseApiBayDetail(String jsonText, String pageUrl, String detailUrl) throws IOException {
        try {
            org.json.JSONObject obj = new org.json.JSONObject(jsonText);
            String hash = obj.optString("info_hash", "").trim();
            if (!hash.matches("(?i)[a-f0-9]{40}") || SearchCore.isAllSameHex(hash)) return null;
            String title = obj.optString("name", "").trim();
            if (title.isEmpty() || "File not found".equalsIgnoreCase(title)) return null;
            String lower = hash.toLowerCase(java.util.Locale.ROOT);
            SearchCore.Result r = buildResult(title,
                "magnet:?xt=urn:btih:" + lower + "&dn=" + SearchCore.enc(title), pageUrl, detailUrl);
            long size = obj.optLong("size", -1L);
            if (size > 0) r.sizeBytes = size;
            int seeds = obj.optInt("seeders", -1);
            if (seeds >= 0) r.seeders = seeds;
            long added = obj.optLong("added", -1L);
            if (added > 0 && added < 4_102_444_800L) r.dateMs = added * 1000L;
            return r;
        } catch (org.json.JSONException bad) {
            return null;
        }
    }

    private static String extractDetailTitle(String html, String magnetTail, String fallback) {
        if (magnetTail != null) {
            Matcher dn = DN_PARAM.matcher(magnetTail);
            if (dn.find()) {
                try {
                    String decoded = SearchCore.decode(dn.group(1)).replace('+', ' ').trim();
                    if (!decoded.isEmpty()) return decoded;
                } catch (RuntimeException ignored) { }
            }
        }
        if (html != null) {
            Matcher h = H1_TITLE.matcher(html);
            if (h.find()) {
                String raw = h.group(1) != null ? h.group(1) : h.group(2);
                if (raw != null) {
                    String clean = org.jsoup.Jsoup.parse(raw).text().replaceAll("\\s*\\(download torrent\\).*$", "").trim();
                    if (!clean.isEmpty() && !clean.equalsIgnoreCase("The Pirate Bay")) return clean;
                }
            }
        }
        return fallback;
    }

    private static SearchCore.Result buildResult(String title, String magnet, String pageUrl, String detailUrl) throws IOException {
        try { return new SearchCore.Result(title, magnet, pageUrl, LABEL,
                "BTIH 来自 TorrentSeeker CSE 指向的 " + detailUrl + " · 未测做种状态"); }
        catch (RuntimeException bad) { throw new IOException("TorrentSeeker 结果不可构造", bad); }
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<SearchCore.Result>();
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String pageUrl = ORIGIN + "/search.php?q=" + SearchCore.enc(q);
        byte[] pageBody = SolverBridge.getNoDns(solver, pageUrl, 15000);
        String html = new String(pageBody, StandardCharsets.UTF_8);
        List<String> urls = detailLinks(html);
        if (urls.isEmpty()) {
            for (String reader : new String[] { "https://r.jinaai.cn/", "https://r.jina.ai/" }) {
                try {
                    String viaReader = new String(SearchCore.readerGet(reader + pageUrl, java.util.Collections.<String,String>emptyMap()), StandardCharsets.UTF_8);
                    urls = detailLinks(viaReader);
                    if (!urls.isEmpty()) break;
                } catch (IOException ignored) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                }
            }
        }
        List<String> preferred = new ArrayList<String>();
        for (String candidate : urls) {
            if (candidate.contains("://1337x.st/") || candidate.contains(".1337x.st/")
                    || candidate.contains("://eztvx.to/") || candidate.contains(".eztvx.to/")) {
                continue;
            }
            preferred.add(candidate);
        }
        List<String> pool = preferred.isEmpty() ? urls : preferred;
        final List<String> detailUrls = pool.subList(0, Math.min(pool.size(), DETAIL_FETCH_LIMIT));
        if (detailUrls.isEmpty()) throw new IOException("TorrentSeeker CSE 未给出详情链接");
        final String referer = pageUrl;
        List<ParallelFetch.Attempt<SearchCore.Result>> attempts = ParallelFetch.map(detailUrls.size(), 4,
            new ParallelFetch.Work<SearchCore.Result>() {
                @Override public SearchCore.Result run(int index) throws IOException {
                    String detailUrl = detailUrls.get(index);
                    Matcher tpbId = TPB_DESC_ID.matcher(detailUrl);
                    if (tpbId.matches()) {
                        try {
                            byte[] apiBytes = SolverBridge.getNoDns(solver, "https://apibay.org/t.php?id=" + tpbId.group(1), 10000);
                            SearchCore.Result viaApi = parseApiBayDetail(new String(apiBytes, StandardCharsets.UTF_8), pageUrl, detailUrl);
                            if (viaApi != null) return viaApi;
                        } catch (IOException apiErr) {
                            if (SearchCore.isCancellation(apiErr)) throw new java.io.InterruptedIOException("已取消");
                        }
                    }
                    byte[] body = SolverBridge.getNoDns(solver, detailUrl, 7000);
                    String html = new String(body, StandardCharsets.UTF_8);
                    Matcher magnet = PAT_HOISTED_1.matcher(html);
                    if (!magnet.find()) {
                        Matcher bare = PAT_HOISTED_2.matcher(html);
                        if (!bare.find()) throw new IOException("详情页缺少 BTIH");
                        String fallback = LABEL + " " + bare.group(0).substring(0, 8);
                        return buildResult(extractDetailTitle(html, null, fallback),
                            "magnet:?xt=urn:btih:" + bare.group(0), pageUrl, detailUrl);
                    }
                    String rawGroup = magnet.group(1).replace("&amp;", "&");
                    String shortId = rawGroup.length() >= 8 ? rawGroup.substring(0, 8) : rawGroup;
                    String fallback = LABEL + " " + shortId;
                    return buildResult(extractDetailTitle(html, rawGroup, fallback),
                        "magnet:?xt=urn:btih:" + rawGroup, pageUrl, detailUrl);
                }
            });
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<String, SearchCore.Result>();
        for (ParallelFetch.Attempt<SearchCore.Result> attempt : attempts) {
            if (attempt.value == null) continue;
            SearchCore.Result previous = rows.putIfAbsent(attempt.value.key, attempt.value);
            if (previous != null) previous.merge(attempt.value);
        }
        if (rows.isEmpty()) throw new IOException("TorrentSeeker 详情页未给出有效 BTIH");
        return new ArrayList<SearchCore.Result>(rows.values());
    }
}
