package org.magnetscope.app;

import java.io.IOException;
import java.io.InterruptedIOException;

/** Shared decision for a solver failure: use an already-fetched body when one is configured. */
final class BridgeRelayFallback {
    interface Relay { byte[] fetch(String url) throws IOException; }

    private BridgeRelayFallback() {}

    static byte[] afterBridgeFailure(String url, IOException bridgeFailure, Relay relay) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
        if (relay == null) throw bridgeFailure;
        byte[] body = null;
        try { body = relay.fetch(url); }
        catch (IOException relayFailure) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
            bridgeFailure.addSuppressed(relayFailure);
        }
        if (body != null && body.length > 0) return body;
        throw bridgeFailure;
    }
}
