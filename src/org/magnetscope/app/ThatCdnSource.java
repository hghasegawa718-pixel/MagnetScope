/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  org.json.JSONArray
 *  org.json.JSONException
 *  org.json.JSONObject
 *  org.jsoup.Jsoup
 *  org.jsoup.nodes.Document
 *  org.jsoup.nodes.Element
 */
package org.magnetscope.app;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.magnetscope.app.B64;
import org.magnetscope.app.ParallelFetch;
import org.magnetscope.app.SearchCore;

public final class ThatCdnSource
implements SearchCore.Source {
    private static final String BRAND = "https://soxiongmao.top/";
    private static final String LABEL = "\u78c1\u529b\u718a\u732b";
    private static final Pattern RDATA = Pattern.compile("(?is)<meta[^>]*name=[\"']rdata[\"'][^>]*content=[\"']([^\"']+)");
    private static final Pattern HASH = Pattern.compile("(?i)magnet:\\?xt=urn:btih:([a-f0-9]{40})");
    private static final Pattern SIZE = Pattern.compile("\u6587\u4ef6\u5927\u5c0f:\\s*([0-9]+(?:[.,][0-9]+)?\\s*[A-Za-z]{1,3})");
    private static final Pattern DATE = Pattern.compile("\u6536\u5f55\u65f6\u95f4:\\s*(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2})");
    private final Fetch fetch;

    public ThatCdnSource() {
        this(ThatCdnSource::httpGet);
    }

    ThatCdnSource(Fetch fetch) {
        this.fetch = fetch;
    }

    @Override
    public String id() {
        return "thatcdn";
    }

    @Override
    public String label() {
        return LABEL;
    }

    @Override
    public boolean supportsPagination() {
        return false;
    }

    static String decodeRdata(String string) throws IOException {
        Matcher matcher = RDATA.matcher(string);
        if (!matcher.find()) {
            throw new IOException("ThatCDN \u53d1\u5e03\u9875\u6ca1\u6709 rdata");
        }
        StringBuilder stringBuilder = new StringBuilder();
        for (String string2 : matcher.group(1).split(",")) {
            stringBuilder.append((CharSequence)new StringBuilder(string2).reverse());
        }
        try {
            JSONObject jSONObject = new JSONObject(new String(B64.decode(stringBuilder.toString()), StandardCharsets.UTF_8));
            JSONArray jSONArray = jSONObject.optJSONArray("urls");
            if (jSONArray == null || jSONArray.length() == 0) {
                throw new IOException("ThatCDN rdata \u6ca1\u6709 urls");
            }
            String string3 = jSONArray.optString(0, "").trim();
            if (!string3.startsWith("https://")) {
                throw new IOException("ThatCDN rdata url \u975e\u6cd5");
            }
            return string3.endsWith("/") ? string3 : string3 + "/";
        }
        catch (IllegalArgumentException | JSONException throwable) {
            throw new IOException("ThatCDN rdata \u89e3\u7801\u5931\u8d25", throwable);
        }
    }

    static String uid() {
        String string = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder stringBuilder = new StringBuilder();
        for (int i = 0; i < 10; ++i) {
            stringBuilder.append(string.charAt((int)(Math.random() * (double)string.length())));
        }
        return stringBuilder.append('_').append(new SimpleDateFormat("yyyyMMddHHmmss", Locale.ROOT).format(new Date())).toString();
    }

    @Override
    public List<SearchCore.Result> search(String string, int n2) throws IOException {
        JSONObject jSONObject;
        SearchCore.requirePage(n2);
        if (string == null || string.trim().isEmpty()) {
            throw new IllegalArgumentException("\u641c\u7d22\u8bcd\u4e0d\u80fd\u4e3a\u7a7a");
        }
        if (n2 > 1) {
            return new ArrayList<SearchCore.Result>();
        }
        LinkedHashMap<String, String> linkedHashMap = new LinkedHashMap<String, String>();
        String string2 = this.fetch.get(BRAND, "", linkedHashMap);
        String string3 = ThatCdnSource.decodeRdata(string2);
        String string4 = ThatCdnSource.uid();
        linkedHashMap.put("aywcUid", string4);
        long l = System.currentTimeMillis();
        String string5 = this.fetch.get(string3 + "/anti/recaptcha/v4/gen?aywcUid=" + string4 + "&_=" + l, string3, linkedHashMap);
        try {
            jSONObject = new JSONObject(string5);
        }
        catch (JSONException jSONException) {
            throw new IOException("ThatCDN \u4ee4\u724c\u54cd\u5e94\u4e0d\u662f\u6709\u6548 JSON", jSONException);
        }
        if (jSONObject.optInt("errno", -1) != 0) {
            throw new IOException("ThatCDN \u6311\u6218\u4ee4\u724c\u83b7\u53d6\u5931\u8d25");
        }
        long l2 = Math.max(1L, System.currentTimeMillis() - l);
        this.fetch.get(string3 + "/anti/recaptcha/v4/verify?token=" + SearchCore.enc(jSONObject.optString("token", "")) + "&aywcUid=" + string4 + "&costtime=" + l2, string3, linkedHashMap);
        String string6 = string3 + "search?keyword=" + SearchCore.enc(string.trim());
        String string7 = this.fetch.get(string6, string3, linkedHashMap);
        List<Ref> list = ThatCdnSource.parseSearch(string7, string6);
        if (list.isEmpty()) {
            return new ArrayList<SearchCore.Result>();
        }
        int n3 = Math.min(list.size(), 8);
        List<ParallelFetch.Attempt<String>> list2 = ParallelFetch.map(n3, 8, n -> {
            String detailBody = this.fetch.get(((Ref)list.get((int)n)).detail, string6, new LinkedHashMap<String, String>(linkedHashMap));
            Matcher matcher = HASH.matcher(detailBody);
            if (!matcher.find()) {
                throw new IOException("ThatCDN \u8be6\u60c5\u9875\u6ca1\u6709\u78c1\u94fe");
            }
            return matcher.group(1).toLowerCase(Locale.ROOT);
        });
        LinkedHashMap<String, SearchCore.Result> linkedHashMap2 = new LinkedHashMap<String, SearchCore.Result>();
        for (int i = 0; i < n3; ++i) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("\u5df2\u53d6\u6d88");
            }
            ParallelFetch.Attempt<String> attempt = list2.get(i);
            if (attempt == null || attempt.value == null) continue;
            Ref ref = list.get(i);
            String string8 = "magnet:?xt=urn:btih:" + (String)attempt.value + "&dn=" + SearchCore.enc(ref.title);
            SearchCore.Result result = new SearchCore.Result(ref.title, string8, ref.detail, LABEL, "BTIH \u6765\u81ea\u516c\u5f00\u8be6\u60c5\u9875\uff0c\u6807\u9898\u3001\u5927\u5c0f\u3001\u65e5\u671f\u4e0e\u6587\u4ef6\u6e05\u5355\u6765\u81ea\u641c\u7d22\u9875 \u00b7 \u672a\u6d4b\u505a\u79cd\u72b6\u6001");
            if (ref.size > 0L) {
                result.sizeBytes = ref.size;
            }
            if (ref.date > 0L) {
                result.dateMs = ref.date;
            }
            result.sourceFileNames.addAll(ref.files);
            SearchCore.Result result2 = linkedHashMap2.putIfAbsent(result.key, result);
            if (result2 == null) continue;
            result2.merge(result);
        }
        return new ArrayList<SearchCore.Result>(linkedHashMap2.values());
    }

    static String cookieHeader(Map<String, String> map) {
        StringBuilder stringBuilder = new StringBuilder();
        for (Map.Entry<String, String> entry : map.entrySet()) {
            if (stringBuilder.length() > 0) {
                stringBuilder.append("; ");
            }
            stringBuilder.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return stringBuilder.toString();
    }

    static List<Ref> parseSearch(String string, String string2) {
        Document document = Jsoup.parse((String)string, (String)string2);
        ArrayList<Ref> arrayList = new ArrayList<Ref>();
        for (Element element : document.select("div.panel")) {
            Matcher matcher;
            String string3;
            if (Thread.currentThread().isInterrupted()) {
                return arrayList;
            }
            Element element2 = element.selectFirst("h3.panel-title a[href^=\"/detail/\"]");
            if (element2 == null || (string3 = element2.text().trim()).isEmpty()) continue;
            Ref ref = new Ref(string3, element2.absUrl("href"));
            String string4 = element.text();
            Matcher matcher2 = SIZE.matcher(string4);
            if (matcher2.find()) {
                ref.size = SearchCore.parseSize(matcher2.group(1).replaceAll("(?i)([KMGT])b", "$1B"));
            }
            if ((matcher = DATE.matcher(string4)).find()) {
                try {
                    ref.date = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).parse(matcher.group(1)).getTime();
                }
                catch (Exception exception) {
                    // empty catch block
                }
            }
            for (Element element3 : element.select("ul.list-unstyled li")) {
                Element element4 = element3.selectFirst("span");
                if (element4 == null) continue;
                String string5 = element4.text().trim();
                if (!string5.isEmpty() && string5.length() < 160) {
                    ref.files.add(string5);
                }
                if (ref.files.size() < 8) continue;
                break;
            }
            arrayList.add(ref);
            if (arrayList.size() < 8) continue;
            break;
        }
        return arrayList;
    }

    static String httpGet(String url, String referer, Map<String,String> cookies) throws IOException {
        String current = url;
        for (int attempt = 0; attempt < 5; attempt++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
            URL target = new URL(current);
            if (!"https".equals(target.getProtocol()) || target.getUserInfo() != null)
                throw new IOException("仅支持 HTTPS 地址");
            HttpURLConnection connection = (HttpURLConnection) target.openConnection();
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(8000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/158.0.0.0 Safari/537.36");
            connection.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/json,*/*;q=0.5");
            if (referer != null && !referer.isEmpty()) connection.setRequestProperty("Referer", referer);
            String cookie = cookieHeader(cookies);
            if (!cookie.isEmpty()) connection.setRequestProperty("Cookie", cookie);
            try {
                int code = connection.getResponseCode();
                for (Map.Entry<String,java.util.List<String>> header : connection.getHeaderFields().entrySet()) {
                    if (header.getKey() == null || !"Set-Cookie".equalsIgnoreCase(header.getKey()) || header.getValue() == null) continue;
                    for (String raw : header.getValue()) {
                        String pair = raw.split(";", 2)[0].trim();
                        int eq = pair.indexOf('=');
                        if (eq > 0) cookies.put(pair.substring(0, eq).trim(), pair.substring(eq+1).trim());
                    }
                }
                if (code >= 300 && code < 400) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("重定向缺少地址");
                    current = new URL(target, location.trim().replace(" ", "%20")).toString();
                    continue;
                }
                if (code != 200) throw new IOException("ThatCDN HTTP " + code);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                java.io.InputStream input = connection.getInputStream();
                try {
                    byte[] buffer = new byte[16384];
                    int count;
                    while ((count = input.read(buffer)) >= 0) {
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
                        if (out.size() + count > SearchCore.MAX_BYTES) throw new IOException("ThatCDN 响应过大");
                        out.write(buffer, 0, count);
                    }
                } finally {
                    if (input != null) input.close();
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("ThatCDN 重定向次数过多");
    }

    static interface Fetch {
        public String get(String var1, String var2, Map<String, String> var3) throws IOException;
    }

    private static final class Ref {
        final String title;
        final String detail;
        final List<String> files = new ArrayList<String>();
        long size = -1L;
        long date = -1L;

        Ref(String string, String string2) {
            this.title = string;
            this.detail = string2;
        }
    }
}
