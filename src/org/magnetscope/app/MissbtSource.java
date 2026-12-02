package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** S1238 missbt.com: JS-rendered search, hash links in results, magnets in detail JSON. */
public final class MissbtSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("href=\"/en/torrent/([a-fA-F0-9]{40})/([^\"?]+)\"");
    private static final Pattern PAT_HOISTED_2 = Pattern.compile("(?i)magnet:\\?xt=urn:btih:[^\\\\\"<\\s]+");
    private static final String ORIGIN = "https://missbt.com";
    private static final String LABEL = "MissBT";
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    public MissbtSource() { this(SearchCore::get); }
    public MissbtSource(Fetcher fetcher) { this.fetcher = fetcher; }
    @Override public String id() { return "missbt"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    static String searchUrl(String query, int page) {
        return ORIGIN + "/en/search?q=" + SearchCore.enc(query.trim()) + (page > 1 ? "&page=" + page : "");
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = searchUrl(query, page);
        String html = new String(fetcher.get(url), StandardCharsets.UTF_8);
        Matcher link = PAT_HOISTED_1.matcher(html);
        final List<String[]> refs = new ArrayList<>();
        while (link.find() && refs.size() < 20) refs.add(new String[]{link.group(1), link.group(2)});
        // 逐站合同：20 个详情页串行会撞 9 秒看门狗，必须并发。
        List<ParallelFetch.Attempt<SearchCore.Result>> magnets = ParallelFetch.map(refs.size(), 8, index -> {
            String[] ref = refs.get(index);
            String detail = ORIGIN + "/en/torrent/" + ref[0] + "/" + ref[1];
            String body = new String(fetcher.get(detail), StandardCharsets.UTF_8);
            Matcher mm = PAT_HOISTED_2.matcher(body);
            if (!mm.find()) throw new IOException("MissBT 详情页未给出磁链");
            String mag = mm.group().replace("&amp;", "&").replace("\\\\u0026", "&");
            String title = ref[1].replaceAll("[-_]", " ").trim();
            return new SearchCore.Result(title, mag, detail, LABEL,
                "BTIH 与磁链来自 MissBT 详情页 · 未测做种状态");
        });
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (int i = 0; i < refs.size(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            ParallelFetch.Attempt<SearchCore.Result> attempt = magnets.get(i);
            if (attempt == null || attempt.value == null) continue;
            SearchCore.Result r = attempt.value;
            SearchCore.Result previous = rows.putIfAbsent(r.key, r);
            if (previous != null) previous.merge(r);
        }
        return new ArrayList<>(rows.values());
    }
}
