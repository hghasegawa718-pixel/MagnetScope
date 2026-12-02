package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class AniSourceSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("anisource");
        List<String> requests = new ArrayList<>();
        AniSourceSource source = new AniSourceSource(url -> {
            requests.add(url);
            if (url.contains("tpage=2")) return Files.readAllBytes(fixtures.resolve("search-onepiece-p2.html"));
            if (url.contains("nope-xyz-20261119")) return Files.readAllBytes(fixtures.resolve("search-empty.html"));
            return Files.readAllBytes(fixtures.resolve("search-one-p1.html"));
        });

        List<SearchCore.Result> rows = source.search("one", 1);
        check(requests.size() == 1, "one HTML request per query page");
        check(requests.get(0).equals("https://asnet.pw/?search=one"), "public search contract");
        check(rows.size() == 12, "twelve real AniSource items parsed from saved response");
        check(rows.stream().allMatch(r -> r.key.matches("(?i)urn:btih:[a-f0-9]{40}")), "showprofile 40hex becomes 40-hex BTIH identity");
        check(rows.stream().allMatch(r -> r.magnet.startsWith("magnet:?xt=urn:btih:")), "constructed magnet carries BTIH");
        check(rows.stream().allMatch(r -> r.page.startsWith("https://asnet.pw/showprofile/")), "detail page from real href");
        check(rows.stream().allMatch(r -> r.note.contains("AniSource")), "source note preserved");
        check(rows.get(0).dateMs > 0, "site date with fixed UTC-9 offset parsed");
        check(rows.get(0).title.contains("One Thousand and One Nights"), "Download-prefixed title cleaned");
        check(rows.stream().allMatch(r -> r.sizeBytes < 0 && r.seeders < 0), "unknown size and seeders stay unknown");

        check(!source.supportsPagination(), "keyword search is single-page: tpage=2 redirects to an unfiltered catalog");
        int beforePaging = requests.size();
        check(source.search("one piece", 2).isEmpty(), "no keyword page 2 is exposed");
        check(requests.size() == beforePaging, "fake page 2 makes no HTTP request");

        String redirected = new String(Files.readAllBytes(fixtures.resolve("search-onepiece-p2.html")), StandardCharsets.UTF_8);
        check(!redirected.contains("one%20piece") && redirected.contains("?tpage=2"),
            "saved page-two body is the unfiltered catalog that the live site returns for any keyword");

        check(source.search("nope-xyz-20261119", 1).isEmpty(), "valid empty response yields no rows");
        int before = requests.size();
        check(source.search("one", 3).isEmpty(), "page beyond keyword contract is empty");
        check(requests.size() == before, "page 3 makes no request");

        try {
            new AniSourceSource(url -> "<html>blocked</html>".getBytes(StandardCharsets.UTF_8)).search("x", 1);
            throw new AssertionError("unrecognized response accepted");
        } catch (IOException expected) {
            check(true, "unrecognized response remains a source error");
        }
    }
}
