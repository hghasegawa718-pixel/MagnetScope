package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class TorrentGalaxyTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        System.out.println("PASS " + message);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("torrentgalaxy");
        byte[] ubuntu = Files.readAllBytes(fixtures.resolve("ubuntu.html"));
        List<String> requests = new ArrayList<>();
        TorrentGalaxySource source = new TorrentGalaxySource(url -> {
            requests.add(url);
            return ubuntu;
        });

        List<SearchCore.Result> first = source.search("ubuntu", 1);
        Set<String> hashes = new HashSet<>();
        for (SearchCore.Result row : first) hashes.add(row.key);
        check(first.size() == 41 && hashes.size() == 41,
                "real TorrentGalaxy page yields 41 distinct magnet rows");
        check(requests.size() == 1
                        && requests.get(0).equals(
                        "https://torrentgalaxy.online/get-posts/keywords:ubuntu"),
                "one documented public HTML search request is made");

        SearchCore.Result observed = first.get(0);
        check(observed.title.equals("ubuntu-24.04.1-desktop-amd64.iso")
                        && observed.key.equals("urn:btih:4a3f5e08bcef825718eda30637230585e3330599"),
                "title and magnet hash remain paired");
        check(observed.page.equals(
                        "https://torrentgalaxy.online/post-detail/8a6ee9/ubuntu-24-04-1-desktop-amd64-iso/"),
                "details URL is resolved against the public origin");
        check(observed.sizeBytes == 5800000000L && observed.seeders == 53,
                "site size and seed count feed the sortable fields");
        check(observed.dateMs == SearchCore.parseDateIso("2026-04-23")
                        + 12L * 60 * 60 * 1000 + 56L * 60 * 1000,
                "published dd/MM/yy time is retained as UTC");
        check(observed.magnet.contains("&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce"),
                "published tracker list is preserved");

        int before = requests.size();
        check(source.search("ubuntu", 2).isEmpty() && requests.size() == before,
                "unsupported second page stops without a network request");

        byte[] liveEmpty = Files.readAllBytes(fixtures.resolve("empty-live.html"));
        TorrentGalaxySource empty = new TorrentGalaxySource(url -> liveEmpty);
        check(empty.search("no-such-item", 1).isEmpty(),
                "live explicit no-results page remains an empty successful search");

        reject("<html><body><h1>Checking your browser</h1></body></html>", 1);
        reject("<html><body><div class=\"tgxtablerow\">"
                + "<a title=\"broken\" href=\"/post-detail/broken\">broken</a>"
                + "<a href=\"magnet:?xt=urn:btih:not-a-hash\">magnet</a>"
                + "</div></body></html>", 1);

        TorrentGalaxySource encoded = new TorrentGalaxySource(url -> {
            requests.add(url);
            return "<html><body>No results</body></html>".getBytes(StandardCharsets.UTF_8);
        });
        encoded.search("ubuntu & page=2", 1);
        check(requests.get(requests.size() - 1).endsWith(
                        "/get-posts/keywords:ubuntu%20%26%20page%3D2"),
                "query cannot inject an additional page parameter");
    }

    private static void reject(String body, int page) throws Exception {
        TorrentGalaxySource source = new TorrentGalaxySource(
                url -> body.getBytes(StandardCharsets.UTF_8));
        try {
            source.search("ubuntu", page);
            throw new AssertionError("invalid response accepted");
        } catch (IOException expected) {
            check(true, "challenge or malformed result remains a source error");
        }
    }
}
