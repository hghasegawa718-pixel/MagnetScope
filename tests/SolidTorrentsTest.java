package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

public final class SolidTorrentsTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("solidtorrents");
        List<String> requests = new ArrayList<>();
        SolidTorrentsSource source = new SolidTorrentsSource(url -> {
            requests.add(url);
            if (url.contains("q=nonexistentzzz1234567890")) return Files.readAllBytes(fixtures.resolve(url.contains("page=2") ? "empty2.json" : "empty.json"));
            if (url.contains("page=2")) return Files.readAllBytes(fixtures.resolve("page2.json"));
            if (url.contains("q=ubuntu&")) return Files.readAllBytes(fixtures.resolve("page1.json"));
            return Files.readAllBytes(fixtures.resolve("empty.json"));
        });
        List<SearchCore.Result> first = source.search("ubuntu", 1);
        List<SearchCore.Result> second = source.search("ubuntu", 2);
        check(first.size() == 20 && second.size() == 20, "two live Ubuntu response fixtures parsed");
        check(requests.get(0).equals("https://solidtorrents.eu/api/v1/search?q=ubuntu&page=1")
            && requests.get(1).equals("https://solidtorrents.eu/api/v1/search?q=ubuntu&page=2"),
            "public JSON endpoint is used for each page");
        check(Collections.disjoint(first.stream().map(r -> r.key).collect(Collectors.toList()),
                second.stream().map(r -> r.key).collect(Collectors.toList())), "pages have disjoint BTIH sets");
        SearchCore.Result head = first.get(0);
        check(head.key.equals("urn:btih:d540fc48eb12f2833163eed6421d449dd8f1ce1f"),
                "uppercase live infohash normalizes to the published BTIH");
        check(head.sizeBytes == 2097152000 && head.seeders == 28 && head.dateMs == -1,
                "bytes and site snapshot seeders retained; null createdAt stays unknown");
        check(head.page.equals("https://solidtorrents.eu/search?q=ubuntu"), "result links to the site search page");
        List<SearchCore.Result> empty = source.search("nonexistentzzz1234567890", 1);
        check(empty.isEmpty(), "explicit empty response returns no results");
        int count = requests.size();
        check(source.search("nonexistentzzz1234567890", 2).isEmpty(), "terminal page returns no results");
        check(requests.size() == count + 1, "one request still made for an explicit second page");
        source.search("ubuntu & 数", 1);
        check(requests.get(requests.size() - 1).equals(
                "https://solidtorrents.eu/api/v1/search?q=ubuntu%20%26%20%E6%95%B0&page=1"),
                "query is encoded and cannot inject parameters");
        List<String> proxyRequests = new ArrayList<>();
        SolidTorrentsSource proxied = new SolidTorrentsSource(url -> {
            proxyRequests.add(url);
            if (!url.startsWith("https://r.jinaai.cn/")) throw new IOException("direct DNS blocked");
            String raw = new String(Files.readAllBytes(fixtures.resolve("page1.json")), StandardCharsets.UTF_8);
            return ("Title: URL Source: solidtorrents\nMarkdown Content: " + raw).getBytes(StandardCharsets.UTF_8);
        });
        check(proxied.search("ubuntu", 1).size() == 20, "solved-body proxy fallback parses the same public JSON");
        String newMirror = "https://r.jinaai.cn/https://solidtorrents.eu/api/v1/search?q=ubuntu&page=1";
        String oldMirror = "https://r.jina.ai/https://solidtorrents.eu/api/v1/search?q=ubuntu&page=1";
        check(proxyRequests.contains(newMirror) && !proxyRequests.contains(oldMirror),
                "new Jina Reader mirror is preferred over the legacy host");
        List<String> mirrorRequests = new ArrayList<>();
        SolidTorrentsSource mirror = new SolidTorrentsSource(url -> {
            mirrorRequests.add(url);
            if (url.startsWith("https://solidtorrents.eu/")) throw new IOException("direct DNS blocked");
            if (url.startsWith("https://solidtorrents.to/")) return Files.readAllBytes(fixtures.resolve("to-page1.json"));
            throw new IOException("unexpected text proxy call");
        });
        List<SearchCore.Result> mirrorRows = mirror.search("ubuntu", 1);
        check(mirrorRows.size() == 20 && mirrorRows.get(0).key.equals(
                "urn:btih:d540fc48eb12f2833163eed6421d449dd8f1ce1f"),
            "solidtorrents.to mirror yields the same real BTIH contract");
        check(mirrorRequests.size() == 2 && mirrorRequests.get(1).equals(
                "https://solidtorrents.to/api/v1/search?q=ubuntu&page=1"),
            "one failed direct attempt yields to the domain mirror before the reader mirror");
        List<String> headerUrls = new ArrayList<>();
        List<String> headerModes = new ArrayList<>();
        SolidTorrentsSource readerWithHeaders = new SolidTorrentsSource(
            url -> { throw new IOException("direct DNS blocked"); },
            (url, map) -> {
                headerUrls.add(url);
                headerModes.add(String.valueOf(map.get("X-Respond-With")) + "/" + map.get("X-Timeout"));
                if (!url.startsWith("https://r.jinaai.cn/")) throw new IOException("unexpected reader");
                return Files.readAllBytes(fixtures.resolve("page1.json"));
            });
        check(readerWithHeaders.search("ubuntu", 1).size() == 20
            && headerUrls.get(0).equals(newMirror)
            && headerModes.get(0).equals("text/30"),
            "reader fallback asks for raw text with an explicit 30 second timeout");
        List<String> firstReaderUrls = new ArrayList<>();
        List<String> firstReaderHeaders = new ArrayList<>();
        SolidTorrentsSource readerFirst = new SolidTorrentsSource(
            url -> { throw new IOException("direct DNS blocked"); },
            (url, map) -> {
                firstReaderUrls.add(url);
                firstReaderHeaders.add(String.valueOf(map.get("X-Respond-With")) + "/" + map.get("X-Timeout"));
                if (!url.startsWith("https://r.jinaai.cn/")) throw new IOException("unexpected reader");
                return Files.readAllBytes(fixtures.resolve("page1.json"));
            }, true);
        check(readerFirst.search("ubuntu", 1).size() == 20
            && firstReaderUrls.get(0).equals(newMirror)
            && firstReaderHeaders.get(0).equals("text/30"),
            "production reader-first path uses the official mirror with a 30s budget");
        final int[] directAfterReaderFailure = {0};
        SolidTorrentsSource readerFallback = new SolidTorrentsSource(
            url -> { directAfterReaderFailure[0]++; return Files.readAllBytes(fixtures.resolve("page1.json")); },
            (url, map) -> { throw new IOException("reader unavailable"); }, true);
        check(readerFallback.search("ubuntu", 1).size() == 20 && directAfterReaderFailure[0] == 1,
            "origin path still serves a page when every reader mirror fails");
        SolidTorrentsSource legacyProxy = new SolidTorrentsSource(url -> {
            if (!url.startsWith("https://r.jina.ai/")) throw new IOException("mirror unavailable");
            String raw = new String(Files.readAllBytes(fixtures.resolve("page1.json")), StandardCharsets.UTF_8);
            return ("Markdown Content: " + raw).getBytes(StandardCharsets.UTF_8);
        });
        check(legacyProxy.search("ubuntu", 1).size() == 20, "legacy Jina host remains a fallback");
        final int[] flakyCalls = {0};
        SolidTorrentsSource retried = new SolidTorrentsSource(url -> {
            if (flakyCalls[0]++ == 0) return "<html>transient upstream error</html>".getBytes(StandardCharsets.UTF_8);
            return Files.readAllBytes(fixtures.resolve("page1.json"));
        });
        check(retried.search("ubuntu", 1).size() == 20 && flakyCalls[0] == 2,
                "one bounded retry recovers a transient non-JSON page");
        byte[] rawPage = Files.readAllBytes(fixtures.resolve("page1.json"));
        SolidTorrentsSource solved = new SolidTorrentsSource(url ->
            ("<html><body><pre>" + new String(rawPage, StandardCharsets.UTF_8) + "</pre></body></html>")
                .getBytes(StandardCharsets.UTF_8));
        check(solved.search("ubuntu", 1).size() == 20, "solved browser pre wrapper parses the same public JSON");

        for (String invalid : new String[] {"<html>blocked</html>", "{\"success\":true,\"results\":[],\"pagination\":{}}"}) {
            try {
                new SolidTorrentsSource(url -> invalid.getBytes(StandardCharsets.UTF_8)).search("sintel", 1);
                throw new AssertionError("malformed response accepted");
            } catch (IOException expected) {
                check(true, "malformed response is a source error");
            }
        }
    }
}





