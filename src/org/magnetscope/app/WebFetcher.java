package org.magnetscope.app;

import android.app.Activity;
import android.app.Dialog;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** Falls back to an in-app WebView so the user can complete a site's normal browser verification. */
public final class WebFetcher {
    public static final class BusyException extends IOException {
        public BusyException(String message) { super(message); }
    }

    private static final List<WebFetcher> ACTIVE = Collections.synchronizedList(new ArrayList<WebFetcher>());
    private final Activity activity;
    private final boolean interactive;
    private final String bridge;
    private WebView web;
    private Dialog dialog;
    private volatile CountDownLatch result = new CountDownLatch(1);
    private volatile CountDownLatch userDone = new CountDownLatch(1);
    private volatile boolean solveCancelled = false;
    private volatile boolean sslFailed = false;
    private volatile String resultText = "";
    private volatile String pendingNonce = "";
    private volatile boolean ready;
    private volatile String loadedOrigin = "";
    private final java.util.concurrent.locks.ReentrantLock browserLock = new java.util.concurrent.locks.ReentrantLock(true);

    @SuppressWarnings("deprecation")
    private static void disableLegacyFileUrlAccess(WebSettings settings) {
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
    }

    public WebFetcher(Activity activity, boolean interactive) { this(activity, interactive, ""); }
    public WebFetcher(Activity activity, boolean interactive, String bridge) {
        this.activity = activity; this.interactive = interactive;
        this.bridge = bridge == null ? "" : bridge.trim();
        synchronized (ACTIVE) {
            if (!ACTIVE.contains(this)) ACTIVE.add(this);
        }
    }

    public byte[] get(String url) throws IOException {
        return getDirectFirst(url);
    }

    /** Hosts whose direct path already failed: avoid repeating a timeout for every order. */
    private static final java.util.Map<String, Long> DIRECT_FAILURES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long DIRECT_RETRY_MS = 60 * 1000L;
    /** Known WAF/SNI-rst hosts: skip doomed direct probe ONLY when an online local solver bridge is active. */
    private static final java.util.Set<String> ALWAYS_BRIDGE_HOSTS = new java.util.HashSet<>(java.util.Arrays.asList(
        "1337x.st", "extratorrent.st", "rarbggo.to", "torrentquest.com", "langzhu.sbs", "www.iyuhuage.site",
        "xn--7ovz63g.com", "projectjav.com", "www.sexy-pics.us", "www.anirena.com",
        "kickass.torrentbay.st", "kickasstorrents.to", "kickass.sx", "www.limetorrents.fun", "limetorrents.info",
        "limetorrents.cc", "www.torrentdownloads.pro", "vstorrent.org", "cilipa.com", "cilisousuo.cc",
        "www.cilisousuo.com", "voicing1.sbs", "search.exfreedomist.com", "uindex.org", "audiobookbay.lu",
        "anisource.net", "clg38.xyz", "btdig.com", "bitcq.com", "www.torrent911.app", "api.tspsearch.dev",
        "8ctnktjz.8800591.xyz", "ig0n7egp.8800592.xyz", "ig207pnf.8800593.xyz", "ig2kxlps.8800594.xyz",
        "kdahz0jv.8800592.xyz", "hsg8scvc.8800593.xyz", "0dz0z4ll.8800594.xyz", "pirateiro.io", "torrentela.com",
        "bigfangroup.org", "www.torlock.com", "www7.torrent9.to", "www.torrent9.club", "torrent9.to",
        "www.magnetdownload.com", "xiongmaoso.cc", "yhg007.com", "nnmclub.to", "btsearch.love"
    ));

    private boolean isInteractiveAllowed() {
        if (!interactive) return false;
        String tag = SearchCore.currentTaskTag();
        return tag == null || !tag.startsWith("probe:");
    }

    public byte[] getDirectFirst(String url) throws IOException {
        boolean allowUi = isInteractiveAllowed();
        String host = hostOf(url);
        Long failedAt = host == null ? null : DIRECT_FAILURES.get(host);
        boolean bridgeActive = !bridge.isEmpty() && !SolverBridge.isBridgeOffline(bridge);
        boolean alwaysBridge = bridgeActive && host != null && ALWAYS_BRIDGE_HOSTS.contains(host.toLowerCase(Locale.ROOT));
        boolean tryDirect = !alwaysBridge && (failedAt == null || System.currentTimeMillis() - failedAt >= DIRECT_RETRY_MS);
        boolean challenged = false;
        IOException directFailure = null;
        if (tryDirect) {
            try {
                byte[] direct = SearchCore.get(url);
                challenged = isChallenge(new String(direct, StandardCharsets.UTF_8));
                if (!challenged) return direct;
            } catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new InterruptedIOException("已取消");
                directFailure = failure;
            }
            if (host != null) {
                if (DIRECT_FAILURES.size() >= 512) {
                    long cutoff = System.currentTimeMillis() - DIRECT_RETRY_MS;
                    DIRECT_FAILURES.entrySet().removeIf(e -> e.getValue() == null || e.getValue() < cutoff);
                    if (DIRECT_FAILURES.size() >= 512) DIRECT_FAILURES.clear();
                }
                DIRECT_FAILURES.put(host.toLowerCase(Locale.ROOT), System.currentTimeMillis());
            }
            if (bridge.isEmpty() && !allowUi) {
                if (directFailure != null) throw directFailure;
                if (challenged) throw new IOException("站点返回浏览器验证页");
            }
        }
        if (bridge.isEmpty() && !allowUi) {
            byte[] relayed = SearchCore.relayOnly(url);
            if (relayed != null) return relayed;
            throw new IOException("站点直连冷却中");
        }
        return bridgeOrBrowser(url, directFailure);
    }

    /** Parse host via java.net.URL (aligned with SearchCore) so unencoded '[' or '|' never bypasses or breaks subresources. */
    static String hostOf(String url) {
        if (url == null) return null;
        String trimmed = url.trim();
        if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://")) return null;
        try {
            String h = new URL(trimmed).getHost();
            return h == null || h.isEmpty() ? null : h.toLowerCase(Locale.ROOT);
        } catch (MalformedURLException failure) { return null; }
    }

    static boolean isAllowedWebUrl(String url) {
        if (!SearchCore.isHttpUrl(url)) return false;
        String host = hostOf(url);
        if (SearchCore.isBlockedHost(host)) return false;
        try {
            String scheme = new URL(url.trim()).getProtocol();
            return "https".equalsIgnoreCase(scheme)
                || ("http".equalsIgnoreCase(scheme) && SearchCore.cleartextAllowed(host));
        } catch (MalformedURLException e) { return false; }
    }

    private byte[] bridgeOrBrowser(String url, IOException priorDirectFailure) throws IOException {
        boolean allowUi = isInteractiveAllowed();
        if (!bridge.isEmpty()) {
            SolverBridge sb = priorDirectFailure == null
                ? new SolverBridge(bridge)
                : new SolverBridge(bridge, null);
            try { return sb.get(url); }
            catch (IOException failure) {
                if (SearchCore.isCancellation(failure)) throw new InterruptedIOException("已取消");
                if (priorDirectFailure == null) {
                    try {
                        byte[] direct = SearchCore.get(url);
                        if (!isChallenge(new String(direct, StandardCharsets.UTF_8))) {
                            String host = hostOf(url);
                            if (host != null) DIRECT_FAILURES.remove(host);
                            return direct;
                        }
                    } catch (IOException retryErr) {
                        if (SearchCore.isCancellation(retryErr)) throw new InterruptedIOException("已取消");
                        priorDirectFailure = retryErr;
                    }
                }
                if (!allowUi) {
                    IOException effective = (priorDirectFailure != null && isGenericBridgeSkip(failure))
                        ? withSuppressed(priorDirectFailure, failure) : failure;
                    return BridgeRelayFallback.afterBridgeFailure(url, effective, target -> SearchCore.relayOnly(target));
                }
            }
        }
        if (!allowUi) {
            if (priorDirectFailure != null) throw priorDirectFailure;
            return SearchCore.get(url);
        }
        return browser(url, "GET", null);
    }

    private static boolean isGenericBridgeSkip(IOException failure) {
        if (failure instanceof SolverBridge.BridgeOfflineException) return true;
        String msg = failure == null || failure.getMessage() == null ? "" : failure.getMessage();
        return msg.contains("求解桥未返回求解正文") || msg.contains("求解桥未连接") || msg.contains("求解桥离线");
    }

    private static IOException withSuppressed(IOException primary, IOException secondary) {
        if (secondary != null && primary != secondary) primary.addSuppressed(secondary);
        return primary;
    }

    public byte[] post(String url, String body) throws IOException {
        if (!isInteractiveAllowed()) return SearchCore.post(url, body);
        try {
            byte[] direct = SearchCore.post(url, body);
            if (!isChallenge(new String(direct, StandardCharsets.UTF_8))) return direct;
        } catch (IOException failure) {
            if (SearchCore.isCancellation(failure)) {
                throw new InterruptedIOException("已取消");
            }
        }
        return browser(url, "POST", body);
    }

    static String originOf(String url) {
        if (url == null || url.trim().isEmpty()) return "";
        String trimmed = url.trim();
        if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://")) return "";
        try {
            URL u = new URL(trimmed);
            String scheme = u.getProtocol();
            String host = u.getHost();
            if (scheme == null || host == null || host.isEmpty()) return "";
            String lowScheme = scheme.toLowerCase(Locale.ROOT);
            String lowHost = host.toLowerCase(Locale.ROOT);
            int port = u.getPort();
            boolean defaultPort = port < 0
                || ("https".equals(lowScheme) && port == 443)
                || ("http".equals(lowScheme) && port == 80);
            return defaultPort ? (lowScheme + "://" + lowHost) : (lowScheme + "://" + lowHost + ":" + port);
        } catch (MalformedURLException failure) {
            return "";
        }
    }

    /** Only reuse in-page fetch() when the open WebView is already on the target's exact origin. */
    static boolean canReuseJsFetch(boolean ready, String loadedOrigin, String targetUrl) {
        if (!ready || loadedOrigin == null || loadedOrigin.isEmpty()) return false;
        String targetOrigin = originOf(targetUrl);
        return !targetOrigin.isEmpty() && loadedOrigin.equals(targetOrigin);
    }

    private byte[] browser(String url, String method, String body) throws IOException {
        boolean locked;
        try {
            // 0.1.1012: this used to be tryLock(2500 ms) on an unfair lock. BitlordTurnstile holds the
            // browser for ~12 s per page while it solves Turnstile, so every other caller gave up after
            // 2.5 s and reported "内置浏览器验证通道繁忙，跳过并发排队" — 1337x and bitcq did exactly
            // that in R264/R265. Wait for a real slot instead (a round has ~190 sources; 15 s of waiting
            // is far cheaper than a lost source), and keep the lock fair so late arrivals queue FIFO
            // instead of the oldest waiter being starved.
            // 0.1.1016: 15 s was still not enough — 1337x and bitcq kept hitting BusyException in R1015
            // because Bitlord can have two or three Turnstile pages queued ahead (12 s each) and the lock
            // is fair, so a newcomer legitimately waits behind all of them. These sources already spend
            // 30-45 s each; letting them wait up to 45 s costs nothing and stops losing them.
            locked = browserLock.tryLock(45000L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("已取消");
        }
        if (!locked) {
            throw new BusyException("内置浏览器验证通道繁忙，跳过并发排队");
        }
        try {
            return browserLocked(url, method, body);
        } finally {
            browserLock.unlock();
        }
    }

    private byte[] browserLocked(String url, String method, String body) throws IOException {
        boolean isPost = "POST".equalsIgnoreCase(method);
        if (!ready) {
            if (isPost) {
                String origin = originOf(url);
                String landing = origin.isEmpty() ? url : (origin + "/");
                open(landing);
                String html = jsFetch(url, method, body);
                if (isChallenge(html)) {
                    solve(landing);
                    html = jsFetch(url, method, body);
                    if (isChallenge(html)) throw new IOException("浏览器验证未完成");
                }
                return html.getBytes(StandardCharsets.UTF_8);
            }
            open(url);
        } else if (canReuseJsFetch(ready, loadedOrigin, url)) {
            String html = jsFetch(url, method, body);
            if (isChallenge(html)) {
                String origin = originOf(url);
                String solveTarget = isPost ? (origin.isEmpty() ? url : (origin + "/")) : url;
                solve(solveTarget);
                if (isPost) {
                    html = jsFetch(url, method, body);
                    if (isChallenge(html)) throw new IOException("浏览器验证未完成");
                    return html.getBytes(StandardCharsets.UTF_8);
                }
                return resultText.getBytes(StandardCharsets.UTF_8);
            }
            return html.getBytes(StandardCharsets.UTF_8);
        } else if (isPost) {
            String origin = originOf(url);
            String landing = origin.isEmpty() ? url : (origin + "/");
            navigate(landing);
            String html = jsFetch(url, method, body);
            if (isChallenge(html)) {
                solve(landing);
                html = jsFetch(url, method, body);
                if (isChallenge(html)) throw new IOException("浏览器验证未完成");
            }
            return html.getBytes(StandardCharsets.UTF_8);
        } else {
            navigate(url);
        }
        String html = resultText;
        if (isChallenge(html)) solve(url);
        return resultText.getBytes(StandardCharsets.UTF_8);
    }

    private void navigate(String url) throws IOException {
        if (!isAllowedWebUrl(url)) throw new IOException("拒绝在内置浏览器中打开受限地址");
        if (web == null || dialog == null) {
            ready = false;
            open(url);
            return;
        }
        loadedOrigin = "";
        final CountDownLatch navLatch = reset();
        runUi(() -> {
            if (web != null && isAllowedWebUrl(url)) web.loadUrl(url);
            else navLatch.countDown();
        });
        await(navLatch, 45);
        if (sslFailed) throw new IOException("站点 TLS 证书校验失败");
        if (isChallenge(resultText)) solve(url);
    }

    private void open(String url) throws IOException {
        if (!isAllowedWebUrl(url)) throw new IOException("拒绝在内置浏览器中打开受限地址");
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || SearchCore.isScopeCancelled()) {
            throw new InterruptedIOException("已取消");
        }
        synchronized (ACTIVE) {
            if (!ACTIVE.contains(this)) ACTIVE.add(this);
        }
        loadedOrigin = "";
        final CountDownLatch openLatch = reset();
        runUi(() -> {
            try { if (dialog != null && dialog.isShowing()) dialog.dismiss(); } catch (Exception ignored) { }
            try { if (web != null) web.destroy(); } catch (Exception ignored) { }
            dialog = null;
            web = new WebView(activity);
            WebSettings settings = web.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            disableLegacyFileUrlAccess(settings);
            settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            settings.setJavaScriptCanOpenWindowsAutomatically(false);
            settings.setGeolocationEnabled(false);
            settings.setMediaPlaybackRequiresUserGesture(true);
            settings.setSaveFormData(false);
            settings.setLoadWithOverviewMode(true);
            settings.setUseWideViewPort(true);
            settings.setUserAgentString("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36");
            try { android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(web, false); } catch (Throwable ignored) { }
            web.addJavascriptInterface(new Bridge(), "MsBridge");
            web.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
                    String next = request == null || request.getUrl() == null ? "" : request.getUrl().toString();
                    return !isAllowedWebUrl(next);
                }
                @SuppressWarnings("deprecation")
                @Override public boolean shouldOverrideUrlLoading(WebView view, String nextUrl) {
                    return !isAllowedWebUrl(nextUrl);
                }
                @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, android.webkit.WebResourceRequest request) {
                    String next = request == null || request.getUrl() == null ? "" : request.getUrl().toString();
                    boolean mainFrame = request == null || request.isForMainFrame();
                    if (!mainFrame) {
                        String low = next.toLowerCase(Locale.ROOT);
                        if (low.startsWith("data:image/") || low.startsWith("data:font/") || low.startsWith("data:application/font") || low.startsWith("data:application/wasm")) {
                            return null;
                        }
                        if (low.startsWith("blob:")) {
                            String curOrig = loadedOrigin;
                            if (curOrig != null && !curOrig.isEmpty() && originOf(next.substring(5)).equals(curOrig)) {
                                return null;
                            }
                        }
                    }
                    if (!isAllowedWebUrl(next) || SearchCore.resolvesToBlockedAddress(hostOf(next))) {
                        return new android.webkit.WebResourceResponse("text/plain", "UTF-8", 403, "Blocked",
                            Collections.<String, String>emptyMap(), new java.io.ByteArrayInputStream(new byte[0]));
                    }
                    return null;
                }
                @Override public void onPageFinished(WebView view, String pageUrl) {
                    String pageOrigin = originOf(pageUrl);
                    loadedOrigin = pageOrigin;
                    capture(result);
                }
                @Override public void onReceivedSslError(WebView view, android.webkit.SslErrorHandler handler, android.net.http.SslError error) {
                    sslFailed = true;
                    if (handler != null) handler.cancel();
                    result.countDown();
                }
                @android.annotation.TargetApi(26)
                @Override public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                    ready = false;
                    loadedOrigin = "";
                    try { if (dialog != null && dialog.isShowing()) dialog.dismiss(); } catch (Exception ignored) { }
                    try { if (web != null) web.destroy(); } catch (Exception ignored) { }
                    dialog = null;
                    web = null;
                    solveCancelled = true;
                    result.countDown();
                    userDone.countDown();
                    return true;
                }
            });
            Button continueButton = new Button(activity);
            continueButton.setText("验证完成后继续");
            continueButton.setOnClickListener(v -> {
                try { if (dialog != null && dialog.isShowing()) dialog.hide(); } catch (Exception ignored) { }
                userDone.countDown();
            });
            LinearLayout box = new LinearLayout(activity);
            box.setOrientation(LinearLayout.VERTICAL);
            box.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            box.addView(continueButton, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            dialog = new Dialog(activity);
            dialog.setTitle("站点浏览器验证");
            dialog.setContentView(box);
            // 0.1.1021: without this, the only way out of the dialog is the button or the back key,
            // so it looked like it "blocked every operation". Tapping outside now cancels the solve
            // and hands the source back to the quiet path.
            dialog.setCanceledOnTouchOutside(true);
            dialog.setOnCancelListener(d -> {
                solveCancelled = true;
                userDone.countDown();
                result.countDown();
            });
            // 0.1.1025: configure the window while it is still hidden so the first painted frame
            // is already off-screen (no flash before the dialog is moved).
            hideVerificationWindow(dialog);
            if (isAllowedWebUrl(url)) web.loadUrl(url);
            else openLatch.countDown();
        });
        await(openLatch, 45);
        if (sslFailed) throw new IOException("站点 TLS 证书校验失败");
        if (isChallenge(resultText)) solve(url);
        ready = !loadedOrigin.isEmpty();
    }

    /** 0.1.1025: non-focusable, non-touchable, dim-less, off-screen window for the solver WebView. */
    private static void hideVerificationWindow(Dialog dialog) {
        if (dialog == null) return;
        android.view.Window w = dialog.getWindow();
        if (w == null) return;
        w.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                 | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                 | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
        w.setDimAmount(0f);
        android.view.WindowManager.LayoutParams lp = w.getAttributes();
        lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
        lp.x = -10000;
        lp.y = -10000;
        lp.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
        lp.height = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
        // 0.1.1026: the -10000 coordinates alone are clamped back on-screen by the window manager
        // (screenshot on 0.1.1025 still showed the white "验证完成后继续" dialog). alpha=0 makes the
        // window truly invisible while the WebView keeps executing JavaScript for the challenge.
        lp.alpha = 0f;
        w.setAttributes(lp);
        // extra layer: also make the decor view invisible in case the window alpha is ignored
        android.view.View decor = w.getDecorView();
        if (decor != null) { decor.setAlpha(0f); }
    }

    private void solve(String url) throws IOException {
        if (!isAllowedWebUrl(url)) throw new IOException("拒绝在内置浏览器中打开受限地址");
        final CountDownLatch doneLatch = new CountDownLatch(1);
        solveCancelled = false;
        userDone = doneLatch;
        loadedOrigin = "";
        reset();
        runUi(() -> {
            if (dialog == null || web == null) { doneLatch.countDown(); return; }
            if (!isAllowedWebUrl(url)) { doneLatch.countDown(); return; }
            // 0.1.1025: apply the off-screen window config BEFORE showing the dialog too. The old
            // order was dialog.show() then setAttributes, which made the dialog paint one visible
            // frame on the normal position before it jumped off-screen — the "flashes then closes"
            // symptom. hideVerificationWindow(dialog) is also called when the dialog is created.
            hideVerificationWindow(dialog);
            dialog.show();
            hideVerificationWindow(dialog);
            web.loadUrl(url);
        });
        try {
            // 0.1.1021: Cloudflare's "Just a moment…" auto-solves in a few seconds with no human
            // interaction. The old code did a single `await(doneLatch, 180)` and kept the dialog on
            // top of the app for the whole timeout (or until the user pressed the button), which is
            // the "blocking every operation" bug. Poll the rendered DOM and dismiss the instant the
            // challenge is gone; keep waiting only while the page still looks like a challenge.
            long deadline = System.currentTimeMillis() + 180_000L;
            while (System.currentTimeMillis() < deadline) {
                if (doneLatch.getCount() == 0 || solveCancelled || sslFailed) break;
                final CountDownLatch capLatch = reset();
                runUi(() -> capture(capLatch));
                boolean captured;
                try {
                    captured = capLatch.await(3, TimeUnit.SECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("已取消");
                }
                if (captured && !isChallenge(resultText)) break; // auto-solved, no human needed
            }
            if (solveCancelled) throw new IOException("已取消浏览器验证");
            if (sslFailed) throw new IOException("站点 TLS 证书校验失败");
            final CountDownLatch capLatch = reset();
            runUi(() -> capture(capLatch));
            await(capLatch, 30);
            if (isChallenge(resultText)) throw new IOException("浏览器验证未完成");
        } finally {
            runUi(() -> {
                try { if (dialog != null && dialog.isShowing()) dialog.hide(); } catch (Exception ignored) { }
            });
        }
    }

    private String jsFetch(String url, String method, String body) throws IOException {
        if (!isAllowedWebUrl(url)) throw new IOException("拒绝浏览器跨站访问受限地址");
        String nonce = java.util.UUID.randomUUID().toString().replace("-", "");
        pendingNonce = nonce;
        String tok = JSONObject.quote(nonce);
        boolean isPost = body != null || "POST".equalsIgnoreCase(method);
        String init = "{method:" + JSONObject.quote(method) + ",credentials:'include'";
        if (isPost) init += ",headers:{'Content-Type':'application/x-www-form-urlencoded'}";
        if (body != null) init += ",body:" + JSONObject.quote(body);
        init += "}";
        String js = "fetch(" + JSONObject.quote(url) + "," + init + ")"
            + ".then(function(r){if(r.redirected&&new URL(r.url).origin!==location.origin)throw new Error('禁止跨站重定向');return r.text()})"
            + ".then(function(t){MsBridge.onResult(" + tok + ",t)})"
            + ".catch(function(e){MsBridge.onResult(" + tok + ",'ERR '+e)})";
        final CountDownLatch fetchLatch = reset();
        runUi(() -> { if (web != null) web.evaluateJavascript(js, null); else fetchLatch.countDown(); });
        await(fetchLatch, 45);
        pendingNonce = "";
        if (resultText.startsWith("ERR ")) throw new IOException("浏览器请求失败：" + resultText.substring(4));
        return resultText;
    }

    private CountDownLatch reset() {
        CountDownLatch next = new CountDownLatch(1);
        result = next;
        resultText = "";
        sslFailed = false;
        return next;
    }

    /** Read outerHTML directly via evaluateJavascript's native callback without exposing tokens in page script. */
    private void capture(final CountDownLatch latch) {
        if (web == null) {
            latch.countDown();
            return;
        }
        web.evaluateJavascript("(function(){return document.documentElement?document.documentElement.outerHTML:'';})()", value -> {
            if (this.result == latch) {
                resultText = decodeJsString(value);
            }
            latch.countDown();
        });
    }

    static String decodeJsString(String jsonQuoted) {
        if (jsonQuoted == null || "null".equals(jsonQuoted) || jsonQuoted.isEmpty()) return "";
        if (jsonQuoted.length() > SearchCore.MAX_BYTES * 2) return "";
        try {
            String out = new JSONArray("[" + jsonQuoted + "]").optString(0, "");
            return out.length() > SearchCore.MAX_BYTES ? out.substring(0, SearchCore.MAX_BYTES) : out;
        } catch (Exception ignored) {
            return jsonQuoted.length() > SearchCore.MAX_BYTES ? jsonQuoted.substring(0, SearchCore.MAX_BYTES) : jsonQuoted;
        }
    }

    private void runUi(Runnable runnable) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            result.countDown();
            userDone.countDown();
            return;
        }
        activity.runOnUiThread(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) {
                result.countDown();
                userDone.countDown();
                return;
            }
            runnable.run();
        });
    }
    private void await(CountDownLatch latch, long seconds) throws IOException {
        try { if (!latch.await(seconds, TimeUnit.SECONDS)) throw new IOException("浏览器验证等待超时"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new InterruptedIOException("已取消"); }
    }
    static boolean isChallenge(String html) {
        if (html == null) return true;
        String lower = html.toLowerCase(Locale.ROOT);
        if (lower.contains("cf-chl-widget") || lower.contains("challenge-platform") || lower.contains("正在进行安全验证")) {
            return true;
        }
        // A real result page can legitimately contain "Just a Moment" in a
        // torrent title. Strong BTIH markers win before the title heuristic.
        if (lower.contains("magnet:?xt=urn:btih:") || lower.contains("magnet:?xt=urn:btmh:")) return false;
        // Cloudflare WAF rejects the request before any JS challenge is issued.
        // The title is the only reliable marker; route it through the solved
        // browser instead of handing the 403 body to HTML parsers.
        String title = lower.contains("</title>") ? lower.substring(0, lower.indexOf("</title>")) : lower;
        if (title.contains("attention required") || title.contains("just a moment")) {
            return true;
        }
        if (lower.contains("magnet:?xt=") || lower.length() > 24000) return false;
        return lower.contains("<title>just a moment") || lower.contains("just a moment...") || lower.contains("请稍候");
    }

    private final class Bridge {
        @JavascriptInterface public void onResult(String nonce, String text) {
            String expected = pendingNonce;
            if (expected.isEmpty() || !expected.equals(nonce)) return;
            pendingNonce = "";
            if (text != null && text.length() > SearchCore.MAX_BYTES) {
                resultText = "ERR 响应超过大小上限";
            } else {
                resultText = text == null ? "" : text;
            }
            result.countDown();
        }
    }

    public static void closeAll() {
        List<WebFetcher> copy;
        synchronized (ACTIVE) { copy = new ArrayList<>(ACTIVE); ACTIVE.clear(); }
        closeList(copy);
    }

    /** Close only fetchers belonging to a specific Activity so recreate() never clobbers the new Activity. */
    public static void closeFor(Activity target) {
        if (target == null) return;
        List<WebFetcher> copy = new ArrayList<>();
        synchronized (ACTIVE) {
            java.util.Iterator<WebFetcher> it = ACTIVE.iterator();
            while (it.hasNext()) {
                WebFetcher f = it.next();
                if (f.activity == target) {
                    copy.add(f);
                    it.remove();
                }
            }
        }
        closeList(copy);
    }

    private static void closeList(List<WebFetcher> copy) {
        for (WebFetcher fetcher : copy) {
            fetcher.ready = false;
            fetcher.loadedOrigin = "";
            fetcher.pendingNonce = "";
            fetcher.result.countDown();
            fetcher.userDone.countDown();
            if (fetcher.activity != null) {
                fetcher.activity.runOnUiThread(() -> {
                    try { if (fetcher.dialog != null && fetcher.dialog.isShowing()) fetcher.dialog.dismiss(); } catch (Exception ignored) { }
                    try { if (fetcher.web != null) fetcher.web.destroy(); } catch (Exception ignored) { }
                    fetcher.dialog = null;
                    fetcher.web = null;
                    fetcher.ready = false;
                    fetcher.loadedOrigin = "";
                });
            }
        }
    }
}
