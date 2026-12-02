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

/**
 * 52BT public search index. Its permanent address page publishes a 30-minute rotating
 * hostname algorithm; the numbered /search-&lt;terms&gt;-0-0-&lt;page&gt;.html route on the
 * current host exposes a BTIH for every result card. No account or API key is involved.
 */
public final class Bt52Source implements SearchCore.Source {
    private static final String LABEL = "52BT";
    private static final String[] DOMAINS = {"529075.xyz", "529076.xyz"};
    private static final String SALT = "address-page-2026";
    private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789";
    private static final long SLOT_MS = 30L * 60L * 1000L;
    private static final Pattern HASH = Pattern.compile("/hash/([a-fA-F0-9]{40})\\.html(?:\\?.*)?$");
    private static final Pattern EMPTY = Pattern.compile("共\\s*0\\s*条");

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;

    public Bt52Source() { this(SearchCore::get); }
    Bt52Source(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "bt52"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws IOException {
        return search(query, page, System.currentTimeMillis());
    }

    List<SearchCore.Result> search(String query, int page, long epochMs) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String safe = SearchCore.encPathSegment(query.trim()).replace("-", "%2D");
        String suffix = "/search-" + safe + "-0-0-" + page + ".html?lang=en";
        IOException failure = null;
        for (String origin : rotatingOrigins(epochMs)) {
            try {
                String body = new String(fetcher.get(origin + suffix), StandardCharsets.UTF_8);
                return parse(body, origin + suffix);
            } catch (IOException e) {
                if (SearchCore.isCancellation(e)) throw new java.io.InterruptedIOException("已取消");
                failure = e;
            }
        }
        throw new IOException("52BT 搜索失败：" + (failure == null ? "未知原因" : failure.getMessage()), failure);
    }

    /** Port of the address page's FNV-1a + xorshift generator; verified against live hosts. */
    static long slot(long epochMs) { return Math.floorDiv(epochMs, SLOT_MS); }

    static String code(String seed) {
        int hash = 0x811c9dc5;
        for (int i = 0; i < seed.length(); i++) {
            hash ^= seed.charAt(i);
            hash *= 16777619;
        }
        int state = hash == 0 ? 1 : hash;
        StringBuilder result = new StringBuilder(8);
        for (int i = 0; i < 8; i++) {
            state ^= state << 13;
            state ^= state >>> 17;
            state ^= state << 5;
            result.append(ALPHABET.charAt((int) ((state & 0xffffffffL) % ALPHABET.length())));
        }
        return result.toString();
    }

    /** Current slot first, then adjacent slots for device clock skew or a stale edge. */
    static List<String> rotatingOrigins(long epochMs) {
        long current = slot(epochMs);
        LinkedHashMap<String, String> unique = new LinkedHashMap<>();
        for (long offset : new long[] {0, -1, 1}) {
            long candidate = current + offset;
            for (int index = 0; index < DOMAINS.length; index++) {
                String seed = SALT + "|" + DOMAINS[index] + "|" + candidate + "|" + index;
                String host = code(seed) + "." + DOMAINS[index];
                unique.putIfAbsent(host, "https://" + host);
            }
        }
        return new ArrayList<>(unique.values());
    }

    static List<SearchCore.Result> parse(String body, String requestUrl) throws IOException {
        Document doc = Jsoup.parse(body, requestUrl);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (Element card : doc.select("article.resource-card")) {
            Element link = card.selectFirst("h2 a[href]");
            if (link == null) continue;
            Matcher hash = HASH.matcher(link.attr("href"));
            if (!hash.find()) continue;
            Element titleNode = link.clone();
            for (Element category : titleNode.select(".zsky-result-category")) category.remove();
            String title = titleNode.text().trim();
            if (title.isEmpty()) continue;
            String infoHash = hash.group(1).toLowerCase(Locale.ROOT);
            SearchCore.Result row = new SearchCore.Result(
                title,
                "magnet:?xt=urn:btih:" + infoHash + "&dn=" + SearchCore.enc(title),
                link.absUrl("href"),
                LABEL,
                "公开索引页提供信息哈希与文件大小 · 未测做种状态"
            );
            for (Element meta : card.select(".resource-meta span")) {
                String value = meta.text().trim().replace('：', ':');
                int colon = value.indexOf(':');
                if (colon < 0) continue;
                String label = value.substring(0, colon), field = value.substring(colon + 1).trim();
                if (label.equals("大小") || label.equals("Size")) row.sizeBytes = SearchCore.parseSize(field);
                else if (label.equals("添加时间") || label.equals("Added")) row.dateMs = SearchCore.parseDateIso(field);
            }
            SearchCore.Result previous = rows.putIfAbsent(row.key, row);
            if (previous != null) previous.merge(row);
        }
        if (rows.isEmpty() && !EMPTY.matcher(doc.text()).find())
            throw new IOException("52BT 页面无可识别结果；可能是验证页、限流页或格式变更");
        return new ArrayList<>(rows.values());
    }
}


