package org.magnetscope.app;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Magnet-Search public keyword API; page salt is bound to a session cookie. */
public final class MagnetSearchApiSource implements SearchCore.Source {
    public interface Fetcher { byte[] get(String url) throws IOException; }
    private static final Pattern SALT = Pattern.compile("var searchSalt = '([^']+)'");
    private static final Pattern BTIH = Pattern.compile("(?i)^[a-f0-9]{40}$");
    private static final Pattern READER_ROW = Pattern.compile(
        "(?s)\\[([^\\]]+)\\]\\(https://magnet-search\\.com/[^/\\s]+/([a-fA-F0-9]{40})"
        + "(?:\\s+\\\"([^\\\"]*)\\\")?\\)");
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36";
    private final String id, label, origin;
    private final Fetcher fetcher;
    private final boolean readerFirst;
    private volatile String cachedSalt;

    public MagnetSearchApiSource(String id, String label, String origin) {
        this(id, label, origin, sessionFetcher(origin), false);
    }
    MagnetSearchApiSource(String id, String label, String origin, Fetcher fetcher) {
        this(id, label, origin, fetcher, false);
    }
    private MagnetSearchApiSource(String id, String label, String origin, Fetcher fetcher, boolean readerFirst) {
        this.id = id; this.label = label; this.origin = origin; this.fetcher = fetcher;
        this.readerFirst = readerFirst;
    }
    public static MagnetSearchApiSource withReaderFirst(String id, String label, String origin, Fetcher fetcher) {
        return new MagnetSearchApiSource(id, label, origin, fetcher, true);
    }

    private static Fetcher sessionFetcher(final String origin) {
        final java.util.concurrent.atomic.AtomicReference<String> cookie = new java.util.concurrent.atomic.AtomicReference<>("");
        return new Fetcher() {
            @Override public byte[] get(String url) throws IOException {
                Response response = httpGet(url, cookie.get(), origin);
                if (response.cookie != null && !response.cookie.isEmpty()) cookie.set(response.cookie);
                return response.body;
            }
        };
    }

    @Override public String id() { return id; }
    @Override public String label() { return label; }
    @Override public boolean supportsPagination() { return true; }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new IOException("关键词不能为空");
        String encoded = SearchCore.enc(q);
        if (readerFirst) {
            List<SearchCore.Result> salvaged = fromReaderPage(q, page);
            if (!salvaged.isEmpty()) return salvaged;
        }
        JSONObject data = null;
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            String salt = salt(q, attempt > 0);
            long t = System.currentTimeMillis() / 1000L;
            String sign = sha256(q + t + salt);
            String url = origin + "/api/searchByKeyword/" + encoded
                + "?page=" + page + "&pageSize=20&category=all&timeSpan=all&t=" + t + "&sign=" + sign;
            try {
                data = new JSONObject(new String(fetcher.get(url), StandardCharsets.UTF_8));
                break;
            } catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                last = failure;
                cachedSalt = null;
            } catch (Exception failure) {
                last = new IOException("Magnet-Search API 返回非 JSON；签名或会话可能已过期");
                cachedSalt = null;
            }
        }
        if (data == null) throw last == null ? new IOException("Magnet-Search API 未返回数据") : last;
        JSONArray items = data.optJSONArray("items");
        if (items == null) throw new IOException("Magnet-Search API 响应缺少 items");
        if (items.length() == 0) return java.util.Collections.emptyList();
        List<SearchCore.Result> rows = new ArrayList<SearchCore.Result>();
        Set<String> seen = new LinkedHashSet<String>();
        for (int i = 0; i < items.length(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            JSONObject source = item.optJSONObject("_source");
            if (source == null) continue;
            String hash = source.optString("infohash", "");
            if (!BTIH.matcher(hash).matches() || !seen.add(hash.toLowerCase(Locale.ROOT))) continue;
            String title = source.optString("name", hash);
            SearchCore.Result result = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title),
                origin + "/" + SearchCore.enc(title) + "/" + hash,
                label, "BTIH、大小与索引时间来自 Magnet-Search 公开 API · 未测做种状态");
            long rawSize = source.optLong("size", -1L);
            result.sizeBytes = rawSize > 0 ? rawSize : -1L;
            long rawTime = source.optLong("createTime", -1L);
            result.dateMs = rawTime <= 0 ? -1L : (rawTime < 10_000_000_000L ? rawTime * 1000L : rawTime);
            rows.add(result);
        }
        if (rows.isEmpty()) throw new IOException("Magnet-Search API 没有可识别的 BTIH");
        return rows;
    }

    /** Parse public Reader output that mirrors the site's result links. */
    static List<SearchCore.Result> fromReaderPage(String query, int page) {
        List<SearchCore.Result> rows = new ArrayList<SearchCore.Result>();
        if (query == null || query.trim().isEmpty()) return rows;
        String[] readers = {"https://r.jinaai.cn/", "https://r.jina.ai/"};
        String pageUrl = "https://magnet-search.com/" + SearchCore.enc(query.trim())
            + "?category=all&timeSpan=all";
        for (String reader : readers) {
            try {
                byte[] body = SearchCore.readerGet(reader + pageUrl, null);
                rows.addAll(parseReaderRows(new String(body, StandardCharsets.UTF_8), page));
                if (!rows.isEmpty()) return rows;
            } catch (Exception ignored) {
                if (Thread.currentThread().isInterrupted()) break;
            }
        }
        return rows;
    }

    static List<SearchCore.Result> parseReaderRows(String body, int page) {
        List<SearchCore.Result> rows = new ArrayList<SearchCore.Result>();
        Set<String> seen = new LinkedHashSet<String>();
        Matcher m = READER_ROW.matcher(body == null ? "" : body);
        int start = (page - 1) * 20, index = 0;
        while (m.find()) {
            if (index++ < start) continue;
            String hash = m.group(2).toLowerCase(Locale.ROOT);
            if (!seen.add(hash)) continue;
            String title = m.group(3) != null && !m.group(3).trim().isEmpty()
                ? m.group(3).trim() : m.group(1).trim();
            if (title.isEmpty()) title = hash;
            SearchCore.Result r = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title),
                "https://magnet-search.com/" + SearchCore.enc(title) + "/" + hash,
                labelStatic(), "BTIH 与标题来自 Magnet-Search 公开结果页 · 未测做种状态");
            rows.add(r);
            if (rows.size() >= 20) break;
        }
        return rows;
    }

    private static String labelStatic() { return "Magnet-Search"; }

    private synchronized String salt(String query, boolean refresh) throws IOException {
        String current = refresh ? null : cachedSalt;
        if (current != null && !current.isEmpty()) return current;
        String url = origin + "/" + SearchCore.enc(query) + "?category=all&timeSpan=all&_=" + System.currentTimeMillis();
        String html = new String(fetcher.get(url), StandardCharsets.UTF_8);
        Matcher m = SALT.matcher(html);
        if (!m.find()) throw new IOException("Magnet-Search 搜索页缺少 searchSalt");
        current = m.group(1);
        if (current.isEmpty()) throw new IOException("Magnet-Search searchSalt 为空");
        cachedSalt = current;
        return current;
    }

    private static String sha256(String value) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte b : digest) out.append(String.format(Locale.ROOT, "%02x", b));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException e) { throw new IOException("SHA-256 不可用", e); }
    }

    private static Response httpGet(String url, String cookie, String origin) throws IOException {
        String current = url;
        URL originUrl = new URL(origin);
        for (int hop = 0; hop < 4; hop++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            URL target = new URL(current);
            if (!"https".equalsIgnoreCase(target.getProtocol()) || target.getUserInfo() != null
                    || SearchCore.isBlockedHost(target.getHost())) {
                throw new IOException("仅支持公开无凭据 HTTPS 地址");
            }
            SearchCore.verifyResolvedPublicAddresses(target.getHost());
            boolean sameOrig = SearchCore.sameOrigin(originUrl, target);
            HttpURLConnection c = (HttpURLConnection) target.openConnection();
            c.setConnectTimeout(3000); c.setReadTimeout(6000); c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "application/json,text/html,*/*");
            c.setRequestProperty("Accept-Encoding", "gzip, deflate");
            c.setRequestProperty("Cache-Control", "no-cache");
            c.setRequestProperty("Pragma", "no-cache");
            if (sameOrig && cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
            if (sameOrig && current.contains("/api/searchByKeyword/")) {
                c.setRequestProperty("Origin", origin);
                c.setRequestProperty("Referer", origin + "/");
                c.setRequestProperty("X-Requested-With", "XMLHttpRequest");
            }
            SearchCore.trackConn(c);
            try {
                int status = c.getResponseCode();
                if (SearchCore.isRedirectStatus(status)) {
                    String loc = c.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) throw new IOException("重定向缺少地址");
                    current = SearchCore.resolveRedirectUrl(target, loc);
                    continue;
                }
                if (status != 200) throw new IOException("Magnet-Search HTTP " + status);
                StringBuilder cookies = new StringBuilder();
                if (sameOrig) {
                    for (Map.Entry<String,List<String>> e : c.getHeaderFields().entrySet()) {
                        if (e.getKey() == null || !e.getKey().equalsIgnoreCase("Set-Cookie")) continue;
                        for (String value : e.getValue()) {
                            if (value == null) continue;
                            if (cookies.length() > 0) cookies.append("; ");
                            int cut = value.indexOf(';');
                            cookies.append(cut >= 0 ? value.substring(0, cut) : value);
                        }
                    }
                }
                byte[] body;
                InputStream in = c.getInputStream();
                try {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192]; int n;
                    while ((n = in.read(buf)) >= 0) {
                        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                        if (out.size() + n > SearchCore.MAX_BYTES) throw new IOException("响应超过 4 MiB");
                        out.write(buf, 0, n);
                    }
                    body = SearchCore.decompress(out.toByteArray(), c.getHeaderField("Content-Encoding"));
                } finally { in.close(); }
                return new Response(body, cookies.toString());
            } finally { SearchCore.untrackConn(c); c.disconnect(); }
        }
        throw new IOException("Magnet-Search 重定向次数过多");
    }

    private static final class Response {
        final byte[] body; final String cookie;
        Response(byte[] body, String cookie) { this.body = body; this.cookie = cookie; }
    }
}
