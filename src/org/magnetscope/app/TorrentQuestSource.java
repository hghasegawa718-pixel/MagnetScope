package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** S0350 torrentquest.com: JS-rendered /search/?q= publishes inline magnets in a result table. */
public final class TorrentQuestSource implements SearchCore.Source {
    private static final String ORIGIN = "https://torrentquest.com";
    private static final String LABEL = "TorrentQuest";
    private static final Pattern PAT_ROW = Pattern.compile("(?is)<tr>\\s*<td class=\"m\">\\s*<a href=\"(magnet:\\?xt=urn:btih:[^\"]+)\".*?</tr>");
    private static final Pattern PAT_TITLE = Pattern.compile("(?is)<td class=\"n\">.*?<a href=\"[^\"]+\" title=\"([^\"]+)\"|<a href=\"[^\"]+\" title=\"([^\"]+)\"");
    private static final Pattern PAT_SIZE = Pattern.compile("(?i)(?<![a-z0-9])([0-9]+(?:\\.[0-9]+)?)\\s+([KMGT]?i?B)(?![a-z0-9])");
    private static final Pattern PAT_SIZE_TD = Pattern.compile("(?is)<td>\\s*([0-9]+(?:\\.[0-9]+)?\\s*[KMGT]?i?B)\\s*</td>");
    private static final Pattern PAT_SEED = Pattern.compile("(?is)<td class=\"s\">\\s*([0-9,]+)");
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    public TorrentQuestSource() { this(SearchCore::get); }
    public TorrentQuestSource(Fetcher fetcher) { this.fetcher = fetcher; }
    @Override public String id() { return "torrentquest"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = ORIGIN + "/search/?q=" + SearchCore.enc(query.trim());
        String html = new String(fetcher.get(url), StandardCharsets.UTF_8);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        Matcher row = PAT_ROW.matcher(html);
        while (row.find()) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            String magnet = row.group(1).replace("&amp;", "&");
            String block = row.group();
            String title = "";
            Matcher tm = PAT_TITLE.matcher(block);
            if (tm.find()) title = (tm.group(1) != null ? tm.group(1) : tm.group(2)).trim();
            if (title.isEmpty()) title = LABEL;
            SearchCore.Result r;
            try { r = new SearchCore.Result(title, magnet, url, LABEL, "BTIH 与磁链来自 TorrentQuest 搜索页 · 未测做种状态"); }
            catch (RuntimeException bad) { continue; }
            Matcher smTd = PAT_SIZE_TD.matcher(block);
            if (smTd.find()) {
                r.sizeBytes = SearchCore.parseSize(smTd.group(1));
            } else {
                String afterAnchor = block;
                int firstCloseA = block.indexOf("</a>");
                if (firstCloseA > 0) afterAnchor = block.substring(firstCloseA + 4);
                Matcher sm = PAT_SIZE.matcher(afterAnchor);
                if (sm.find()) r.sizeBytes = SearchCore.parseSize(sm.group(1) + " " + sm.group(2));
            }
            Matcher seed = PAT_SEED.matcher(block);
            if (seed.find()) r.seeders = SearchCore.parseInt(seed.group(1));
            SearchCore.Result previous = rows.putIfAbsent(r.key, r);
            if (previous != null) previous.merge(r);
        }
        return new ArrayList<>(rows.values());
    }
}
