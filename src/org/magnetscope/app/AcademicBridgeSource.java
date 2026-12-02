package org.magnetscope.app;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Bridge-side compact Academic Torrents catalog search with automatic direct XML fallback. */
public final class AcademicBridgeSource implements SearchCore.Source {
    private final String solver;
    private final AcademicTorrentsSource directFallback;
    public AcademicBridgeSource(String solver) {
        this(solver, AcademicTorrentsSource.withSharedCache(SearchCore::get));
    }
    AcademicBridgeSource(String solver, AcademicTorrentsSource directFallback) {
        this.solver = solver;
        this.directFallback = directFallback;
    }
    @Override public String id() { return "academictorrents"; }
    @Override public String label() { return "Academic Torrents"; }
    @Override public boolean supportsPagination() { return true; }
    @Override public int timeoutMs() { return 12000; }
    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (page > 1) {
            return directFallback != null ? directFallback.search(q, page) : new ArrayList<SearchCore.Result>();
        }
        String raw;
        try {
            raw = SolverBridge.academicSearch(solver, q);
        } catch (IOException bridgeErr) {
            if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
            if (directFallback != null) return directFallback.search(q, page);
            throw bridgeErr;
        }
        JSONArray rows;
        try { rows = new JSONArray(raw); }
        catch (org.json.JSONException bad) {
            if (directFallback != null) return directFallback.search(q, page);
            throw new IOException("学术目录桥结果无法识别", bad);
        }
        java.util.LinkedHashMap<String, SearchCore.Result> out = new java.util.LinkedHashMap<String, SearchCore.Result>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String hash = row.optString("hash", "");
            if (!hash.matches("[a-fA-F0-9]{40}") || SearchCore.isAllSameHex(hash)) continue;
            String lowerHash = hash.toLowerCase(java.util.Locale.ROOT);
            String title = row.optString("title", "Academic Torrents");
            String link = row.optString("link", "https://academictorrents.com/details/" + lowerHash);
            if (!SearchCore.canFetchUrl(link)) link = "https://academictorrents.com/details/" + lowerHash;
            SearchCore.Result r = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + lowerHash + "&dn=" + SearchCore.enc(title),
                link, label(), "公开学术目录 · 未测做种状态");
            long sz = row.optLong("size", -1L);
            if (sz <= 0) sz = SearchCore.parseSize(row.optString("size", ""));
            if (sz > 0) r.sizeBytes = sz;
            SearchCore.Result prev = out.putIfAbsent(r.key, r);
            if (prev != null) prev.merge(r);
            if (out.size() >= 30) break;
        }
        return new ArrayList<SearchCore.Result>(out.values());
    }
}
