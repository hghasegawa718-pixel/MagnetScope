package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

public final class JsonSearchApiTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]);
        verify("yourbittorrent", JsonSearchApiSource.yourBittorrent(), "YourBittorrent",
            "https://yourbittorrent.com", "dafc8c076ca2f3ed376eeae7c76a0d6be2415c45", fixtures);
        verify("torrentfunk", JsonSearchApiSource.torrentFunk(), "TorrentFunk",
            "https://www.torrentfunk.com", "dafc8c076ca2f3ed376eeae7c76a0d6be2415c45", fixtures);
    }

    private static void verify(final String folder, final JsonSearchApiSource production,
                               final String label, final String origin, final String headHash,
                               Path fixtures) throws Exception {
        Path dir = fixtures.resolve(folder);
        final List<String> requests = new ArrayList<>();
        JsonSearchApiSource.Fetcher fetcher = url -> {
            requests.add(url);
            if (url.contains("q=nonexistentzzz")) return Files.readAllBytes(dir.resolve("empty.json"));
            return Files.readAllBytes(dir.resolve(url.contains("page=2") ? "page2.json" : "page1.json"));
        };
        JsonSearchApiSource source = new JsonSearchApiSource(production.id(), label, origin, "test note", fetcher);
        check(source.id().equals(folder) && source.label().equals(label), folder + " identity");
        List<SearchCore.Result> first = source.search("ubuntu", 1);
        List<SearchCore.Result> second = source.search("ubuntu", 2);
        check(first.size() == 20 && second.size() == 20, folder + " two live page fixtures parsed");
        check(requests.get(0).equals(origin + "/api/search.json?q=ubuntu&limit=20&page=1")
            && requests.get(1).equals(origin + "/api/search.json?q=ubuntu&limit=20&page=2"),
            folder + " one documented JSON request per page");
        check(Collections.disjoint(first.stream().map(r -> r.key).collect(Collectors.toList()),
                second.stream().map(r -> r.key).collect(Collectors.toList())), folder + " pages have disjoint BTIH sets");
        SearchCore.Result head = first.get(0);
        check(head.key.equals("urn:btih:" + headHash), folder + " published infohash becomes the BTIH identity");
        check(head.sizeBytes == 6518974464L && head.seeders == 128
            && head.dateMs == 1784239289000L, folder + " bytes, seeds and added_iso retained");
        check(head.page.equals(origin + "/search?q=ubuntu") && head.sources.contains(label),
            folder + " result links to the site search and keeps the source");
        check(SearchCore.hasDirectTorrent(head) && head.torrentUrl.startsWith(origin.startsWith("https://www.")
                ? "https://ft.t0r.store/tor/" : "https://yourbittorrent.com/down/"),
            folder + " publisher torrent_file becomes the direct download link");
        check(source.search("nonexistentzzz1234567890", 1).isEmpty(), folder + " explicit empty JSON returns no rows");
        source.search("ubuntu & 数", 1);
        check(requests.get(requests.size() - 1).equals(
                origin + "/api/search.json?q=ubuntu%20%26%20%E6%95%B0&limit=20&page=1"),
            folder + " query is encoded and cannot inject parameters");
        for (String invalid : new String[] {"<html>blocked</html>",
                "{\"status\":\"ok\",\"page\":2,\"results\":[]}",
                "{\"status\":\"error\",\"page\":1,\"results\":[]}",
                "{\"status\":\"ok\",\"page\":1,\"results\":[{\"infohash\":\"bad\"}]}"}) {
            try {
                new JsonSearchApiSource("x", label, origin, "note", url -> invalid.getBytes(StandardCharsets.UTF_8))
                    .search("sintel", 1);
                throw new AssertionError(folder + " malformed response accepted: " + invalid);
            } catch (IOException expected) {
                check(true, folder + " malformed response rejected");
            }
        }
    }
}