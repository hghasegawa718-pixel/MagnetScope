package org.magnetscope.app;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/** Public Yihuagong HTML contract; index rows do not prove download availability. */
public final class YihuagongSource implements SearchCore.Source {
    private static final String RELEASE = "https://xn--7ovz63g.com/";
    private static final Object RATE_LOCK = new Object();
    private static long nextRequestNanos;
    private static final Pattern HASH = Pattern.compile("/hash/([a-fA-F0-9]{40})\\.html");
    private static final String EMPTY_TEXT = "没有找到匹配资源，可以尝试更换关键词或减少筛选条件。";

    interface Fetcher { byte[] get(String url) throws IOException; }
    interface Clock { long millis(); }
    private final Fetcher fetcher;
    private final Clock clock;
    private RotationSource.Config config;
    private long configExpires;

    public YihuagongSource() { this(SearchCore::get, System::currentTimeMillis); }
    YihuagongSource(Fetcher fetcher, Clock clock) { this.fetcher = fetcher; this.clock = clock; }
    public String id() { return "yihuagong"; }
    public String label() { return "移花宫"; }

    private byte[] request(String url) throws IOException {
        // A failure ends this source. Never retry another generated mirror on a challenge/429.
        synchronized (RATE_LOCK) {
            long wait = nextRequestNanos - System.nanoTime();
            if (wait > 0) {
                try { Thread.sleep(wait / 1000000L, (int) (wait % 1000000L)); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("已取消");
                }
            }
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
            nextRequestNanos = System.nanoTime() + 2000000000L;
        }
        return fetcher.get(url);
    }

    static String queryUrl(String origin, String query, int page) {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String safe = SearchCore.encPathSegment(query.trim()).replace("-", "%2D");
        // Public GET route observed after the site's normal search form redirect.
        return origin + "/search-" + safe + "-0-0-" + page + ".html"
            + (page == 1 ? "" : "?pager_direction=next&time_range=all");
    }

    public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        RotationSource.Config current;
        synchronized (this) {
            long now = clock.millis();
            if (config == null || now >= configExpires) {
                // Reuse the existing data-literal parser and rotation algorithm, never eval JS.
                config = RotationSource.parseConfig(new String(request(RELEASE), StandardCharsets.UTF_8));
                configExpires = now + 30L * 60 * 1000;
            }
            current = config;
        }
        String url = queryUrl(current.origin(clock.millis()), query, page);
        return parse(new String(request(url), StandardCharsets.UTF_8), url);
    }

    public static List<SearchCore.Result> parse(String body, String url) throws IOException {
        final URI origin;
        try {
            URI request = new URI(url);
            if (!"https".equalsIgnoreCase(request.getScheme()) || request.getHost() == null
                || request.getUserInfo() != null) throw new IllegalArgumentException("invalid request origin");
            origin = new URI("https", null, request.getHost(), request.getPort(), "/", null, null);
        } catch (Exception e) {
            throw new IOException("移花宫请求地址必须含有效的 HTTPS 来源", e);
        }
        if (body.startsWith("\uFEFF")) body = body.substring(1);
        Document doc = Jsoup.parse(body, url);
        Elements mains = doc.select("main#main-content.zsky-search-wrap");
        if (!doc.title().contains(" - 移花宫 - ") || mains.size() != 1
            || doc.selectFirst("form[action=/search] input[name=search]") == null) {
            throw new IOException("移花宫页面不可识别，可能是验证页、错误页或格式变更");
        }
        Element main = mains.first();
        Elements summaries = main.select(".zsky-summary-line .zsky-summary-meta");
        Elements counts = summaries.select("b");
        Elements lists = main.select("div.search_list");
        if (summaries.size() != 1 || counts.size() != 1 || lists.size() != 1) {
            throw new IOException("移花宫主计数或结果列表不唯一，不能选择其中一份作为结果");
        }
        Element count = counts.first(), list = lists.first();
        String total = count.text().trim();
        if (!total.matches("[0-9]+")) throw new IOException("移花宫缺少明确结果计数，不能当作空页");
        boolean zero = total.matches("0+");
        Elements cards = list.select("article.zsky-result-row");
        Elements empty = list.select("section.zsky-empty-card");
        if (zero) {
            if (!cards.isEmpty() || empty.size() != 1 || !EMPTY_TEXT.equals(empty.first().text())) {
                throw new IOException("移花宫空结果标记与计数或条目矛盾");
            }
            return new ArrayList<>();
        }
        if (cards.isEmpty() || !empty.isEmpty()) {
            throw new IOException("移花宫正数计数与结果条目矛盾");
        }
        LinkedHashMap<String, SearchCore.Result> results = new LinkedHashMap<>();
        for (Element card : cards) {
            Element link = card.selectFirst("a.zsky-result-name.zsky-result-link[href]");
            Matcher hash = link == null ? null : HASH.matcher(link.attr("href"));
            if (hash == null || !hash.matches()) throw new IOException("移花宫条目缺少已验证的信息哈希路径");
            Element clean = link.clone();
            clean.select(".zsky-result-category").remove();
            String title = clean.text().trim();
            if (title.isEmpty()) throw new IOException("移花宫条目缺少标题");
            String note = "索引哈希（按已核验详情格式生成磁链） · 未测元数据或做种状态";
            Element metadata = card.selectFirst(".zsky-result-meta");
            if (metadata != null) note += " · 站方字段 " + metadata.text();
            SearchCore.Result row = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + hash.group(1) + "&dn=" + SearchCore.enc(title),
                origin.resolve(link.attr("href")).toASCIIString(), "移花宫", note);
            if (metadata != null) {
                for (Element field : metadata.children()) {
                    String value = field.text();
                    if (value.startsWith("大小：")) row.sizeBytes = SearchCore.parseSize(value);
                    if (value.startsWith("添加时间：")) row.dateMs = SearchCore.parseDateIso(value.substring("添加时间：".length()));
                }
            }
            SearchCore.Result old = results.get(row.key);
            if (old == null) results.put(row.key, row); else old.merge(row);
        }
        return new ArrayList<>(results.values());
    }
}

