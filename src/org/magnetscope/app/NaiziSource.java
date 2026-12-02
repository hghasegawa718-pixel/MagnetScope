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

/** naizi.icu publishes BTIH in /detail/<hash> routes; detail pages carry the magnet and file list. */
public final class NaiziSource implements SearchCore.Source {
    private static final String ORIGIN = "https://naizi.icu";
    private static final String LABEL = "磁力世界（naizi）";
    private static final Pattern HASH = Pattern.compile("(?i)[a-f0-9]{40}");
    private static final Pattern DATE = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})");
    private static final Pattern SIZE_PATTERN = Pattern.compile("([0-9][0-9.,]*\\s*[KMGTPE]?B)", Pattern.CASE_INSENSITIVE);

    public interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    public NaiziSource() { this(SearchCore::get); }
    public NaiziSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "naizi"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    static String searchUrl(String query, int page) {
        String base = ORIGIN + "/list/" + SearchCore.enc(query.trim());
        return page <= 1 ? base : base + "?page=" + page;
    }

    private String get(String url) throws IOException {
        return new String(fetcher.get(url), StandardCharsets.UTF_8);
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = searchUrl(query, page);
        List<Ref> refs = parseSearch(get(url), url);
        int limit = Math.min(refs.size(), 8);
        List<ParallelFetch.Attempt<SearchCore.Result>> details = ParallelFetch.map(limit, 8, index -> {
            String detail = get(refs.get(index).detail);
            SearchCore.Result enriched = parseDetail(detail, refs.get(index));
            if (enriched == null) throw new IOException("磁力世界详情页没有可用磁链");
            return enriched;
        });
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (int i = 0; i < refs.size(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Ref ref = refs.get(i);
            SearchCore.Result r = i < limit && details.get(i) != null ? details.get(i).value : null;
            if (r == null) r = searchResult(ref, url);
            SearchCore.Result prev = rows.putIfAbsent(r.key, r);
            if (prev != null) prev.merge(r);
        }
        return new ArrayList<>(rows.values());
    }

    static List<Ref> parseSearch(String html, String requestUrl) {
        Document doc = Jsoup.parse(html, requestUrl);
        List<Ref> out = new ArrayList<>();
        for (Element card : doc.select("div.list-item")) {
            if (Thread.currentThread().isInterrupted()) return out;
            Element link = card.selectFirst("h5 a[href^=/detail/]");
            if (link == null) continue;
            Matcher hash = HASH.matcher(link.attr("href"));
            if (!hash.find()) continue;
            String title = link.text().trim();
            if (title.isEmpty()) continue;
            Ref ref = new Ref(hash.group().toLowerCase(Locale.ROOT), title, link.absUrl("href"));
            String meta = card.selectFirst("div.meta") == null ? "" : card.selectFirst("div.meta").text();
            Matcher size = SIZE_PATTERN.matcher(meta.replace('\u00a0', ' ').replace('\u202f', ' '));
            if (size.find()) ref.size = SearchCore.parseSize(size.group());
            Matcher date = DATE.matcher(meta);
            if (date.find()) ref.date = SearchCore.parseDateIso(date.group(1));
            out.add(ref);
        }
        return out;
    }

    static SearchCore.Result searchResult(Ref ref, String requestUrl) {
        SearchCore.Result r = new SearchCore.Result(ref.title,
            "magnet:?xt=urn:btih:" + ref.hash + "&dn=" + SearchCore.enc(ref.title), ref.detail, LABEL,
            "BTIH 来自公开搜索页的 /detail/{hash} 路由，大小与日期来自同一行 · 未测做种状态");
        if (ref.size > 0) r.sizeBytes = ref.size;
        if (ref.date > 0) r.dateMs = ref.date;
        return r;
    }

    static SearchCore.Result parseDetail(String html, Ref ref) {
        Document doc = Jsoup.parse(html);
        Element magnet = doc.selectFirst("input#magnet-link[value^=magnet:?xt=urn:btih:]");
        if (magnet == null) return null;
        Matcher hash = HASH.matcher(magnet.attr("value"));
        if (!hash.find()) return null;
        String btih = hash.group().toLowerCase(Locale.ROOT);
        String title = doc.selectFirst("h1") == null ? ref.title : doc.selectFirst("h1").text().trim();
        if (title.isEmpty()) title = ref.title;
        SearchCore.Result r = new SearchCore.Result(title,
            "magnet:?xt=urn:btih:" + btih + "&dn=" + SearchCore.enc(title), ref.detail, LABEL,
            "BTIH 来公开详情页，大小写与收录时间、文件列表来自同一页 · 未测做种状态");
        if (ref.size > 0) r.sizeBytes = ref.size; else r.sizeBytes = detailSize(doc);
        if (ref.date > 0) r.dateMs = ref.date; else r.dateMs = detailDate(doc);
        for (Element item : doc.select("div.item")) {
            Element name = item.selectFirst("span");
            if (name == null) continue;
            String value = name.text().trim();
            if (!value.isEmpty()) r.addFileName(value);
            if (r.sourceFileNames.size() >= 12) break;
        }
        return r;
    }
    private static long detailSize(Document doc) {
        Element tag = doc.selectFirst("strong[data-lang-key=fileSize]");
        if (tag == null || tag.parent() == null) return -1;
        String text = tag.parent().text().replace(tag.text(), "").trim();
        return SearchCore.parseSize(text);
    }
    private static long detailDate(Document doc) {
        Element tag = doc.selectFirst("strong[data-lang-key=inclusionTime]");
        if (tag == null || tag.parent() == null) return -1;
        String text = tag.parent().text().replace(tag.text(), "").trim();
        Matcher m = DATE.matcher(text);
        return m.find() ? SearchCore.parseDateIso(m.group(1)) : -1;
    }
    static final class Ref {
        final String hash, title, detail;
        long size = -1, date = -1;
        Ref(String hash, String title, String detail) { this.hash = hash; this.title = title; this.detail = detail; }
    }
}

