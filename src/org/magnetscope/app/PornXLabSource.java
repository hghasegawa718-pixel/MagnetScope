package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/**
 * PornXLab's public catalogue search. The result page publishes the asset id in
 * its thumbnail URL; the mirror publishes a direct .torrent for that id. The
 * site does not print BTIH in HTML, so each candidate is verified by parsing the
 * real torrent bytes before it enters the aggregate result list.
 */
public final class PornXLabSource implements SearchCore.Source {
    private static final String ORIGIN = "https://www.pornxlab.com";
    private static final String MIRROR = "https://dl.pornxlab.com/bt/";
    private static final String PREFIX = "[pornxlab.com].";
    private static final String LABEL = "PornXLab";
    private static final Pattern ASSET_ID = Pattern.compile("/mini/[0-9]+/([0-9]+)_");

    interface Fetcher { byte[] get(String url) throws IOException; }

    private static final String PTORRENTS_ORIGIN = "https://www.ptorrents.com";
    private final Fetcher fetcher;
    private final Fetcher binaryFetcher;
    private final String origin, sourceId, sourceLabel;
    private final int candidateLimit;

    public PornXLabSource() { this(SearchCore::get); }
    public PornXLabSource(Fetcher fetcher) {
        this(fetcher, ORIGIN, "pornxlab", LABEL, 20);
    }
    public PornXLabSource(Fetcher fetcher, String origin, String sourceId, String sourceLabel, int candidateLimit) {
        this(fetcher, fetcher, origin, sourceId, sourceLabel, candidateLimit);
    }
    PornXLabSource(Fetcher fetcher, Fetcher binaryFetcher, String origin, String sourceId, String sourceLabel, int candidateLimit) {
        if (fetcher == null || origin == null || origin.isEmpty()) throw new IllegalArgumentException("fetcher/origin required");
        this.fetcher = fetcher;
        this.binaryFetcher = binaryFetcher != null ? binaryFetcher : fetcher;
        this.origin = origin.endsWith("/") ? origin.substring(0, origin.length() - 1) : origin;
        this.sourceId = sourceId == null || sourceId.isEmpty() ? "pornxlab" : sourceId;
        this.sourceLabel = sourceLabel == null || sourceLabel.isEmpty() ? LABEL : sourceLabel;
        this.candidateLimit = candidateLimit <= 0 ? Integer.MAX_VALUE : candidateLimit;
    }
    /** Jackett's por nxlab definition lists ptorrents.com as the legacy mirror of the same catalogue. */
    public static PornXLabSource ptorrents(Fetcher fetcher) {
        return new PornXLabSource(fetcher, PTORRENTS_ORIGIN, "ptorrents", "PornXLab（ptorrents）", 12);
    }
    public static PornXLabSource withBinaryBridge(Fetcher htmlFetcher, String bridge) {
        return new PornXLabSource(htmlFetcher, rawTorrentFetcher(bridge), ORIGIN, "pornxlab", LABEL, 20);
    }
    public static PornXLabSource ptorrentsWithBinaryBridge(Fetcher htmlFetcher, String bridge) {
        return new PornXLabSource(htmlFetcher, rawTorrentFetcher(bridge), PTORRENTS_ORIGIN, "ptorrents", "PornXLab（ptorrents）", 12);
    }
    private static Fetcher rawTorrentFetcher(final String bridge) {
        return url -> {
            try {
                byte[] direct = SearchCore.get(url);
                if (direct != null && direct.length > 0 && direct[0] == 'd') return direct;
            } catch (IOException directErr) {
                if (SearchCore.isCancellation(directErr)) throw new java.io.InterruptedIOException("已取消");
                if (bridge == null || bridge.trim().isEmpty()) throw directErr;
            }
            if (bridge != null && !bridge.trim().isEmpty()) {
                List<byte[]> batch = SolverBridge.getBytesBatch(bridge, Arrays.asList(url));
                if (!batch.isEmpty() && batch.get(0) != null && batch.get(0).length > 0) return batch.get(0);
            }
            throw new IOException("PornXLab 种子二进制拉取失败");
        };
    }

    @Override public String id() { return sourceId; }
    @Override public String label() { return sourceLabel; }
    @Override public int timeoutMs() { return 120000; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String keyword = query.trim();
        String url = origin + "/s.php?search=" + SearchCore.enc(keyword)
            + (page > 1 ? "&page=" + page : "");
        String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
        List<Candidate> candidates = parseSearch(body, url, keyword);
        final List<Candidate> selected = candidates.size() > candidateLimit
            ? new ArrayList<>(candidates.subList(0, candidateLimit)) : candidates;
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        int failed = 0;
        List<ParallelFetch.Attempt<SearchCore.Result>> fetched = ParallelFetch.map(
            selected.size(), 8, index -> {
                Candidate candidate = selected.get(index);
                String direct = directUrl(candidate.id);
                SearchCore.Result row = parseTorrent(trimTrailingNul(binaryFetcher.get(direct)), direct);
                if (row == null) return null;
                row.title = candidate.title;
                row.page = candidate.detail;
                row.torrentUrl = direct;
                if (!row.sources.contains(sourceLabel)) { row.sources.clear(); row.sources.add(sourceLabel); }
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
            throw new IOException("PornXLab 搜索命中 " + failed + " 项，但种子元数据均无法解析");
        if (failed > 0) for (SearchCore.Result row : rows.values())
            row.note += " · " + failed + " 项种子元数据读取失败";
        return new ArrayList<>(rows.values());
    }

    static String directUrl(String id) {
        if (id == null || !id.matches("[0-9]+")) throw new IllegalArgumentException("非法的 PornXLab 资产编号");
        return MIRROR + PREFIX + id + ".torrent";
    }

    /** The publisher appends a stray NUL to some responses; bencode requires exact lengths. */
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

    List<Candidate> parseSearch(String body, String requestUrl, String keyword) throws IOException {
        if (body == null) throw new IOException("PornXLab 响应为空");
        Document doc = Jsoup.parse(body, requestUrl);
        String header = doc.selectFirst("h1.keywords-header") == null ? "" : doc.selectFirst("h1.keywords-header").text();
        if (!doc.select("div.image-wrapper").isEmpty() && header.isEmpty())
            throw new IOException("PornXLab 搜索页格式无法识别");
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
            if (title.isEmpty() || !detail.startsWith(origin + "/")) continue;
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
