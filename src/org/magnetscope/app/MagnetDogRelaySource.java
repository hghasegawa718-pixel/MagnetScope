package org.magnetscope.app;

import java.io.IOException;
import java.util.List;

/** MagnetDog through the verified 2-argument adapter path with an explicit source id. */
public final class MagnetDogRelaySource implements SearchCore.Source {
    private final MagnetDogSource delegate;

    public MagnetDogRelaySource() {
        // clg38.xyz is WAF-blocked; clg34.cc is the verified live search contract.
        // Keep the relay-first path but fall back to the working mirror.
        this(new MagnetDogSource("https://clg34.cc", "magnetdog_clg34", "磁力狗(clg34)"));
    }
    MagnetDogRelaySource(MagnetDogSource delegate) { this.delegate = delegate; }

    @Override public String id() { return "magnetdog_relay"; }
    @Override public String label() { return "磁力狗（正文代理）"; }
    @Override public boolean supportsPagination() { return true; }
    @Override public int timeoutMs() { return 9500; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        return delegate.search(query, page);
    }
}
