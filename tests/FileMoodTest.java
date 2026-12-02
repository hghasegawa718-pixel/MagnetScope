package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class FileMoodTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        System.out.println("PASS " + message);
    }

    public static void main(String[] args) throws Exception {
        Path fixtureRoot = Path.of(args[0]);
        Path fixtures = fixtureRoot.resolve("filemood");
        byte[] positive = Files.readAllBytes(fixtures.resolve("positive.html"));
        byte[] liveFirst = Files.readAllBytes(fixtures.resolve("positive-live-f0.html"));
        byte[] second = Files.readAllBytes(fixtures.resolve("positive-f20.html"));
        List<String> requests = new ArrayList<>();
        FileMoodSource source = new FileMoodSource(url -> {
            requests.add(url);
            return positive;
        });

        List<SearchCore.Result> rows = source.search("ubuntu", 1);
        Set<String> hashes = new HashSet<>();
        for (SearchCore.Result row : rows) hashes.add(row.key);
        check(rows.size() == 20 && hashes.size() == 20,
                "real FileMood result page yields 20 distinct hashes");
        check(requests.size() == 1 && requests.get(0).equals(
                        "https://filemood.com/result?q=ubuntu%20in%3Atitle&f=0"),
                "one public title-scoped search request with the first offset is made");

        SearchCore.Result observed = rows.get(0);
        check(observed.title.equals("ubuntu-26.04.1-desktop-amd64.iso")
                        && observed.key.equals("urn:btih:5b1e0d988fc7a0c9e99bd852071681a59974b39f"),
                "result filename and detail-page hash remain paired");
        check(observed.sizeBytes == 6500000000L && observed.seeders == 1969,
                "site size and seed count feed sortable fields");
        check(observed.page.contains(
                        "ubuntu-26.04.1-desktop-amd64.iso-5b1e0d988fc7a0c9e99bd852071681a59974b39f.html"),
                "details URL comes from the matching result row");

        SearchCore.Result original = SearchCore.torrent(
                Files.readAllBytes(fixtureRoot.resolve("linuxtracker/ubuntu-original.torrent")),
                "original");
        SearchCore.Result crossChecked = rows.stream()
                .filter(row -> row.key.equals(original.key))
                .findFirst().orElse(null);
        check(crossChecked != null
                        && crossChecked.title.equals("ubuntu-26.04-desktop-amd64.iso"),
                "FileMood detail hash matches an independently obtained real torrent");

        // The two live captures come from one session: f=0 and f=20 are disjoint.
        List<String> liveRequests = new ArrayList<>();
        FileMoodSource live = new FileMoodSource(url -> {
            liveRequests.add(url);
            return liveRequests.size() == 1 ? liveFirst : second;
        });
        List<SearchCore.Result> firstPage = live.search("ubuntu", 1);
        List<SearchCore.Result> next = live.search("ubuntu", 2);
        Set<String> firstHashes = new HashSet<>();
        for (SearchCore.Result row : firstPage) firstHashes.add(row.key);
        Set<String> nextHashes = new HashSet<>();
        for (SearchCore.Result row : next) nextHashes.add(row.key);
        check(firstPage.size() == 20 && next.size() == 20
                        && java.util.Collections.disjoint(firstHashes, nextHashes),
                "live f=0 and f=20 responses supply 40 distinct hashes");
        check(liveRequests.size() == 2 && liveRequests.get(0).endsWith("in%3Atitle&f=0")
                        && liveRequests.get(1).endsWith("in%3Atitle&f=20"),
                "pagination requests the site's 20-row offsets");

        FileMoodSource empty = new FileMoodSource(
                url -> "<html><body><h2>No results found</h2></body></html>"
                        .getBytes(StandardCharsets.UTF_8));
        check(empty.search("no-such-item", 1).isEmpty(),
                "explicit no-results marker remains an empty successful search");

        reject("<html><body><h1>Checking your browser</h1></body></html>");
        reject("<html><body><p class=\"filedir\"><a href=\"/broken.html\">broken</a></p></body></html>");

        FileMoodSource encoded = new FileMoodSource(url -> {
            requests.add(url);
            return "<html><body>No results</body></html>".getBytes(StandardCharsets.UTF_8);
        });
        encoded.search("ubuntu & page=2", 1);
        check(requests.get(requests.size() - 1).endsWith(
                        "/result?q=ubuntu%20%26%20page%3D2%20in%3Atitle&f=0"),
                "query cannot inject an additional page parameter");
    }

    private static void reject(String body) throws Exception {
        FileMoodSource source = new FileMoodSource(
                url -> body.getBytes(StandardCharsets.UTF_8));
        try {
            source.search("ubuntu", 1);
            throw new AssertionError("invalid response accepted");
        } catch (IOException expected) {
            check(true, "challenge or malformed result remains a source error");
        }
    }
}
