package org.magnetscope.app;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/**
 * MyPornClub public catalogue. The keyword route publishes detail links and
 * pagination; each detail page publishes the publisher's magnet and an HTTPS
 * .torrent direct link. BTIH comes from the site's own magnet, never from a
 * made-up hash. The public Jina Reader HTML endpoint keeps these selectors and
 * is used only when the origin cannot be read directly.
 */
public final class MyPornClubSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("/t/([^?]+)");
    private static final Pattern PAT_HOISTED_2 = Pattern.compile("(?i)([0-9.,]+)\\s*(b|kb|mb|gb|tb)");
    private static final Pattern PAT_HOISTED_3 = Pattern.compile("(?:^|&)xl=([0-9]+)");
    private static final String ORIGIN = "https://www.myporn.club";
    private static final String READER = "https://r.jinaai.cn/";
    private static final String BACKUP_READER = "https://r.jina.ai/";
    private static final String LABEL = "MyPornClub";
    private static final int DETAIL_LIMIT = 24;
    private static final int BATCH_DETAIL_LIMIT = 12;
    private static final Pattern BTIH = Pattern.compile("urn:btih:([a-fA-F0-9]{40})");
    private static final Pattern PAGE_COUNT = Pattern.compile("Page\\s+(\\d+)\\s+of\\s+(\\d+)");
    private static final Map<String, String> READER_HEADERS = Collections.singletonMap("X-Respond-With", "html");

    interface Fetcher { byte[] get(String url) throws IOException; }
    interface BatchFetcher { List<byte[]> get(List<String> urls) throws IOException; }
    private final Fetcher fetcher, reader;
    private final BatchFetcher batch;

    public MyPornClubSource() {
        this(SearchCore::get, url -> SearchCore.readerGet(url, READER_HEADERS));
    }
    MyPornClubSource(Fetcher fetcher) { this(fetcher, url -> { throw new IOException("no reader configured"); }, null); }
    MyPornClubSource(Fetcher fetcher, Fetcher reader) { this(fetcher, reader, null); }
    MyPornClubSource(Fetcher fetcher, Fetcher reader, BatchFetcher batch) {
        this.fetcher = fetcher;
        this.reader = reader;
        this.batch = batch;
    }

    /** Fetch the keyword page and its detail pages in one browser-bridge batch. */
    public static MyPornClubSource withBatch(Fetcher fetcher, Fetcher reader, String bridge) {
        if (bridge == null || bridge.trim().isEmpty()) return new MyPornClubSource(fetcher, reader);
        SolverBridge solver = new SolverBridge(bridge);
        return new MyPornClubSource(fetcher, reader, solver::getBatch);
    }

    @Override public String id() { return "mypornclub"; }
    @Override public String label() { return LABEL; }
    @Override public int timeoutMs() { return 210000; }

    static String readerUrl(String target) { return READER + SearchCore.enc(target); }
    static String backupReaderUrl(String target) { return BACKUP_READER + SearchCore.enc(target); }

    private static boolean isReaderInvalid(String viaReader) {
        if (viaReader == null || viaReader.isEmpty() || ProjectJavSource.isBrowserError(viaReader)) return true;
        String lower = viaReader.toLowerCase(Locale.ROOT);
        return lower.contains("just a moment") || lower.contains("security verification") || lower.contains("err_connection_");
    }

    private String fetch(String url) throws IOException { return fetch(url, new boolean[1], false); }

    private String fetch(String url, boolean[] usedReader, boolean preferReader) throws IOException {
        if (preferReader) usedReader[0] = true;
        IOException directFailure = null;
        if (!preferReader) {
            try {
                String directBody = new String(fetcher.get(url), StandardCharsets.UTF_8);
                if (!SolverBridge.isChallenge(directBody)) return directBody;
                directFailure = new IOException("MyPornClub 返回挑战页");
                usedReader[0] = true;
            } catch (IOException direct) {
                if (SearchCore.isCancellation(direct)) throw new InterruptedIOException("已取消");
                usedReader[0] = true;
                directFailure = direct;
            }
        }
        IOException primaryReaderErr = null;
        try {
            String viaReader = new String(reader.get(readerUrl(url)), StandardCharsets.UTF_8);
            if (!isReaderInvalid(viaReader)) return viaReader;
            primaryReaderErr = new IOException("MyPornClub Reader 返回挑战页");
        } catch (IOException readerErr) {
            if (SearchCore.isCancellation(readerErr)) throw new InterruptedIOException("已取消");
            primaryReaderErr = readerErr;
        }
        try {
            String viaBackup = new String(reader.get(backupReaderUrl(url)), StandardCharsets.UTF_8);
            if (!isReaderInvalid(viaBackup)) return viaBackup;
        } catch (IOException backupErr) {
            if (SearchCore.isCancellation(backupErr)) throw new InterruptedIOException("已取消");
            if (primaryReaderErr != null) primaryReaderErr.addSuppressed(backupErr);
            else primaryReaderErr = backupErr;
        }
        if (directFailure != null) throw directFailure;
        if (primaryReaderErr != null) throw primaryReaderErr;
        throw new IOException("MyPornClub Reader 返回挑战页");
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String keyword = query.trim().replaceAll("\\s+", "-");
        String url = searchUrl(keyword, page);
        if (batch != null) {
            List<SearchCore.Result> combined = combinedBatchSearch(batch, url, query.trim());
            if (!combined.isEmpty()) return combined;
        }
        boolean[] searchReader = new boolean[1];
        String body = fetch(url, searchReader, false);
        boolean detailReader = searchReader[0];
        int detailLimit = detailReader ? 4 : DETAIL_LIMIT;
        PageInfo found = parseSearch(body, url, query.trim());
        int attempted = Math.min(detailLimit, found.candidates.size());
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        int failed = 0;
        List<ParallelFetch.Attempt<SearchCore.Result>> fetched = ParallelFetch.map(
            attempted, detailReader ? 4 : 6, index -> {
                Candidate candidate = found.candidates.get(index);
                String detailBody = fetch(candidate.detail, new boolean[1], detailReader);
                MagnetInfo info = parseDetail(detailBody, candidate.detail);
                SearchCore.Result row;
                try {
                    row = new SearchCore.Result(candidate.title, info.magnet,
                        candidate.detail, LABEL, "信息哈希与种子直链来自 MyPornClub · 未测做种状态");
                } catch (IllegalArgumentException bad) {
                    Matcher hm = BTIH.matcher(info.magnet);
                    if (!hm.find()) throw new IOException("MyPornClub 磁链格式无效", bad);
                    row = new SearchCore.Result(candidate.title,
                        "magnet:?xt=urn:btih:" + hm.group(1).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(candidate.title),
                        candidate.detail, LABEL, "信息哈希与种子直链来自 MyPornClub · 未测做种状态");
                }
                row.torrentUrl = info.direct;
                row.sizeBytes = info.sizeBytes >= 0 ? info.sizeBytes : candidate.sizeBytes;
                row.seeders = candidate.seeders;
                row.note += " · 站点公开 .torrent 直链";
                return row;
            });
        for (ParallelFetch.Attempt<SearchCore.Result> attempt : fetched) {
            if (attempt.failure != null) { failed++; continue; }
            SearchCore.Result row = attempt.value;
            SearchCore.Result previous = rows.putIfAbsent(row.key, row);
            if (previous != null) previous.merge(row);
        }
        if (rows.isEmpty() && failed > 0)
            throw new IOException("MyPornClub 搜索命中 " + failed + " 项，但详情均无法解析");
        if (detailReader && attempted >= detailLimit) for (SearchCore.Result row : rows.values())
            row.note += " · Reader 回退下本页最多解析前 " + detailLimit + " 项详情";
        if (failed > 0) for (SearchCore.Result row : rows.values())
            row.note += " · " + failed + " 项详情读取失败";
        return new ArrayList<>(rows.values());
    }



    static List<SearchCore.Result> combinedBatchSearch(BatchFetcher batch, String url, String keyword) {
        try {
            List<byte[]> first = batch.get(java.util.Collections.singletonList(url));
            if (first == null || first.isEmpty()) return new ArrayList<>();
            String body = new String(first.get(0), StandardCharsets.UTF_8);
            if (body.isEmpty() || SolverBridge.isChallenge(body)) return new ArrayList<>();
            PageInfo found = parseSearch(body, url, keyword);
            List<String> targets = new ArrayList<>();
            for (Candidate candidate : found.candidates) {
                if (targets.size() >= BATCH_DETAIL_LIMIT) break;
                targets.add(candidate.detail);
            }
            if (targets.isEmpty()) return new ArrayList<>();
            List<byte[]> bodies = batch.get(targets);
            if (bodies == null) return new ArrayList<>();
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            for (int i = 0; i < targets.size() && i < bodies.size(); i++) {
                try {
                    Candidate candidate = found.candidates.get(i);
                    MagnetInfo info = parseDetail(new String(bodies.get(i), StandardCharsets.UTF_8), targets.get(i));
                    SearchCore.Result row;
                    try {
                        row = new SearchCore.Result(candidate.title, info.magnet,
                            candidate.detail, LABEL, "信息哈希与种子直链来自 MyPornClub · 未测做种状态");
                    } catch (IllegalArgumentException bad) {
                        Matcher hm = BTIH.matcher(info.magnet);
                        if (!hm.find()) continue;
                        row = new SearchCore.Result(candidate.title,
                            "magnet:?xt=urn:btih:" + hm.group(1).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(candidate.title),
                            candidate.detail, LABEL, "信息哈希与种子直链来自 MyPornClub · 未测做种状态");
                    }
                    row.torrentUrl = info.direct;
                    row.sizeBytes = info.sizeBytes >= 0 ? info.sizeBytes : candidate.sizeBytes;
                    row.seeders = candidate.seeders;
                    row.note += " · 站点公开 .torrent 直链";
                    SearchCore.Result previous = rows.putIfAbsent(row.key, row);
                    if (previous != null) previous.merge(row);
                } catch (IOException ignored) { }
            }
            return new ArrayList<>(rows.values());
        } catch (IOException failure) {
            if (Thread.currentThread().isInterrupted()) return new ArrayList<>();
            return new ArrayList<>();
        }
    }

    static String searchUrl(String keyword, int page) {
        if (keyword == null || keyword.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        return ORIGIN + "/s/" + SearchCore.encPathSegment(keyword.trim()) + (page > 1 ? "/" + page : "");
    }

    static PageInfo parseSearch(String body, String requestUrl, String keyword) throws IOException {
        if (body == null) throw new IOException("MyPornClub 响应为空");
        Document doc = Jsoup.parse(body, requestUrl);
        Elements blocks = doc.select("div.torrents_list > div.torrent_element");
        if (blocks.isEmpty()) {
            if (doc.title().contains("Torrents On MyPorn")) return new PageInfo(new ArrayList<>(), false);
            throw new IOException("MyPornClub 搜索页格式无法识别");
        }
        List<Candidate> hits = new ArrayList<>();
        LinkedHashMap<String, Candidate> unique = new LinkedHashMap<>();
        for (Element block : blocks) {
            Element link = block.selectFirst("a[href^='/t/'][title]");
            if (link == null) continue;
            String id = block.attr("data-alphaid");
            if (id.isEmpty()) {
                Matcher idMatch = PAT_HOISTED_1.matcher(link.attr("href"));
                if (idMatch.find()) id = idMatch.group(1);
            }
            if (id.isEmpty()) continue;
            String title = titleOf(block, link);
            String detail = link.absUrl("href");
            if (title.isEmpty() || !detail.startsWith(ORIGIN + "/t/")) continue;
            if (keyword != null && !AnibtSource.relevant(title + " " + detail, keyword)) continue;
            int seeders = number(block.selectFirst("span.teiv_seeders") == null
                ? "" : block.selectFirst("span.teiv_seeders").text());
            long size = sizeOf(block);
            Candidate candidate = new Candidate(id, title, detail, seeders, size);
            if (unique.putIfAbsent(id, candidate) == null) hits.add(candidate);
        }
        Matcher pages = PAGE_COUNT.matcher(doc.text());
        boolean hasNext = doc.selectFirst("a.pagpn") != null;
        if (pages.find()) {
            try { hasNext = Integer.parseInt(pages.group(1)) < Integer.parseInt(pages.group(2)); }
            catch (RuntimeException ignored) { /* keep the link-based answer */ }
        }
        return new PageInfo(hits, hasNext);
    }

    private static String titleOf(Element block, Element link) {
        Element span = block.selectFirst("span.torrent_element_text_span");
        if (span != null) {
            Element copy = span.clone();
            for (Element tag : copy.select("i")) tag.remove();
            String value = copy.text().replace('\u00a0', ' ').trim();
            if (!value.isEmpty()) return value;
        }
        String fallback = link.attr("title");
        int cut = fallback.length();
        for (String marker : new String[] {"\r", "\n", "http://", "https://", " #"}) {
            int at = fallback.indexOf(marker);
            if (at >= 0) cut = Math.min(cut, at);
        }
        return fallback.substring(0, cut).trim();
    }

    private static long sizeOf(Element block) {
        Element sizeCell = null;
        for (Element cell : block.select("span.teiv")) {
            if (cell.text().matches("(?i)[0-9.,]+\\s*(b|kb|mb|gb|tb)")) { sizeCell = cell; break; }
        }
        if (sizeCell == null) return -1;
        Matcher matcher = PAT_HOISTED_2
            .matcher(sizeCell.text());
        if (!matcher.find()) return -1;
        try {
            double value = Double.parseDouble(matcher.group(1).replace(",", ""));
            String unit = matcher.group(2).toLowerCase(Locale.ROOT);
            long multiplier = unit.equals("tb") ? 1L << 40 : unit.equals("gb") ? 1L << 30
                : unit.equals("mb") ? 1L << 20 : unit.equals("kb") ? 1L << 10 : 1L;
            return (long) (value * multiplier);
        } catch (NumberFormatException error) { return -1; }
    }

    private static int number(String value) {
        try { return Integer.parseInt(value.replaceAll("[^0-9]", "")); }
        catch (Exception error) { return -1; }
    }

    static MagnetInfo parseDetail(String body, String requestUrl) throws IOException {
        if (body == null) throw new IOException("MyPornClub 详情为空");
        Document doc = Jsoup.parse(body, requestUrl);
        Element magnet = doc.selectFirst("a[href^=\"magnet:?xt=\"]");
        if (magnet == null) throw new IOException("MyPornClub 详情没有站点磁链");
        String link = magnet.attr("href");
        if (!BTIH.matcher(link).find()) throw new IOException("MyPornClub 磁链没有有效 BTIH");
        Element download = doc.selectFirst("a[href*=\"download.php\"]");
        if (download == null) throw new IOException("MyPornClub 详情没有种子直链");
        String direct = download.absUrl("href");
        if (direct.startsWith("//")) direct = "https:" + direct;
        if (!direct.startsWith("https://") || !direct.contains("download.php"))
            throw new IOException("MyPornClub 种子直链不可用");
        long size = -1;
        Matcher xl = PAT_HOISTED_3.matcher(link);
        if (xl.find()) { try { size = Long.parseLong(xl.group(1)); } catch (NumberFormatException ignored) {} }
        return new MagnetInfo(link, direct, size);
    }

    static final class Candidate {
        final String id, title, detail;
        final int seeders;
        final long sizeBytes;
        Candidate(String id, String title, String detail, int seeders, long sizeBytes) {
            this.id = id; this.title = title; this.detail = detail;
            this.seeders = seeders; this.sizeBytes = sizeBytes;
        }
    }
    static final class PageInfo {
        final List<Candidate> candidates;
        final boolean hasNext;
        PageInfo(List<Candidate> candidates, boolean hasNext) {
            this.candidates = candidates; this.hasNext = hasNext;
        }
    }
    static final class MagnetInfo {
        final String magnet, direct;
        final long sizeBytes;
        MagnetInfo(String magnet, String direct, long sizeBytes) {
            this.magnet = magnet; this.direct = direct; this.sizeBytes = sizeBytes;
        }
    }
}