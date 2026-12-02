package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class IJavTorrentTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("ijavtorrent");
        List<String> requests = new ArrayList<>();
        IJavTorrentSource source = new IJavTorrentSource(url -> {
            requests.add(url);
            if (url.contains("zzqqxxvv")) return Files.readAllBytes(fixtures.resolve("control.html"));
            if (url.contains("page=2")) return Files.readAllBytes(fixtures.resolve("page2.html"));
            if (url.contains("searchTerm=jav")) return Files.readAllBytes(fixtures.resolve("search.html"));
            throw new IOException("unexpected URL " + url);
        });

        List<SearchCore.Result> rows = source.search("jav", 1);
        check(requests.get(0).equals("https://ijavtorrent.com/?searchTerm=jav"),
            "keyword reaches the public iJavTorrent route");
        check(rows.size() >= 5, "live first page produces real magnets");
        check(rows.stream().map(r -> r.key).distinct().count() == rows.size(), "results are unique by BTIH");
        check(rows.stream().allMatch(r -> r.key.matches("urn:btih:[a-fA-F0-9]{40}")),
            "all identities are 40-hex BTIH from the site");
        check(requests.size() == 1, "one search request is enough because magnets are inline");

        requests.clear();
        List<SearchCore.Result> second = source.search("jav", 2);
        check(requests.get(0).equals("https://ijavtorrent.com/?searchTerm=jav&page=2"),
            "page number reaches the public route");
        check(second.size() >= 4 && Collections.disjoint(rows.stream().map(r -> r.key).collect(java.util.stream.Collectors.toSet()),
                second.stream().map(r -> r.key).collect(java.util.stream.Collectors.toSet())),
            "second page yields distinct live magnets");

        requests.clear();
        check(source.search("zzqqxxvv", 1).isEmpty(), "control word returns no results");
        check(requests.equals(Collections.singletonList("https://ijavtorrent.com/?searchTerm=zzqqxxvv")),
            "control word does not invent rows");

        boolean rejected = false;
        try {
            new IJavTorrentSource(url -> "<html><h1>Search: other</h1></html>".getBytes("UTF-8")).search("jav", 1);
        } catch (IOException expected) { rejected = true; }
        check(rejected, "an unconfirmed keyword is rejected");

        List<String> readerRequests = new ArrayList<>();
        IJavTorrentSource viaReader = new IJavTorrentSource(
            url -> { throw new IOException("origin unreachable"); },
            url -> {
                readerRequests.add(url);
                if (url.contains("zzqqxxvv")) return Files.readAllBytes(fixtures.resolve("jina-control.html"));
                if (url.contains("page%3D2")) return Files.readAllBytes(fixtures.resolve("jina-page2.html"));
                return Files.readAllBytes(fixtures.resolve("jina-search.html"));
            });
        List<SearchCore.Result> readerRows = viaReader.search("jav", 1);
        check(readerRows.size() >= 5, "reader HTML fallback yields the same real magnets");
        check(readerRequests.get(0).equals(IJavTorrentSource.readerUrl("https://ijavtorrent.com/?searchTerm=jav")),
            "the reader receives an encoded public target");
        check(viaReader.search("jav", 2).size() >= 4, "reader fallback supports the second page");
        check(viaReader.search("zzqqxxvv", 1).isEmpty(), "reader fallback rejects the no-hit popular list");
    }
}
