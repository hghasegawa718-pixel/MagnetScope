package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class Bt52SourceTest {
    private static final long FIXED_NOW = 997355L * 30L * 60L * 1000L;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        System.out.println("PASS " + message);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("bt52");
        byte[] rotated = Files.readAllBytes(fixtures.resolve("search-rotated.html"));
        byte[] first = Files.readAllBytes(fixtures.resolve("search-p1.html"));
        byte[] second = Files.readAllBytes(fixtures.resolve("search-p2.html"));
        List<String> requests = new ArrayList<>();
        Bt52Source source = new Bt52Source(url -> {
            requests.add(url);
            if (requests.size() == 1) return rotated;
            if (requests.size() == 2) return second;
            return first;
        });

        List<String> origins = Bt52Source.rotatingOrigins(FIXED_NOW);
        check(origins.get(0).equals("https://0i8durjc.529075.xyz")
                        && origins.get(1).equals("https://ytow713o.529076.xyz"),
                "published 30-minute rotation algorithm matches the live address page");

        List<SearchCore.Result> page1 = source.search("ubuntu", 1, FIXED_NOW);
        Set<String> hashes = new HashSet<>();
        for (SearchCore.Result row : page1) hashes.add(row.key);
        check(page1.size() == 20 && hashes.size() == 20,
                "live rotated 52BT page yields 20 distinct BTIHs");
        check(requests.size() == 1 && requests.get(0).equals(
                "https://0i8durjc.529075.xyz/search-ubuntu-0-0-1.html?lang=en"),
                "search uses the current published host and numbered route");

        SearchCore.Result head = page1.get(0);
        check(head.key.matches("urn:btih:[a-f0-9]{40}") && !head.title.isEmpty()
                        && head.sizeBytes > 0,
                "parser pairs a real BTIH with title, size and page URL");

        List<SearchCore.Result> page2 = source.search("ubuntu", 2, FIXED_NOW);
        Set<String> next = new HashSet<>();
        for (SearchCore.Result row : page2) next.add(row.key);
        check(page2.size() == 20 && next.size() == 20
                        && java.util.Collections.disjoint(hashes, next),
                "second page supplies 20 new hashes without overlap");
        check(requests.get(1).endsWith("/search-ubuntu-0-0-2.html?lang=en"),
                "page number maps directly to the public route");

        // Mandatory dedup rule: one row per BTIH, direct-link row wins.
        SearchRanking ranking = new SearchRanking("ubuntu");
        SearchCore.Result direct = new SearchCore.Result(
                head.title, head.magnet + "&dn=direct", head.page, "a direct source",
                "publisher .torrent");
        direct.torrentUrl = "https://example.org/ubuntu.torrent";
        SearchCore.MergeOutcome outcome = SearchCore.mergePreferred(head, direct, ranking::compareResults);
        check(SearchCore.hasDirectTorrent(outcome.keep) && outcome.keep.key.equals(head.key),
                "dedup keeps the direct-link row for the same information hash");
        List<SearchCore.Result> sorted = ranking.sort(
                java.util.Arrays.asList(head, direct), SearchRanking.Order.RELEVANCE);
        check(SearchCore.hasDirectTorrent(sorted.get(0)),
                "direct-link resource is displayed ahead of the magnet-only duplicate");

        Bt52Source empty = new Bt52Source(url -> {
            requests.add(url);
            return "<html><body><p>共 0 条</p></body></html>".getBytes(StandardCharsets.UTF_8);
        });
        check(empty.search("no-such-item", 1, FIXED_NOW).isEmpty(),
                "explicit zero-count page is a successful empty search");

        Bt52Source rotatingFallback = new Bt52Source(url -> {
            requests.add(url);
            if (url.contains("0i8durjc")) throw new IOException("mock primary failure");
            return first;
        });
        int before = requests.size();
        check(rotatingFallback.search("ubuntu", 1, FIXED_NOW).size() == 20
                        && requests.size() == before + 2,
                "next published host is used when the current one fails");

        Bt52Source rejected = new Bt52Source(
                url -> "<html><body><h1>Just a moment...</h1></body></html>"
                        .getBytes(StandardCharsets.UTF_8));
        try {
            rejected.search("ubuntu", 1, FIXED_NOW);
            throw new AssertionError("challenge page accepted");
        } catch (IOException expected) {
            check(true, "challenge page is reported as a source error");
        }
    }
}
