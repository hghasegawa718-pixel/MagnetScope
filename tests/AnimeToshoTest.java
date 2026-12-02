package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

public final class AnimeToshoTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("animetosho");
        List<String> requests = new ArrayList<>();
        AnimeToshoSource source = new AnimeToshoSource(url -> {
            requests.add(url);
            if (url.contains("q=nomatch123456789")) return Files.readAllBytes(fixtures.resolve("empty.json"));
            if (url.contains("page=2")) return Files.readAllBytes(fixtures.resolve("page2.json"));
            return Files.readAllBytes(fixtures.resolve("page1.json"));
        });
        List<SearchCore.Result> first = source.search("one piece", 1);
        List<SearchCore.Result> second = source.search("one piece", 2);
        check(first.size() >= 70 && second.size() >= 70, "two live AnimeTosho JSON pages parsed");
        check(requests.get(0).equals("https://feed.animetosho.net/json?qx=1&q=one%20piece&page=1")
            && requests.get(1).equals("https://feed.animetosho.net/json?qx=1&q=one%20piece&page=2"),
            "qx=1 enables keyword paging and each page takes one request");
        check(Collections.disjoint(first.stream().map(r -> r.key).collect(Collectors.toList()),
                second.stream().map(r -> r.key).collect(Collectors.toList())), "pages have distinct BTIH sets");
        SearchCore.Result head = first.get(0);
        check(head.key.equals("urn:btih:71c0af05fc81270006e2b5978643990bc10ef80b"),
                "published infohash becomes the result key");
        check(head.magnet.startsWith("magnet:?xt=urn:btih:71c0af05fc81270006e2b5978643990bc10ef80b"),
                "published magnet is retained with its trackers");
        check(head.sizeBytes == 1448467962 && head.seeders == 250 && head.dateMs == 1794947436L * 1000,
                "site size, seeders and timestamp feed sorting");
        check(head.page.startsWith("https://animetosho.net/view/"), "result links to the original site record");
        check(source.search("nomatch123456789", 1).isEmpty(), "explicit empty JSON page is accepted");
        source.search("ubuntu & 数", 1);
        check(requests.get(requests.size() - 1).equals(
                "https://feed.animetosho.net/json?qx=1&q=ubuntu%20%26%20%E6%95%B0&page=1"),
                "query is encoded and cannot inject parameters");
        for (String invalid : new String[] {"{\"results\":[]}", "[{\"title\":\"x\"}]", "[1,2]"}) {
            try {
                new AnimeToshoSource(url -> invalid.getBytes(java.nio.charset.StandardCharsets.UTF_8)).search("x", 1);
                throw new AssertionError("invalid feed accepted");
            } catch (IOException expected) {
                check(true, "challenge or unusable row is a source error");
            }
        }
    }
}
