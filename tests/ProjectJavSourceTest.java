package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

public final class ProjectJavSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path folder, String name) {
        try { return Files.readAllBytes(folder.resolve(name)); } catch (IOException e) { throw new RuntimeException(e); }
    }

    public static void main(String[] args) throws Exception {
        String onePage = new String(Files.readAllBytes(Path.of(args[0], "projectjav", "projectjav-avengers-page1.html")), StandardCharsets.UTF_8);
        int[] onePageRequests = {0};
        ProjectJavSource onePageSource = new ProjectJavSource(url -> { onePageRequests[0]++; return onePage.getBytes(StandardCharsets.UTF_8); });
        check(onePageSource.search("avengers", 1).size() >= 1, "live one-page ProjectJav search yields a real BTIH");
        check(onePageSource.search("avengers", 2).isEmpty() && onePageRequests[0] == 1,
            "a keyword without a site paginator does not request or accept page 2");

        Path fixtures = Path.of(args[0]).resolve("projectjav");
        List<String> urls = new ArrayList<>();
        ProjectJavSource source = new ProjectJavSource(url -> {
            urls.add(url);
            if (url.contains("page=2")) return read(fixtures, "search-onepiece-page2.html");
            if (url.contains("zzqqxxnomatch123")) return read(fixtures, "search-nomatch.html");
            if (url.contains("searchTerm=one")) return read(fixtures, "search-onepiece-page1.html");
            throw new IOException("unexpected " + url);
        });
        check(source.id().equals("projectjav") && source.label().contains("成人"), "ProjectJav identity and adult label");
        check(!source.enabledByDefault(), "adult source stays opt-in");

        List<SearchCore.Result> first = source.search("one piece", 1);
        List<SearchCore.Result> second = source.search("one piece", 2);
        check(first.size() >= 20 && second.size() >= 20, "two archived real search pages parse");
        check(urls.get(0).endsWith("/?searchTerm=one%20piece")
            && urls.get(1).contains("&page=2"), "searchTerm and page reach the request");
        check(Collections.disjoint(
            first.stream().map(r -> r.key).collect(Collectors.toList()),
            second.stream().map(r -> r.key).collect(Collectors.toList())), "pages carry distinct BTIH sets");

        SearchCore.Result head = first.get(0);
        check(head.key.equals("urn:btih:2fb35a49e9d1dd9417c9edcf84b730d9688406c9"),
            "published magnet hash becomes the result identity");
        check(head.title.toUpperCase(Locale.ROOT).contains("ONE-324") && head.magnet.contains("&dn=") && head.magnet.contains("&tr="),
            "real title and tracker set survive the double entity encoding");
        check(head.sizeBytes == 1500000000L, "site size feeds sorting");
        check(head.seeders == 44, "site seeder count is preserved");
        check(head.dateMs > 0 && head.page.endsWith("/movie/one-324-158261"), "site date and detail page are preserved");

        String p1 = new String(read(fixtures, "search-onepiece-page1.html"), StandardCharsets.UTF_8);
        check(ProjectJavSource.hasNextPage(p1, 1) && ProjectJavSource.hasNextPage(p1, 2),
            "paginator exposes the following pages");
        check(ProjectJavSource.confirmsKeyword(p1, "one piece")
            && !ProjectJavSource.confirmsKeyword(p1, "ubuntu"), "search header confirms only the submitted keyword");
        check(source.search("zzqqxxnomatch123", 1).isEmpty(), "popular-movie fallback is not presented as a hit");

        String bridged = new String(read(fixtures, "bridge-abp001.html"), StandardCharsets.UTF_8);
        List<SearchCore.Result> bridgedRows = new ProjectJavSource(url -> read(fixtures, "bridge-abp001.html"))
            .search("ABP-001", 1);
        check(bridgedRows.size() == 12, "solved bridge page yields 12 real ProjectJav rows");
        check(bridgedRows.get(0).key.equals("urn:btih:1aa1b6e80052da42dd91c1d82faf71e2b411a3b1"),
            "solved bridge row carries the site infohash");
        check(ProjectJavSource.confirmsKeyword(bridged, "ABP-001"),
            "lowercase search header confirms the submitted keyword case-insensitively");

        try {
            new ProjectJavSource(url -> read(fixtures, "home.html")).search("one piece", 1);
            throw new AssertionError("home page accepted as a search response");
        } catch (IOException expected) { check(true, "home page without search header stays an error"); }
        check(ProjectJavSource.isBrowserError("<html>ERR_CONNECTION_CLOSED</html>")
            && !ProjectJavSource.isBrowserError(p1), "browser network diagnostics are not searched as site pages");
        try {
            new ProjectJavSource(url -> "<html>ERR_CONNECTION_CLOSED</html>".getBytes(StandardCharsets.UTF_8))
                .search("one piece", 1);
            throw new AssertionError("browser error accepted");
        } catch (IOException expected) { check(true, "browser network error stays a source error"); }
        try {
            new ProjectJavSource(url -> "<html>Just a moment...</html>".getBytes(StandardCharsets.UTF_8))
                .search("one piece", 1);
            throw new AssertionError("challenge accepted");
        } catch (IOException expected) { check(true, "Cloudflare challenge stays an error"); }
        List<String> readerUrls = new ArrayList<>();
        ProjectJavSource fallback = new ProjectJavSource(
            url -> { throw new IOException("origin blocked"); },
            url -> {
                readerUrls.add(url);
                return url.contains("page%3D2")
                    ? read(fixtures, "jina-jav-page2.html") : read(fixtures, "jina-jav-page1.html");
            });
        List<SearchCore.Result> viaReader = fallback.search("jav", 1);
        check(viaReader.size() >= 10, "Jina HTML fallback parses the real ProjectJav search page");
        check(readerUrls.get(0).equals(ProjectJavSource.readerUrl("https://projectjav.com/?searchTerm=jav")),
            "reader fallback requests the exact public search URL through r.jinaai.cn");
        check(viaReader.get(0).key.equals("urn:btih:9c3aa663529ade99c01fb4c6104ca7c344a37340"),
            "reader-retained magnet becomes the same dedup identity");
        List<SearchCore.Result> readerPage2 = fallback.search("jav", 2);
        check(readerPage2.size() >= 4, "reader fallback also parses page 2");
        check(readerPage2.stream().map(r -> r.key)
                .anyMatch(k -> viaReader.stream().noneMatch(p -> p.key.equals(k))),
            "reader page 2 adds at least one new BTIH");

        ProjectJavSource badReader = new ProjectJavSource(
            url -> { throw new IOException("origin blocked"); },
            url -> "<html>Just a moment...</html>".getBytes(StandardCharsets.UTF_8));
        try {
            badReader.search("jav", 1);
            throw new AssertionError("reader challenge accepted");
        } catch (IOException expected) { check(true, "reader challenge is not presented as search results"); }    }
}

