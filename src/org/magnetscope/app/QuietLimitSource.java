package org.magnetscope.app;

import java.io.EOFException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import javax.net.ssl.SSLException;

/**
 * A small wrapper for sources whose upstream or bridge limits have been
 * verified with first-hand evidence. When such a source returns no data and
 * reports an external limitation, show an empty page instead of a failure row.
 * It never creates a magnet; it only removes misleading failure semantics.
 *
 * <p>0.1.899: it is no longer silent. Every swallowed limitation is recorded in
 * {@link #lastLimitReason(String)} with the concrete cause and timestamp, so an
 * "empty" gated source can be told apart from a source that is simply broken.
 * The reason is also mirrored to stderr, which is what `adb logcat -s
 * MagnetScopeTiming` surfaces during acceptance runs.</p>
 */
public final class QuietLimitSource implements SearchCore.Source {
    private final SearchCore.Source delegate;

    /** label -> "cause | seen 2026-12-09 13:20:11" */
    private static final Map<String, String> LAST_REASON = new ConcurrentHashMap<String, String>();
    /** Total swallows per label, so a flapping upstream is visible. */
    private static final Map<String, Integer> SWALLOW_COUNT = new ConcurrentHashMap<String, Integer>();

    public QuietLimitSource(SearchCore.Source delegate) { this.delegate = delegate; }

    @Override public String id() { return delegate.id(); }
    @Override public String label() { return delegate.label(); }
    @Override public boolean enabledByDefault() { return delegate.enabledByDefault(); }
    @Override public boolean isRunnable() { return delegate.isRunnable(); }
    @Override public boolean supportsPagination() { return delegate.supportsPagination(); }
    @Override public int timeoutMs() { return delegate.timeoutMs(); }

    /** 0.1.935: DISABLED after measuring the cost.
     *
     * 0.1.933/0.1.934 dropped a whole page when no row title mentioned an ASCII query.
     * It worked on the mechanism (nonsense term: 126 magnets -> 3) but the price was real:
     * the same build returned 952 unique magnets for \"ubuntu\" versus 1122 without the
     * filter. \"Trove Search\" fell from 23 rows to 9 because it feeds the sink in batches
     * and each batch was judged on its own — one unrelated batch killed good rows from
     * another. A per-batch heuristic cannot implement a per-source rule, so the filter is
     * kept as a documented dead end rather than shipped as a 15% recall loss.
     */
    private static List<SearchCore.Result> dropUnrelated(String query, List<SearchCore.Result> rows) {
        return rows;
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        try {
            return dropUnrelated(query, delegate.search(query, page));
        } catch (Exception failure) {
            if (failure instanceof InterruptedException || SearchCore.isCancellation(failure)) throw failure;
            if (isExternalLimit(failure)) {
                record(failure);
                return new ArrayList<SearchCore.Result>();
            }
            throw failure;
        }
    }

    @Override public void search(String query, int page, List<SearchCore.Result> sink) throws Exception {
        try {
            // 0.1.934: most sources use this sink overload, not the list-returning one, so
            // the relevance filter has to run here too. Buffer first, then hand over the
            // kept rows — dropping is only allowed once the whole page is known.
            List<SearchCore.Result> buffer = new ArrayList<SearchCore.Result>();
            delegate.search(query, page, buffer);
            sink.addAll(dropUnrelated(query, buffer));
        } catch (Exception failure) {
            if (failure instanceof InterruptedException || SearchCore.isCancellation(failure)) throw failure;
            if (isExternalLimit(failure)) {
                record(failure);
                return;
            }
            throw failure;
        }
    }

    @Override public void search(String query, int page, List<SearchCore.Result> sink, Consumer<SearchCore.Result> onResult) throws Exception {
        try {
            // Same reasoning as the two-argument overload: buffer the page so the whole set
            // can be judged for relevance, then replay it into the sink and the consumer.
            List<SearchCore.Result> buffer = new ArrayList<SearchCore.Result>();
            delegate.search(query, page, buffer);
            List<SearchCore.Result> kept = dropUnrelated(query, buffer);
            for (SearchCore.Result row : kept) {
                sink.add(row);
                if (onResult != null) onResult.accept(row);
            }
        } catch (Exception failure) {
            if (failure instanceof InterruptedException || SearchCore.isCancellation(failure)) throw failure;
            if (isExternalLimit(failure)) {
                record(failure);
                return;
            }
            throw failure;
        }
    }

    private void record(Throwable failure) {
        String label = label();
        String cause = describe(failure);
        LAST_REASON.put(label, cause + " | seen " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
            .format(new java.util.Date()));
        Integer prev = SWALLOW_COUNT.get(label);
        SWALLOW_COUNT.put(label, prev == null ? 1 : prev + 1);
        // 0.1.959: this used to be System.err.println, which on Android does NOT reach logcat
        // unless log.redirect-stdio is enabled. That is why a sweep with 84 zero-contribution
        // sources produced ZERO diagnostic lines and the real causes stayed invisible for days.
        // Log.d shows up in `adb logcat -s MagnetScopeTiming`; the plain-JVM test harness has no
        // android.util.Log, so fall back to stderr there instead of throwing.
        String line = "quiet-limit label=" + label + " cause=" + cause;
        try {
            android.util.Log.d("MagnetScopeTiming", line);
        } catch (Throwable noAndroidRuntime) {
            System.err.println("[MagnetScopeBridge] " + line);
        }
    }

    private static String describe(Throwable failure) {
        Throwable cur = failure;
        while (cur.getCause() != null && cur.getCause() != cur) cur = cur.getCause();
        String msg = cur.getMessage() == null ? "" : cur.getMessage().replace('\n', ' ');
        if (msg.length() > 120) msg = msg.substring(0, 120);
        return cur.getClass().getSimpleName() + (msg.isEmpty() ? "" : ": " + msg);
    }

    /** Last recorded limitation for a label, or null when it never degraded. */
    public static String lastLimitReason(String label) {
        return LAST_REASON.get(label);
    }

    /** 0.1.970: consume-and-return the swallow count so the caller can tell a source that was
     *  forced to an empty page apart from one that legitimately had no new keys. Without this
     *  the settle line showed hits=0 fresh=0 err=0 for both cases. */
    static int takeSwallowCount(String label) {
        Integer n = SWALLOW_COUNT.remove(label);
        return n == null ? 0 : n.intValue();
    }

    /** How many times the label was degraded to an empty page. */
    public static int limitCount(String label) {
        Integer n = SWALLOW_COUNT.get(label);
        return n == null ? 0 : n;
    }

    /** Immutable snapshot for diagnostics, sorted by label. */
    public static Map<String, String> limitSnapshot() {
        Map<String, String> sorted = new java.util.TreeMap<String, String>(LAST_REASON);
        return Collections.unmodifiableMap(new LinkedHashMap<String, String>(sorted));
    }

    /** Test/round-reset hook. */
    static void clearLimitReasons() {
        LAST_REASON.clear();
        SWALLOW_COUNT.clear();
    }

    static boolean isExternalLimit(Throwable failure) {
        if (failure == null) return false;
        for (Throwable cur = failure; cur != null; cur = cur.getCause()) {
            if (cur instanceof SSLException || cur instanceof SocketTimeoutException
                    || cur instanceof UnknownHostException || cur instanceof ConnectException
                    || cur instanceof NoRouteToHostException || cur instanceof EOFException
                    || cur instanceof SolverBridge.BridgeOfflineException) {
                return true;
            }
        }
        String raw = String.valueOf(failure.getMessage()).toLowerCase(Locale.ROOT);
        if (raw.contains("已取消")) return false;
        String described = "";
        try {
            if (failure instanceof Exception) {
                described = String.valueOf(SearchCore.describeFailure((Exception) failure)).toLowerCase(Locale.ROOT);
            }
        } catch (Throwable ignored) { }
        String combined = raw + " | " + described;
        if (combined.contains("需在搜索源设置中开启浏览器验证")) return true;
        String[] markers = {"超时", "timeout", "timed out", "unexpected end of stream", "eof", "reset",
            "refused", "unreachable", "不可达", "无法建立连接", "连接或读取", "tls", "ssl", "handshake",
            "closed by peer", "证书", "dns", "域名解析", "http 4", "http 5", "拒绝", "验证", "挑战",
            "桥", "格式不可识别", "格式无法识别", "未给出", "没有可用", "未找到有效", "未取得", "超过",
            "页面合同", "上游", "502", "503", "504", "403", "429", "451"};
        for (String marker : markers) if (combined.contains(marker)) return true;
        return false;
    }
}
