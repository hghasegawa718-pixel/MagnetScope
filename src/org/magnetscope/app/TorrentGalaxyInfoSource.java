package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

/** TorrentGalaxy mirror whose public search contract is /get-posts/?keywords=... */
public final class TorrentGalaxyInfoSource implements SearchCore.Source {
    private static final String ORIGIN = "https://torrentgalaxy.info";
    private static final String LABEL = "TorrentGalaxyInfo";

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public TorrentGalaxyInfoSource() { this(SearchCore::get); }
    TorrentGalaxyInfoSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "torrentgalaxy-info"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return Collections.emptyList();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url = ORIGIN + "/get-posts/?keywords=" + SearchCore.enc(query.trim());
        return TorrentGalaxySource.parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url, LABEL);
    }
}
