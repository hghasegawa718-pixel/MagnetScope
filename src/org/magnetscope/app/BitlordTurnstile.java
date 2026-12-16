package org.magnetscope.app;

import android.app.Activity;
import android.app.Dialog;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import java.io.IOException;

/** Solves BitlordSearch's own Turnstile widget in an in-app WebView. */
public final class BitlordTurnstile {
    private static final String SITE = "https://bitlordsearch.com/";
    private static final String SITEKEY = "0x4AAAAAAF7FSw-iJIXcmQsO";
    private static final String INJECT =
        "(function(){if(window.__msTurnstile)return;window.__msTurnstile=1;"
        + "if(!Element.prototype.attachShadow){Element.prototype.attachShadow=function(){"
        + "var d=document.createElement('div');d.style.display='none';this.appendChild(d);return d;};}"
        + "if(!window.ShadowRoot){window.ShadowRoot=function(){};}"
        + "var s=document.createElement('script');"
        + "s.src='https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit';"
        + "s.onload=function(){var d=document.createElement('div');d.id='ms-turnstile';"
        + "document.body.appendChild(d);turnstile.render(d,{sitekey:'" + SITEKEY + "',"
        + "theme:'light',callback:function(t){window.__msToken=t;}});};"
        + "document.head.appendChild(s);})()";
    private static final String READ =
        "(function(){var t=window.__msToken;if(t&&t.length>20)return t;"
        + "var e=document.querySelector('.cf-turnstile-response')||"
        + "document.querySelector('input[name=cf-turnstile-response]');"
        + "return e&&e.value?e.value:''})()";
    private static final String DIAGNOSE =
        "(function(){return JSON.stringify({host:location.host,url:location.href,"
        + "title:document.title,scripts:document.scripts.length,"
        + "widget:!!document.getElementById('ms-turnstile'),"
        + "text:(document.body?document.body.innerText:'').slice(0,120)})})()";

    private static volatile WebView active;
    private static volatile Dialog holder;
    private static volatile String token = "";
    private static volatile long fetchedAt;

    public static void warm(final Activity activity) {
        if (!token.isEmpty() && System.currentTimeMillis() - fetchedAt < 30 * 60_000L) return;
        new Handler(Looper.getMainLooper()).post(() -> {
            if (active != null) return;
            try {
                CookieManager.getInstance().setAcceptCookie(true);
                WebView web = new WebView(activity);
                if (Build.VERSION.SDK_INT >= 21) {
                    CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
                }
                // Cloudflare explicitly warns that changing the default User-Agent makes challenges fail.
                web.getSettings().setJavaScriptEnabled(true);
                web.getSettings().setDomStorageEnabled(true);
                web.getSettings().setDatabaseEnabled(true);
                web.getSettings().setLoadWithOverviewMode(true);
                web.getSettings().setUseWideViewPort(true);
                web.setWebChromeClient(new WebChromeClient());
                web.setWebViewClient(new WebViewClient() {
                    @Override public void onPageFinished(WebView view, String url) {
                        android.util.Log.i("BitlordTurnstile", "page finished " + url + " current=" + view.getUrl());
                        if (url != null && url.startsWith(SITE)) view.evaluateJavascript(INJECT, null);
                    }
                    @Override public void onReceivedError(WebView view, int code, String text, String url) {
                        android.util.Log.e("BitlordTurnstile", "page error code=" + code + " " + text + " url=" + url);
                    }
                });
                int size = Math.round(activity.getResources().getDisplayMetrics().density * 280);
                LinearLayout box = new LinearLayout(activity);
                box.setOrientation(LinearLayout.VERTICAL);
                box.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, size));
                Dialog dialog = new Dialog(activity);
                dialog.setTitle("BitlordSearch 浏览器验证");
                dialog.setContentView(box);
                dialog.setCancelable(false);
                dialog.getWindow().setFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
                // 0.1.1022: the flags above stop the dialog stealing focus/touches, but it still
                // rendered in the foreground and covered the app. Move the whole window off-screen
                // so the Turnstile WebView keeps executing its JavaScript while the user never sees it.
                android.view.Window w = dialog.getWindow();
                if (w != null) {
                    w.setDimAmount(0f);
                    android.view.WindowManager.LayoutParams lp = w.getAttributes();
                    lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
                    lp.x = -10000;
                    lp.y = -10000;
                    lp.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
                    lp.height = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
                    // 0.1.1026: -10000 is clamped on-screen by the window manager; alpha=0 makes
                    // it truly invisible while the Turnstile WebView keeps running its JavaScript.
                    lp.alpha = 0f;
                    w.setAttributes(lp);
                    android.view.View decor = w.getDecorView();
                    if (decor != null) { decor.setAlpha(0f); }
                }
                dialog.show();
                holder = dialog;
                active = web;
                web.loadUrl(SITE);
                poll(web, 0);
            } catch (Throwable error) {
                android.util.Log.e("BitlordTurnstile", "warm failed", error);
                active = null;
            }
        });
    }

    private static void poll(final WebView web, final int attempt) {
        if (web != active || attempt > 90) {
            android.util.Log.i("BitlordTurnstile", "poll stop attempt=" + attempt + " active=" + (web == active));
            return;
        }
        web.evaluateJavascript(READ, value -> {
            String solution = value == null ? "" : value.replace("\"", "").trim();
            if (solution.length() > 20) {
                token = solution;
                fetchedAt = System.currentTimeMillis();
                android.util.Log.i("BitlordTurnstile", "token obtained len=" + solution.length());
                destroy(web);
                return;
            }
            if (attempt == 0 || attempt % 5 == 0) {
                web.evaluateJavascript(DIAGNOSE, info -> android.util.Log.i("BitlordTurnstile", "page " + info));
            }
            if (attempt == 10 || attempt == 30) {
                final int retry = attempt;
                web.post(() -> {
                    if (web == active) {
                        android.util.Log.i("BitlordTurnstile", "reload attempt=" + retry);
                        web.loadUrl(SITE);
                    }
                });
            }
            new Handler(Looper.getMainLooper()).postDelayed(() -> poll(web, attempt + 1), 1000);
        });
    }

    private static void destroy(WebView web) {
        if (active == web) active = null;
        if (holder != null) { try { holder.dismiss(); } catch (Throwable ignored) { } holder = null; }
        try { web.destroy(); } catch (Throwable ignored) { }
    }

    private static String fromBridge() {
        java.net.HttpURLConnection connection = null;
        try {
            java.net.URL url = new java.net.URL("http://10.0.2.2:8193/token");
            connection = (java.net.HttpURLConnection) url.openConnection(java.net.Proxy.NO_PROXY);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(60000);
            connection.setRequestMethod("GET");
            int code = connection.getResponseCode();
            if (code != 200) return "";
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            try (java.io.InputStream in = connection.getInputStream()) {
                byte[] chunk = new byte[4096];
                int n;
                while ((n = in.read(chunk)) >= 0) out.write(chunk, 0, n);
            }
            String value = new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8).trim();
            return value.length() > 20 ? value : "";
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    public static String await(long timeoutMs) throws IOException {
        String bridged = fromBridge();
        if (!bridged.isEmpty()) {
            token = bridged;
            fetchedAt = System.currentTimeMillis();
            android.util.Log.i("BitlordTurnstile", "token from bridge len=" + bridged.length());
            return bridged;
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            String value = token;
            if (!value.isEmpty()) return value;
            try { Thread.sleep(400); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("BitlordSearch 验证被取消", e);
            }
        }
        throw new IOException("BitlordSearch 浏览器验证未完成");
    }
}
