package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class PandaCdSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    private static Path fixture(Path fixtures, String url) {
        if (url.contains("q=zzzznotarealterm") || url.contains("offset=400")) return fixtures.resolve("empty.xml");
        if (url.contains("offset=100")) return fixtures.resolve("three-offset100.xml");
        if (url.contains("offset=200")) return fixtures.resolve("three-offset200.xml");
        if (url.contains("offset=300")) return fixtures.resolve("three-offset300.xml");
        return fixtures.resolve("three.xml");
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("pandacd");
        List<String> urls = new ArrayList<>();
        PandaCdSource source = new PandaCdSource(url -> {
            urls.add(url);
            return Files.readAllBytes(fixture(fixtures, url));
        });
        List<SearchCore.Result> rows = source.search("music", 1);
        check(rows.size() == 3, "public Torznab rows become three real results");
        check(urls.get(0).equals("https://pandacd.io/api/torznab?t=search&q=music&limit=100&offset=0"),
            "first page requests documented keyword contract at offset 0");
        SearchCore.Result first = rows.get(0);
        check(first.key.equals("urn:btih:4408cc0263eb5800092d583bac1830cb4df191f9"),
            "publisher infohash becomes the dedup key");
        check(first.sizeBytes == 472152595L && first.seeders == 1 && first.dateMs > 0,
            "published bytes, seed count and date feed sorting");
        check(SearchCore.hasDirectTorrent(first)
            && first.torrentUrl.equals("https://pandacd.io/index.php?p=release&action=download&id=50854"),
            "publisher .torrent enclosure is preserved as a direct download");
        int[] directCalls = {0}, fallbackCalls = {0};
        PandaCdSource withFallback = PandaCdSource.withFallback(
            url -> { directCalls[0]++; throw new java.io.IOException("direct blocked"); },
            url -> { fallbackCalls[0]++; return Files.readAllBytes(fixture(fixtures, url)); });
        List<SearchCore.Result> fallbackRows = withFallback.search("music", 1);
        check(directCalls[0] == 1 && fallbackCalls[0] == 1 && fallbackRows.size() == 3,
            "direct failure falls back once to the bridge and still parses real BTIH");
        check(source.supportsPagination(), "public Torznab offset contract enables pagination");

        Set<String> seen = new HashSet<>();
        for (SearchCore.Result row : rows) seen.add(row.key);
        for (int page = 2; page <= 4; page++) {
            List<SearchCore.Result> next = source.search("music", page);
            check(next.size() == 3, "offset page " + page + " returns real BTIH rows");
            for (SearchCore.Result row : next) {
                check(seen.add(row.key), "offset page " + page + " adds a distinct BTIH " + row.key);
                check(SearchCore.hasDirectTorrent(row), "offset page " + page + " keeps the publisher torrent link");
            }
        }
        check(urls.get(1).endsWith("q=music&limit=100&offset=100")
            && urls.get(2).endsWith("q=music&limit=100&offset=200")
            && urls.get(3).endsWith("q=music&limit=100&offset=300"),
            "pages 2/3/4 request offsets 100/200/300");
        check(source.search("music", 5).isEmpty(), "empty offset ends pagination without invented rows");
        check(source.search("zzzznotarealterm", 1).isEmpty(), "nonsense control returns no invented rows");
        check(PandaCdSource.searchUrl("music", 3).endsWith("&offset=200"), "searchUrl computes offset from page");

        PandaCdSource full = new PandaCdSource(url -> Files.readAllBytes(fixtures.resolve("music.xml")));
        List<SearchCore.Result> all = full.search("music", 1);
        check(all.size() == 300, "full 300-row response parses without truncation");
        Set<String> keys = new HashSet<>();
        for (SearchCore.Result row : all) keys.add(row.key);
        check(keys.size() == 300 && all.get(0).torrentUrl != null, "every published row keeps a unique BTIH");
    }
}