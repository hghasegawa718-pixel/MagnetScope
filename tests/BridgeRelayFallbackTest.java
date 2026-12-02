package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

public final class BridgeRelayFallbackTest {
    static void check(boolean b, String d){ if(!b) throw new AssertionError(d); System.out.println("PASS "+d); }
    public static void main(String[] args) throws Exception {
        IOException bridge = new IOException("求解桥未完成验证（状态 502）");
        byte[] body = "magnet:?xt=urn:btih:c87ba9523d37b0fbcceb30f0c4d11e917d9ed0dc".getBytes(StandardCharsets.UTF_8);
        byte[] got = BridgeRelayFallback.afterBridgeFailure("https://magnetdl.pro/data.php?page=1&q=ubuntu", bridge, url -> body);
        check(got == body, "bridge 502 falls back to configured body relay");
        try {
            BridgeRelayFallback.afterBridgeFailure("https://example.invalid/", bridge, url -> null);
            throw new AssertionError("missing relay should rethrow bridge failure");
        } catch (IOException expected) {
            check(expected == bridge, "missing relay keeps original bridge failure");
        }
        IOException relayError = new IOException("正文代理 HTTP 502");
        try {
            BridgeRelayFallback.afterBridgeFailure("https://example.invalid/", bridge, url -> { throw relayError; });
            throw new AssertionError("relay failure should surface bridge failure");
        } catch (IOException expected) {
            check(expected == bridge && expected.getSuppressed().length == 1
                && expected.getSuppressed()[0] == relayError, "relay failure suppressed with cause retained");
        }
    }
}
