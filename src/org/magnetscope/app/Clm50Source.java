package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Magnet Cat (clm50.top): results link to details whose magnet is stored base64+URL encoded. */
public final class Clm50Source implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("(?i)[a-f0-9]{40}");
    public interface Fetcher { byte[] get(String url) throws IOException; }
    private static final String ORIGIN = "https://clm50.top";
    private static final int DETAIL_LIMIT = 24;
    private static final Pattern BLOB = Pattern.compile("decodeURIComponent\\(window\\.atob\\(\"([A-Za-z0-9+/=]+)\"\\)\\)");
    private final Fetcher fetcher;
    private final int detailLimit;

    public Clm50Source() { this(SearchCore::get, DETAIL_LIMIT); }
    Clm50Source(Fetcher fetcher) { this(fetcher, DETAIL_LIMIT); }
    Clm50Source(Fetcher fetcher, int detailLimit) { this.fetcher = fetcher; this.detailLimit = detailLimit; }

    @Override public String id() { return "clm50"; }
    @Override public String label() { return "磁力猫（clm50）"; }
    @Override public boolean supportsPagination() { return false; }

    static String searchUrl(String query) {
        String encoded = Base64.encode(query.getBytes(StandardCharsets.UTF_8)).replace('+','-').replace('/','_');
        return ORIGIN + "/search?word=" + encoded + "&sort=time";
    }
    static String detailUrl(String href) { return ORIGIN + href; }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<SearchCore.Result>();
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new IOException("关键词不能为空");
        String url = searchUrl(q);
        Document doc = Jsoup.parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
        final List<String> details = new ArrayList<String>();
        Set<String> seen = new LinkedHashSet<String>();
        for (Element a : doc.select("a[href^=/information/]")) {
            String href = a.attr("href");
            if (!seen.add(href)) continue;
            details.add(href);
            if (details.size() >= detailLimit) break;
        }
        if (details.isEmpty()) return new ArrayList<SearchCore.Result>();
        List<ParallelFetch.Attempt<SearchCore.Result>> pages = ParallelFetch.map(details.size(), 8, index -> {
            String dUrl = detailUrl(details.get(index));
            String rawHtml = new String(fetcher.get(dUrl), StandardCharsets.UTF_8);
            String decoded = decodePayload(rawHtml);
            if (decoded == null) throw new IOException("详情页缺少编码块");
            Document detail = Jsoup.parse(decoded, dUrl);
            Element magnet = detail.selectFirst("a[href^=\"magnet:?xt=urn:btih:\"]");
            if (magnet == null) throw new IOException("详情页缺少 magnet");
            String href = magnet.attr("href");
            Matcher m = PAT_HOISTED_1.matcher(href);
            if (!m.find()) throw new IOException("详情页缺少 BTIH");
            String hash = m.group().toLowerCase(Locale.ROOT);
            Element heading = detail.selectFirst("h1");
            String title = heading == null ? "" : heading.text().trim();
            if (title.isEmpty()) title = hash;
            String note = "BTIH 来自详情页 base64/URL 编码块中的原始 magnet · 未测做种状态";
            try {
                return new SearchCore.Result(title, href, dUrl, label(), note);
            } catch (IllegalArgumentException badDecodedHref) {
                return new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title), dUrl, label(), note);
            }
        });
        List<SearchCore.Result> rows = new ArrayList<SearchCore.Result>();
        Set<String> hashes = new LinkedHashSet<String>();
        int failures = 0;
        for (int i = 0; i < pages.size(); i++) {
            ParallelFetch.Attempt<SearchCore.Result> att = pages.get(i);
            if (att.value == null) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                failures++;
                continue;
            }
            if (hashes.add(att.value.key)) rows.add(att.value);
        }
        if (rows.isEmpty() && failures > 0) throw new IOException(failures + " 个详情页没有可解码的 magnet");
        return rows;
    }

    static String decodePayload(String html) {
        Matcher m = BLOB.matcher(html);
        if (!m.find()) return null;
        byte[] bytes = Base64.decode(m.group(1));
        if (bytes == null) return null;
        String raw = new String(bytes, StandardCharsets.UTF_8);
        try { return java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8"); }
        catch (Exception e) { return raw; }
    }

    /** Minimal standard Base64 implementation; Android's java.util.Base64 arrived after API 24. */
    static final class Base64 {
        private static final char[] ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
        static String encode(byte[] data) {
            StringBuilder out = new StringBuilder((data.length + 2) / 3 * 4);
            for (int i = 0; i < data.length; i += 3) {
                int b = (data[i] & 0xff) << 16 | (i + 1 < data.length ? (data[i+1] & 0xff) << 8 : 0)
                    | (i + 2 < data.length ? data[i+2] & 0xff : 0);
                out.append(ALPHABET[(b >> 18) & 63]).append(ALPHABET[(b >> 12) & 63]);
                out.append(i + 1 < data.length ? ALPHABET[(b >> 6) & 63] : '=');
                out.append(i + 2 < data.length ? ALPHABET[b & 63] : '=');
            }
            return out.toString();
        }
        static byte[] decode(String text) {
            if (text == null) return null;
            String s = text.trim().replace('-','+').replace('_','/');
            int rem = s.length() & 3;
            if (rem == 1) return null;
            if (rem == 2) s = s + "==";
            else if (rem == 3) s = s + "=";
            byte[] out = new byte[s.length() / 4 * 3];
            int n = 0;
            for (int i = 0; i < s.length(); i += 4) {
                int v = 0;
                for (int j = 0; j < 4; j++) {
                    char c = s.charAt(i+j);
                    int digit;
                    if (c == '=') digit = 0;
                    else {
                        digit = new String(ALPHABET).indexOf(c);
                        if (digit < 0) return null;
                    }
                    v = v << 6 | digit;
                }
                if (n < out.length) out[n++] = (byte)(v >> 16);
                if (n < out.length) out[n++] = (byte)(v >> 8);
                if (n < out.length) out[n++] = (byte)v;
            }
            int pad = s.endsWith("==") ? 2 : s.endsWith("=") ? 1 : 0;
            byte[] result = new byte[n - pad];
            System.arraycopy(out, 0, result, 0, result.length);
            return result;
        }
    }
}
