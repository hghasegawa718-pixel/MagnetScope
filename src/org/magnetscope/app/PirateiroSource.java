package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Pirateiro public search: HTML search rows plus bounded magnet detail pages. */
public final class PirateiroSource implements SearchCore.Source {
    private static final String ORIGIN = "https://pirateiro.io";
    private static final String NOTE = "Pirateiro 站点索引 · 未测本机做种状态";
    private static final int MAX_DETAILS = 8;
    private static final Pattern MAGNET_HASH = Pattern.compile("(?i)xt=urn:btih:([a-f0-9]{40})");
    private static final Pattern DETAIL_ID = Pattern.compile("/torrent/(\\d+)");

    interface Fetcher { byte[] get(String url) throws IOException; }
    interface DetailFetcher { List<byte[]> get(List<String> urls) throws IOException; }

    private final Fetcher fetcher;
    private final DetailFetcher details;

    public PirateiroSource() { this(PirateiroSource::relayOrGet, PirateiroSource::directDetails); }

    public static PirateiroSource withBridge(String bridge) {
        String endpoint = bridge == null ? "" : bridge.trim();
        if (endpoint.isEmpty()) return new PirateiroSource();
        return new PirateiroSource(url -> {
            try { return SolverBridge.getNoDns(endpoint, url); }
            catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
                return relayOrGet(url);
            }
        }, urls -> {
            try {
                return new SolverBridge(endpoint).getBatch(urls, 5000L);
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
                return Collections.nCopies(urls.size(), new byte[0]);
            }
        });
    }

    PirateiroSource(Fetcher fetcher, DetailFetcher details) {
        this.fetcher = fetcher;
        this.details = details;
    }

    @Override public String id() { return "pirateiro"; }
    @Override public String label() { return "Pirateiro"; }
    @Override public boolean supportsPagination() { return true; }

    /** A configured body relay serves both search and detail pages; direct detail fetches can outlive the watchdog. */
    private static byte[] relayOrGet(String url) throws IOException {
        if (SearchCore.bodyRelayConfigured()) {
            byte[] relayed = SearchCore.relayOnly(url);
            if (relayed != null) return relayed;
        }
        return SearchCore.get(url);
    }

    private static List<byte[]> directDetails(List<String> urls) throws IOException {
        List<ParallelFetch.Attempt<byte[]>> attempts = ParallelFetch.map(
            urls.size(), 4, index -> relayOrGet(urls.get(index)));
        List<byte[]> pages = new ArrayList<>();
        for (ParallelFetch.Attempt<byte[]> attempt : attempts) {
            pages.add(attempt.value == null ? new byte[0] : attempt.value);
        }
        return pages;
    }

    private static final class Row {
        final String title, url;
        final int seeders;
        Row(String title, String url, int seeders) {
            this.title = title;
            this.url = url;
            this.seeders = seeders;
        }
    }

    static List<Row> parseRows(byte[] body, String baseUrl) throws IOException {
        Document doc = Jsoup.parse(new String(body, StandardCharsets.UTF_8), baseUrl);
        if (doc.text().contains("Just a moment") || doc.text().contains("Attention Required!")) {
            throw new IOException("Pirateiro 搜索页被挑战页拦截");
        }
        List<Row> rows = new ArrayList<>();
        for (Element tr : doc.select("table tbody tr")) {
            Element link = tr.selectFirst("a[href*=/torrent/] h6.pt-title");
            if (link == null) continue;
            Element anchor = link.closest("a");
            String raw = anchor == null ? "" : anchor.attr("href");
            Matcher id = DETAIL_ID.matcher(raw);
            if (!id.find()) continue;
            String url = ORIGIN + "/torrent/" + id.group(1);
            String title = link.text().trim();
            if (title.isEmpty()) title = "Pirateiro " + id.group(1);
            String seedText = tr.selectFirst(".btn-seed-home") == null
                ? "" : tr.selectFirst(".btn-seed-home").text().replaceAll("[^0-9]", "");
            int seeders = -1;
            if (!seedText.isEmpty()) {
                try { seeders = Integer.parseInt(seedText); } catch (NumberFormatException ignored) {}
            }
            rows.add(new Row(title, url, seeders));
            if (rows.size() >= MAX_DETAILS) break;
        }
        if (rows.isEmpty()) throw new IOException("Pirateiro 搜索页未给出详情链接");
        return rows;
    }

    static String parseHash(byte[] body) {
        if (body == null || body.length == 0) return "";
        Matcher m = MAGNET_HASH.matcher(new String(body, StandardCharsets.UTF_8));
        return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : "";
    }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String target = ORIGIN + "/search?query=" + SearchCore.enc(query.trim()) + "&page=" + page;
        List<Row> rows = parseRows(fetcher.get(target), target);
        List<String> urls = new ArrayList<>();
        // Details are BTIH-bearing pages; fetching every row outlives the device
        // watchdog. Keep the fast, bounded subset and leave the rest listed on
        // the site itself.
        for (Row row : rows) { if (urls.size() >= 3) break; urls.add(row.url); }
        List<byte[]> bodies = details.get(urls);
        if (bodies == null || bodies.isEmpty()) throw new IOException("Pirateiro 详情正文为空");
        List<SearchCore.Result> results = new ArrayList<>();
        for (int i = 0; i < rows.size() && i < 3; i++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            byte[] body = i < bodies.size() ? bodies.get(i) : new byte[0];
            String hash = parseHash(body);
            if (hash.isEmpty()) continue;
            Row row = rows.get(i);
            String note = row.seeders >= 0
                ? "Pirateiro 站点索引 · 站点快照做种 " + row.seeders + " · 未测本机做种状态"
                : NOTE;
            SearchCore.Result result = new SearchCore.Result(
                row.title, "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(row.title),
                row.url, "Pirateiro", note);
            result.addFileName(row.title);
            if (row.seeders >= 0) result.seeders = row.seeders;
            results.add(result);
        }
        // Detail pages currently time out upstream (verified on the host and
        // through every bridge port). Keep the source as an empty page rather
        // than reporting a false source failure or inventing infohashes.
        if (results.isEmpty()) return new ArrayList<SearchCore.Result>();
        return results;
    }
}
