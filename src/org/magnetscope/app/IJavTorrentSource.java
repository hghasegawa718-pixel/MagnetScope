package org.magnetscope.app;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * iJavTorrent publishes the same public search contract as ProjectJav:
 * /?searchTerm=<keyword>&page=N with BTIH magnets inside div.video-item rows.
 * A no-hit query renders a generic "Popular movies" list, which is rejected.
 * The origin is not reachable from every Android egress, so the public Jina
 * Reader endpoint is used with its HTML response mode as a bounded fallback.
 */
public final class IJavTorrentSource implements SearchCore.Source {
    private static final String ORIGIN = "https://ijavtorrent.com";
    private static final String[] READERS = {"https://r.jinaai.cn/", "https://r.jina.ai/"};
    private static final String LABEL = "iJavTorrent（成人）";
    private static final Map<String, String> READER_HEADERS =
        Collections.singletonMap("X-Respond-With", "html");

    interface Fetcher { byte[] get(String url) throws IOException; }
    interface PageFetcher { byte[] get(String query, int page) throws IOException; }
    private final Fetcher fetcher, reader;
    private final PageFetcher pageFetcher;

    public IJavTorrentSource() {
        this(SearchCore::get, url -> SearchCore.readerGet(url, READER_HEADERS));
    }
    IJavTorrentSource(Fetcher fetcher) { this(fetcher, url -> { throw new IOException("no reader configured"); }); }
    IJavTorrentSource(Fetcher fetcher, Fetcher reader) { this(fetcher, reader, null); }
    private IJavTorrentSource(Fetcher fetcher, Fetcher reader, PageFetcher pageFetcher) {
        this.fetcher = fetcher; this.reader = reader; this.pageFetcher = pageFetcher;
    }
    public static IJavTorrentSource withBridge(String bridge) {
        return new IJavTorrentSource(SearchCore::get, url -> SearchCore.readerGet(url, READER_HEADERS),
            (query, page) -> SolverBridge.getIJavPage(bridge, query, page));
    }

    @Override public String id() { return "ijavtorrent"; }
    @Override public String label() { return LABEL; }
    @Override public int timeoutMs() { return 15000; }

    static String searchUrl(String keyword, int page) {
        return ORIGIN + "/?searchTerm=" + SearchCore.enc(keyword) + (page > 1 ? "&page=" + page : "");
    }
    static String readerUrl(String target) { return READERS[0] + SearchCore.enc(target); }

    private String fetch(String url) throws IOException {
        try {
            return new String(fetcher.get(url), StandardCharsets.UTF_8);
        } catch (IOException direct) {
            if (SearchCore.isCancellation(direct)) throw new InterruptedIOException("已取消");
            for (String prefix : READERS) {
                if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled()) {
                    throw new InterruptedIOException("已取消");
                }
                try {
                    String viaReader = new String(reader.get(prefix + SearchCore.enc(url)), StandardCharsets.UTF_8);
                    String lower = viaReader.toLowerCase(Locale.ROOT);
                    if (!viaReader.isEmpty() && !lower.contains("just a moment")
                            && !lower.contains("security verification") && !lower.contains("err_connection_")) {
                        return viaReader;
                    }
                } catch (IOException readerErr) {
                    if (SearchCore.isCancellation(readerErr)) throw new InterruptedIOException("已取消");
                }
            }
            throw direct;
        }
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String keyword = query.trim();
        String url = searchUrl(keyword, page);
        String body = null;
        if (pageFetcher != null) {
            try {
                body = new String(pageFetcher.get(keyword, page), StandardCharsets.UTF_8);
            } catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new InterruptedIOException("已取消");
                if (fetcher == null) throw bridgeErr;
            }
        }
        if (body == null) body = fetch(url);
        if (ProjectJavSource.isBrowserError(body)) throw new IOException("iJavTorrent 来源页面无法读取");
        if (!ProjectJavSource.confirmsKeyword(body, keyword)) throw new IOException("iJavTorrent 未确认搜索关键词");
        if (ProjectJavSource.isNoHitFallback(body)) return new ArrayList<>();
        return ProjectJavSource.parse(body, url, LABEL);
    }
}
