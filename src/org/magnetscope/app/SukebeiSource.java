package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

/** Sukebei is the adult section of Nyaa; its public RSS uses the same field contract. */
public final class SukebeiSource implements SearchCore.Source {
    private static final String LABEL = "Sukebei RSS (成人分区)";

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;

    public SukebeiSource() { this(SearchCore::get); }

    SukebeiSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "sukebei"; }
    @Override public String label() { return LABEL; }
    @Override public boolean enabledByDefault() { return false; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (page > 1) return Collections.emptyList();
        String url = "https://sukebei.nyaa.si/?page=rss&q=" + SearchCore.enc(query.trim());
        return SearchCore.parseNyaa(new String(fetcher.get(url), StandardCharsets.UTF_8), LABEL);
    }
}