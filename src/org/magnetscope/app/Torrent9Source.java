package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Map;
import java.util.concurrent.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Torrent9 public HTML search; magnet hashes live on each result's detail page. */
public final class Torrent9Source implements SearchCore.Source {
    private static final String ORIGIN = "https://www7.torrent9.to";
    private static final String FALLBACK = "https://www.torrent9.club";
    private static final String THIRD = "https://torrent9.to";
    private static final String LABEL = "Torrent9";
    private static final String NOTE = "站点搜索与详情提供公开磁链 · 未测做种状态";
    private static final int MAX_DETAILS = 8;
    private static final Pattern HASH = Pattern.compile("(?i)xt=urn:btih:([a-f0-9]{40}|[a-z2-7]{32})");
    private static final String[] READERS = {"https://r.jinaai.cn/", "https://r.jina.ai/"};
    interface Fetcher { byte[] get(String url) throws IOException; }
    interface HeaderFetcher { byte[] get(String url, Map<String, String> headers) throws IOException; }
    interface DetailBatch { List<byte[]> get(List<String> urls) throws IOException; }
    interface SearchBatch { List<byte[]> get(List<String> urls) throws IOException; }
    private final Fetcher fetcher;
    private final HeaderFetcher headerFetcher;
    private final DetailBatch detailBatch;
    private final SearchBatch searchBatch;

    public Torrent9Source() { this(SearchCore::get, SearchCore::readerGet); }
    Torrent9Source(Fetcher fetcher) { this(fetcher, (HeaderFetcher) null, null); }
    Torrent9Source(Fetcher fetcher, HeaderFetcher headerFetcher) { this(fetcher, headerFetcher, null, null); }
    Torrent9Source(Fetcher fetcher, DetailBatch detailBatch) { this(fetcher, null, detailBatch, null); }
    Torrent9Source(Fetcher fetcher, HeaderFetcher headerFetcher, DetailBatch detailBatch) { this(fetcher, headerFetcher, detailBatch, null); }
    Torrent9Source(SearchBatch searchBatch, DetailBatch detailBatch) { this(SearchCore::get, null, detailBatch, searchBatch); }
    Torrent9Source(Fetcher fetcher, HeaderFetcher headerFetcher, DetailBatch detailBatch, SearchBatch searchBatch) {
        this.fetcher = fetcher;
        this.headerFetcher = headerFetcher;
        this.detailBatch = detailBatch;
        this.searchBatch = searchBatch;
    }

    @Override public String id() { return "torrent9"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String keyword = query.trim();
        String path = page == 1
            ? "/search_torrent/" + SearchCore.enc(keyword.replace(' ', '-')) + ".html"
            : "/search_torrent/" + SearchCore.enc(keyword.replace(' ', '-')) + "/page-" + page;
        // Search mirrors are independent; run them concurrently so a slow host
        // cannot consume the whole per-source display budget.
        List<Candidate> candidates = new ArrayList<>();
        IOException searchFailure = null;
        if (searchBatch != null) {
            List<String> searchUrls = new ArrayList<>();
            for (String origin : new String[] { ORIGIN, FALLBACK, THIRD }) searchUrls.add(origin + path);
            List<byte[]> searchBodies;
            try { searchBodies = searchBatch.get(searchUrls); }
            catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                searchFailure = failure;
                searchBodies = new ArrayList<>();
            }
            for (int i = 0; i < searchBodies.size() && i < searchUrls.size(); i++) {
                Document doc = Jsoup.parse(new String(searchBodies.get(i), StandardCharsets.UTF_8), searchUrls.get(i));
                if (isChallenge(doc)) continue;
                List<Candidate> found = collect(doc, keyword);
                if (!found.isEmpty()) { candidates.addAll(found); break; }
            }
        }
        if (searchBatch == null || candidates.isEmpty()) {
            // A bridge batch can fail as a whole when the shared browser is busy.
            // The public mirrors and Reader fallback remain valid for this source.
            searchFailure = null;
            String[] origins = new String[] { ORIGIN, FALLBACK, THIRD };
            ExecutorService searchPool = ParallelFetch.scopedPool(origins.length);
            CompletionService<List<Candidate>> completion = new ExecutorCompletionService<>(searchPool);
            for (String origin : origins) {
                completion.submit(() -> {
                    Document doc = document(origin + path);
                    if (isChallenge(doc)) throw new IOException("Torrent9 返回安全验证页");
                    return collect(doc, keyword);
                });
            }
            try {
                long deadline = System.currentTimeMillis() + 9000L;
                for (int i = 0; i < origins.length; i++) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                    long remaining = deadline - System.currentTimeMillis();
                    if (remaining <= 0) break;
                    Future<List<Candidate>> task = completion.poll(remaining, TimeUnit.MILLISECONDS);
                    if (task == null) break;
                    try {
                        List<Candidate> found = task.get();
                        if (found != null && !found.isEmpty()) { candidates.addAll(found); break; }
                    } catch (ExecutionException failure) {
                        if (failure.getCause() instanceof IOException) searchFailure = (IOException) failure.getCause();
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new java.io.InterruptedIOException("已取消");
            } finally {
                searchPool.shutdownNow();
            }
        }
        if (candidates.isEmpty()) {
            if (searchFailure != null) throw searchFailure;
            return new ArrayList<>();
        }
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        IOException last = null;
        boolean detailFallback = detailBatch == null;
        if (!detailFallback) {
            List<String> detailUrls = new ArrayList<>();
            for (Candidate candidate : candidates) detailUrls.add(candidate.url);
            List<byte[]> bodies;
            try { bodies = detailBatch.get(detailUrls); }
            catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                last = failure;
                bodies = new ArrayList<>();
            }
            for (int i = 0; i < candidates.size(); i++) {
                if (i >= bodies.size()) break;
                SearchCore.Result result = resolve(Jsoup.parse(new String(bodies.get(i), StandardCharsets.UTF_8), candidates.get(i).url), candidates.get(i));
                if (result == null) continue;
                SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                if (previous != null) previous.merge(result);
            }
            if (rows.isEmpty()) detailFallback = true;
        }
        if (detailFallback) {
        ExecutorService pool = ParallelFetch.scopedPool(Math.min(8, candidates.size()));
        try {
            List<Future<SearchCore.Result>> pending = new ArrayList<>();
            for (Candidate candidate : candidates) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                pending.add(pool.submit(() -> resolve(candidate)));
            }
            for (Future<SearchCore.Result> future : pending) {
                try {
                    SearchCore.Result result = future.get();
                    if (result == null) continue;
                    SearchCore.Result previous = rows.putIfAbsent(result.key, result);
                    if (previous != null) previous.merge(result);
                } catch (ExecutionException failure) {
                    Throwable cause = failure.getCause();
                    if (cause instanceof IOException) last = (IOException) cause;
                    else throw new IOException("Torrent9 详情读取失败", cause);
                }
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException("已取消");
        } finally {
            pool.shutdownNow();
        }
        }
        if (rows.isEmpty() && last != null) throw last;
        return new ArrayList<>(rows.values());
    }


    /** The site mixes related popular rows into a keyword page; keep only keyword rows. */
    static List<Candidate> collect(Document doc, String keyword) {
        List<Candidate> candidates = new ArrayList<>();
        String lower = keyword.toLowerCase(Locale.ROOT);
        for (Element row : doc.select("table.table-striped tbody tr")) {
            if (candidates.size() >= MAX_DETAILS) break;
            Element link = row.selectFirst("a[title][href^=/torrent/]");
            if (link == null) continue;
            String title = link.attr("title").trim();
            String detail = link.absUrl("href");
            if (title.isEmpty() || !detail.startsWith("https://") || !relevant(title, lower)) continue;
            String size = "", date = "", seeds = "";
            for (Element cell : row.select("td")) {
                String value = cell.text().trim();
                if (value.matches("(?i).*\\d+\\s*(?:mo|go|ko|gb|mb|kb).*")) size = value;
                else if (value.matches("\\d{2}/\\d{2}/\\d{4}")) date = value;
                else if (cell.selectFirst("span.seed_ok") != null) seeds = value.replaceAll("[^0-9]", "");
            }
            candidates.add(new Candidate(detail, title, size, date, seeds));
        }
        return candidates;
    }

    static boolean relevant(String title, String lowerKeyword) {
        String titleFolded = SearchCore.foldedText(title);
        String kwFolded = SearchCore.foldedText(lowerKeyword);
        if (!kwFolded.isEmpty() && titleFolded.contains(kwFolded)) return true;
        for (String token : kwFolded.split("[^\\p{L}\\p{N}]+")) {
            if (token.length() >= 2 && titleFolded.contains(token)) return true;
        }
        return false;
    }

    private SearchCore.Result resolve(Candidate candidate) throws IOException {
        return resolve(document(candidate.url), candidate);
    }

    private SearchCore.Result resolve(Document detail, Candidate candidate) throws IOException {
        String magnet = magnet(detail);
        if (magnet == null) return null;
        SearchCore.Result result;
        try {
            result = new SearchCore.Result(candidate.title, magnet, candidate.url, LABEL, NOTE);
        } catch (IllegalArgumentException bad) {
            Matcher hm = HASH.matcher(magnet);
            if (!hm.find()) return null;
            result = new SearchCore.Result(candidate.title,
                "magnet:?xt=urn:btih:" + hm.group(1) + "&dn=" + SearchCore.enc(candidate.title),
                candidate.url, LABEL, NOTE);
        }
        result.sizeBytes = SearchCore.parseSize(candidate.size.replaceAll("(?i)([kmgt])o\\b", "$1B"));
        result.seeders = parseCount(candidate.seeds);
        result.dateMs = parseDate(candidate.date);
        return result;
    }

    static boolean isChallenge(Document doc) {
        String title = doc.title().toLowerCase(Locale.ROOT);
        return title.contains("just a moment") || title.contains("请稍候");
    }

    static String magnet(Document doc) {
        for (Element link : doc.select("a.download[href^=magnet:]")) {
            String value = link.attr("href").trim();
            Matcher hash = HASH.matcher(value);
            if (hash.find() && value.startsWith("magnet:?")) return value;
        }
        return null;
    }

    static long parseDate(String text) {
        if (!text.matches("\\d{2}/\\d{2}/\\d{4}")) return -1;
        try {
            java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("dd/MM/yyyy", Locale.US);
            fmt.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            return fmt.parse(text).getTime();
        } catch (java.text.ParseException ignored) { return -1; }
    }

    static int parseCount(String text) {
        if (text.isEmpty()) return -1;
        try {
            long value = Long.parseLong(text);
            return value >= 0 && value <= Integer.MAX_VALUE ? (int) value : -1;
        } catch (NumberFormatException ignored) { return -1; }
    }

    private static final class Candidate {
        final String url, title, size, date, seeds;
        Candidate(String url, String title, String size, String date, String seeds) {
            this.url = url; this.title = title; this.size = size; this.date = date; this.seeds = seeds;
        }
    }

    /** Direct HTML is preferred; a public reader supplies the same search and detail pages. */
    private Document document(String url) throws IOException {
        IOException directFailure = null;
        try {
            Document direct = Jsoup.parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
            if (!isChallenge(direct)) return direct;
            directFailure = new IOException("Torrent9 returned a challenge page");
        } catch (IOException failure) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("cancelled");
            directFailure = failure;
        }
        if (headerFetcher != null) {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("X-Return-Format", "html");
            headers.put("X-Respond-With", "html");
            headers.put("X-No-Cache", "true");
            headers.put("X-Cache-Tolerance", "0");
            headers.put("X-Timeout", "30");
            for (String reader : READERS) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("cancelled");
                try {
                    Document viaReader = Jsoup.parse(
                        new String(headerFetcher.get(reader + url, headers), StandardCharsets.UTF_8), url);
                    if (!isChallenge(viaReader)) return viaReader;
                } catch (IOException ignored) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("cancelled");
                }
            }
        }
        throw directFailure;
    }
}
