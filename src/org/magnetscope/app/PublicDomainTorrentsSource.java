package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Keyword lookup in the site's published catalog, followed by original torrent metadata. */
public final class PublicDomainTorrentsSource implements SearchCore.Source {
    private static final String BASE_URL = "https://www.publicdomaintorrents.info/";
    private static final String CATALOG = BASE_URL + "nshowcat.html?category=ALL";
    private static final String LABEL = "Public Domain Torrents";
    private static final String FILE_PARAMETER = "&file=";
    private static final int TITLES_PER_PAGE = 3;
    private static final Pattern DETAIL = Pattern.compile("nshowmovie\\.html\\?movieid=[0-9]{1,10}");
    private static final Pattern TORRENT = Pattern.compile(
            "https?://www\\.publicdomaintorrents\\.com/bt/btdownload\\.php\\?type=torrent&file=[A-Za-z0-9_.%+-]+\\.torrent");
    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}]+");

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;
    private final Fetcher binaryFetcher;

    public PublicDomainTorrentsSource() { this(SearchCore::get, SearchCore::get); }

    PublicDomainTorrentsSource(Fetcher fetcher) { this(fetcher, fetcher); }

    PublicDomainTorrentsSource(Fetcher fetcher, Fetcher binaryFetcher) {
        this.fetcher = fetcher;
        this.binaryFetcher = binaryFetcher != null ? binaryFetcher : fetcher;
    }

    public static PublicDomainTorrentsSource withBinaryBridge(Fetcher htmlFetcher, final String bridge) {
        return new PublicDomainTorrentsSource(htmlFetcher, url -> {
            try {
                byte[] direct = SearchCore.get(url);
                if (direct != null && direct.length > 0 && direct[0] == 'd') return direct;
            } catch (IOException directErr) {
                if (SearchCore.isCancellation(directErr)) throw new java.io.InterruptedIOException("已取消");
                if (bridge == null || bridge.trim().isEmpty()) throw directErr;
            }
            if (bridge != null && !bridge.trim().isEmpty()) {
                List<byte[]> batch = SolverBridge.getBytesBatch(bridge, java.util.Arrays.asList(url));
                if (!batch.isEmpty() && batch.get(0) != null && batch.get(0).length > 0) return batch.get(0);
            }
            throw new IOException("Public Domain Torrents 种子二进制拉取失败");
        });
    }

    @Override public String id() { return "publicdomaintorrents"; }

    @Override public String label() { return LABEL; }
    @Override public boolean enabledByDefault() { return true; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        String term = normalize(query == null ? "" : query);
        if (term.isEmpty()) return Collections.emptyList();

        Document catalog = html(CATALOG);
        Map<String, String> matches = new LinkedHashMap<>();
        boolean recognizedCatalog = false;
        for (Element link : catalog.select("a[href^=nshowmovie.html?movieid=]")) {
            String path = link.attr("href");
            if (!DETAIL.matcher(path).matches() || link.text().isEmpty()) continue;
            recognizedCatalog = true;
            if (normalize(link.text()).contains(term)) matches.putIfAbsent(BASE_URL + path, link.text());
        }
        if (!recognizedCatalog) throw new IOException("Public Domain Torrents 目录格式无法识别");

        long first = (page - 1L) * TITLES_PER_PAGE;
        if (first >= matches.size()) return Collections.emptyList();
        List<String> pages = new ArrayList<>(matches.keySet());
        List<SearchCore.Result> results = new ArrayList<>();
        int failed = 0;
        for (int i = (int) first; i < Math.min(first + TITLES_PER_PAGE, pages.size()); i++) {
            String detail = pages.get(i);
            try {
                String torrent = torrentUrl(html(detail));
                SearchCore.Result result = SearchCore.torrent(binaryFetcher.get(torrent), LABEL);
                result.torrentUrl = torrent;
                result.title = matches.get(detail);
                result.page = detail;
                results.add(result);
            } catch (IOException | IllegalArgumentException e) {
                if (Thread.currentThread().isInterrupted()) throw e;
                failed++;
            }
        }
        if (failed > 0) {
            throw new ArchiveSource.PartialResults(results, "Public Domain Torrents 有 " + failed + " 项种子元数据读取失败");
        }
        return results;
    }

    private Document html(String url) throws IOException {
        return Jsoup.parse(new String(fetcher.get(url), StandardCharsets.UTF_8), url);
    }

    private static String torrentUrl(Document detail) throws IOException {
        for (Element link : detail.select("a[href*=btdownload.php]")) {
            String href = link.attr("href");
            if (TORRENT.matcher(href).matches() && simpleTorrentFilename(href)) {
                // The publisher's .com download endpoint also serves this contract via HTTPS.
                return href.startsWith("http:") ? "https:" + href.substring(5) : href;
            }
        }
        throw new IOException("片目未公布可读取的种子元数据");
    }

    private static boolean simpleTorrentFilename(String href) {
        try {
            String filename = SearchCore.decode(href.substring(href.indexOf(FILE_PARAMETER) + FILE_PARAMETER.length()));
            return filename.codePoints().noneMatch(c -> c == '/' || c == '\\' || Character.isISOControl(c));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String normalize(String text) {
        return SEPARATORS.matcher(text.toLowerCase(Locale.ROOT)).replaceAll(" ").trim();
    }
}
