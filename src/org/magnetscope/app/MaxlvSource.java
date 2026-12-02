package org.magnetscope.app;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** S1521 bt.maxlv.net DHTSearch: Next.js search page behind a solved Cloudflare challenge. */
public final class MaxlvSource implements SearchCore.Source {
    static final String ORIGIN = "https://bt.maxlv.net";
    static final String LABEL = "DHTSearch";
    static final String NOTE = "BTIH 来自 DHTSearch 已解 Cloudflare 搜索页 · 未测做种状态";

    interface Searcher { List<SolverBridge.MagnetHit> search(String query, int limit) throws IOException; }
    private final Searcher searcher;

    MaxlvSource(Searcher searcher) { this.searcher = searcher; }
    public MaxlvSource() { this((query, limit) -> { throw new IOException("DHTSearch 需要配置本机求解桥"); }); }
    public static MaxlvSource withBridge(String bridge) {
        return new MaxlvSource((query, limit) -> SolverBridge.maxlvSearch(bridge, query, limit));
    }

    @Override public String id() { return "maxlv"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        List<SolverBridge.MagnetHit> hits = searcher.search(query.trim(), 20);
        List<SearchCore.Result> rows = new ArrayList<>();
        String pageUrl = ORIGIN + "/search?q=" + SearchCore.enc(query.trim());
        for (SolverBridge.MagnetHit hit : hits) {
            if (hit == null || hit.magnet == null || !hit.magnet.contains("xt=urn:btih:")) continue;
            String title = (hit.title == null || hit.title.trim().isEmpty()) ? LABEL : hit.title.trim();
            try { rows.add(new SearchCore.Result(title, hit.magnet, pageUrl, LABEL, NOTE)); }
            catch (RuntimeException ignored) { }
        }
        return rows;
    }
}
