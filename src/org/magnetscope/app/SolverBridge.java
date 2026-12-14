package org.magnetscope.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONArray;
import org.json.JSONObject;

/** Optional local FlareSolverr bridge for sources behind a browser challenge. */
public final class SolverBridge {
    private static final java.util.Map<String, BatchHub> BATCH_HUBS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Long> BRIDGE_OFFLINE_UNTIL = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Set<String> UNSUPPORTED_CMDS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final long BRIDGE_OFFLINE_COOLDOWN_MS = 60_000L;
    private static final java.util.concurrent.ThreadPoolExecutor CLOSE_POOL = createClosePool();
    private static java.util.concurrent.ThreadPoolExecutor createClosePool() {
        java.util.concurrent.ThreadPoolExecutor p = new java.util.concurrent.ThreadPoolExecutor(
            2, 2, 15L, java.util.concurrent.TimeUnit.SECONDS,
            new java.util.concurrent.LinkedBlockingQueue<Runnable>(128), r -> {
                Thread t = new Thread(r, "ms-bridge-close");
                t.setDaemon(true);
                return t;
            }, new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy());
        p.allowCoreThreadTimeOut(true);
        return p;
    }

    /** Fast-fail marker thrown when the configured local bridge port is unreachable or cooling down. */
    public static final class BridgeOfflineException extends IOException {
        public BridgeOfflineException(String message) { super(message); }
        public BridgeOfflineException(String message, Throwable cause) { super(message, cause); }
    }

    /** Reset bridge offline/capability caches when the user updates settings or runs a manual probe. */
    public static void resetBridgeCircuit() {
        BRIDGE_OFFLINE_UNTIL.clear();
        UNSUPPORTED_CMDS.clear();
    }

    public static boolean isBridgeOffline(String bridge) {
        if (bridge == null || bridge.trim().isEmpty()) return false;
        try {
            String ep = normalize(bridge) + "/v1";
            Long until = BRIDGE_OFFLINE_UNTIL.get(ep);
            return until != null && System.currentTimeMillis() < until;
        } catch (IOException ignored) {
            return true;
        }
    }

    private static void checkCustomCmdSupported(String endpoint, String cmd) throws IOException {
        if (UNSUPPORTED_CMDS.contains(endpoint + "|" + cmd)) {
            throw new IOException("求解桥不支持扩展命令 " + cmd);
        }
    }

    private static void maybeNoteUnsupportedCmd(String endpoint, String cmd, String description) {
        if (description == null || cmd == null) return;
        String low = description.toLowerCase(Locale.ROOT);
        // 0.1.965: the old test was
        //   low.contains("command") && low.contains("not ")
        // which is far too broad — any transient error whose text happens to contain both
        // words ("command timed out … not ready", a bridge traceback, etc.) permanently banned
        // the command for the rest of the process via UNSUPPORTED_CMDS. cililianjie.search hit
        // exactly this: after one such message the source returned an empty list in 13 ms
        // (checkCustomCmdSupported throws before any network call) even though the command works
        // and the bridge happily answers {"hits":[...]}. Only match explicit unsupported
        // phrasing now, and never on a timeout.
        if (low.contains("timeout") || low.contains("timed out")) return;
        boolean explicit = low.contains("not implemented")
            || low.contains("unknown cmd")
            || low.contains("unknown command")
            || low.contains("unsupported cmd")
            || low.contains("unsupported command")
            || low.contains("invalid cmd")
            || low.contains("invalid command")
            || low.contains("no such cmd")
            || low.contains("no such command");
        if (!explicit) return;
        if (UNSUPPORTED_CMDS.size() > 256) UNSUPPORTED_CMDS.clear();
        UNSUPPORTED_CMDS.add(endpoint + "|" + cmd);
    }
    private static final long BATCH_WINDOW_MS = 120L;
    private static final long BATCH_PAGE_TIMEOUT_MS = 6500L;
    private static final long BATCH_WAIT_MS = 7200L;
    private static final int BATCH_CHUNK_SIZE = 8;

    interface Fetcher { byte[] get(String url) throws IOException; }
    interface Poster { byte[] post(String url, byte[] body) throws IOException; }

    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_SOLVED_ENTRIES = 24;
    private static final int MAX_SOLVED_TOTAL_BYTES = 16 * 1024 * 1024;
    private static final long SOLVE_TIMEOUT_MS = 120000L;
    private static final long CACHE_TTL_MS = 120000L;
    private static final AtomicLong SESSION_SEQ = new AtomicLong();
    private static final java.util.LinkedHashMap<String, CacheEntry> SOLVED =
        new java.util.LinkedHashMap<String, CacheEntry>(32, 0.75f, true);
    private static long solvedTotalBytes = 0L;

    private static synchronized byte[] getCachedSolved(String key) {
        CacheEntry entry = SOLVED.get(key);
        if (entry == null) return null;
        if (System.currentTimeMillis() - entry.at >= CACHE_TTL_MS) {
            SOLVED.remove(key);
            solvedTotalBytes = Math.max(0L, solvedTotalBytes - entry.body.length);
            return null;
        }
        return entry.body.clone();
    }

    private static synchronized void putCachedSolved(String key, byte[] body) {
        if (key == null || body == null || body.length > MAX_SOLVED_TOTAL_BYTES / 2) return;
        byte[] copy = body.clone();
        long now = System.currentTimeMillis();
        java.util.Iterator<Map.Entry<String, CacheEntry>> exp = SOLVED.entrySet().iterator();
        while (exp.hasNext()) {
            Map.Entry<String, CacheEntry> e = exp.next();
            if (now - e.getValue().at >= CACHE_TTL_MS) {
                solvedTotalBytes = Math.max(0L, solvedTotalBytes - e.getValue().body.length);
                exp.remove();
            }
        }
        CacheEntry prev = SOLVED.put(key, new CacheEntry(copy, now));
        if (prev != null) solvedTotalBytes = Math.max(0L, solvedTotalBytes - prev.body.length);
        solvedTotalBytes += copy.length;
        java.util.Iterator<Map.Entry<String, CacheEntry>> lru = SOLVED.entrySet().iterator();
        while (lru.hasNext() && (SOLVED.size() > MAX_SOLVED_ENTRIES || solvedTotalBytes > MAX_SOLVED_TOTAL_BYTES)) {
            Map.Entry<String, CacheEntry> eldest = lru.next();
            if (eldest.getKey().equals(key) && SOLVED.size() == 1) break;
            solvedTotalBytes = Math.max(0L, solvedTotalBytes - eldest.getValue().body.length);
            lru.remove();
        }
    }

    static synchronized int cachedSolvedCount() { return SOLVED.size(); }
    static synchronized long cachedSolvedBytes() { return solvedTotalBytes; }
    static synchronized void clearSolvedCache() { SOLVED.clear(); solvedTotalBytes = 0L; }
    private static final Poster DEFAULT_POSTER = SolverBridge::postJson;
    private static final Fetcher DEFAULT_DIRECT = SearchCore::get;
    private final String bridge;
    private final Fetcher direct;
    private final Poster poster;

    public SolverBridge(String bridge) { this(bridge, DEFAULT_DIRECT, DEFAULT_POSTER); }
    SolverBridge(String bridge, Fetcher direct) { this(bridge, direct, DEFAULT_POSTER); }
    SolverBridge(String bridge, Fetcher direct, Poster poster) {
        this.bridge = bridge == null ? "" : bridge.trim();
        this.direct = direct;
        this.poster = poster;
    }

    private String cacheScope() throws IOException {
        String norm = normalize(bridge);
        return poster == DEFAULT_POSTER ? norm : (norm + "#" + System.identityHashCode(poster));
    }

    /** One solved page plus the browser cookies needed to call its own AJAX endpoints. */
    public static final class Solved {
        public final String body;
        public final Map<String, String> cookies;
        public final String userAgent;
        public final String session;
        public Solved(String body, Map<String, String> cookies, String userAgent) { this(body, cookies, userAgent, ""); }
        public Solved(String body, Map<String, String> cookies, String userAgent, String session) {
            this.body = body;
            this.cookies = cookies;
            this.userAgent = userAgent;
            this.session = session;
        }
    }

    /** Validate that every upstream URL sent to the local solver bridge is a public HTTPS URL without credentials or blocked hosts. */
    static void verifyBridgeTarget(String target) throws IOException {
        verifyBridgeTarget(target, true);
    }

    static void verifyBridgeTarget(String target, boolean resolveDns) throws IOException {
        if (target == null || !SearchCore.isHttpUrl(target)) {
            throw new IOException("仅支持 HTTPS 搜索地址");
        }
        try {
            URL parsed = new URL(target.trim());
            String protocol = parsed.getProtocol();
            String host = parsed.getHost();
            if (SearchCore.isBlockedHost(host)) {
                throw new IOException("拒绝通过求解桥访问受限本机或内网地址");
            }
            boolean schemeAllowed = "https".equalsIgnoreCase(protocol)
                || ("http".equalsIgnoreCase(protocol) && SearchCore.cleartextAllowed(host));
            if (!schemeAllowed) {
                throw new IOException("仅支持 HTTPS 搜索地址");
            }
            if (resolveDns) {
                SearchCore.verifyResolvedPublicAddresses(host);
            }
        } catch (java.net.MalformedURLException bad) {
            throw new IOException("仅支持 HTTPS 搜索地址", bad);
        }
    }

    static void verifyBridgeTargets(List<String> urls) throws IOException {
        verifyBridgeTargets(urls, true);
    }

    static void verifyBridgeTargets(List<String> urls, boolean resolveDns) throws IOException {
        if (urls == null || urls.isEmpty()) throw new IOException("批量请求地址为空");
        for (String u : urls) verifyBridgeTarget(u, resolveDns);
    }

    public static String getTorrentDownloadsHits(String bridge, String query, int page) throws IOException {
        return compactBridge(bridge, "torrentdownloads.search", query, page);
    }

    public static String getEpubLibreHits(String bridge, String query, int page) throws IOException {
        return compactBridge(bridge, "epublibre.search", query, page);
    }

    public static String getExfreedomistHits(String bridge, String query, int page) throws IOException {
        return compactBridge(bridge, "exfreedomist.search", query, page);
    }

    public static String getCililianjieHits(String bridge, String query, int page) throws IOException {
        return compactBridge(bridge, "cililianjie.search", query, page);
    }

    public static String getGGBasesHits(String bridge, String query, int page) throws IOException {
        return compactBridge(bridge, "ggbases.search", query, page);
    }

    public static String getJTorrentHits(String bridge, String query, int page) throws IOException {
        return compactBridge(bridge, "jtorrent.search", query, page);
    }

    public static String getArchiveHits(String bridge, String query, int page) throws IOException {
        return compactBridge(bridge, "archive.search", query, page);
    }

    public static String getBtsowHits(String bridge, String query, int page) throws IOException {
        return compactBridge(bridge, "btsow.search", query, page);
    }

    private static String compactBridge(String bridge, String cmd, String query, int page) throws IOException {
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        String endpoint = normalize(bridge) + "/v1";
        String diag = "compact-debug cmd=" + cmd + " banned=" + UNSUPPORTED_CMDS.contains(endpoint + "|" + cmd)
            + " setSize=" + UNSUPPORTED_CMDS.size() + " endpoint=" + endpoint;
        try { android.util.Log.d("MagnetScopeTiming", diag); }
        catch (Throwable noAndroidRuntime) { System.err.println(diag); }
        checkCustomCmdSupported(endpoint, cmd);
        JSONObject req = new JSONObject();
        try { req.put("cmd", cmd); req.put("query", query); req.put("page", page); req.put("maxTimeout", 12000); }
        catch (org.json.JSONException bad) { throw new IOException("桥请求无法编码", bad); }
        // 0.1.980: this path used to fire exactly once, while get() has retried twice for a long
        // time. Every compact command therefore died on the first transport hiccup — the sweep
        // showed "ProtocolException: unexpected end of stream" for 无极磁链 (wuji.search) and
        // 磁力天堂, and 502 for LimeTorrents / BitCQ / Torlock, all on sources that answer fine
        // when asked again. Retry once with the same backoff get() uses, and only for failures
        // that are not cancellations and not a definitive "unsupported command".
        byte[] response = null;
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                response = postJson(endpoint, req.toString().getBytes(StandardCharsets.UTF_8), 14000);
                return new String(parsePostResponse(new String(response, StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
            } catch (BridgeOfflineException offline) {
                throw offline;
            } catch (IOException err) {
                if (SearchCore.isCancellation(err)) throw new InterruptedIOException("已取消");
                maybeNoteUnsupportedCmd(endpoint, cmd, err.getMessage());
                if (UNSUPPORTED_CMDS.contains(endpoint + "|" + cmd)) throw err;
                last = err;
            }
            if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled())
                throw new InterruptedIOException("已取消");
            if (attempt + 1 < 2) {
                // Rate-limit answers (403 / 429) need a wider window than a plain transport retry;
                // 450 ms lands inside the same per-second bucket and fails again.
                long pause = RETRY_BACKOFF_MS;
                String msg = last == null || last.getMessage() == null ? "" : last.getMessage();
                if (msg.contains("403") || msg.contains("429")) pause = RATE_LIMIT_BACKOFF_MS;
                try { Thread.sleep(pause); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("已取消");
                }
            }
        }
        throw last != null ? last : new IOException("求解桥 POST 未完成");
    }

    /** Compact Academic Torrents catalog match list returned by the bridge. */
    public static String academicSearch(String bridge, String query) throws IOException {
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        String endpoint = normalize(bridge) + "/v1";
        checkCustomCmdSupported(endpoint, "academic.search");
        JSONObject req = new JSONObject();
        try { req.put("cmd", "academic.search"); req.put("query", query); req.put("maxTimeout", 12000L); }
        catch (org.json.JSONException bad) { throw new IOException("学术目录桥请求无法编码", bad); }
        String response = new String(postJson(endpoint, req.toString().getBytes(StandardCharsets.UTF_8), 14000), StandardCharsets.UTF_8);
        JSONObject root;
        try { root = new JSONObject(response); }
        catch (org.json.JSONException bad) { throw new IOException("学术目录桥返回无法识别", bad); }
        if (!"ok".equalsIgnoreCase(root.optString("status", ""))) {
            String desc = root.optString("description", root.optString("message", "学术目录桥检索失败"));
            maybeNoteUnsupportedCmd(endpoint, "academic.search", desc);
            throw new IOException(desc);
        }
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException(root.optString("description", "学术目录桥未返回正文"));
        return solution.optString("response", "[]");
    }


    /** Run a site-specific bridge command that returns one HTML page in solution.response. */
    private static byte[] commandHtml(String bridge, String cmd, JSONObject extra, int readTimeout) throws IOException {
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        String endpoint = normalize(bridge) + "/v1";
        checkCustomCmdSupported(endpoint, cmd);
        int boundedTimeout = Math.max(8000, Math.min(readTimeout, 18000));
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", cmd);
            request.put("maxTimeout", boundedTimeout);
            if (extra != null) {
                java.util.Iterator<String> keys = extra.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    request.put(key, extra.get(key));
                }
            }
        } catch (org.json.JSONException bad) { throw new IOException("桥请求无法编码", bad); }
        byte[] response = postJson(endpoint,
            request.toString().getBytes(StandardCharsets.UTF_8), boundedTimeout + 2000);
        try {
            return parsePostResponse(new String(response, StandardCharsets.UTF_8));
        } catch (IOException err) {
            maybeNoteUnsupportedCmd(endpoint, cmd, err.getMessage());
            throw err;
        }
    }


    public static byte[] getExtraTorrentPage(String bridge, String query, int page) throws IOException {
        JSONObject extra = new JSONObject();
        try { extra.put("query", query); extra.put("page", page); }
        catch (org.json.JSONException bad) { throw new IOException("ExtraTorrent 请求无法编码", bad); }
        return commandHtml(bridge, "extratorrent.search", extra, 45000);
    }

    public static byte[] getFanhaolouPage(String bridge, String query, int page) throws IOException {
        JSONObject extra = new JSONObject();
        try { extra.put("query", query); extra.put("page", page); }
        catch (org.json.JSONException bad) { throw new IOException("番号楼请求无法编码", bad); }
        return commandHtml(bridge, "fanhaolou.search", extra, 45000);
    }

    public static byte[] getIJavPage(String bridge, String query, int page) throws IOException {
        JSONObject extra = new JSONObject();
        try { extra.put("query", query); extra.put("page", page); }
        catch (org.json.JSONException bad) { throw new IOException("iJavTorrent 请求无法编码", bad); }
        return commandHtml(bridge, "ijav.search", extra, 45000);
    }

    public static byte[] getLanzhuPage(String bridge, String query, int page) throws IOException {
        JSONObject extra = new JSONObject();
        try { extra.put("query", query); extra.put("page", page); }
        catch (org.json.JSONException bad) { throw new IOException("蓝竹磁力请求无法编码", bad); }
        return commandHtml(bridge, "lanzhu.search", extra, 15000);
    }

    public static byte[] getClttfourPage(String bridge, String query, int page) throws IOException {
        JSONObject extra = new JSONObject();
        try { extra.put("query", query); extra.put("page", page); }
        catch (org.json.JSONException bad) { throw new IOException("磁力天堂请求无法编码", bad); }
        return commandHtml(bridge, "clttfour.search", extra, 15000);
    }

    public static byte[] getAniSourcePage(String bridge, String query, int page) throws IOException {
        JSONObject extra = new JSONObject();
        try { extra.put("query", query); extra.put("page", page); }
        catch (org.json.JSONException bad) { throw new IOException("AniSource 请求无法编码", bad); }
        return commandHtml(bridge, "anisource.search", extra, 45000);
    }

    public static byte[] getBitcqPage(String bridge, String query, int page) throws IOException {
        JSONObject extra = new JSONObject();
        try { extra.put("query", query); extra.put("page", page); }
        catch (org.json.JSONException bad) { throw new IOException("BitCQ 请求无法编码", bad); }
        return commandHtml(bridge, "bitcq.search", extra, 45000);
    }

    /** Fetch one URL through the bridge without batch response framing. */
    /** Bridge GET without device-side DNS verification, with an explicit read budget. */
    public static byte[] getNoDns(String bridge, String target, int readTimeout) throws IOException {
        verifyBridgeTarget(target, false);
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.get");
            request.put("url", target);
            request.put("maxTimeout", readTimeout);
        } catch (org.json.JSONException badRequest) { throw new IOException("求解桥 GET 请求无法编码", badRequest); }
        return postRetrying(normalize(bridge) + "/v1", request, readTimeout);
    }
    /** Bridge GET without device-side DNS verification, for hosts whose public
     *  record is polluted on the handset but resolved correctly by the bridge. */
    public static byte[] getNoDns(String bridge, String target) throws IOException {
        verifyBridgeTarget(target, false);
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.get");
            request.put("url", target);
            request.put("maxTimeout", 9000L);
        } catch (org.json.JSONException badRequest) { throw new IOException("求解桥 GET 请求无法编码", badRequest); }
        return postRetrying(normalize(bridge) + "/v1", request, 0);
    }

    /**
     * 0.1.990: both getNoDns overloads used to fire exactly once. They carry most of the sources
     * that go through the bridge with a pre-resolved host (KnabenSource, VsthouseSource,
     * TorrentKittySource, UindexSource, 1337x …), so a single transient bridge or site hiccup cost
     * that source's whole page — the sweep showed "求解桥 POST 未返回成功状态" on knaben /
     * torrentfunk / vsthouse / vstorrent / Magnet-Search in the same round while the same hosts
     * answered normally minutes later. Retry once with the shared backoff, and use the wider pause
     * for rate-limit answers. An offline bridge still fails immediately.
     */
    private static byte[] postRetrying(String endpoint, JSONObject request, int readTimeout) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                byte[] response = readTimeout > 0
                    ? postJson(endpoint, request.toString().getBytes(StandardCharsets.UTF_8), readTimeout)
                    : postJson(endpoint, request.toString().getBytes(StandardCharsets.UTF_8));
                return parsePostResponse(new String(response, StandardCharsets.UTF_8));
            } catch (BridgeOfflineException offline) {
                throw offline;
            } catch (IOException err) {
                if (SearchCore.isCancellation(err)) throw new InterruptedIOException("已取消");
                last = err;
            }
            if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled())
                throw new InterruptedIOException("已取消");
            if (attempt + 1 < 2) {
                long pause = RETRY_BACKOFF_MS;
                String msg = last == null || last.getMessage() == null ? "" : last.getMessage();
                if (msg.contains("403") || msg.contains("429")) pause = RATE_LIMIT_BACKOFF_MS;
                try { Thread.sleep(pause); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("已取消");
                }
            }
        }
        throw last != null ? last : new IOException("求解桥 GET 未完成");
    }

    public static byte[] get(String bridge, String target) throws IOException {
        verifyBridgeTarget(target, true);
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        String endpoint = normalize(bridge) + "/v1";
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.get");
            request.put("url", target);
            request.put("maxTimeout", 9000L);
        } catch (org.json.JSONException badRequest) { throw new IOException("求解桥 GET 请求无法编码", badRequest); }
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                byte[] response = postJson(endpoint, request.toString().getBytes(StandardCharsets.UTF_8));
                JSONObject root = new JSONObject(new String(response, StandardCharsets.UTF_8));
                // request.get replies carry only {"solution": ...}; the top-level status
                // marker is optional, matching parsePostResponse(). An explicit error is
                // still a failure, and so is any other non-ok named status.
                String topStatus = root.optString("status", "");
                if ("error".equalsIgnoreCase(topStatus)
                        || (!"ok".equalsIgnoreCase(topStatus) && !topStatus.isEmpty())) {
                    last = new IOException(root.optString("description", root.optString("message", "求解桥 GET 未完成")));
                    continue;
                }
                JSONObject solution = root.optJSONObject("solution");
                if (solution == null) {
                    last = new IOException(root.optString("description", "求解桥 GET 未完成"));
                    continue;
                }
                int status = solution.optInt("status", -1);
                String body = solution.optString("response", "");
                boolean realBody = hasRealPageMarkers(body);
                if ((status != 200 && !realBody) || body.isEmpty() || isChallenge(body)) {
                    last = new IOException("求解桥未完成验证（状态 " + status + "）");
                    continue;
                }
                return body.getBytes(StandardCharsets.UTF_8);
            } catch (org.json.JSONException failure) {
                last = new IOException("求解桥 GET 返回格式无法识别", failure);
            } catch (BridgeOfflineException offline) {
                throw offline;
            } catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new InterruptedIOException("已取消");
                last = failure;
            }
            if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled()) throw new InterruptedIOException("已取消");
            // 0.1.976: the second attempt used to fire with no pause at all, which cannot help a
            // per-second rate limit. Several sites answer 502 only while the sweep's first-page
            // burst is in flight (LimeTorrents, BitCQ, Torlock, AnimeTosho, FitGirl, 种子吧 all
            // show 求解桥未完成验证（状态 502）on one page but keep producing rows on others).
            // Back off a little before the retry so the second attempt lands in the next window.
            if (attempt + 1 < 2) {
                try { Thread.sleep(RETRY_BACKOFF_MS); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("已取消");
                }
            }
        }
        throw last;
    }
    /** Pause before the single retry of a failed bridge GET. */
    private static final long RETRY_BACKOFF_MS = 450L;
    /** Wider pause when the failure looks like a per-second rate limit (403 / 429). */
    private static final long RATE_LIMIT_BACKOFF_MS = 1500L;

    public static byte[] getBatched(String bridge, String target) throws IOException {
        verifyBridgeTarget(target, true);
        String endpoint;
        try { endpoint = normalize(bridge); }
        catch (IOException failure) { throw new IOException("该来源需要配置本机求解桥", failure); }
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        BatchHub hub = BATCH_HUBS.computeIfAbsent(endpoint, BatchHub::new);
        if (!hub.isAvailable()) return new SolverBridge(bridge).get(target);
        try {
            byte[] batched = hub.fetch(target);
            if (batched != null && batched.length > 0) return batched;
            return new SolverBridge(bridge).get(target);
        } catch (IOException failure) {
            if (SearchCore.isCancellation(failure)) {
                throw new InterruptedIOException("已取消");
            }
            byte[] relayed = SearchCore.relayOnly(target);
            if (relayed != null && relayed.length > 0) return relayed;
            throw failure;
        }
    }

    /** HTTPS GET with explicit headers through the host proxy bridge. */
    public static byte[] getWithHeaders(String bridge, String url, Map<String, String> headers) throws IOException {
        verifyBridgeTarget(url);
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.get.headers");
            request.put("url", url);
            request.put("maxTimeout", 15000);
            JSONObject wire = new JSONObject();
            if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) wire.put(e.getKey(), e.getValue());
            request.put("headers", wire);
        } catch (org.json.JSONException bad) { throw new IOException("桥请求无法编码", bad); }
        return parsePostResponse(new String(postJson(normalize(bridge) + "/v1",
            request.toString().getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8));
    }

    /** HTTPS GET with explicit headers through the bridge without device-side DNS validation. */
    public static byte[] getWithHeadersNoDns(String bridge, String url, Map<String, String> headers) throws IOException {
        verifyBridgeTarget(url, false);
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.get.headers");
            request.put("url", url);
            request.put("maxTimeout", 12000L);
            JSONObject wire = new JSONObject();
            if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) wire.put(e.getKey(), e.getValue());
            request.put("headers", wire);
        } catch (org.json.JSONException bad) { throw new IOException("桥请求无法编码", bad); }
        return parsePostResponse(new String(postJson(normalize(bridge) + "/v1",
            request.toString().getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8));
    }

    /** Read single-hop HTTP 30x Location header (e.g. 302-to-magnet) through the host proxy bridge. */
    public static String getLocationNoDns(String bridge, String url, Map<String, String> headers) throws IOException {
        verifyBridgeTarget(url, false);
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.location");
            request.put("url", url);
            request.put("maxTimeout", 10000L);
            JSONObject wire = new JSONObject();
            if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) wire.put(e.getKey(), e.getValue());
            request.put("headers", wire);
        } catch (org.json.JSONException bad) { throw new IOException("桥请求无法编码", bad); }
        byte[] raw = parsePostResponse(new String(postJson(normalize(bridge) + "/v1",
            request.toString().getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8));
        return new String(raw, StandardCharsets.UTF_8).trim();
    }

    /** Follow HTTPS redirects on the host proxy bridge and return the final landing URL. */
    public static String getFinalUrlNoDns(String bridge, String target) throws IOException {
        verifyBridgeTarget(target, false);
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.get");
            request.put("url", target);
            request.put("maxTimeout", 9000L);
        } catch (org.json.JSONException badRequest) { throw new IOException("求解桥 GET 请求无法编码", badRequest); }
        byte[] response = postJson(normalize(bridge) + "/v1", request.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject root;
        try { root = new JSONObject(new String(response, StandardCharsets.UTF_8)); }
        catch (org.json.JSONException failure) { throw new IOException("求解桥 GET 返回格式无法识别", failure); }
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null || solution.optInt("status", -1) != 200)
            throw new IOException("求解桥未返回成功落地域");
        return solution.optString("url", target);
    }

    /** POST a JSON body through the bridge without device-side DNS validation. */
    public static byte[] postNoDns(String bridge, String url, String body, java.util.Map<String,String> headers) throws IOException {
        verifyBridgeTarget(url, false);
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.post");
            request.put("url", url);
            request.put("body", body);
            request.put("maxTimeout", 15000L);
            JSONObject wireHeaders = new JSONObject();
            if (headers != null) for (java.util.Map.Entry<String,String> header : headers.entrySet())
                wireHeaders.put(header.getKey(), header.getValue());
            request.put("headers", wireHeaders);
        } catch (org.json.JSONException bad) { throw new IOException("桥请求无法编码", bad); }
        return parsePostResponse(new String(postJson(normalize(bridge) + "/v1",
            request.toString().getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8));
    }

    /** POST a JSON body through the bridge's host-proxy transport. */
    public static byte[] post(String bridge, String url, String body, java.util.Map<String,String> headers) throws IOException {
        verifyBridgeTarget(url);
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        String endpoint = normalize(bridge);
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.post");
            request.put("url", url);
            request.put("body", body);
            request.put("maxTimeout", 8000L);
            JSONObject wireHeaders = new JSONObject();
            if (headers != null) for (java.util.Map.Entry<String,String> header : headers.entrySet())
                wireHeaders.put(header.getKey(), header.getValue());
            request.put("headers", wireHeaders);
        } catch (org.json.JSONException badRequest) { throw new IOException("求解桥 POST 请求无法编码", badRequest); }
        byte[] wire = request.toString().getBytes(StandardCharsets.UTF_8);
        IOException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                byte[] response = postJson(endpoint + "/v1", wire);
                return parsePostResponse(new String(response, StandardCharsets.UTF_8));
            } catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new InterruptedIOException("已取消");
                if (failure instanceof BridgeOfflineException) throw failure;
                last = failure;
                String message = failure.getMessage() == null ? "" : failure.getMessage().toLowerCase(Locale.ROOT);
                if (attempt >= 2 || !message.contains("unexpected end of stream")) throw failure;
                // Under a full-source search the bridge can close an idle keep-
                // alive just as the app starts reading. A short backoff keeps
                // the retry from repeating the same timing on the next socket.
                try { Thread.sleep(60L * (attempt + 1)); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("已取消");
                }
            }
        }
        throw last;
    }

    static byte[] parsePostResponseDebug(String response, String label) throws IOException {
        try {
            return parsePostResponse(response);
        } catch (IOException e) {
            System.err.println("[MagnetScopeBridge] " + label + " reject response=" + response.substring(0, Math.min(400, response.length())));
            throw e;
        }
    }

    static byte[] parsePostResponse(String response) throws IOException {
        JSONObject root;
        try { root = new JSONObject(response); }
        catch (org.json.JSONException failure) { throw new IOException("求解桥 POST 返回格式无法识别", failure); }
        // Bridge commands such as request.get return only {"solution": ...}
        // without a top-level status marker. Accept that shape when a valid
        // solution is present; real errors still carry status="error".
        String top = root.optString("status", "");
        if (!"ok".equalsIgnoreCase(top) && !top.isEmpty() && !"error".equalsIgnoreCase(top))
            throw new IOException(root.optString("description", root.optString("message", "求解桥 POST 未完成")));
        if ("error".equalsIgnoreCase(top))
            throw new IOException(root.optString("description", root.optString("message", "求解桥 POST 未完成")));
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException("求解桥 POST 未返回成功状态");
        // 0.1.973: this used to be `solution.optInt("status", -1) != 200` outright. Several
        // Cloudflare-fronted sites answer 403 while still shipping the complete result page:
        // x1337x.ws/search/ubuntu/1/ is 403 with 25,461 B and 20 /torrent/ links, and its
        // detail pages are 200 with real urn:btih anchors. The strict check threw
        // "求解桥 POST 未返回成功状态" and the source fell back to a direct fetch that could not
        // pass TLS. The other three bridge entry points (L442, L956, L1009) already use
        // hasRealPageMarkers for exactly this reason; do the same here.
        int status = solution.optInt("status", -1);
        String body = solution.optString("response", "");
        boolean realBody = hasRealPageMarkers(body);
        if ((status != 200 && !realBody) || body.isEmpty() || isChallenge(body))
            throw new IOException("求解桥 POST 未返回成功状态");
        return body.getBytes(StandardCharsets.UTF_8);
    }

    /** Compact AniRena detail metadata: only SHA-1 and the publisher .torrent link cross the bridge. */
    public static List<AniRenaSource.CompactDetail> getAnirenaDetails(String bridge, List<String> urls) throws IOException {
        verifyBridgeTargets(urls, true);
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.anirena.batch");
            request.put("urls", new JSONArray(urls));
            request.put("maxTimeout", 9000L);
        } catch (org.json.JSONException badRequest) { throw new IOException("AniRena 批量请求无法编码", badRequest); }
        byte[] response = postJson(normalize(bridge) + "/v1", request.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject root;
        try { root = new JSONObject(new String(response, StandardCharsets.UTF_8)); }
        catch (org.json.JSONException failure) { throw new IOException("AniRena 批量返回格式无法识别", failure); }
        if (!"ok".equalsIgnoreCase(root.optString("status", "")))
            throw new IOException(root.optString("description", "AniRena 批量未完成"));
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException(root.optString("description", "AniRena 批量未返回正文"));
        JSONArray rows;
        try { rows = new JSONArray(solution.optString("response", "[]")); }
        catch (org.json.JSONException failure) { throw new IOException("AniRena 批量正文无法识别", failure); }
        List<AniRenaSource.CompactDetail> details = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject item = rows.optJSONObject(i);
            details.add(new AniRenaSource.CompactDetail(item == null ? "" : item.optString("hash", ""),
                item == null ? "" : item.optString("direct", "")));
        }
        return details;
    }




    /** uIndex search page, including p= pagination, from a cleared browser context. */
    public static byte[] getUindexPage(String bridge, String url) throws IOException {
        verifyBridgeTarget(url);
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.uindex.page");
            request.put("url", url);
            request.put("maxTimeout", 9000L);
        } catch (org.json.JSONException badRequest) { throw new IOException("uIndex 请求无法编码", badRequest); }
        byte[] response = postJson(normalize(bridge) + "/v1", request.toString().getBytes(StandardCharsets.UTF_8));
        return parsePostResponse(new String(response, StandardCharsets.UTF_8));
    }

    /** One cleared EZTV search page with layout=def_wlinks already submitted. */
    public static byte[] getEztvCleared(String bridge, String url) throws IOException {
        verifyBridgeTarget(url);
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.eztv.search");
            request.put("url", url);
            request.put("maxTimeout", 9000L);
        } catch (org.json.JSONException badRequest) { throw new IOException("EZTV 请求无法编码", badRequest); }
        byte[] response = postJson(normalize(bridge) + "/v1", request.toString().getBytes(StandardCharsets.UTF_8));
        return parsePostResponse(new String(response, StandardCharsets.UTF_8));
    }

    /** 1337x search page plus its detail pages from one cleared Chromium context. */
    public static final class Cf1337Page {
        public final String search;
        public final List<byte[]> details;
        public final boolean challenge;
        public final int status;
        public Cf1337Page(String search, List<byte[]> details, boolean challenge, int status) {
            this.search = search; this.details = details; this.challenge = challenge; this.status = status;
        }
    }

    /** Solve 1337x once per call on the bridge; the browser keeps the cleared session between pages. */
    public static Cf1337Page get1337xSolved(String bridge, String query, int page) throws IOException {
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.1337x.search");
            request.put("query", query);
            request.put("page", page);
            request.put("maxTimeout", 9000L);
        } catch (org.json.JSONException badRequest) { throw new IOException("1337x 请求无法编码", badRequest); }
        byte[] response = postJson(normalize(bridge) + "/v1", request.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject root;
        try { root = new JSONObject(new String(response, StandardCharsets.UTF_8)); }
        catch (org.json.JSONException failure) { throw new IOException("1337x 求解返回格式无法识别", failure); }
        if (!"ok".equalsIgnoreCase(root.optString("status", "")))
            throw new IOException(root.optString("description", "1337x 求解未完成"));
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException(root.optString("description", "1337x 求解未返回正文"));
        JSONObject payload;
        try { payload = new JSONObject(solution.optString("response", "{}")); }
        catch (org.json.JSONException failure) { throw new IOException("1337x 正文无法识别", failure); }
        List<byte[]> details = new ArrayList<>();
        JSONArray rows = payload.optJSONArray("details");
        if (rows != null) for (int i = 0; i < rows.length(); i++) {
            JSONObject item = rows.optJSONObject(i);
            if (item != null && item.optInt("status", 0) == 200)
                details.add(item.optString("body", "").getBytes(StandardCharsets.UTF_8));
        }
        return new Cf1337Page(payload.optString("body", ""), details,
            payload.optBoolean("challenge", false), payload.optInt("status", 0));
    }

    public static List<byte[]> getBytesBatch(String bridge, List<String> urls) throws IOException {
        verifyBridgeTargets(urls, false);
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        String endpoint = normalize(bridge);
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.bytes.batch");
            request.put("urls", new JSONArray(urls));
            request.put("maxTimeout", 6500L);
        } catch (org.json.JSONException badRequest) { throw new IOException("求解桥二进制批量请求无法编码", badRequest); }
        byte[] response = postJson(endpoint + "/v1", request.toString().getBytes(StandardCharsets.UTF_8));
        return parseBytesBatch(new String(response, StandardCharsets.UTF_8));
    }

    static List<byte[]> parseBytesBatch(String response) throws IOException {
        JSONObject root;
        try { root = new JSONObject(response); }
        catch (org.json.JSONException failure) { throw new IOException("求解桥二进制批量返回格式无法识别", failure); }
        if (!"ok".equalsIgnoreCase(root.optString("status", "")))
            throw new IOException(root.optString("description", "求解桥未返回二进制正文"));
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException("求解桥未返回二进制正文");
        JSONArray rows;
        try { rows = new JSONArray(solution.optString("response", "[]")); }
        catch (org.json.JSONException failure) { throw new IOException("求解桥二进制批量正文无法识别", failure); }
        List<byte[]> bodies = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            String encoded = rows.optString(i, "");
            bodies.add(encoded.isEmpty() ? new byte[0] : decodeBase64(encoded));
        }
        return bodies;
    }

    private static byte[] decodeBase64(String text) throws IOException {
        try {
            return B64.decode(text);
        } catch (IllegalArgumentException bad) {
            throw new IOException("求解桥二进制正文不是合法 base64", bad);
        }
    }

    private static boolean hasMagnetHash(String magnet) {
        if (magnet == null || magnet.length() < 16) return false;
        String low = magnet.toLowerCase(Locale.ROOT);
        return low.contains("xt=urn:btih:") || low.contains("xt=urn:btmh:");
    }

    private static boolean hasRealPageMarkers(String page) {
        if (page == null || page.isEmpty() || isChallenge(page)) return false;
        String low = page.toLowerCase(Locale.ROOT);
        // 0.1.973: 1337x search pages carry none of the original markers — the list is a
        // <table class="table-list"> with <td class="coll-1 name"> rows linking to /torrent/.
        // Without "table-list" / "coll-1 name" a 403-with-results list page (x1337x.ws is
        // exactly that: 25,461 B, 20 /torrent/ links, status 403) was treated as a challenge
        // shell and thrown away.
        return low.contains("magnet:?xt=urn:btih:") || low.contains("magnet:?xt=urn:btmh:")
            || page.contains("video-item") || page.contains("torrent_element")
            || page.contains("cellMainLink") || page.contains("intervalMinutes")
            || page.contains("list-area") || page.contains("torrents_list")
            || page.contains("epinfo") || page.contains("info_hash")
            || low.contains("table-list") || low.contains("coll-1 name")
            || low.contains("/hash/");
    }

    /** One explicit batch round trip; returns positionally aligned bodies, empty for late pages. */
    static List<byte[]> batchPost(String bridge, List<String> urls, Poster poster, long timeoutMs) throws IOException {
        verifyBridgeTargets(urls, poster == DEFAULT_POSTER);
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.get.batch");
            request.put("urls", new JSONArray(urls));
            request.put("maxTimeout", Math.max(1000L, Math.min(timeoutMs, 60000L)));
        } catch (org.json.JSONException badRequest) { throw new IOException("求解桥批量请求无法编码", badRequest); }
        byte[] response = poster.post(normalize(bridge) + "/v1", request.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject root;
        try { root = new JSONObject(new String(response, StandardCharsets.UTF_8)); }
        catch (org.json.JSONException failure) { throw new IOException("求解桥批量返回格式无法识别", failure); }
        if (!"ok".equalsIgnoreCase(root.optString("status", "")))
            throw new IOException(root.optString("description", "求解桥未返回批量正文"));
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException("求解桥未返回批量正文");
        JSONArray rows;
        try { rows = new JSONArray(solution.optString("response", "[]")); }
        catch (org.json.JSONException failure) { throw new IOException("求解桥批量正文无法识别", failure); }
        List<byte[]> pages = new ArrayList<>();
        for (int i = 0; i < urls.size(); i++) {
            JSONObject row = i < rows.length() ? rows.optJSONObject(i) : null;
            String page = row == null ? "" : row.optString("response", "");
            boolean real = hasRealPageMarkers(page);
            if (row == null || page.isEmpty() || isChallenge(page)
                || (row.optInt("status", -1) != 200 && !real)) pages.add(new byte[0]);
            else pages.add(page.getBytes(StandardCharsets.UTF_8));
        }
        return pages;
    }

    private static final class BatchHub {
        private static final long FAILURE_COOLDOWN_MS = 30_000L;
        private final String endpoint;
        private final java.util.ArrayDeque<BatchRequest> queue = new java.util.ArrayDeque<>();
        private final java.util.concurrent.ScheduledThreadPoolExecutor timer = createTimer();
        private final java.util.concurrent.ThreadPoolExecutor workers = createWorkers();
        private volatile long disabledUntilMs = 0L;

        private static java.util.concurrent.ScheduledThreadPoolExecutor createTimer() {
            java.util.concurrent.ScheduledThreadPoolExecutor s = new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
                Thread thread = new Thread(r, "magnetscope-bridge-timer");
                thread.setDaemon(true);
                return thread;
            });
            s.setRemoveOnCancelPolicy(true);
            return s;
        }

        private static java.util.concurrent.ThreadPoolExecutor createWorkers() {
            java.util.concurrent.ThreadPoolExecutor p = new java.util.concurrent.ThreadPoolExecutor(
                8, 8, 30L, java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>(), r -> {
                    Thread thread = new Thread(r, "magnetscope-bridge-batch");
                    thread.setDaemon(true);
                    return thread;
                });
            p.allowCoreThreadTimeOut(true);
            return p;
        }

        BatchHub(String endpoint) { this.endpoint = endpoint; }

        boolean isAvailable() { return System.currentTimeMillis() >= disabledUntilMs; }

        byte[] fetch(String target) throws IOException {
            BatchRequest request = new BatchRequest(target);
            synchronized (queue) {
                queue.add(request);
                if (queue.size() == 1) timer.schedule(this::flush, BATCH_WINDOW_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
            }
            try { return request.future.get(BATCH_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("已取消");
            } catch (Exception failure) {
                request.future.cancel(true);
                throw new IOException("求解桥批量窗口未完成", failure);
            }
        }

        private void flush() {
            List<BatchRequest> batch;
            synchronized (queue) {
                batch = new ArrayList<>(queue);
                queue.clear();
            }
            if (batch.isEmpty()) return;
            for (int start = 0; start < batch.size(); start += BATCH_CHUNK_SIZE) {
                final List<BatchRequest> chunk = new ArrayList<>(
                    batch.subList(start, Math.min(batch.size(), start + BATCH_CHUNK_SIZE)));
                workers.execute(() -> processChunk(chunk));
            }
        }

        private void processChunk(List<BatchRequest> chunk) {
            List<String> urls = new ArrayList<>();
            for (BatchRequest request : chunk) urls.add(request.url);
            try {
                List<byte[]> bodies = batchPost(endpoint, urls, SolverBridge::postJson, BATCH_PAGE_TIMEOUT_MS);
                for (int i = 0; i < chunk.size(); i++) chunk.get(i).future.complete(bodies.get(i));
            } catch (IOException failure) {
                disabledUntilMs = System.currentTimeMillis() + FAILURE_COOLDOWN_MS;
                for (BatchRequest request : chunk)
                    request.future.completeExceptionally(new IOException("批量桥不可用", failure));
            }
        }
    }

    private static final class BatchRequest {
        final String url;
        final java.util.concurrent.CompletableFuture<byte[]> future = new java.util.concurrent.CompletableFuture<>();
        BatchRequest(String url) { this.url = url; }
    }

    /** Solve a page without the body cache and retain its cookies and user agent. */
    public Solved solvePage(String target) throws IOException {
        verifyBridgeTarget(target, poster == DEFAULT_POSTER);
        if (bridge.isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        String endpoint = normalize(bridge);
        String session = "ms-" + Long.toHexString(System.currentTimeMillis()) + "-" + SESSION_SEQ.incrementAndGet();
        boolean handoffSucceeded = false;
        try {
            try {
                JSONObject create = new JSONObject();
                try {
                    create.put("cmd", "sessions.create");
                    create.put("session", session);
                    create.put("session_ttl_minutes", 5);
                } catch (org.json.JSONException badRequest) { throw new IOException("求解桥会话请求无法编码", badRequest); }
                poster.post(endpoint + "/v1", create.toString().getBytes(StandardCharsets.UTF_8));
            } catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw failure;
            }
            JSONObject request = new JSONObject();
            try {
                request.put("cmd", "request.get");
                request.put("url", target);
                request.put("session", session);
                request.put("session_ttl_minutes", 5);
                request.put("maxTimeout", Math.min(SOLVE_TIMEOUT_MS, 8000L));
            } catch (org.json.JSONException badRequest) { throw new IOException("求解桥请求无法编码", badRequest); }
            byte[] response = poster.post(endpoint + "/v1", request.toString().getBytes(StandardCharsets.UTF_8));
            JSONObject root;
            try { root = new JSONObject(new String(response, StandardCharsets.UTF_8)); }
            catch (org.json.JSONException failure) { throw new IOException("求解桥返回格式无法识别", failure); }
            if (!"ok".equalsIgnoreCase(root.optString("status", "")))
                throw new IOException(root.optString("description", "求解桥未完成验证"));
            JSONObject solution = root.optJSONObject("solution");
            if (solution == null) throw new IOException(root.optString("description", "求解桥未返回求解正文"));
            int status = solution.optInt("status", -1);
            String body = solution.optString("response", "");
            boolean realBody = hasRealPageMarkers(body);
            if ((status != 200 && !realBody) || body.isEmpty() || isChallenge(body)) {
                throw new IOException("求解桥未完成验证（状态 " + status + "）");
            }
            Map<String, String> cookies = new HashMap<>();
            JSONArray list = solution.optJSONArray("cookies");
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject cookie = list.optJSONObject(i);
                    if (cookie == null) continue;
                    String name = cookie.optString("name", "");
                    if (!name.isEmpty()) cookies.put(name, cookie.optString("value", ""));
                }
            }
            String userAgent = solution.optString("userAgent", "Mozilla/5.0");
            Solved solved = new Solved(body, cookies, userAgent, session);
            handoffSucceeded = true;
            return solved;
        } finally {
            if (!handoffSucceeded) closeSession(session);
        }
    }

    /** Fetch several already solved pages in one bridge call, preserving input order. */
    public List<byte[]> getBatch(List<String> urls) throws IOException { return getBatch(urls, SOLVE_TIMEOUT_MS); }

    /** Fetch a batch with an explicit per-page deadline so a slow tail cannot consume the display budget. */
    public List<byte[]> getBatch(List<String> urls, long timeoutMs) throws IOException {
        long startedAt = System.currentTimeMillis();
        verifyBridgeTargets(urls, poster == DEFAULT_POSTER);
        if (bridge.isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.get.batch");
            request.put("urls", new JSONArray(urls));
            request.put("maxTimeout", Math.max(1000L, Math.min(timeoutMs, 15000L)));
        } catch (org.json.JSONException badRequest) { throw new IOException("求解桥批量请求无法编码", badRequest); }
        byte[] response = poster.post(normalize(bridge) + "/v1", request.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject root;
        try { root = new JSONObject(new String(response, StandardCharsets.UTF_8)); }
        catch (org.json.JSONException failure) { throw new IOException("求解桥批量返回格式无法识别", failure); }
        if (!"ok".equalsIgnoreCase(root.optString("status", "")))
            throw new IOException(root.optString("description", "求解桥未返回批量正文"));
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException(root.optString("description", "求解桥未返回批量正文"));
        JSONArray rows;
        try { rows = new JSONArray(solution.optString("response", "[]")); }
        catch (org.json.JSONException failure) { throw new IOException("求解桥批量正文无法识别", failure); }
        if (rows.length() == 0) throw new IOException("求解桥批量正文为空");
        List<byte[]> pages = new ArrayList<>(urls.size());
        for (int i = 0; i < urls.size(); i++) {
            JSONObject row = i < rows.length() ? rows.optJSONObject(i) : null;
            String page = row == null ? "" : row.optString("response", "");
            boolean realBody = hasRealPageMarkers(page);
            if (row == null || page.isEmpty() || isChallenge(page) || (row.optInt("status", -1) != 200 && !realBody)) {
                // Keep positional alignment with the requested URLs when one page is null or late.
                pages.add(new byte[0]);
                continue;
            }
            pages.add(page.getBytes(StandardCharsets.UTF_8));
        }
        System.err.println("[MagnetScopeBridge] batch " + urls.size() + " pages=" + pages.size()
            + " ms=" + (System.currentTimeMillis() - startedAt));
        return pages;
    }

    /** A magnet extracted by the bridge, so large detail pages never cross the device link. */
    public static final class MagnetHit {
        public final String magnet;
        public final String title;
        public MagnetHit(String magnet, String title) { this.magnet = magnet; this.title = title; }
    }

    /** Fetch compact magnet/title records for already solved pages in one bridge call. */
    public static List<MagnetHit> getMagnets(String bridge, List<String> urls, long timeoutMs) throws IOException {
        long startedAt = System.currentTimeMillis();
        verifyBridgeTargets(urls);
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.magnets.batch");
            request.put("urls", new JSONArray(urls));
            request.put("maxTimeout", Math.max(1000L, Math.min(timeoutMs, 15000L)));
        } catch (org.json.JSONException badRequest) { throw new IOException("紧凑磁链请求无法编码", badRequest); }
        byte[] response = postJsonRead(normalize(bridge) + "/v1", request.toString().getBytes(StandardCharsets.UTF_8), 20000);
        JSONObject root;
        try { root = new JSONObject(new String(response, StandardCharsets.UTF_8)); }
        catch (org.json.JSONException failure) { throw new IOException("紧凑磁链返回格式无法识别", failure); }
        if (!"ok".equalsIgnoreCase(root.optString("status", "")))
            throw new IOException(root.optString("description", "紧凑磁链桥未完成"));
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException(root.optString("description", "紧凑磁链桥未返回正文"));
        JSONArray rows;
        try { rows = new JSONArray(solution.optString("response", "[]")); }
        catch (org.json.JSONException failure) { throw new IOException("紧凑磁链列表无法识别", failure); }
        List<MagnetHit> hits = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            JSONArray found = row.optJSONArray("hits");
            if (found == null) continue;
            for (int j = 0; j < found.length(); j++) {
                JSONObject hit = found.optJSONObject(j);
                if (hit == null) continue;
                String magnet = hit.optString("magnet", "");
                if (!hasMagnetHash(magnet)) continue;
                hits.add(new MagnetHit(magnet, hit.optString("title", "")));
            }
        }
        System.err.println("[MagnetScopeBridge] magnets " + urls.size() + " hits=" + hits.size()
            + " ms=" + (System.currentTimeMillis() - startedAt));
        return hits;
    }

    /** Full ThatCdn-family search resolved inside one warm bridge browser session. */
    public static List<MagnetHit> thatCdnSearch(String bridge, String host, String query, int limit) throws IOException {
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        String safeHost = requirePublicBridgeHost(host, "", "ThatCdn");
        if (query == null || query.trim().isEmpty()) throw new IOException("搜索词不能为空");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "thatcdn.search");
            request.put("host", safeHost);
            request.put("query", query.trim());
            request.put("limit", Math.max(1, Math.min(limit, 2)));  // ThatCdn: keep cold solve under device watchdog
            request.put("maxTimeout", 25000L);
        } catch (org.json.JSONException badRequest) { throw new IOException("ThatCdn 桥请求无法编码", badRequest); }
        byte[] response = postJson(normalize(bridge) + "/v1", request.toString().getBytes(StandardCharsets.UTF_8), 30000);
        JSONObject root;
        try { root = new JSONObject(new String(response, StandardCharsets.UTF_8)); }
        catch (org.json.JSONException failure) { throw new IOException("ThatCdn 桥返回格式无法识别", failure); }
        if (!"ok".equalsIgnoreCase(root.optString("status", "")))
            throw new IOException(root.optString("description", "ThatCdn 桥未完成求解"));
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException("ThatCdn 桥未返回正文");
        JSONArray rows;
        try { rows = new JSONArray(solution.optString("response", "[]")); }
        catch (org.json.JSONException failure) { throw new IOException("ThatCdn 结果无法识别", failure); }
        List<MagnetHit> hits = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String magnet = row.optString("magnet", "");
            if (!hasMagnetHash(magnet)) continue;
            hits.add(new MagnetHit(magnet, row.optString("title", "")));
        }
        System.err.println("[MagnetScopeBridge] thatcdn " + host + " q=" + query + " hits=" + hits.size());
        return hits;
    }

    /** Full 838888-family search: hex route + /hash detail BTIH, one session per host. */
    public static List<MagnetHit> m888Search(String bridge, String query, int page, int limit, String host) throws IOException {
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        if (query == null || query.trim().isEmpty()) throw new IOException("搜索词不能为空");
        String safeHost = requirePublicBridgeHost(host, "", "838888");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "m888.search");
            request.put("host", safeHost);
            request.put("query", query.trim());
            request.put("page", Math.max(1, page));
            request.put("limit", Math.max(1, Math.min(limit, 10)));
            request.put("maxTimeout", 25000L);
        } catch (org.json.JSONException badRequest) { throw new IOException("838888 桥请求无法编码", badRequest); }
        byte[] response = postJson(normalize(bridge) + "/v1", request.toString().getBytes(StandardCharsets.UTF_8), 30000);
        JSONObject root;
        try { root = new JSONObject(new String(response, StandardCharsets.UTF_8)); }
        catch (org.json.JSONException failure) { throw new IOException("838888 桥返回格式无法识别", failure); }
        if (!"ok".equalsIgnoreCase(root.optString("status", "")))
            throw new IOException(root.optString("description", "838888 桥未完成求解"));
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException("838888 桥未返回正文");
        JSONArray rows;
        try { rows = new JSONArray(solution.optString("response", "[]")); }
        catch (org.json.JSONException failure) { throw new IOException("838888 结果无法识别", failure); }
        List<MagnetHit> hits = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String magnet = row.optString("magnet", "");
            if (!hasMagnetHash(magnet)) continue;
            hits.add(new MagnetHit(magnet, row.optString("title", "")));
        }
        System.err.println("[MagnetScopeBridge] m888 host=" + host + " q=" + query + " hits=" + hits.size());
        return hits;
    }

    /** Full Zhongziso search: Turnstile solved in one persistent browser session. */
    public static List<MagnetHit> zhongzisoSearch(String bridge, String query, int page, int limit) throws IOException {
        return zhongzisoSearch(bridge, query, page, limit, "zhongziso.com");
    }

    private static String requirePublicBridgeHost(String rawHost, String defaultHost, String label) throws IOException {
        String h = (rawHost == null || rawHost.trim().isEmpty()) ? defaultHost : rawHost.trim().toLowerCase(Locale.ROOT);
        if (h.isEmpty() || !h.matches("[a-z0-9.-]+") || h.startsWith(".") || h.endsWith(".") || h.contains("..")
                || SearchCore.isBlockedHost(h)) {
            throw new IOException("无效的 " + label + " 站点域名");
        }
        SearchCore.verifyResolvedPublicAddresses(h);
        return h;
    }

    /** Same /list contract on a second Zhongziso-domain mirror. */
    public static List<MagnetHit> zhongzisoSearch(String bridge, String query, int page, int limit, String host) throws IOException {
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        if (query == null || query.trim().isEmpty()) throw new IOException("搜索词不能为空");
        String safeHost = requirePublicBridgeHost(host, "zhongziso.com", "种子搜");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "zhongziso.search");
            request.put("host", safeHost);
            request.put("query", query.trim());
            request.put("page", Math.max(1, page));
            request.put("limit", Math.max(1, Math.min(limit, 30)));
            request.put("maxTimeout", 25000L);
        } catch (org.json.JSONException badRequest) { throw new IOException("种子搜桥请求无法编码", badRequest); }
        byte[] response = postJson(normalize(bridge) + "/v1", request.toString().getBytes(StandardCharsets.UTF_8), 28000);
        JSONObject root;
        try { root = new JSONObject(new String(response, StandardCharsets.UTF_8)); }
        catch (org.json.JSONException failure) { throw new IOException("种子搜桥返回格式无法识别", failure); }
        if (!"ok".equalsIgnoreCase(root.optString("status", "")))
            throw new IOException(root.optString("description", "种子搜桥未完成求解"));
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException("种子搜桥未返回正文");
        JSONArray rows;
        try { rows = new JSONArray(solution.optString("response", "[]")); }
        catch (org.json.JSONException failure) { throw new IOException("种子搜结果无法识别", failure); }
        List<MagnetHit> hits = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String magnet = row.optString("magnet", "");
            if (!hasMagnetHash(magnet)) continue;
            hits.add(new MagnetHit(magnet, row.optString("title", "")));
        }
        System.err.println("[MagnetScopeBridge] zhongziso q=" + query + " page=" + page + " hits=" + hits.size());
        return hits;
    }

    /** Full DHTSearch (bt.maxlv.net) search resolved inside one solved browser page. */
    public static List<MagnetHit> maxlvSearch(String bridge, String query, int limit) throws IOException {
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        if (query == null || query.trim().isEmpty()) throw new IOException("搜索词不能为空");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "maxlv.search");
            request.put("query", query.trim());
            request.put("limit", Math.max(1, Math.min(limit, 20)));
            request.put("maxTimeout", 25000L);
        } catch (org.json.JSONException badRequest) { throw new IOException("DHTSearch 桥请求无法编码", badRequest); }
        byte[] response = postJson(normalize(bridge) + "/v1", request.toString().getBytes(StandardCharsets.UTF_8), 28000);
        JSONObject root;
        try { root = new JSONObject(new String(response, StandardCharsets.UTF_8)); }
        catch (org.json.JSONException failure) { throw new IOException("DHTSearch 桥返回格式无法识别", failure); }
        if (!"ok".equalsIgnoreCase(root.optString("status", "")))
            throw new IOException(root.optString("description", "DHTSearch 桥未完成求解"));
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException("DHTSearch 桥未返回正文");
        JSONArray rows;
        try { rows = new JSONArray(solution.optString("response", "[]")); }
        catch (org.json.JSONException failure) { throw new IOException("DHTSearch 结果无法识别", failure); }
        List<MagnetHit> hits = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String magnet = row.optString("magnet", "");
            if (!hasMagnetHash(magnet)) continue;
            hits.add(new MagnetHit(magnet, row.optString("title", "")));
        }
        System.err.println("[MagnetScopeBridge] maxlv q=" + query + " hits=" + hits.size());
        return hits;
    }

    /** Full heimacili search resolved inside one warm bridge browser session. */
    public static List<MagnetHit> heimaciliSearch(String bridge, String query, int limit) throws IOException {
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        if (query == null || query.trim().isEmpty()) throw new IOException("搜索词不能为空");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "heimacili.search");
            request.put("query", query.trim());
            request.put("limit", Math.max(1, Math.min(limit, 2)));  // heimacili: keep cold solve under device watchdog
            request.put("maxTimeout", 25000L);
        } catch (org.json.JSONException badRequest) { throw new IOException("黑马磁力桥请求无法编码", badRequest); }
        byte[] response = postJson(normalize(bridge) + "/v1", request.toString().getBytes(StandardCharsets.UTF_8), 28000);
        JSONObject root;
        try { root = new JSONObject(new String(response, StandardCharsets.UTF_8)); }
        catch (org.json.JSONException failure) { throw new IOException("黑马磁力桥返回格式无法识别", failure); }
        if (!"ok".equalsIgnoreCase(root.optString("status", "")))
            throw new IOException(root.optString("description", "黑马磁力桥未完成求解"));
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException("黑马磁力桥未返回正文");
        JSONArray rows;
        try { rows = new JSONArray(solution.optString("response", "[]")); }
        catch (org.json.JSONException failure) { throw new IOException("黑马磁力结果无法识别", failure); }
        List<MagnetHit> hits = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String magnet = row.optString("magnet", "");
            if (!hasMagnetHash(magnet)) continue;
            hits.add(new MagnetHit(magnet, row.optString("title", "")));
        }
        System.err.println("[MagnetScopeBridge] heimacili q=" + query + " hits=" + hits.size());
        return hits;
    }

    /** Full OpenBT search: the ALTCHA proof-of-work is solved inside the bridge browser. */
    public static List<MagnetHit> openbtSearch(String bridge, String query, int limit) throws IOException {
        return openbtSearch(bridge, query, limit, "openbt.cc", "zh-cn");
    }

    public static List<MagnetHit> openbtSearch(String bridge, String query, int limit, String host, String locale) throws IOException {
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        if (query == null || query.trim().isEmpty()) throw new IOException("搜索词不能为空");
        String safeHost = requirePublicBridgeHost(host, "openbt.cc", "OpenBT");
        String safeLocale = (locale == null || locale.trim().isEmpty()) ? "zh-cn" : locale.trim().toLowerCase(Locale.ROOT);
        if (!safeLocale.matches("[a-z]{2,3}(-[a-z0-9]{2,8})?")) throw new IOException("无效的 OpenBT 语言区域");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "openbt.search");
            request.put("host", safeHost);
            request.put("locale", safeLocale);
            request.put("query", query.trim());
            request.put("limit", Math.max(1, Math.min(limit, 12)));
            request.put("maxTimeout", 25000L);
        } catch (org.json.JSONException badRequest) { throw new IOException("OpenBT 桥请求无法编码", badRequest); }
        byte[] response = postJson(normalize(bridge) + "/v1", request.toString().getBytes(StandardCharsets.UTF_8), 28000);
        JSONObject root;
        try { root = new JSONObject(new String(response, StandardCharsets.UTF_8)); }
        catch (org.json.JSONException failure) { throw new IOException("OpenBT 桥返回格式无法识别", failure); }
        if (!"ok".equalsIgnoreCase(root.optString("status", "")))
            throw new IOException(root.optString("description", "OpenBT 桥未完成求解"));
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException("OpenBT 桥未返回正文");
        JSONArray rows;
        try { rows = new JSONArray(solution.optString("response", "[]")); }
        catch (org.json.JSONException failure) { throw new IOException("OpenBT 结果无法识别", failure); }
        List<MagnetHit> hits = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String magnet = row.optString("magnet", "");
            if (!hasMagnetHash(magnet)) continue;
            hits.add(new MagnetHit(magnet, row.optString("title", "")));
        }
        System.err.println("[MagnetScopeBridge] openbt q=" + query + " hits=" + hits.size());
        return hits;
    }

    /** Wuji/Tiantiancili API projection; in_app=true is required for real BTIH. */
    public static List<WujiSource.Hit> wujiSearch(String bridge, String query, int limit) throws IOException {
        if (bridge == null || bridge.trim().isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        if (query == null || query.trim().isEmpty()) throw new IOException("搜索词不能为空");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "wuji.search");
            request.put("host", "xinxincilikk.com");
            request.put("query", query.trim());
            request.put("limit", Math.max(1, Math.min(limit, 20)));
            request.put("maxTimeout", 15000L);
        } catch (org.json.JSONException badRequest) { throw new IOException("无极磁链桥请求无法编码", badRequest); }
        byte[] response = null;
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                response = postJsonRead(normalize(bridge) + "/v1", request.toString().getBytes(StandardCharsets.UTF_8), 20000);
                last = null;
                break;
            } catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new InterruptedIOException("已取消");
                if (failure instanceof BridgeOfflineException) throw failure;
                last = failure;
                String message = failure.getMessage() == null ? "" : failure.getMessage().toLowerCase(Locale.ROOT);
                if (attempt == 1 || !message.contains("unexpected end of stream")) throw failure;
                // 0.1.982: this retry fired with no pause, so it read the same truncated stream
                // again and 无极磁链 still reported "unexpected end of stream" every sweep.
                try { Thread.sleep(RETRY_BACKOFF_MS); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("已取消");
                }
            }
        }
        if (last != null) throw last;
        JSONObject root;
        try { root = new JSONObject(new String(response, StandardCharsets.UTF_8)); }
        catch (org.json.JSONException failure) { throw new IOException("无极磁链桥返回格式无法识别", failure); }
        if (!"ok".equalsIgnoreCase(root.optString("status", ""))) throw new IOException(root.optString("description", "无极磁链桥未完成"));
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException("无极磁链桥未返回正文");
        JSONArray rows;
        try { rows = new JSONArray(solution.optString("response", "[]")); }
        catch (org.json.JSONException failure) { throw new IOException("无极磁链结果无法识别", failure); }
        List<WujiSource.Hit> hits = new ArrayList<WujiSource.Hit>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String magnet = row.optString("magnet", "");
            if (!hasMagnetHash(magnet)) continue;
            hits.add(new WujiSource.Hit(magnet, row.optString("title", ""), row.optString("size", ""), row.optString("href", "")));
        }
        System.err.println("[MagnetScopeBridge] wuji q=" + query + " hits=" + hits.size());
        return hits;
    }

    /** Execute a POST inside the already solved browser session and return its response body. */
    public String post(String session, String target, String postData) throws IOException {
        if (session == null || session.isEmpty()) throw new IOException("求解桥会话已结束");
        verifyBridgeTarget(target, poster == DEFAULT_POSTER);
        if (bridge.isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.post");
            request.put("url", target);
            request.put("session", session);
            request.put("postData", postData);
            request.put("maxTimeout", 15000L);
            JSONObject headers = new JSONObject();
            headers.put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            headers.put("X-Requested-With", "XMLHttpRequest");
            request.put("headers", headers);
        } catch (org.json.JSONException badRequest) { throw new IOException("求解桥 POST 请求无法编码", badRequest); }
        byte[] response = poster.post(normalize(bridge) + "/v1", request.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject root;
        try { root = new JSONObject(new String(response, StandardCharsets.UTF_8)); }
        catch (org.json.JSONException failure) { throw new IOException("求解桥返回格式无法识别", failure); }
        if (!"ok".equalsIgnoreCase(root.optString("status", "")))
            throw new IOException(root.optString("description", "求解桥未返回 POST 正文"));
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) throw new IOException(root.optString("description", "求解桥未返回 POST 正文"));
        if (solution.optInt("status", -1) != 200) throw new IOException("求解桥 POST HTTP " + solution.optInt("status", -1));
        return solution.optString("response", "");
    }

    public void closeSession(String session) {
        if (session == null || session.isEmpty() || bridge.isEmpty()) return;
        final String s = session;
        CLOSE_POOL.execute(() -> {
            try {
                JSONObject destroy = new JSONObject();
                destroy.put("cmd", "sessions.destroy");
                destroy.put("session", s);
                poster.post(normalize(bridge) + "/v1", destroy.toString().getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) { }
        });
    }

    /** Solve a public page whose own client definition supplies ordinary display cookies. */
    public byte[] get(String target, Map<String, String> cookies) throws IOException {
        if (cookies == null || cookies.isEmpty()) return get(target);
        verifyBridgeTarget(target, poster == DEFAULT_POSTER);
        if (bridge.isEmpty()) return direct.get(target);
        JSONObject request = new JSONObject();
        StringBuilder identity = new StringBuilder(target);
        try {
            request.put("cmd", "request.get");
            request.put("url", target);
            request.put("maxTimeout", Math.min(SOLVE_TIMEOUT_MS, 12000L));
            JSONArray list = new JSONArray();
            for (Map.Entry<String, String> entry : new java.util.TreeMap<>(cookies).entrySet()) {
                String k = entry.getKey() == null ? "" : entry.getKey();
                String v = entry.getValue() == null ? "" : entry.getValue();
                JSONObject cookie = new JSONObject();
                cookie.put("name", k);
                cookie.put("value", v);
                list.put(cookie);
                identity.append('|').append(k.length()).append(':').append(k).append('=').append(v.length()).append(':').append(v);
            }
            request.put("cookies", list);
        } catch (org.json.JSONException failure) { throw new IOException("求解桥请求无法编码", failure); }
        return solveWithRequest(request, target, cacheScope() + "\n" + identity);
    }

    /** Resolve a page inside an existing named session, reusing its browser and clearance. */
    public byte[] getInSession(String session, String target) throws IOException {
        if (session == null || session.isEmpty()) throw new IOException("求解桥会话已结束");
        verifyBridgeTarget(target, poster == DEFAULT_POSTER);
        if (bridge.isEmpty()) return direct.get(target);
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.get");
            request.put("url", target);
            request.put("session", session);
            request.put("session_ttl_minutes", 5);
            request.put("maxTimeout", Math.min(SOLVE_TIMEOUT_MS, 8000L));
        } catch (org.json.JSONException failure) { throw new IOException("求解桥请求无法编码", failure); }
        return solveWithRequest(request, target, cacheScope() + "\n" + session + "\n" + target);
    }

    /** Solve with FlareSolverr's ephemeral browser: a named session stalled on uIndex. */
    public byte[] get(String target) throws IOException {
        verifyBridgeTarget(target, poster == DEFAULT_POSTER);
        if (bridge.isEmpty()) return direct.get(target);
        JSONObject request = new JSONObject();
        try {
            request.put("cmd", "request.get");
            request.put("url", target);
            request.put("maxTimeout", Math.min(SOLVE_TIMEOUT_MS, 8000L));
        } catch (org.json.JSONException failure) { throw new IOException("求解桥请求无法编码", failure); }
        return solveWithRequest(request, target, cacheScope() + "\n" + target);
    }

    private byte[] solveWithRequest(JSONObject request, String target, String key) throws IOException {
        byte[] hit = getCachedSolved(key);
        if (hit != null) return hit;
        String endpoint = normalize(bridge);
        byte[] response;
        try {
            response = poster.post(endpoint + "/v1", request.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException firstFailure) {
            if (SearchCore.isCancellation(firstFailure)) throw new InterruptedIOException("已取消");
            if (firstFailure instanceof BridgeOfflineException) {
                if (direct != null) return direct.get(target);
                throw firstFailure;
            }
            try { Thread.sleep(750L); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("已取消");
            }
            if (SearchCore.isScopeCancelled()) throw new InterruptedIOException("已取消");
            try {
                response = poster.post(endpoint + "/v1", request.toString().getBytes(StandardCharsets.UTF_8));
            } catch (IOException secondFailure) {
                if (SearchCore.isCancellation(secondFailure)) throw new InterruptedIOException("已取消");
                if (direct != null) return direct.get(target);
                throw secondFailure;
            }
        }
        JSONObject root;
        try { root = new JSONObject(new String(response, StandardCharsets.UTF_8)); }
        catch (org.json.JSONException failure) { throw new IOException("求解桥返回格式无法识别", failure); }
        boolean allowDirectFallback = direct != null && (poster == DEFAULT_POSTER || direct != DEFAULT_DIRECT);
        // Bridge command replies such as request.get omit the top-level status and
        // put the real outcome in solution.status. Accept that shape; still reject
        // an explicit error or any other named non-ok status, just like parsePostResponse().
        String topStatus = root.optString("status", "");
        if ("error".equalsIgnoreCase(topStatus)
                || (!"ok".equalsIgnoreCase(topStatus) && !topStatus.isEmpty())) {
            if (allowDirectFallback) {
                try {
                    byte[] fallbackBody = direct.get(target);
                    if (!isChallenge(new String(fallbackBody, StandardCharsets.UTF_8))) return fallbackBody;
                } catch (IOException fallbackErr) {
                    if (SearchCore.isCancellation(fallbackErr)) throw new InterruptedIOException("已取消");
                }
            }
            String desc = root.optString("description", root.optString("message", "求解桥未返回求解正文"));
            throw new IOException(desc.isEmpty() ? "求解桥未返回求解正文" : desc);
        }
        JSONObject solution = root.optJSONObject("solution");
        if (solution == null) {
            if (allowDirectFallback) {
                try {
                    byte[] fallbackBody = direct.get(target);
                    if (!isChallenge(new String(fallbackBody, StandardCharsets.UTF_8))) return fallbackBody;
                } catch (IOException fallbackErr) {
                    if (SearchCore.isCancellation(fallbackErr)) throw new InterruptedIOException("已取消");
                }
            }
            String desc = root.optString("description", root.optString("message", "求解桥未返回求解正文"));
            throw new IOException(desc.isEmpty() ? "求解桥未返回求解正文" : desc);
        }
        int status = solution.optInt("status", -1);
        String body = solution.optString("response", "");
        boolean realBody = hasRealPageMarkers(body);
        if ((status != 200 && !realBody) || body.isEmpty() || isChallenge(body)) {
            System.err.println("[MagnetScopeBridge] WARN solver challenge url=" + target + " status=" + status + " bytes=" + body.length());
            throw new IOException("求解桥未完成验证（状态 " + status + "）");
        }
        byte[] solved = body.getBytes(StandardCharsets.UTF_8);
        putCachedSolved(key, solved);
        System.err.println("[MagnetScopeBridge] INFO solver ok url=" + target + " status=" + status + " bytes=" + body.length());
        return solved;
    }

    static boolean isChallenge(String html) {
        if (html == null) return true;
        String lower = html.toLowerCase(java.util.Locale.ROOT);
        String title = lower.contains("</title>") ? lower.substring(0, lower.indexOf("</title>")) : lower;
        if (title.contains("just a moment") || title.contains("please wait") || title.contains("attention required")
            || title.contains("请稍候") || title.contains("正在进行安全验证")) return true;
        // Real RSS/JSON feeds can carry Cloudflare analytics or a challenge
        // beacon elsewhere in the document. Strong content markers win before
        // the generic challenge script check.
        if (lower.contains("magnet:?xt=urn:btih:") || lower.contains("magnet:?xt=urn:btmh:")) return false;
        if (lower.contains("cellmainlink") || lower.contains("intervalminutes")
            || lower.contains("list-area") || lower.contains("/hash/")) return false;
        if ((lower.contains("<rss") && (lower.contains("info_hash") || lower.contains("<item")))) return false;
        if (lower.contains("cf-chl-widget")) return true;
        if (lower.contains("challenge-platform")) {
            int links = 0, at = 0;
            while ((at = lower.indexOf("<a ", at)) >= 0) {
                links++; at += 3;
                if (links >= 6) break;
            }
            return links < 6;
        }
        return false;
    }

    static String normalize(String value) throws IOException {
        if (value == null) throw new IOException("该来源需要配置本机求解桥");
        String bridge = value.trim();
        int comma = bridge.indexOf(',');
        if (comma >= 0) bridge = bridge.substring(0, comma).trim();
        if (bridge.isEmpty()) throw new IOException("该来源需要配置本机求解桥");
        final URI u;
        try { u = URI.create(bridge); }
        catch (IllegalArgumentException bad) { throw new IOException("仅允许本机求解桥", bad); }
        String scheme = u.getScheme();
        String host = u.getHost();
        int port = u.getPort();
        String path = u.getRawPath();
        if (scheme == null || !"http".equalsIgnoreCase(scheme)
                || u.getRawUserInfo() != null
                || host == null
                || port < 1 || port > 65535
                || u.getRawQuery() != null || u.getRawFragment() != null
                || (path != null && !path.isEmpty() && !"/".equals(path))) {
            throw new IOException("仅允许本机求解桥");
        }
        String lowHost = host.toLowerCase(Locale.ROOT);
        if ("10.0.2.2".equals(lowHost) && BridgeDetector.isPhysicalAndroidDevice()) {
            throw new IOException("物理设备拒绝访问模拟器网关地址");
        }
        if (!("127.0.0.1".equals(lowHost) || "localhost".equals(lowHost) || "10.0.2.2".equals(lowHost))) {
            throw new IOException("仅允许本机求解桥");
        }
        return "http://" + lowHost + ":" + port;
    }

    private static byte[] postJsonRead(String endpoint, byte[] body, int readTimeout) throws IOException {
        Long offlineUntil = BRIDGE_OFFLINE_UNTIL.get(endpoint);
        if (offlineUntil != null) {
            if (System.currentTimeMillis() < offlineUntil) {
                throw new BridgeOfflineException("本机求解桥离线冷却中，自动降级直连");
            }
            BRIDGE_OFFLINE_UNTIL.remove(endpoint, offlineUntil);
        }
        final long[] connectBackoffsMs = {120L, 250L, 500L};
        HttpURLConnection connection = null;
        for (int connectAttempt = 0; connectAttempt < 4; connectAttempt++) {
            HttpURLConnection candidate = (HttpURLConnection) new URL(endpoint).openConnection(Proxy.NO_PROXY);
            SearchCore.trackConn(candidate);
            try {
                candidate.setInstanceFollowRedirects(false);
                candidate.setRequestMethod("POST");
                candidate.setConnectTimeout(2500);
                candidate.setReadTimeout(readTimeout);
                candidate.setDoOutput(true);
                candidate.setRequestProperty("Content-Type", "application/json");
                candidate.setRequestProperty("Accept-Encoding", "gzip, deflate");
                candidate.setRequestProperty("Connection", "close");
                try (OutputStream output = candidate.getOutputStream()) { output.write(body); }
                connection = candidate;
                break;
            } catch (IOException connectErr) {
                SearchCore.untrackConn(candidate);
                candidate.disconnect();
                if (SearchCore.isCancellation(connectErr)) throw connectErr;
                if (connectAttempt < connectBackoffsMs.length) {
                    try { Thread.sleep(connectBackoffsMs[connectAttempt]); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException("已取消");
                    }
                    continue;
                }
                BRIDGE_OFFLINE_UNTIL.put(endpoint, System.currentTimeMillis() + BRIDGE_OFFLINE_COOLDOWN_MS);
                throw new BridgeOfflineException("本机求解桥未连接，自动降级直连", connectErr);
            }
        }
        try {
            int code = connection.getResponseCode();
            if (code == 502 || code == 503 || code == 504) {
                BRIDGE_OFFLINE_UNTIL.put(endpoint, System.currentTimeMillis() + BRIDGE_OFFLINE_COOLDOWN_MS);
                throw new BridgeOfflineException("求解桥 HTTP " + code);
            }
            if (code < 200 || code >= 300) throw new IOException("求解桥 HTTP " + code);
            InputStream input = connection.getInputStream();
            if (input == null) throw new IOException("求解桥 HTTP " + code);
            try (InputStream stream = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = stream.read(buffer)) >= 0) {
                    if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled()) throw new InterruptedIOException("已取消");
                    if (out.size() + count > MAX_BYTES) throw new IOException("求解桥响应过大");
                    out.write(buffer, 0, count);
                }
                return SearchCore.decompress(out.toByteArray(), connection.getHeaderField("Content-Encoding"), MAX_BYTES);
            }
        } catch (java.net.ConnectException | java.net.NoRouteToHostException connectErr) {
            BRIDGE_OFFLINE_UNTIL.put(endpoint, System.currentTimeMillis() + BRIDGE_OFFLINE_COOLDOWN_MS);
            throw new BridgeOfflineException("本机求解桥未连接，自动降级直连", connectErr);
        } finally {
            SearchCore.untrackConn(connection);
            connection.disconnect();
        }
    }

    private static byte[] postJson(String endpoint, byte[] body) throws IOException {
        return postJson(endpoint, body, 15000);
    }

    private static byte[] postJson(String endpoint, byte[] body, int readTimeout) throws IOException {
        IOException last = null;
        final long[] backoffsMs = {150L, 300L, 500L, 800L, 1200L};
        for (int attempt = 0; attempt < 6; attempt++) {
            try { return postJsonRead(endpoint, body, readTimeout); }
            catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new InterruptedIOException("已取消");
                if (failure instanceof BridgeOfflineException) throw failure;
                last = failure;
                String message = failure.getMessage() == null ? "" : failure.getMessage().toLowerCase(Locale.ROOT);
                boolean streamClosed = (failure instanceof java.io.EOFException)
                    || message.contains("unexpected end of stream")
                    || message.contains("premature eof")
                    || message.contains("connection reset")
                    || message.contains("broken pipe");
                if (attempt == 5 || (!streamClosed && !message.contains("timeout"))) throw failure;
                if (streamClosed) {
                    try { Thread.sleep(backoffsMs[attempt]); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException("已取消");
                    }
                }
            }
        }
        throw last;
    }

    private static byte[] postJsonOnce(String endpoint, byte[] body) throws IOException {
        return postJsonRead(endpoint, body, 15000);
    }

    private static final class CacheEntry {
        final byte[] body;
        final long at;
        CacheEntry(byte[] body, long at) { this.body = body; this.at = at; }
    }
}


