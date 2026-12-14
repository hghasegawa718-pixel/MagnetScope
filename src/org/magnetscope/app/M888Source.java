package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import java.util.ArrayList;
import java.util.List;

/** S1340/S1341 838888 family: hex query route with /hash detail BTIH pages. */
public final class M888Source implements SearchCore.Source {
    static final String NOTE = "BTIH 来自 838888 已解 Cloudflare 的详情页 · 未测做种状态";

    interface Searcher { List<SolverBridge.MagnetHit> search(String query, int page, int limit) throws IOException; }
    private final String id, label, host;
    private final Searcher searcher;

    M888Source(String id, String host, String label, Searcher searcher) {
        this.id = id; this.host = host; this.label = label; this.searcher = searcher;
    }
    public M888Source(String id, String host, String label) {
        this(id, host, label, (q, p, l) -> { throw new IOException(label + " 需要配置本机求解桥"); });
    }
    public static M888Source withBridge(String bridge, String id, String host, String label) {
        return new M888Source(id, host, label,
            (q, p, l) -> SolverBridge.m888Search(bridge, q, p, l, host));
    }
    /** Fast contract: fetch the search page through the bridge and read the
     *  BTIH from its /hash/<40-hex>.html cards; no 40s per-host solve command. */
    public static M888Source withPageBridge(String bridge, String id, String host, String label) {
        return new M888Source(id, host, label, (q, p, l) -> {
            StringBuilder hexBuilder = new StringBuilder();
            for (byte b : q.trim().getBytes(StandardCharsets.UTF_8))
                hexBuilder.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
            String hex = hexBuilder.toString();
            String url = "https://" + host + "/search/" + SearchCore.encPathSegment(hex)
                + "-" + p + "-.html?zxss=yes";
            byte[] raw = SolverBridge.getNoDns(bridge, url);
            String html = new String(raw, StandardCharsets.UTF_8);
            Document doc = Jsoup.parse(html, url);
            List<SolverBridge.MagnetHit> hits = new ArrayList<>();
            Pattern hashPattern = Pattern.compile("(?i)/hash/([a-f0-9]{40})\\.html");
            for (Element a : doc.select("h3 a[href]")) {
                Matcher m = hashPattern.matcher(a.attr("href"));
                if (!m.find()) continue;
                String title = a.text().trim();
                if (title.isEmpty()) continue;
                hits.add(new SolverBridge.MagnetHit(
                    "magnet:?xt=urn:btih:" + m.group(1).toLowerCase(java.util.Locale.ROOT), title));
                if (hits.size() >= l) break;
            }
            if (hits.isEmpty()) throw new IOException("838888 搜索页未给出 /hash/ BTIH");
            return hits;
        });
    }

    @Override public String id() { return id; }
    @Override public String label() { return label; }
    @Override public boolean supportsPagination() { return true; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        List<SolverBridge.MagnetHit> hits = searcher.search(query.trim(), page, 5);
        List<SearchCore.Result> rows = new ArrayList<>();
        String pageUrl = "https://" + host + "/";
        for (SolverBridge.MagnetHit hit : hits) {
            if (hit == null || hit.magnet == null || !hit.magnet.contains("xt=urn:btih:")) continue;
            String title = (hit.title == null || hit.title.trim().isEmpty()) ? label : hit.title.trim();
            try { rows.add(new SearchCore.Result(title, hit.magnet, pageUrl, label, NOTE)); }
            catch (RuntimeException ignored) { }
        }
        return rows;
    }
}
