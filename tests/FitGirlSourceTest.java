package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class FitGirlSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixture = Path.of(args[0]).resolve("fitgirl");
        String one = FitGirlSource.searchUrl("cyberpunk", 1);
        String two = FitGirlSource.searchUrl("cyberpunk", 2);
        check(one.equals("https://fitgirl-repacks.site/wp-json/wp/v2/posts?search=cyberpunk&per_page=20&page=1"),
            "keyword uses the public WordPress REST search endpoint");
        check(two.equals("https://fitgirl-repacks.site/wp-json/wp/v2/posts?search=cyberpunk&per_page=20&page=2"),
            "pagination uses the documented page parameter");

        Map<String, byte[]> bodies = new HashMap<>();
        bodies.put(FitGirlSource.searchUrl("hades", 1), Files.readAllBytes(fixture.resolve("page1.json")));
        bodies.put(FitGirlSource.searchUrl("hades", 2), Files.readAllBytes(fixture.resolve("page2.json")));
        bodies.put(FitGirlSource.searchUrl("ubuntu", 1), Files.readAllBytes(fixture.resolve("empty.json")));
        List<String> requests = new ArrayList<>();
        FitGirlSource source = new FitGirlSource(url -> {
            requests.add(url);
            byte[] body = bodies.get(url);
            return body == null ? Files.readAllBytes(fixture.resolve("empty.json")) : body;
        });

        int[] directCalls = {0}, fallbackCalls = {0};
        FitGirlSource withFallback = FitGirlSource.withFallback(
            url -> { directCalls[0]++; throw new java.io.IOException("direct blocked"); },
            url -> { fallbackCalls[0]++; return Files.readAllBytes(fixture.resolve("page1.json")); });
        List<SearchCore.Result> fallbackRows = withFallback.search("hades", 1);
        check(directCalls[0] == 1 && fallbackCalls[0] == 1 && fallbackRows.size() == 13,
            "direct failure falls back once to the bridge and still parses real BTIH");
        int[] pastEndFallback = {0};
        FitGirlSource pastEnd = FitGirlSource.withFallback(
            url -> { throw new SearchCore.HttpStatusFailure(400); },
            url -> { pastEndFallback[0]++; return Files.readAllBytes(fixture.resolve("page1.json")); });
        check(pastEnd.search("hades", 2).isEmpty() && pastEndFallback[0] == 0,
            "WordPress HTTP 400 past the last page is an empty result without bridge fallback");
        List<SearchCore.Result> rows = source.search("hades", 1);
        check(rows.size() == 13, "one real REST page yields thirteen unique BTIH rows");
        check(requests.size() == 1 && requests.get(0).equals(FitGirlSource.searchUrl("hades", 1)),
            "one keyword search needs one direct request, with no detail fan-out");
        SearchCore.Result first = rows.get(0);
        check(first.key.equals("urn:btih:dcfe9db4cc362227a2881b50c2387466a9c0b70a"),
            "published uppercase infohash becomes a lowercase normalized identity");
        check(first.title.startsWith("God of War III Remastered"),
            "published magnet display name is preferred over the post title");
        check(first.sizeBytes == 9800000000L, "nominal repack size with 'from' prefix is parsed exactly");
        check(first.dateMs > 0, "REST GMT publication time is converted to epoch milliseconds");
        check(first.page.equals("https://fitgirl-repacks.site/god-of-war-3-remastered/"),
            "post permalink becomes the detail page");
        check(first.magnet.contains("tr=udp%3A%2F%2Fopentor.net"),
            "published tracker parameters are preserved");
        check(first.note.contains("未测做种状态"), "unknown seed status is disclosed");

        List<SearchCore.Result> page2 = source.search("hades", 2);
        check(page2.size() == 15 && requests.size() == 2, "page two yields a distinct real REST page");
        check(page2.stream().noneMatch(row -> row.key.equals(first.key)),
            "page two carries different BTIH identities");
        check(source.search("ubuntu", 1).isEmpty(), "a valid zero-item REST response remains zero results");

        try {
            new FitGirlSource(url -> "<html>Just a moment...</html>".getBytes(StandardCharsets.UTF_8))
                .search("x", 1);
            throw new AssertionError("challenge page accepted");
        } catch (java.io.IOException expected) {
            check(true, "a challenge page is rejected as a source error");
        }
        try {
            new FitGirlSource(url -> "{}".getBytes(StandardCharsets.UTF_8)).search("x", 1);
            throw new AssertionError("non-array JSON accepted");
        } catch (java.io.IOException expected) {
            check(true, "a non-array JSON response is rejected");
        }
        source.search("x & y", 1);
        check(requests.get(requests.size() - 1).equals(
            "https://fitgirl-repacks.site/wp-json/wp/v2/posts?search=x%20%26%20y&per_page=20&page=1"),
            "punctuation is encoded inside the query parameter");
    }
}
