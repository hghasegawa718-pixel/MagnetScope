package org.magnetscope.app;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/** zsky-based Chinese indexes expose BTIH in /hash/<hex>.html on server-rendered search pages. */
public final class ZskyIndexSource implements SearchCore.Source {
    private static final java.util.regex.Pattern HASH_PATH = java.util.regex.Pattern.compile("(?i)/hash/([a-f0-9]{40})\\.html");
    private static final long FETCH_BUDGET_MS = 8000L;

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final String id, label;
    private final List<String> origins;
    private final Fetcher fetcher, fallback;
    private final boolean defaultOn;

    public ZskyIndexSource(String id, String label, String origin, Fetcher fetcher) {
        this(id, label, Collections.singletonList(origin), fetcher, null, true);
    }

    public ZskyIndexSource(String id, String label, String origin, Fetcher fetcher, Fetcher fallback) {
        this(id, label, Collections.singletonList(origin), fetcher, fallback, true);
    }

    public ZskyIndexSource(String id, String label, String origin, Fetcher fetcher, Fetcher fallback, boolean defaultOn) {
        this(id, label, Collections.singletonList(origin), fetcher, fallback, defaultOn);
    }

    public ZskyIndexSource(String id, String label, List<String> origins, Fetcher fetcher, Fetcher fallback, boolean defaultOn) {
        this.id = id;
        this.label = label;
        this.origins = new ArrayList<>();
        for (String value : origins) this.origins.add(value.endsWith("/") ? value.substring(0, value.length() - 1) : value);
        this.fetcher = fetcher;
        this.fallback = fallback;
        this.defaultOn = defaultOn;
    }

    @Override public String id() { return id; }
    @Override public String label() { return label; }
    @Override public boolean enabledByDefault() { return defaultOn; }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (origins.isEmpty()) throw new IOException(label + " 没有已配置镜像");
        String encoded = SearchCore.encPathSegment(query.trim()).replace("-", "%2D");
        final List<String> urls = new ArrayList<>();
        for (String origin : origins) urls.add(origin + "/search-" + encoded + "-0-0-" + page + ".html");
        // 0.1.949: single-origin mirrors have no fallback, so a transient 429 ("Verifying your
        // request") used to abort the whole page and the caller marked the source END. Measured on
        // clmmbt.com: page 2 returned 429 while pages 3 and 4 each served 20 fresh /hash/ rows.
        // One short retry recovers those pages instead of losing the entire tail.
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                return fetchFirst(urls);
            } catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new InterruptedIOException("已取消");
                last = failure;
                if (urls.size() > 1) throw failure;   // multi-origin already raced all mirrors
                if (attempt == 0) {
                    try {
                        Thread.sleep(1200L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException("已取消");
                    }
                }
            }
        }
        throw last != null ? last : new IOException(label + " 未返回可用结果");
    }

    private static boolean isValidZskyBody(String body) {
        return body != null && (body.contains("zsky") || body.contains("/hash/")
            || body.contains("resource-card") || body.contains("zsky-result")
            || body.contains("没有找到") || body.contains("未找到"));
    }

    private List<SearchCore.Result> fetchFirst(final List<String> urls) throws Exception {
        String primaryUrl = urls.get(0);
        IOException primaryFailure = null;
        try {
            byte[] bytes = fetchOne(primaryUrl);
            String body = new String(bytes, StandardCharsets.UTF_8);
            if (isChallenge(body)) {
                primaryFailure = new IOException(label + " 返回访问验证页");
            } else if (!isValidZskyBody(body)) {
                primaryFailure = new IOException(label + " 页面格式不可识别");
            } else {
                return parse(body, primaryUrl, label);
            }
        } catch (IOException err) {
            if (SearchCore.isCancellation(err)) throw new InterruptedIOException("已取消");
            primaryFailure = err;
        }
        if (urls.size() == 1) {
            throw primaryFailure != null ? primaryFailure : new IOException(label + " 未返回可用结果");
        }
        List<String> backups = urls.subList(1, urls.size());
        ExecutorService pool = ParallelFetch.scopedPool(Math.min(4, Math.max(1, backups.size())));
        CompletionService<Page> completion = new ExecutorCompletionService<>(pool);
        Map<Future<Page>, String> owners = new HashMap<>();
        for (final String url : backups) {
            Future<Page> future = completion.submit(() -> new Page(fetchOne(url), url));
            owners.put(future, url);
        }
        List<IOException> failures = new ArrayList<>();
        if (primaryFailure != null) failures.add(primaryFailure);
        boolean sawValidEmpty = false;
        try {
            long deadline = System.currentTimeMillis() + FETCH_BUDGET_MS;
            for (int i = 0; i < backups.size(); i++) {
                if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled()) {
                    throw new InterruptedIOException("已取消");
                }
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) break;
                Future<Page> future = completion.poll(remaining, TimeUnit.MILLISECONDS);
                if (future == null) break;
                try {
                    Page page = future.get();
                    String body = new String(page.body, StandardCharsets.UTF_8);
                    if (isChallenge(body)) { failures.add(new IOException(page.url + " 返回访问验证页")); continue; }
                    if (!isValidZskyBody(body)) { failures.add(new IOException(page.url + " 页面格式不可识别")); continue; }
                    List<SearchCore.Result> rows = parse(body, page.url, label);
                    if (!rows.isEmpty()) return rows;
                    sawValidEmpty = true;
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (SearchCore.isCancellation(cause)) throw new InterruptedIOException("已取消");
                    if (cause instanceof IOException) failures.add((IOException) cause);
                    else failures.add(new IOException(owners.get(future) + " 读取失败", cause));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("已取消");
                }
            }
        } finally {
            pool.shutdownNow();
        }
        if (sawValidEmpty) return Collections.emptyList();
        IOException error = new IOException(label + " 所有镜像均未返回可用结果：" + (failures.isEmpty() ? "无明细" : failures.get(0).getMessage()));
        for (IOException failure : failures) error.addSuppressed(failure);
        throw error;
    }

    private byte[] fetchOne(String url) throws IOException {
        try {
            return fetcher.get(url);
        } catch (IOException directFailure) {
            if (SearchCore.isCancellation(directFailure)) throw new InterruptedIOException("已取消");
            if (fallback == null) throw directFailure;
            try {
                return fallback.get(url);
            } catch (IOException fallbackFailure) {
                if (SearchCore.isCancellation(fallbackFailure)) throw new InterruptedIOException("已取消");
                directFailure.addSuppressed(fallbackFailure);
                throw directFailure;
            }
        }
    }

    static boolean isChallenge(String body) {
        return body.contains("Just a moment...") || body.contains("cf-challenge")
            || body.contains("正在验证访问") || body.contains("网址安全中心");
    }

    static List<SearchCore.Result> parse(String body, String requestUrl, String label) {
        Document doc = Jsoup.parse(body, requestUrl);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        Elements cards = doc.select("article.resource-card, article.zsky-result-row");
        for (Element card : cards) {
            Element link = card.selectFirst("a[href^=/hash/]");
            if (link == null) continue;
            java.util.regex.Matcher hash = HASH_PATH.matcher(link.attr("href"));
            if (!hash.find()) continue;
            Element clone = link.clone();
            clone.select(".zsky-result-category, .magcat-category").remove();
            String title = clone.text().trim();
            String btih = hash.group(1).toLowerCase(Locale.ROOT);
            if (title.isEmpty()) title = btih;
            String added = "", size = "";
            for (Element span : card.select(".resource-meta span, .zsky-result-meta span")) {
                String value = span.text().trim();
                if (value.startsWith("添加时间：")) added = value.substring(value.indexOf('：') + 1).trim();
                else if (value.startsWith("大小：")) size = value.substring(value.indexOf('：') + 1).trim();
            }
            SearchCore.Result result = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + btih + "&dn=" + SearchCore.enc(title),
                link.absUrl("href").isEmpty() ? requestUrl : link.absUrl("href"), label,
                "BTIH 来自站点搜索页，大小与日期来自同一行 · 未测做种状态");
            result.sizeBytes = SearchCore.parseSize(size);
            result.dateMs = SearchCore.parseDateIso(added);
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(rows.values());
    }

    private static final class Page {
        final byte[] body;
        final String url;
        Page(byte[] body, String url) { this.body = body; this.url = url; }
    }
}
