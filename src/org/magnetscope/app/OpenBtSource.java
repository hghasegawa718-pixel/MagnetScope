package org.magnetscope.app;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * OpenBT family: the search route is guarded by the site's own ALTCHA proof-of-work.
 * The local browser bridge solves the challenge and returns compact magnet hits
 * from the real search page and its real detail pages. Both openbt.cc (zh-cn)
 * and openbtao.cc (en) use the same contract.
 */
public final class OpenBtSource implements SearchCore.Source {
    private static final String NOTE = "BTIH 来自已通过 OpenBT ALTCHA 验证的详情页 · 未测做种状态";
    public interface Searcher { List<SolverBridge.MagnetHit> search(String query, int limit) throws IOException; }
    private final String id, origin, label, locale;
    private final Searcher searcher;

    public OpenBtSource() { this("openbt", "https://openbt.cc", "OpenBT", "zh-cn", null); }
    OpenBtSource(Searcher searcher) { this("openbt", "https://openbt.cc", "OpenBT", "zh-cn", searcher); }
    OpenBtSource(String id, String origin, String label, String locale, Searcher searcher) {
        this.id = id; this.origin = origin; this.label = label; this.locale = locale; this.searcher = searcher;
    }
    public static OpenBtSource withBridge(String bridge) {
        return new OpenBtSource((q, limit) -> SolverBridge.openbtSearch(bridge, q, limit));
    }
    public static OpenBtSource openBtao(String bridge) {
        return new OpenBtSource("openbtao", "https://openbtao.cc", "OpenBT（openbtao）", "en",
                (q, limit) -> SolverBridge.openbtSearch(bridge, q, limit, "openbtao.cc", "en"));
    }
    @Override public String id() { return id; }
    @Override public String label() { return label; }
    @Override public boolean supportsPagination() { return false; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (searcher == null) throw new IOException("OpenBT 家族来源需要配置本机 ALTCHA 求解桥");
        List<SearchCore.Result> rows = new ArrayList<>();
        for (SolverBridge.MagnetHit hit : searcher.search(query.trim(), 8)) {
            if (hit == null || hit.magnet == null || !hit.magnet.contains("xt=urn:btih:")) continue;
            String title = (hit.title == null || hit.title.trim().isEmpty()) ? label : hit.title.trim();
            try {
                rows.add(new SearchCore.Result(title, hit.magnet,
                        origin + "/" + locale + "/search?q=" + SearchCore.enc(query.trim()), label, NOTE));
            } catch (RuntimeException bad) { continue; }
        }
        return rows;
    }
}
