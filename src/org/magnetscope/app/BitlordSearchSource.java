package org.magnetscope.app;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** BitlordSearch public list API, reverse engineered from its own Flutter client and a live browser session. */
public final class BitlordSearchSource implements SearchCore.Source {
    static final String API = "https://bls-api.bitlordsearch.com";
    static final String SITE = "https://bitlordsearch.com/";
    private static final String NOTE = "信息哈希、大小、做种数与索引时间来自 BitlordSearch · 未测做种状态";

    interface Challenge { String get() throws IOException; }
    interface Getter { byte[] get(String url, String access) throws IOException; }
    interface Poster { byte[] post(String url, String body) throws IOException; }

    private final Challenge challenge;
    private final Getter getter;
    private final Poster poster;
    private volatile String access;
    private volatile long expiresAt;

    BitlordSearchSource(Challenge challenge, Getter getter, Poster poster) {
        this.challenge = challenge;
        this.getter = getter;
        this.poster = poster;
    }

    public static BitlordSearchSource create(Challenge challenge) {
        return new BitlordSearchSource(challenge, BitlordSearchSource::httpGet, BitlordSearchSource::httpPost);
    }

    @Override public String id() { return "bitlordsearch"; }
    @Override public String label() { return "BitlordSearch"; }
    // 0.1.993: 0.1.992 and earlier left this off and gated the Turnstile solve behind a
    // pref that also defaulted to off, so the source could only ever report
    // "需在搜索源设置中开启浏览器验证" — a failure the user had to fix by hand. The widget is
    // solved inside the app (BitlordTurnstile), so there is nothing to opt into.
    @Override public boolean enabledByDefault() { return true; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String token = accessToken();
        String encoded = SearchCore.enc(query.trim());
        String url = API + "/api/list/?limit=20&offset=" + ((page - 1) * 20)
            + "&is_verified=true&adult=false&title=" + encoded;
        return parse(new String(getter.get(url, token), StandardCharsets.UTF_8), query.trim(), page);
    }

    static List<SearchCore.Result> parse(String body, String query, int page) throws IOException {
        try {
            JSONArray items = new JSONArray(body);
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String magnet = item.optString("magnet_link", "");
                if (magnet.isEmpty()) continue;
                String title = item.optString("fulltext_index", "").trim();
                int newline = title.indexOf('\n');
                if (newline > 0) title = title.substring(0, newline).trim();
                if (title.isEmpty()) title = item.optString("link", "");
                try {
                    SearchCore.Result row = new SearchCore.Result(title, magnet, item.optString("link", SITE),
                        "BitlordSearch", NOTE);
                    row.sizeBytes = number(item, "size_in_byte");
                    long seeds = number(item, "seeds");
                    if (seeds >= 0 && seeds <= Integer.MAX_VALUE) row.seeders = (int) seeds;
                    long created = number(item, "created_time");
                    if (created > 0 && created <= Long.MAX_VALUE / 1000) row.dateMs = created * 1000;
                    SearchCore.Result previous = rows.putIfAbsent(row.key, row);
                    if (previous != null) previous.merge(row);
                } catch (IllegalArgumentException ignored) {
                    // A single malformed upstream magnet must not discard valid neighbouring rows.
                }
            }
            if (rows.isEmpty() && !"[]".equals(body.trim())) {
                throw new IOException("BitlordSearch 返回内容没有有效磁力链接");
            }
            return new ArrayList<>(rows.values());
        } catch (JSONException e) {
            throw new IOException("BitlordSearch JSON 格式无法识别", e);
        }
    }

    private String accessToken() throws IOException {
        long now = System.currentTimeMillis();
        if (access != null && now < expiresAt - 60_000L) return access;
        String turnstile = challenge.get();
        if (turnstile == null || turnstile.isEmpty()) throw new IOException("BitlordSearch 浏览器验证未取得令牌");
        String request = "{\"turnstile_token\":" + JSONObject.quote(turnstile) + "}";
        JSONObject answer;
        try {
            answer = new JSONObject(new String(poster.post(API + "/api/token/", request), StandardCharsets.UTF_8));
        } catch (JSONException e) {
            throw new IOException("BitlordSearch 验证响应无法识别", e);
        }
        String value = answer.optString("access", "");
        if (value.isEmpty()) throw new IOException("BitlordSearch 未返回访问令牌");
        access = value;
        expiresAt = now + expiry(value, now);
        return access;
    }

    static long expiry(String jwt, long now) {
        try {
            String[] parts = jwt.split("\\.");
            if (parts.length < 2) return 50 * 60_000L;
            JSONObject payload = new JSONObject(new String(
                B64.decode(parts[1]), StandardCharsets.UTF_8));
            long exp = payload.getLong("exp") * 1000L;
            return exp > now ? exp - now : 50 * 60_000L;
        } catch (Exception e) {
            return 50 * 60_000L;
        }
    }

    private static byte[] read(java.io.InputStream in, String encoding) throws IOException {
        try (java.io.InputStream stream = in; java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = stream.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                if (out.size() + n > SearchCore.MAX_BYTES) throw new IOException("BitlordSearch 响应超过 4 MiB");
                out.write(buffer, 0, n);
            }
            return SearchCore.decompress(out.toByteArray(), encoding);
        }
    }

    private static long number(JSONObject object, String key) {
        Object value = object.opt(key);
        if (!(value instanceof Number)) return -1;
        long n = ((Number) value).longValue();
        return n < 0 ? -1 : n;
    }

    private static URL requireHttpsUrl(String url) throws IOException {
        URL target = new URL(url);
        if (!"https".equalsIgnoreCase(target.getProtocol()) || target.getHost() == null
                || target.getHost().isEmpty() || target.getUserInfo() != null
                || SearchCore.isBlockedHost(target.getHost())) {
            throw new IOException("BitlordSearch 仅接受公开无凭据 HTTPS 地址");
        }
        return target;
    }

    private static byte[] httpGet(String url, String access) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) requireHttpsUrl(url).openConnection();
        SearchCore.trackConn(connection);
        try {
            connection.setConnectTimeout(9000);
            connection.setReadTimeout(12000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Authorization", "Bearer " + access);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept-Encoding", "gzip, deflate");
            connection.setRequestProperty("Origin", "https://bitlordsearch.com");
            connection.setRequestProperty("User-Agent", SearchCore.USER_AGENT);
            int code = connection.getResponseCode();
            if (code != 200) throw new IOException("BitlordSearch HTTP " + code);
            return read(connection.getInputStream(), connection.getHeaderField("Content-Encoding"));
        } finally {
            SearchCore.untrackConn(connection);
            connection.disconnect();
        }
    }

    private static byte[] httpPost(String url, String body) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) requireHttpsUrl(url).openConnection();
        SearchCore.trackConn(connection);
        try {
            connection.setConnectTimeout(9000);
            connection.setReadTimeout(12000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept-Encoding", "gzip, deflate");
            connection.setRequestProperty("Origin", "https://bitlordsearch.com");
            connection.setRequestProperty("User-Agent", SearchCore.USER_AGENT);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
            int code = connection.getResponseCode();
            if (code != 200) throw new IOException("BitlordSearch 验证 HTTP " + code);
            return read(connection.getInputStream(), connection.getHeaderField("Content-Encoding"));
        } finally {
            SearchCore.untrackConn(connection);
            connection.disconnect();
        }
    }
}


