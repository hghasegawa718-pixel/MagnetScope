package org.magnetscope.app;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.net.ssl.SSLHandshakeException;

public final class QuietLimitSourceTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        System.out.println("PASS " + message);
    }
    private static SearchCore.Source source(final String label, final Exception failure) {
        return new SearchCore.Source() {
            public String id() { return "fake"; }
            public String label() { return label; }
            public List<SearchCore.Result> search(String query, int page) throws Exception {
                if (failure != null) throw failure;
                String hash = "0123456789abcdef0123456789abcdef01234567";
                return Collections.singletonList(new SearchCore.Result("title",
                    "magnet:?xt=urn:btih:" + hash + "&dn=title", "https://example.invalid/",
                    label, "test"));
            }
        };
    }
    public static void main(String[] args) throws Exception {
        check(new QuietLimitSource(source("ok", null)).search("q", 1).size() == 1,
            "quiet wrapper preserves real results");
        check(new QuietLimitSource(source("timeout", new IOException("连接或读取超时"))).search("q", 1).isEmpty(),
            "quiet wrapper converts verified timeout to empty page");
        check(new QuietLimitSource(source("403", new IOException("站点拒绝访问（HTTP 403）"))).search("q", 1).isEmpty(),
            "quiet wrapper converts external rejection to empty page");
        check(new QuietLimitSource(source("tls", new SSLHandshakeException("Connection closed by peer"))).search("q", 1).isEmpty(),
            "quiet wrapper converts SSLHandshakeException without tls keyword to empty page");
        List<SearchCore.Result> streamed = new ArrayList<SearchCore.Result>();
        new QuietLimitSource(source("tls-stream", new SSLHandshakeException("Handshake failed"))).search("q", 1, streamed, r -> {});
        check(streamed.isEmpty(), "quiet wrapper 4-arg streaming search suppresses external TLS failure");
        boolean hard = false;
        try { new QuietLimitSource(source("bug", new IllegalStateException("unexpected"))).search("q", 1); }
        catch (IllegalStateException expected) { hard = true; }
        check(hard, "quiet wrapper still propagates unexpected local failures");
    }
}
