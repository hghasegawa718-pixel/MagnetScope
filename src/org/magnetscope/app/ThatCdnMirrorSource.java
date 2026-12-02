package org.magnetscope.app;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * ThatCdn-family mirrors that share the heimacili contract:
 * /search?keyword= cards linking to /detail/ pages that publish BTIH.
 * All are behind Cloudflare managed challenge and need one warm bridge
 * browser session that shares the clearance across search + details.
 */
public final class ThatCdnMirrorSource implements SearchCore.Source {
    private final String id, host, label;
    private final boolean defaultEnabled;
    /** Resolves the whole search inside one bridge browser session. */
    interface Searcher { List<SolverBridge.MagnetHit> search(String query, int limit) throws IOException; }
    private final Searcher searcher;

    public ThatCdnMirrorSource(String id, String host, String label, String bridge) {
        this(id, host, label, true, bridge);
    }
    public ThatCdnMirrorSource(String id, String host, String label, boolean defaultEnabled, String bridge) {
        this(id, host, label, defaultEnabled,
             (q, limit) -> SolverBridge.thatCdnSearch(bridge, host, q, limit));
    }
    ThatCdnMirrorSource(String id, String host, String label, Searcher searcher) {
        this(id, host, label, true, searcher);
    }
    ThatCdnMirrorSource(String id, String host, String label, boolean defaultEnabled, Searcher searcher) {
        this.id = id; this.host = host; this.label = label;
        this.defaultEnabled = defaultEnabled; this.searcher = searcher;
    }
    @Override public String id() { return id; }
    @Override public String label() { return label; }
    @Override public boolean enabledByDefault() { return defaultEnabled; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        List<SolverBridge.MagnetHit> hits = searcher.search(query.trim(), 5);
        List<SearchCore.Result> rows = new ArrayList<>();
        String pageUrl = "https://" + host + "/search?keyword=" + SearchCore.enc(query.trim());
        for (SolverBridge.MagnetHit hit : hits) {
            if (hit == null || hit.magnet == null || !hit.magnet.contains("xt=urn:btih:")) continue;
            String title = (hit.title == null || hit.title.trim().isEmpty()) ? label : hit.title.trim();
            SearchCore.Result r;
            try { r = new SearchCore.Result(title, hit.magnet, pageUrl, label,
                    "BTIH 来自已解 Cloudflare 挑战的 " + host + " 详情页 · 未测做种状态"); }
            catch (RuntimeException bad) { continue; }
            rows.add(r);
        }
        return rows;
    }
}