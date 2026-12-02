package org.magnetscope.app;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Host-side compact Internet Archive search with automatic fallback to full ArchiveSource. */
public final class ArchiveBridgeSource implements SearchCore.Source {
    private final String solver;
    private final ArchiveSource directFallback;
    public ArchiveBridgeSource(String solver) { this(solver, new ArchiveSource()); }
    ArchiveBridgeSource(String solver, ArchiveSource directFallback) {
        this.solver = solver;
        this.directFallback = directFallback;
    }
    @Override public String id() { return "archive"; }
    @Override public String label() { return "Internet Archive"; }
    @Override public int timeoutMs() { return 12000; }

    @Override public void search(String query, int page, List<SearchCore.Result> sink) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        List<SearchCore.Result> compact;
        try {
            compact = fetchCompact(query.trim(), page);
        } catch (IOException bridgeErr) {
            if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
            if (directFallback != null) {
                directFallback.search(query, page, sink);
                return;
            }
            throw bridgeErr;
        }
        java.util.function.Consumer<SearchCore.Result> live = ParallelFetch.live();
        for (SearchCore.Result r : compact) {
            if (sink != null) sink.add(r);
            if (live != null) live.accept(r);
        }
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        try {
            return fetchCompact(query.trim(), page);
        } catch (IOException bridgeErr) {
            if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
            if (directFallback != null) return directFallback.search(query, page);
            throw bridgeErr;
        }
    }

    static List<SearchCore.Result> parseCompact(String raw) throws IOException {
        JSONObject root;
        try { root = new JSONObject(raw); }
        catch (org.json.JSONException bad) { throw new IOException("Internet Archive 桥结果无法识别", bad); }
        if (root.has("error")) throw new IOException("Internet Archive 桥失败：" + root.optString("error"));
        JSONArray hits = root.optJSONArray("hits");
        if (hits == null) {
            String hitsStr = root.optString("hits", "");
            if (!hitsStr.isEmpty() && !"null".equalsIgnoreCase(hitsStr)) {
                try { hits = new JSONArray(hitsStr); }
                catch (org.json.JSONException bad) { throw new IOException("Internet Archive 桥结果无法识别", bad); }
            }
        }
        if (hits == null) return new ArrayList<SearchCore.Result>();
        java.util.LinkedHashMap<String, SearchCore.Result> out = new java.util.LinkedHashMap<String, SearchCore.Result>();
        for (int i = 0; i < hits.length(); i++) {
            JSONObject item = hits.optJSONObject(i);
            if (item == null) continue;
            String hash = item.optString("hash", "");
            if (!hash.matches("(?i)[a-f0-9]{40}") || SearchCore.isAllSameHex(hash)) continue;
            String lowerHash = hash.toLowerCase(java.util.Locale.ROOT);
            String ident = item.optString("identifier", "");
            String title = item.optString("title", ident.isEmpty() ? lowerHash : ident);
            String fallbackDetails = "https://archive.org/details/" + SearchCore.encPathSegment(ident);
            String details = item.optString("details", fallbackDetails);
            if (!SearchCore.canFetchUrl(details)) details = fallbackDetails;
            SearchCore.Result r = new SearchCore.Result(title,
                "magnet:?xt=urn:btih:" + lowerHash + "&dn=" + SearchCore.enc(title),
                details, "Internet Archive", "馆藏提供种子哈希与直链 · 未测做种状态");
            String direct = item.optString("torrentUrl", "");
            if (direct.startsWith("https://archive.org/download/") && SearchCore.canFetchUrl(direct)) {
                r.torrentUrl = direct;
            }
            JSONObject fileSizes = item.optJSONObject("fileSizes");
            JSONArray files = item.optJSONArray("files");
            if (files != null) {
                for (int j = 0; j < files.length(); j++) {
                    String fn = files.optString(j, "");
                    if (!fn.isEmpty()) {
                        long fsz = (fileSizes != null && fileSizes.has(fn)) ? fileSizes.optLong(fn, -1L) : -1L;
                        r.addFileName(fn, fsz);
                    }
                }
            }
            long size = item.optLong("size", -1);
            if (size > 0) r.sizeBytes = size;
            String date = item.optString("date", "");
            if (date.length() >= 10) r.dateMs = SearchCore.parseDateIso(date.substring(0, 10));
            SearchCore.Result prev = out.putIfAbsent(r.key, r);
            if (prev != null) prev.merge(r);
        }
        return new ArrayList<SearchCore.Result>(out.values());
    }

    private List<SearchCore.Result> fetchCompact(String q, int page) throws IOException {
        return parseCompact(SolverBridge.getArchiveHits(solver, q, page));
    }
}
