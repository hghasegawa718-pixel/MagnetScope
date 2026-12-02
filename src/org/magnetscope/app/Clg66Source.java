package org.magnetscope.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Ciligou/clg66: the /information/ slug is Base32 of the published 20-byte BTIH. */
public final class Clg66Source implements SearchCore.Source {
    public interface Fetcher { byte[] get(String url) throws IOException; }
    public interface Challenger { void solve(String url) throws IOException; }
    private static final String ORIGIN = "https://clg66.top";
    private static final Pattern ID = Pattern.compile("([a-z2-7]{32})");
    private static final Pattern SIZE = Pattern.compile("文件大小[:：]\\s*([0-9]+(?:[.,][0-9]+)?\\s*[A-Za-z]{1,3})");
    private static final Pattern DATE = Pattern.compile("创建时间[:：]\\s*(\\d{4}-\\d{2}-\\d{2})");
    private static final Map<String, String> COOKIES = new ConcurrentHashMap<String, String>();
    private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz234567";

    private final Fetcher fetcher;
    private final Challenger challenger;

    public Clg66Source() { this(Clg66Source::sessionGet, Clg66Source::solveChallenge); }
    Clg66Source(Fetcher fetcher) { this(fetcher, url -> { }); }
    Clg66Source(Fetcher fetcher, Challenger challenger) { this.fetcher = fetcher; this.challenger = challenger; }

    @Override public String id() { return "clg66"; }
    @Override public String label() { return "磁力狗（clg66）"; }
    @Override public boolean supportsPagination() { return true; }

    static String searchUrl(String query, int page) {
        String word = B64.urlEncodeNoPad(query.trim().getBytes(StandardCharsets.UTF_8));
        return ORIGIN + "/search?word=" + word + "&sort=time&p=" + page;
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = searchUrl(query, page);
        byte[] body = fetcher.get(url);
        String html = new String(body, StandardCharsets.UTF_8);
        if (html.contains("act=challenge")) {
            challenger.solve(url);
            html = new String(fetcher.get(url), StandardCharsets.UTF_8);
        }
        if (html.contains("keyword error")) throw new IOException("站点拒绝该关键词");
        Document doc = Jsoup.parse(html, url);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<String, SearchCore.Result>();
        for (Element item : doc.select("#Search_list_wrapper li")) {
            if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled()) throw new java.io.InterruptedIOException("已取消");
            Element a = item.selectFirst("a[href^=/information/]");
            if (a == null) continue;
            String href = a.attr("href");
            String slug = href.substring(href.lastIndexOf('/') + 1);
            Matcher id = ID.matcher(slug);
            if (!id.matches()) continue;
            String hash = base32Hex(slug);
            String title = a.text().trim();
            if (title.isEmpty()) title = hash;
            String detail = ORIGIN + "/information/" + slug;
            String magnet = "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title);
            SearchCore.Result r = new SearchCore.Result(title, magnet, detail, label(),
                "BTIH 由详情页 ID 的 Base32 直接解码，标题、大小与日期来自搜索页 · 未测做种状态");
            String info = item.text();
            Matcher size = SIZE.matcher(info);
            if (size.find()) r.sizeBytes = SearchCore.parseSize(size.group(1).replaceAll("(?i)([KMGT])b", "$1B"));
            Matcher date = DATE.matcher(info);
            if (date.find()) r.dateMs = SearchCore.parseDateIso(date.group(1));
            r.addFileName(title);
            SearchCore.Result prev = rows.putIfAbsent(r.key, r);
            if (prev != null) prev.merge(r);
        }
        return new ArrayList<SearchCore.Result>(rows.values());
    }

    static String base32Hex(String slug) {
        String value = slug.toLowerCase(Locale.ROOT);
        int bits = 0, count = 0;
        StringBuilder hex = new StringBuilder(40);
        for (int i = 0; i < value.length(); i++) {
            int digit = ALPHABET.indexOf(value.charAt(i));
            if (digit < 0) throw new IllegalArgumentException("非法 Base32 ID");
            bits = (bits << 5) | digit;
            count += 5;
            if (count >= 8) {
                count -= 8;
                hex.append(String.format(Locale.ROOT, "%02x", (bits >>> count) & 0xff));
            }
        }
        return hex.toString();
    }

    /** Isolated per-search cookie session so concurrent CSRF callers (e.g. EpubLibre, Btsow) never clobber each other. */
    static final class Session {
        private final Map<String, String> jar = new ConcurrentHashMap<>();
        byte[] get(String url) throws IOException { return requestWithJar(url, "GET", null, null, null, jar); }
        byte[] post(String url, String formBody) throws IOException {
            return requestWithJar(url, "POST", formBody, "application/x-www-form-urlencoded; charset=UTF-8", null, jar);
        }
        byte[] postJson(String url, String jsonBody, Map<String, String> headers) throws IOException {
            return requestWithJar(url, "POST", jsonBody, "application/json; charset=UTF-8", headers, jar);
        }
    }

    static Session newSession() { return new Session(); }

    /** Simple cookie-aware HTTPS GET/POST for the site's one-button challenge. */
    static byte[] request(String url, String method, String formBody) throws IOException {
        String ct = formBody != null ? "application/x-www-form-urlencoded; charset=UTF-8" : null;
        return requestWithJar(url, method, formBody, ct, null, COOKIES);
    }

    private static byte[] requestWithJar(String url, String method, String formBody, String contentType,
            Map<String, String> extraHeaders, Map<String, String> store) throws IOException {
        URL initialTarget = null;
        String curMethod = method;
        String curBody = formBody;
        for (int redirects = 0; redirects < 4; redirects++) {
            if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled()) throw new java.io.InterruptedIOException("已取消");
            URL target = new URL(url);
            if (!"https".equalsIgnoreCase(target.getProtocol()) || target.getUserInfo() != null
                    || SearchCore.isBlockedHost(target.getHost())) {
                throw new IOException("仅支持公开无凭据 HTTPS 地址");
            }
            SearchCore.verifyResolvedPublicAddresses(target.getHost());
            if (initialTarget == null) initialTarget = target;
            boolean sameOrig = SearchCore.sameOrigin(initialTarget, target);
            if (!sameOrig) {
                curMethod = "GET";
                curBody = null;
            }
            HttpURLConnection c = (HttpURLConnection) target.openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(9000);
            c.setInstanceFollowRedirects(false);
            c.setRequestMethod(curMethod);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36");
            c.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.8");
            c.setRequestProperty("Accept-Encoding", "gzip, deflate");
            if (sameOrig && extraHeaders != null) {
                for (Map.Entry<String, String> h : extraHeaders.entrySet()) {
                    if (h.getKey() != null && h.getValue() != null) c.setRequestProperty(h.getKey(), h.getValue());
                }
            }
            String cookie = cookiesFor(store, target.getHost());
            if (!cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
            if (curBody != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", contentType != null ? contentType : "application/x-www-form-urlencoded; charset=UTF-8");
            }
            SearchCore.trackConn(c);
            try {
                if (curBody != null) {
                    OutputStream out = c.getOutputStream();
                    try { out.write(curBody.getBytes(StandardCharsets.UTF_8)); } finally { out.close(); }
                }
                int code = c.getResponseCode();
                for (Map.Entry<String, List<String>> hdr : c.getHeaderFields().entrySet()) {
                    if (hdr.getKey() != null && hdr.getKey().equalsIgnoreCase("Set-Cookie")) {
                        rememberCookies(store, target.getHost(), hdr.getValue());
                    }
                }
                if (SearchCore.isRedirectStatus(code)) {
                    String location = c.getHeaderField("Location");
                    if (location == null) throw new IOException("重定向缺少地址");
                    if (code == 301 || code == 302 || code == 303) {
                        curMethod = "GET";
                        curBody = null;
                    }
                    url = SearchCore.resolveRedirectUrl(target, location);
                    continue;
                }
                if (code != 200) throw new IOException("HTTP " + code);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                InputStream in = c.getInputStream();
                try {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled()) throw new java.io.InterruptedIOException("已取消");
                        if (out.size() + n > SearchCore.MAX_BYTES) throw new IOException("响应超过 4 MiB");
                        out.write(buf, 0, n);
                    }
                } finally { in.close(); }
                return SearchCore.decompress(out.toByteArray(), c.getHeaderField("Content-Encoding"));
            } finally { SearchCore.untrackConn(c); c.disconnect(); }
        }
        throw new IOException("重定向次数过多");
    }

    static byte[] sessionGet(String url) throws IOException { return request(url, "GET", null); }
    /** Shared cookie-aware POST for other sites with session-bound CSRF tokens. */
    static byte[] sessionPost(String url, String formBody) throws IOException { return request(url, "POST", formBody); }
    static void solveChallenge(String url) throws IOException { request(url, "POST", "act=challenge"); }

    private static String cookiesFor(Map<String, String> store, String host) {
        String value = store.get(host.toLowerCase(Locale.ROOT));
        return value == null ? "" : value;
    }

    private static void rememberCookies(Map<String, String> store, String host, List<String> fresh) {
        if (fresh == null || fresh.isEmpty()) return;
        String key = host.toLowerCase(Locale.ROOT);
        store.compute(key, (k, existing) -> {
            Map<String, String> jar = new LinkedHashMap<String, String>();
            if (existing != null && !existing.isEmpty()) {
                for (String part : existing.split(";")) {
                    int eq = part.indexOf('=');
                    if (eq > 0) jar.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
                }
            }
            for (String line : fresh) {
                if (line == null) continue;
                String[] parts = line.split(";");
                int eq = parts[0].indexOf('=');
                if (eq > 0 && jar.size() < 32) jar.put(parts[0].substring(0, eq).trim(), parts[0].substring(eq + 1).trim());
            }
            StringBuilder out = new StringBuilder();
            for (Map.Entry<String, String> entry : jar.entrySet()) {
                if (out.length() > 0) out.append("; ");
                out.append(entry.getKey()).append('=').append(entry.getValue());
            }
            return out.toString();
        });
    }
}
