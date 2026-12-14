package org.magnetscope.app;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TorrentZeta searches LinuxTracker torrent pages.
 *
 * <p>0.1.977: this used to go exclusively through a public Google Custom Search widget
 * (cx {@code 000495191132523084442:xfmovb88toi}). That index stopped returning LinuxTracker
 * pages — the token call still succeeds, but {@code results} carries no 40-hex, so the source
 * threw "CSE 结果没有可识别的 BTIH；页面合同可能已变化" on every sweep.
 *
 * <p>LinuxTracker itself still serves a normal searchable index
 * ({@code index.php?page=torrents&search=…}) whose rows are
 * {@code <a class="torrent-name" href="/torrents/<40-hex>/">}. Querying it directly keeps the
 * same product intent without depending on somebody else's CSE, and the CSE path is kept as a
 * fallback for if that index ever comes back.
 */
public final class TorrentZetaSource implements SearchCore.Source {
    public interface Fetcher {
        byte[] get(String url, Map<String, String> headers) throws IOException;
    }

    private static final String LABEL = "TorrentZeta";
    private static final String CX = "000495191132523084442:xfmovb88toi";
    private static final String CSE_JS = "https://cse.google.com/cse.js?cx=" + CX;
    private static final String GS_L = "partner-generic.3...635.635.0.675.1.1.0.0.0.0.0.0..0.0.csems%2Cnrl%3D10...0.....34.partner-generic..1.0.0.";
    private static final Pattern BTIH = Pattern.compile("(?i)\\b[a-f0-9]{40}\\b");
    private static final Pattern TOKEN = Pattern.compile("\"cse_token\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern CSELIB = Pattern.compile("\"cselibVersion\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern FEXP = Pattern.compile("\"fexp\"\\s*:\\s*\\[([^\\]]+)\\]");
    private static final Pattern MONTH_DATE = Pattern.compile("([A-Z][a-z]{2})\\s+(\\d{1,2}),\\s+(\\d{4})");
    private static final Pattern RELATIVE_DAYS = Pattern.compile("(?i)(\\d+)\\s+days?\\s+ago");

    private final Fetcher fetcher;

    public TorrentZetaSource() { this(TorrentZetaSource::defaultFetch); }
    /** The Google CSE token and result calls are fast through the solved bridge
     *  but outlive the device watchdog on the handset's direct link. */
    public static TorrentZetaSource withBridge(String bridge) {
        return new TorrentZetaSource((url, headers) -> SolverBridge.getNoDns(bridge, url, 9000));
    }
    TorrentZetaSource(Fetcher fetcher) { this.fetcher = fetcher; }

    private static byte[] defaultFetch(String url, Map<String, String> headers) throws IOException {
        return SearchCore.getWithHeaders(url, headers);
    }

    @Override public String id() { return "torrentzeta"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new IOException("关键词不能为空");
        // Direct LinuxTracker first: it is the content this source is about, and it does not
        // depend on the dead CSE index. Fall back to the CSE path if the site is unreachable.
        try {
            List<SearchCore.Result> direct = searchLinuxTracker(q, page);
            if (!direct.isEmpty()) return direct;
        } catch (IOException directFailed) {
            if (SearchCore.isCancellation(directFailed)) throw new java.io.InterruptedIOException("已取消");
        }
        return searchViaCse(q, page);
    }

    /** LinuxTracker's own search page: one anchor per row, hash embedded in the detail path. */
    private static final Pattern LT_HREF = Pattern.compile("/torrents/([a-fA-F0-9]{40})/");
    private static final String LT_SEARCH = "https://linuxtracker.org/index.php?page=torrents&search=";

    static String linuxTrackerUrl(String query, int page) {
        return LT_SEARCH + SearchCore.enc(query) + "&category=0"
            + (page > 1 ? "&active=1&order=0&by=0&page=" + page : "");
    }

    List<SearchCore.Result> searchLinuxTracker(String q, int page) throws IOException {
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Accept-Language", "en-US,en;q=0.9");
        headers.put("Accept", "text/html,application/xhtml+xml");
        String url = linuxTrackerUrl(q, page);
        String body = new String(fetcher.get(url, headers), StandardCharsets.UTF_8);
        List<SearchCore.Result> rows = new ArrayList<SearchCore.Result>();
        for (org.jsoup.nodes.Element link : org.jsoup.Jsoup.parse(body, "https://linuxtracker.org/")
                .select("a.torrent-name[href]")) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Matcher m = LT_HREF.matcher(link.attr("href"));
            if (!m.find()) continue;
            String title = link.text().trim();
            if (title.isEmpty()) continue;
            String btih = m.group(1).toLowerCase(Locale.ROOT);
            SearchCore.Result row = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + btih + "&dn=" + SearchCore.enc(title),
                "https://linuxtracker.org/torrents/" + btih + "/", LABEL,
                "LinuxTracker 公开搜索页；BTIH 来自详情链接 · 未测做种状态");
            row.addFileName(title);
            org.jsoup.nodes.Element cell = link.parent();
            if (cell != null) {
                org.jsoup.nodes.Element meta = cell.selectFirst("span.torrent-mobile-meta");
                if (meta != null) {
                    long size = SearchCore.parseSize(meta.text());
                    if (size > 0) row.sizeBytes = size;
                }
            }
            rows.add(row);
        }
        if (rows.isEmpty()) throw new IOException("LinuxTracker 搜索页未给出 /torrents/<hash>/ 结果");
        return rows;
    }

    List<SearchCore.Result> searchViaCse(String q, int page) throws Exception {
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Accept-Language", "en-US,en;q=0.9");
        headers.put("Referer", "https://torrentzeta.com/");
        headers.put("Accept", "*/*");
        String js = new String(fetcher.get(CSE_JS, headers), StandardCharsets.UTF_8);
        String token = group(js, TOKEN, "cse_token");
        String cselib = group(js, CSELIB, "cselibVersion");
        String fexp = group(js, FEXP, "fexp").replace("\"", "").replace(" ", "");
        if (fexp.isEmpty()) throw new IOException("Google CSE 响应缺少 fexp");

        int start = (page - 1) * 10;
        StringBuilder url = new StringBuilder("https://cse.google.com/cse/element/v1?");
        url.append("rsz=filtered_cse&num=10&hl=en&source=gcsc");
        url.append("&cselibv=").append(SearchCore.enc(cselib));
        url.append("&cx=").append(SearchCore.enc(CX));
        url.append("&q=").append(SearchCore.enc(q));
        url.append("&safe=off&cse_tok=").append(SearchCore.enc(token));
        url.append("&sort=&exp=cc%2Csps&fexp=").append(SearchCore.enc(fexp));
        url.append("&oq=").append(SearchCore.enc(q));
        url.append("&gs_l=").append(GS_L);
        if (start > 0) url.append("&start=").append(start);
        url.append("&callback=google.search.cse.api1153&rurl=https%3A%2F%2Ftorrentzeta.com%2F");

        String body = new String(fetcher.get(url.toString(), headers), StandardCharsets.UTF_8);
        int first = body.indexOf('{');
        int last = body.lastIndexOf('}');
        if (first < 0 || last <= first) throw new IOException("Google CSE 未返回 JSON 正文：" + brief(body));
        JSONObject data = new JSONObject(body.substring(first, last + 1));
        JSONArray results = data.optJSONArray("results");
        if (results == null) throw new IOException("Google CSE 响应缺少 results：" + brief(body));

        List<SearchCore.Result> rows = new ArrayList<SearchCore.Result>();
        for (int i = 0; i < results.length(); i++) {
            JSONObject item = results.optJSONObject(i);
            if (item == null) continue;
            String pageUrl = item.optString("url", item.optString("unescapedUrl", ""));
            try { pageUrl = SearchCore.decode(pageUrl); } catch (IllegalArgumentException ignored) { }
            Matcher hash = BTIH.matcher(pageUrl);
            if (!hash.find()) continue;
            String title = item.optString("titleNoFormatting", stripTags(item.optString("title", "")));
            if (title.trim().isEmpty()) title = hash.group(0);
            String btih = hash.group(0).toLowerCase(Locale.ROOT);
            SearchCore.Result row = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + btih + "&dn=" + SearchCore.enc(title),
                pageUrl, LABEL,
                "Google CSE 索引；BTIH 来自 LinuxTracker 详情链接 · 未测做种状态");
            row.addFileName(title);
            row.dateMs = parseDate(item.optString("contentNoFormatting", ""));
            rows.add(row);
        }
        if (results.length() > 0 && rows.isEmpty())
            throw new IOException("CSE 结果没有可识别的 BTIH；页面合同可能已变化");
        return rows;
    }

    private static String group(String text, Pattern pattern, String name) throws IOException {
        Matcher matcher = pattern.matcher(text);
        if (!matcher.find()) throw new IOException("Google CSE 响应缺少 " + name + "：" + brief(text));
        return matcher.group(1);
    }

    private static String stripTags(String text) {
        return text == null ? "" : text.replaceAll("<[^>]+>", "")
            .replace("&quot;", "\"").replace("&amp;", "&").replace("&nbsp;", " ").trim();
    }

    private static String brief(String text) {
        if (text == null) return "";
        return text.length() > 180 ? text.substring(0, 180) : text;
    }

    static long parseDate(String content) {
        if (content == null) return -1;
        Matcher month = MONTH_DATE.matcher(content);
        if (month.find()) {
            try {
                SimpleDateFormat format = new SimpleDateFormat("MMM d, yyyy", Locale.US);
                format.setLenient(false);
                format.setTimeZone(TimeZone.getTimeZone("UTC"));
                Date date = format.parse(month.group(0));
                if (date != null) return date.getTime();
            } catch (Exception ignored) { }
        }
        Matcher relative = RELATIVE_DAYS.matcher(content);
        if (relative.find()) {
            try {
                long days = Long.parseLong(relative.group(1));
                return System.currentTimeMillis() - days * 24L * 60L * 60L * 1000L;
            } catch (NumberFormatException ignored) { }
        }
        return -1;
    }
}
