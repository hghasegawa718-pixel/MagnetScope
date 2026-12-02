package org.magnetscope.app;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * S1232 jtorrent.net: the site reads a public static index at index.jtorrent.net.
 * We parse only the bucket and shard pointers from the release manifest, use the
 * third-party-unverified posting slice (the slice that actually publishes BTIH),
 * and hydrate the selected document shards. The manifest body is cached per release.
 */
public final class JTorrentSource implements SearchCore.Source {
    public interface Fetcher { byte[] get(String url, Map<String, String> headers) throws IOException; }
    interface PageFetcher { String get(String query, int page) throws IOException; }
    private static final String BACKEND = "https://index.jtorrent.net/";
    private static final String LABEL = "JTorrent";
    private static final int LIMIT = 10;
    private static final Pattern SHARD = Pattern.compile(
        "(?s)\\{\\s*\"bytes\"\\s*:\\s*\\d+\\s*,\\s*\"count\"\\s*:\\s*\\d+\\s*,\\s*\"end_doc_id\"\\s*:\\s*(\\d+)\\s*,\\s*\"id\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"path\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"start_doc_id\"\\s*:\\s*(\\d+)");
    private static final Pattern BUCKET = Pattern.compile(
        "(?s)\\{\\s*\"bytes\"\\s*:\\s*\\d+\\s*,\\s*\"id\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"part\"\\s*:\\s*\\d+\\s*,\\s*\"path\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern TOKEN = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Pattern BTIH = Pattern.compile("(?i)(?<![a-f0-9])[a-f0-9]{40}(?![a-f0-9])");

    private static volatile Cache cache;
    private static final class Cache {
        String release;
        final Map<String, List<String>> buckets = new HashMap<String, List<String>>();
        final List<Shard> shards = new ArrayList<Shard>();
        int thirdPartyIndex = 1;
    }
    private static final class Shard {
        final long start, end; final String path;
        Shard(long start, long end, String path) { this.start=start; this.end=end; this.path=path; }
    }
    private static final Pattern SCOPES_BLOCK = Pattern.compile("(?s)\"scopes\"\\s*:\\s*\\[(.*?)\\]");
    private static final Pattern QUOTED_STRING = Pattern.compile("\"([^\"]*)\"");
    private final Fetcher fetcher;
    private final PageFetcher pageFetcher;
    public JTorrentSource() { this(JTorrentSource::defaultFetch, null); }
    JTorrentSource(Fetcher fetcher) { this(fetcher, null); }
    private JTorrentSource(Fetcher fetcher, PageFetcher pageFetcher) { this.fetcher = fetcher; this.pageFetcher = pageFetcher; }
    public static JTorrentSource withBridge(String bridge) {
        return new JTorrentSource(JTorrentSource::defaultFetch, (q, p) -> SolverBridge.getJTorrentHits(bridge, q, p));
    }
    private static String sanitizeBackendPath(String raw) throws IOException {
        if (raw == null) throw new IOException("JTorrent 分片路径为空");
        String p = raw.trim();
        while (p.startsWith("/")) p = p.substring(1);
        if (p.isEmpty() || p.contains("..") || p.contains("://") || p.contains("\\") || p.contains("@") || p.indexOf(' ') >= 0) {
            throw new IOException("拒绝非法的 JTorrent 分片路径");
        }
        return p;
    }
    private static JSONObject parseObject(String text) throws IOException {
        try { return new JSONObject(text); } catch (Exception bad) { throw new IOException("JTorrent JSON 对象解析失败", bad); }
    }
    private static JSONArray parseArray(String text) throws IOException {
        try { return new JSONArray(text); } catch (Exception bad) { throw new IOException("JTorrent JSON 数组解析失败", bad); }
    }
    static byte[] defaultFetch(String url, Map<String, String> headers) throws IOException {
        return SearchCore.getWithHeaders(url, headers);
    }
    static List<SearchCore.Result> parseCompact(String body) throws IOException {
        JSONObject root;
        try { root = new JSONObject(body); }
        catch (Exception bad) { throw new IOException("JTorrent 桥结果无法识别", bad); }
        JSONArray hits = root.optJSONArray("hits");
        if (hits == null) throw new IOException("JTorrent 桥结果缺少 hits");
        LinkedHashMap<String, SearchCore.Result> out = new LinkedHashMap<String, SearchCore.Result>();
        for (int i=0;i<hits.length();i++) {
            JSONObject item = hits.optJSONObject(i);
            if (item == null) continue;
            String hash = item.optString("hash", "");
            if (!BTIH.matcher(hash).matches() || SearchCore.isAllSameHex(hash)) continue;
            String lowerHash = hash.toLowerCase(Locale.ROOT);
            String title = item.optString("title", lowerHash);
            String magnet = item.optString("magnet", "magnet:?xt=urn:btih:" + lowerHash);
            String details = item.optString("details", BACKEND);
            if (!SearchCore.canFetchUrl(details)) details = BACKEND;
            String note = "JTorrent 静态公开索引 · 站点标注 third-party-unverified · BTIH 来自索引文档，未测本机做种状态";
            SearchCore.Result r;
            try {
                r = new SearchCore.Result(title, magnet, details, LABEL, note);
            } catch (IllegalArgumentException bad) {
                try {
                    r = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + lowerHash + "&dn=" + SearchCore.enc(title), details, LABEL, note);
                } catch (IllegalArgumentException ignored) { continue; }
            }
            r.sizeBytes = SearchCore.parseSize(item.optString("size", ""));
            r.seeders = SearchCore.parseInt(item.optString("seeders", ""));
            String date = item.optString("date", "");
            if (date.length() >= 10) r.dateMs = SearchCore.parseDateIso(date.substring(0, 10));
            String torrentUrl = item.optString("torrentUrl", "");
            if (torrentUrl.startsWith("https://") && SearchCore.canFetchUrl(torrentUrl)) r.torrentUrl = torrentUrl;
            SearchCore.Result prev = out.putIfAbsent(r.key, r);
            if (prev != null) prev.merge(r);
        }
        return new ArrayList<SearchCore.Result>(out.values());
    }

    @Override public String id() { return "jtorrent"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }
    @Override public int timeoutMs() { return 15000; }

    private String get(String url) throws IOException {
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("Accept", "application/json");
        headers.put("Origin", "https://www.jtorrent.net");
        return new String(fetcher.get(url, headers), StandardCharsets.UTF_8);
    }

    private byte[] getLarge(String url) throws IOException {
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        final int chunk = 256 * 1024;
        for (long offset = 0; ; offset += chunk) {
            if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled()) {
                throw new java.io.InterruptedIOException("已取消");
            }
            Map<String, String> headers = new LinkedHashMap<String, String>();
            headers.put("Accept", "application/json");
            headers.put("Origin", "https://www.jtorrent.net");
            headers.put("Range", "bytes=" + offset + "-" + (offset + chunk - 1));
            byte[] part;
            try { part = fetcher.get(url, headers); }
            catch (IOException error) {
                if (offset > 0 && (error instanceof SearchCore.HttpStatusFailure)
                        && ((SearchCore.HttpStatusFailure) error).status == 416) {
                    break;
                }
                throw error;
            }
            if (part.length == 0) break;
            output.write(part, 0, part.length);
            if (part.length < chunk) break;
            if (output.size() > 32 * 1024 * 1024) throw new IOException("JTorrent 清单超过限制");
        }
        return output.toByteArray();
    }

    private Cache manifest() throws Exception {
        String statusText = get(BACKEND + "data/status.json");
        JSONObject status;
        try { status = new JSONObject(statusText); }
        catch (RuntimeException bad) { throw new IOException("JTorrent status.json 不是有效 JSON", bad); }
        String currentPath = sanitizeBackendPath(status.optString("search_manifest", "data/v4/current.json"));
        String currentText = get(BACKEND + currentPath);
        String releasePath = sanitizeBackendPath(parseObject(currentText).optString("manifest_path"));
        Cache current = cache;
        if (current != null && releasePath.equals(current.release)) return current;
        String raw = new String(getLarge(BACKEND + releasePath), StandardCharsets.UTF_8);
        Cache next = new Cache();
        next.release = releasePath;
        Matcher bucket = BUCKET.matcher(raw);
        while (bucket.find()) {
            String id = bucket.group(1);
            String bPath = sanitizeBackendPath(bucket.group(2));
            if (!next.buckets.containsKey(id)) next.buckets.put(id, new ArrayList<String>());
            next.buckets.get(id).add(bPath);
        }
        Matcher shard = SHARD.matcher(raw);
        while (shard.find()) {
            try {
                next.shards.add(new Shard(Long.parseLong(shard.group(4)), Long.parseLong(shard.group(1)), sanitizeBackendPath(shard.group(3))));
            } catch (NumberFormatException ignored) { }
        }
        Matcher scopesMatcher = SCOPES_BLOCK.matcher(raw);
        if (scopesMatcher.find()) {
            Matcher itemMatcher = QUOTED_STRING.matcher(scopesMatcher.group(1));
            int idx = 0;
            while (itemMatcher.find()) {
                if ("third-party-unverified".equals(itemMatcher.group(1))) {
                    next.thirdPartyIndex = idx;
                    break;
                }
                idx++;
            }
        }
        if (next.buckets.isEmpty() || next.shards.isEmpty()) throw new IOException("JTorrent 清单缺少搜索分片");
        cache = next;
        return next;
    }

    private List<long[]> postings(Cache state, String token) throws Exception {
        String plain = token.replaceAll("[^a-z0-9]", "");
        String bucketId;
        if (!plain.isEmpty()) {
            bucketId = (plain.length() >= 2 ? plain.substring(0, 2) : plain + "_").toLowerCase(Locale.ROOT);
            if (bucketId.length() < 2) bucketId += "_";
        } else {
            String uni = token.toLowerCase(Locale.ROOT);
            bucketId = uni.length() >= 2 ? uni.substring(0, 2) : (uni + "_");
            if (!state.buckets.containsKey(bucketId)) bucketId = "__";
        }
        List<String> paths = state.buckets.get(bucketId);
        if (paths == null) return Collections.emptyList();
        List<long[]> output = new ArrayList<long[]>();
        for (String path : paths) {
            JSONObject payload = parseObject(get(BACKEND + sanitizeBackendPath(path)));
            JSONObject entry = payload.optJSONObject("tokens") != null ? payload.optJSONObject("tokens").optJSONObject(token) : null;
            JSONArray rows = null;
            if (entry != null) rows = entry.optJSONArray("postings");
            if (entry != null && rows == null) {
                JSONArray chunks = entry.optJSONArray("chunks");
                rows = new JSONArray();
                if (chunks != null) for (int i=0;i<chunks.length();i++) {
                    JSONObject chunkObj = chunks.optJSONObject(i);
                    if (chunkObj == null) continue;
                    String chunkPath = chunkObj.optString("path", "");
                    if (chunkPath.isEmpty()) continue;
                    JSONObject chunk = parseObject(get(BACKEND + sanitizeBackendPath(chunkPath)));
                    JSONArray chunkRows = chunk.optJSONArray("postings");
                    if (chunkRows == null) chunkRows = chunk.optJSONArray("results");
                    if (chunkRows != null) for (int j=0;j<chunkRows.length();j++) rows.put(chunkRows.opt(j));
                }
            }
            // Reduced fixtures publish only the selected token's postings.
            if (rows == null && payload.optJSONArray("postings") != null && token.equals(payload.optString("token")))
                rows = payload.optJSONArray("postings");
            if (rows == null) continue;
            for (int i=0;i<rows.length();i++) {
                JSONArray row = rows.optJSONArray(i);
                if (row == null || row.length() < 5) continue;
                if (row.optInt(3, -1) != state.thirdPartyIndex) continue;
                output.add(new long[] { row.optLong(0), row.optLong(1), row.optLong(2), row.optLong(3), row.optLong(4) });
            }
        }
        return output;
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) throw new IOException("搜索词不能为空");
        if (pageFetcher != null) {
            try {
                return parseCompact(pageFetcher.get(q, page));
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
                if (fetcher == null) throw bridgeErr;
            }
        }
        Cache state = manifest();
        List<String> tokens = new ArrayList<String>();
        Matcher words = TOKEN.matcher(q);
        while (words.find()) {
            String token = words.group();
            boolean hasNonAscii = false;
            for (int i = 0; i < token.length(); i++) {
                if (token.charAt(i) > 127) { hasNonAscii = true; break; }
            }
            if ((token.length() >= 2 || hasNonAscii) && !tokens.contains(token)) tokens.add(token);
            if (tokens.size() >= 8) break;
        }
        if (tokens.isEmpty()) return new ArrayList<SearchCore.Result>();
        Map<Long, Integer> scores = null;
        for (String token : tokens) {
            Map<Long, Integer> current = new HashMap<Long, Integer>();
            for (long[] row : postings(state, token)) current.put(row[0], (int) row[4]);
            if (scores == null) scores = current;
            else {
                Set<Long> common = new HashSet<Long>(scores.keySet());
                common.retainAll(current.keySet());
                Map<Long, Integer> merged = new HashMap<Long, Integer>();
                for (Long docId : common) merged.put(docId, scores.get(docId) + current.get(docId));
                scores = merged;
            }
        }
        if (scores == null || scores.isEmpty()) return new ArrayList<SearchCore.Result>();
        final Map<Long, Integer> finalScores = scores;
        List<Long> ids = new ArrayList<Long>(finalScores.keySet());
        Collections.sort(ids, (a, b) -> {
            int byScore = Integer.compare(finalScores.get(b), finalScores.get(a));
            return byScore != 0 ? byScore : Long.compare(a, b);
        });
        int from = (page - 1) * LIMIT;
        if (from >= ids.size()) return new ArrayList<SearchCore.Result>();
        int to = Math.min(ids.size(), from + LIMIT);
        final Map<Long, String> paths = new HashMap<Long, String>();
        for (long id : ids.subList(from, to)) {
            for (Shard shard : state.shards)
                if (id >= shard.start && id <= shard.end) { paths.put(id, shard.path); break; }
        }
        final List<Long> wanted = ids.subList(from, to);
        final List<String> uniquePaths = new ArrayList<String>(new java.util.LinkedHashSet<String>(paths.values()));
        List<ParallelFetch.Attempt<Map<Long, SearchCore.Result>>> attempts = ParallelFetch.map(uniquePaths.size(), 6, new ParallelFetch.Work<Map<Long, SearchCore.Result>>() {
            @Override public Map<Long, SearchCore.Result> run(int index) throws IOException {
                String path = uniquePaths.get(index);
                JSONArray docs = parseArray(get(BACKEND + path));
                Map<Long, SearchCore.Result> rows = new LinkedHashMap<Long, SearchCore.Result>();
                for (int i=0;i<docs.length();i++) {
                    JSONObject doc = docs.optJSONObject(i);
                    if (doc == null || !wanted.contains(doc.optLong("doc_id"))) continue;
                    String magnet = doc.optString("magnet");
                    Matcher hash = BTIH.matcher(magnet);
                    if (!hash.find()) continue;
                    String title = doc.optString("title", hash.group(0));
                    String detailsUrl = doc.optString("details_url", BACKEND);
                    String note = "JTorrent 静态公开索引 · 站点标注 third-party-unverified · BTIH 来自索引文档，未测本机做种状态";
                    SearchCore.Result row;
                    try {
                        row = new SearchCore.Result(title, magnet.replace("&amp;", "&"), detailsUrl, LABEL, note);
                    } catch (IllegalArgumentException bad) {
                        row = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash.group(0).toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(title),
                            detailsUrl, LABEL, note);
                    }
                    row.sizeBytes = SearchCore.parseSize(doc.optString("size"));
                    row.seeders = SearchCore.parseInt(String.valueOf(doc.opt("seeders")));
                    String date = doc.optString("date_added");
                    if (date.length() >= 10) {
                        try {
                            SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
                            format.setTimeZone(TimeZone.getTimeZone("UTC"));
                            row.dateMs = format.parse(date.substring(0, 10)).getTime();
                        } catch (java.text.ParseException ignored) { }
                    }
                    String tUrl = doc.optString("torrent_url", "");
                    if (tUrl.startsWith("https://") && SearchCore.canFetchUrl(tUrl)) row.torrentUrl = tUrl;
                    rows.put(doc.optLong("doc_id"), row);
                }
                return rows;
            }
        });
        Map<Long, SearchCore.Result> byDoc = new HashMap<Long, SearchCore.Result>();
        for (ParallelFetch.Attempt<Map<Long, SearchCore.Result>> attempt : attempts) {
            if (attempt.value != null) byDoc.putAll(attempt.value);
        }
        LinkedHashMap<String, SearchCore.Result> results = new LinkedHashMap<String, SearchCore.Result>();
        for (Long docId : wanted) {
            SearchCore.Result row = byDoc.get(docId);
            if (row == null) continue;
            SearchCore.Result previous = results.putIfAbsent(row.key, row);
            if (previous != null) previous.merge(row);
        }
        return new ArrayList<SearchCore.Result>(results.values());
    }
}
