package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** torrentzota212.com: /search/index?keywords=<q> results link to /torrent/<id>.html with BTIH magnets. */
public final class TorrentzotaSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("(?i)magnet:\\?xt=urn:btih:([a-f0-9]{40})[^\"'<>\\s]*");
    private static final String ORIGIN = "https://torrentzota212.com";
    private static final String LABEL = "TorrentZota";
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    private final String origin;
    private final String id;
    private final String label;
    public TorrentzotaSource() { this(ORIGIN, "torrentzota", LABEL, SearchCore::get); }
    public TorrentzotaSource(Fetcher fetcher) { this(ORIGIN, "torrentzota", LABEL, fetcher); }
    public TorrentzotaSource(String origin, String id, String label) { this(origin, id, label, SearchCore::get); }
    public TorrentzotaSource(String origin, String id, String label, Fetcher fetcher) {
        this.origin = origin; this.id = id; this.label = label; this.fetcher = fetcher;
    }
    @Override public String id() { return id; }
    @Override public String label() { return label; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String searchUrl = origin + "/search/index?keywords=" + SearchCore.enc(query.trim());
        String html = new String(fetcher.get(searchUrl), StandardCharsets.UTF_8);
        LinkedHashMap<String, String> links = new LinkedHashMap<>();
        String linkRe = origin.contains("torrentrj") ? "/v/\\d+" : "/torrent/[A-Za-z0-9]+\\.html";
        Matcher card = Pattern.compile("(?is)<a[^>]*href=\"(" + linkRe + ")\"[^>]*>(.*?)</a>").matcher(html);
        while (card.find()) {
            String title = card.group(2).replaceAll("(?is)<[^>]+>", "").trim();
            if (title.isEmpty()) title = label;
            links.putIfAbsent(card.group(1), title);
        }
        List<java.util.Map.Entry<String, String>> detailEntries = new ArrayList<>();
        for (java.util.Map.Entry<String, String> e : links.entrySet()) {
            if (detailEntries.size() >= 3) break;
            detailEntries.add(e);
        }
        if (detailEntries.isEmpty()) return new ArrayList<>();
        List<ParallelFetch.Attempt<SearchCore.Result>> attempts = ParallelFetch.map(detailEntries.size(), 3, index -> {
            java.util.Map.Entry<String, String> e = detailEntries.get(index);
            String detailUrl = origin + e.getKey();
            String detail = new String(fetcher.get(detailUrl), StandardCharsets.UTF_8);
            Matcher m = PAT_HOISTED_1.matcher(detail);
            if (!m.find()) return null;
            String magnet = m.group().replace("&amp;", "&");
            try {
                return new SearchCore.Result(e.getValue(), magnet, detailUrl, label,
                    "BTIH 来自 " + origin + " 详情页 · 未测做种状态");
            } catch (RuntimeException bad) {
                return null;
            }
        });
        LinkedHashMap<String, SearchCore.Result> unique = new LinkedHashMap<>();
        IOException firstFailure = null;
        int failures = 0;
        for (ParallelFetch.Attempt<SearchCore.Result> attempt : attempts) {
            if (attempt == null) continue;
            if (attempt.failure != null) {
                failures++;
                if (firstFailure == null && attempt.failure instanceof IOException) {
                    firstFailure = (IOException) attempt.failure;
                }
                continue;
            }
            if (attempt.value != null) {
                SearchCore.Result prev = unique.putIfAbsent(attempt.value.key, attempt.value);
                if (prev != null) prev.merge(attempt.value);
            }
        }
        if (unique.isEmpty() && failures == detailEntries.size() && firstFailure != null) {
            throw firstFailure;
        }
        return new ArrayList<>(unique.values());
    }
}
