package org.magnetscope.app;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** S1334 zhongziso.com: Cloudflare Turnstile-gated /list/<query>/<page> magnet index. */
public final class ZhongzisoSource implements SearchCore.Source {
    static final String ORIGIN = "https://zhongziso.com";
    static final String LABEL = "种子搜";
    static final String NOTE = "BTIH 来自 Zhongziso 已解 Turnstile 的搜索页 · 未测做种状态";

    interface Searcher { List<SolverBridge.MagnetHit> search(String query, int page, int limit) throws IOException; }
    private final String id, label, host;
    private final Searcher searcher;

    ZhongzisoSource(String id, String host, String label, Searcher searcher) {
        this.id = id; this.host = host; this.label = label; this.searcher = searcher;
    }
    ZhongzisoSource(Searcher searcher) { this("zhongziso", "zhongziso.com", LABEL, searcher); }
    public ZhongzisoSource() { this("zhongziso", "zhongziso.com", LABEL,
        (q, p, l) -> { throw new IOException("种子搜需要配置本机求解桥"); }); }
    public ZhongzisoSource(String id, String host, String label) {
        this(id, host, label, (q, p, l) -> { throw new IOException(label + " 需要配置本机求解桥"); });
    }
    public static ZhongzisoSource withBridge(String bridge) {
        return withBridge(bridge, "zhongziso", "zhongziso.com", LABEL);
    }
    public static ZhongzisoSource withBridge(String bridge, String id, String host, String label) {
        return new ZhongzisoSource(id, host, label,
            (q, p, l) -> SolverBridge.zhongzisoSearch(bridge, q, p, l, host));
    }

    @Override public String id() { return id; }
    @Override public String label() { return label; }
    @Override public boolean supportsPagination() { return true; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        List<SolverBridge.MagnetHit> hits = searcher.search(query.trim(), page, 15);
        List<SearchCore.Result> rows = new ArrayList<>();
        String pageUrl = "https://" + host + "/list/" + SearchCore.enc(query.trim()) + "/" + page;
        for (SolverBridge.MagnetHit hit : hits) {
            if (hit == null || hit.magnet == null || !hit.magnet.contains("xt=urn:btih:")) continue;
            String title = (hit.title == null || hit.title.trim().isEmpty()) ? label : hit.title.trim();
            try { rows.add(new SearchCore.Result(title, hit.magnet, pageUrl, label, NOTE)); }
            catch (RuntimeException ignored) { }
        }
        return rows;
    }
}
