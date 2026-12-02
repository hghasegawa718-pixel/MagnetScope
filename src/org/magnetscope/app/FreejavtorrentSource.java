package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Public Free JAV Torrent catalogue: derive BTIH from publisher's real .torrent bytes. */
public final class FreejavtorrentSource implements SearchCore.Source {
    private static final String ORIGIN = "https://www.freejavtorrent.com";
    private static final String MIRROR = "https://j.freejavtorrent.com/bt/";
    private static final String PREFIX = "[freejavtorrent.com].";
    private static final String LABEL = "Free JAV Torrent";
    private static final Pattern ASSET_ID = Pattern.compile("/mini/[0-9]+/([0-9]+)[^/\"']*?\\.jpg");

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;

    public FreejavtorrentSource() { this(SearchCore::get); }
    FreejavtorrentSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "freejavtorrent"; }
    @Override public String label() { return LABEL; }
    @Override public int timeoutMs() { return 120000; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String keyword = query.trim();
        String url = ORIGIN + "/s.php?search=" + SearchCore.enc(keyword)
            + (page > 1 ? "&page=" + page : "");
        String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
        List<Candidate> candidates = parseSearch(body, url, keyword);
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        int failed = 0;
        List<ParallelFetch.Attempt<SearchCore.Result>> fetched = ParallelFetch.map(
            candidates.size(), 8, index -> {
                Candidate candidate = candidates.get(index);
                String direct = directUrl(candidate.id);
                SearchCore.Result row = parseTorrent(trimTrailingNul(fetcher.get(direct)), direct);
                if (row == null) return null;
                row.title = candidate.title;
                row.page = candidate.detail;
                row.torrentUrl = direct;
                row.note += " · 站点公开 .torrent 直链";
                return row;
            });
        for (ParallelFetch.Attempt<SearchCore.Result> attempt : fetched) {
            if (attempt.failure != null) { failed++; continue; }
            SearchCore.Result row = attempt.value;
            if (row == null) { failed++; continue; }
            SearchCore.Result previous = rows.putIfAbsent(row.key, row);
            if (previous != null) previous.merge(row);
        }
        if (rows.isEmpty() && failed > 0)
            throw new IOException("Free JAV Torrent 搜索命中 " + failed + " 项，但种子元数据均无法解析");
        if (failed > 0) for (SearchCore.Result row : rows.values())
            row.note += " · " + failed + " 项种子元数据读取失败";
        return new ArrayList<>(rows.values());
    }

    static String directUrl(String id) {
        if (id == null || !id.matches("[0-9]+")) throw new IllegalArgumentException("非法的 Free JAV Torrent 资产编号");
        return MIRROR + PREFIX + id + ".torrent";
    }

    static byte[] trimTrailingNul(byte[] bytes) {
        if (bytes == null) return new byte[0];
        int length = bytes.length;
        while (length > 0 && bytes[length - 1] == 0) length--;
        return Arrays.copyOf(bytes, length);
    }

    static SearchCore.Result parseTorrent(byte[] bytes, String direct) {
        if (bytes == null || bytes.length == 0 || bytes[0] != 'd') return null;
        try {
            return SearchCore.torrent(bytes, LABEL);
        } catch (Exception error) {
            return null;
        }
    }

    static List<Candidate> parseSearch(String body, String requestUrl, String keyword) throws IOException {
        if (body == null) throw new IOException("Free JAV Torrent 响应为空");
        Document doc = Jsoup.parse(body, requestUrl);
        Element header = doc.selectFirst("h1.keywords-header");
        if (!doc.select("div.image-wrapper").isEmpty() && header == null)
            throw new IOException("Free JAV Torrent 搜索页格式无法识别");
        List<Candidate> hits = new ArrayList<>();
        LinkedHashMap<String, Candidate> unique = new LinkedHashMap<>();
        for (Element wrapper : doc.select("div.image-wrapper")) {
            Element image = wrapper.selectFirst("img[src]");
            Element link = wrapper.selectFirst("a.overlay[href]");
            if (image == null || link == null) continue;
            Matcher matcher = ASSET_ID.matcher(image.attr("src"));
            if (!matcher.find()) continue;
            String id = matcher.group(1);
            String title = link.text().replace('\u00a0', ' ').trim();
            String detail = link.absUrl("href");
            if (title.isEmpty() || !detail.startsWith(ORIGIN + "/")) continue;
            if (!AnibtSource.relevant(title + " " + detail, keyword)) continue;
            Candidate candidate = new Candidate(id, title, detail);
            if (unique.putIfAbsent(id, candidate) == null) hits.add(candidate);
        }
        return hits;
    }

    static final class Candidate {
        final String id, title, detail;
        Candidate(String id, String title, String detail) {
            this.id = id; this.title = title; this.detail = detail;
        }
    }
}
