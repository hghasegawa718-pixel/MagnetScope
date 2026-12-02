package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;

/** AniBT's public anime RSS search: one keyword request, no page input, publisher torrent links. */
public final class AnibtSource implements SearchCore.Source {
    private static final String ORIGIN = "https://anibt.net";
    private static final String LABEL = "AniBT";
    private static final Pattern BTIH = Pattern.compile("(?i)^[a-f0-9]{40}$");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public AnibtSource() { this(SearchCore::get); }
    AnibtSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "anibt"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (page > 1) return Collections.emptyList();
        String url = ORIGIN + "/rss/magnets.xml?q=" + SearchCore.enc(query.trim());
        return parse(new String(fetcher.get(url), StandardCharsets.UTF_8), query.trim(), url);
    }

    static List<SearchCore.Result> parse(String body, String keyword, String requestUrl) throws IOException {
        if (body == null) throw new IOException("AniBT 响应为空");
        Document doc = Jsoup.parse(body, requestUrl, Parser.xmlParser());
        if (doc.getElementsByTag("rss").isEmpty() || doc.getElementsByTag("channel").isEmpty())
            throw new IOException("AniBT RSS 格式无法识别");
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (Element item : doc.getElementsByTag("item")) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            Element torrent = item.getElementsByTag("torrent").first();
            if (torrent == null) continue;
            String hash = text(torrent, "infohash");
            if (!BTIH.matcher(hash).matches()) continue;
            String title = text(item, "title");
            String fileName = text(torrent, "filename");
            if (title.isEmpty()) title = fileName;
            String animeTitle = text(item, "anibt:animeTitle");
            String animeTitleEn = text(item, "anibt:animeTitleEnglish");
            String releaseTitle = text(item, "anibt:releaseTitle");
            if (title.isEmpty()) continue;
            if (!relevant(title + " " + fileName + " " + animeTitle + " " + animeTitleEn + " " + releaseTitle, keyword)) continue;
            String lower = hash.toLowerCase(Locale.ROOT);
            String magnet = "magnet:?xt=urn:btih:" + lower + "&dn=" + SearchCore.enc(title);
            String detail = text(item, "link");
            if (!detail.startsWith("https://")) detail = text(torrent, "link");
            if (!detail.startsWith("https://")) detail = requestUrl;
            SearchCore.Result row = new SearchCore.Result(title, magnet, detail, LABEL,
                "信息哈希、大小与时间来自 AniBT 公开 RSS · 站点提供 .torrent 直链 · 未测做种状态");
            String direct = item.getElementsByTag("enclosure").attr("url");
            if (direct.startsWith("https://") && direct.endsWith(".torrent")) row.torrentUrl = direct;
            String fallback = text(item, "anibt:torrentUrl");
            if (row.torrentUrl == null && fallback.startsWith("https://") && fallback.endsWith(".torrent"))
                row.torrentUrl = fallback;
            long size = number(text(torrent, "contentLength"));
            if (size <= 0) size = number(item.getElementsByTag("enclosure").attr("length"));
            if (size > 0) row.sizeBytes = size;
            long date = SearchCore.parseDateRFC822(text(item, "pubDate"));
            if (date > 0) row.dateMs = date;
            SearchCore.Result previous = rows.putIfAbsent(row.key, row);
            if (previous != null) previous.merge(row);
        }
        if (rows.isEmpty() && !doc.getElementsByTag("item").isEmpty())
            throw new IOException("AniBT 条目缺少可验证的信息哈希或关键词命中");
        return new ArrayList<>(rows.values());
    }

    /** The site filters server-side; require the query to survive in published title fields too. */
    static boolean relevant(String text, String keyword) {
        if (text == null || keyword == null) return false;
        String body = SearchCore.foldedText(text);
        String term = SearchCore.foldedText(keyword);
        if (term.isEmpty()) return false;
        if (body.contains(term)) return true;
        String compactBody = body.replaceAll("[^\\p{L}\\p{N}]", "");
        String[] words = term.split("[^\\p{L}\\p{N}]+");
        boolean hasMultiChar = false;
        for (String w : words) {
            if (w.length() >= 2) { hasMultiChar = true; break; }
        }
        boolean checked = false;
        for (String word : words) {
            if (word.length() < 2 && (hasMultiChar || word.isEmpty() || !SearchCore.isCjkCodePoint(word.codePointAt(0)))) continue;
            String compact = word.replaceAll("[^\\p{L}\\p{N}]", "");
            if (!compact.isEmpty()) {
                checked = true;
                if (!compactBody.contains(compact)) return false;
            }
        }
        return checked || compactBody.contains(term.replaceAll("[^\\p{L}\\p{N}]", ""));
    }

    private static String text(Element parent, String tag) {
        Element child = parent.getElementsByTag(tag).first();
        return child == null ? "" : child.text().trim();
    }

    private static long number(String value) {
        try { return Long.parseLong(value.trim()); }
        catch (Exception e) { return -1; }
    }
}
