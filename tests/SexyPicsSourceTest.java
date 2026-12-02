package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class SexyPicsSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixture = Path.of(args[0]).resolve("sexy-pics");
        String one = SexyPicsSource.searchUrl("hegre 1080p", 1);
        String two = SexyPicsSource.searchUrl("hegre 1080p", 2);
        check(one.equals("https://www.sexy-pics.us/search/?q=hegre%201080p&m=1"),
            "live search form route is used for keywords");
        check(two.equals(one), "current route has no second page");

        Map<String, byte[]> bodies = new HashMap<>();
        bodies.put(one, Files.readAllBytes(fixture.resolve("page1.html")));
        List<String> requests = new ArrayList<>();
        SexyPicsSource source = new SexyPicsSource(url -> {
            requests.add(url);
            byte[] body = bodies.get(url);
            return body == null ? Files.readAllBytes(fixture.resolve("page1.html")) : body;
        });

        check(!source.enabledByDefault(), "adult-catalog source stays opt-in");
        List<SearchCore.Result> rows = source.search("hegre 1080p", 1);
        check(rows.size() == 40, "one real search page yields 40 unique BTIH rows");
        check(requests.size() == 1 && requests.get(0).equals(one), "search uses one documented request");
        SearchCore.Result first = rows.get(0);
        check(first.key.equals("urn:btih:d60bc3f0009854e2a913b40919fe83f9fa3100ec"),
            "published infohash becomes the normalized identity");
        check(first.title.equals("Hegre.26.10.27.Hera.Erotic.Photography.XXX.1080p.MP4-WRB"),
            "title is taken from the link title attribute");
        check(first.sizeBytes == 562440000L, "site-reported size is parsed exactly");
        check(first.seeders == 16, "site-reported seeders are retained");
        check(first.dateMs > 0, "relative index age is converted to epoch milliseconds");
        check(first.page.equals("https://www.sexy-pics.us/file/455763/"
            + "hegre.26.10.27.hera.erotic.photography.xxx.1080p.mp4-wrb/"),
            "detail URL is absolute and comes from the row");
        check(first.magnet.contains("tr=udp%3A%2F%2Ftracker.opentrackr.org"),
            "published tracker parameters are preserved");

        check(!source.supportsPagination(), "source declares no pagination for the live route");

        try {
            new SexyPicsSource(url -> Files.readAllBytes(fixture.resolve("challenge.html")))
                .search("ubuntu", 1);
            throw new AssertionError("challenge page accepted");
        } catch (IOException expected) {
            check(true, "Cloudflare interstitial is still reported as a source error");
        }
        List<SearchCore.Result> solvedEmpty = new SexyPicsSource(
            url -> Files.readAllBytes(fixture.resolve("solved-telemetry-empty.html")))
            .search("ubuntu", 1);
        check(solvedEmpty.isEmpty(), "solved page with Cloudflare telemetry but no results is not a failure");
        String dollyUrl = SexyPicsSource.searchUrl("dolly", 1);
        List<SearchCore.Result> solvedRows = new SexyPicsSource(
            url -> Files.readAllBytes(fixture.resolve("dolly-solved.html")))
            .search("dolly", 1);
        check(solvedRows.size() == 40, "live solved page yields 40 real rows");
        check(solvedRows.get(0).key.equals("urn:btih:4d8bc8bc869a4388bbac26bf8a25f19d6fa3b0af"),
            "live solved row exposes the site infohash");
        check(dollyUrl.equals("https://www.sexy-pics.us/search/?q=dolly&m=1"),
            "positive keyword uses the same live search route");
        source.search("x & y", 1);
        check(requests.get(requests.size() - 1).equals(
            "https://www.sexy-pics.us/search/?q=x%20%26%20y&m=1"),
            "punctuation is percent encoded in the query");
        List<SearchCore.Result> liveRows = new SexyPicsSource(url ->
            Files.readAllBytes(fixture.resolve("search-bellesa.html"))).search("bellesa", 1);
        check(liveRows.size() == 14, "current search page yields 14 unique real BTIH rows");
        check(liveRows.get(0).key.equals("urn:btih:ef72fc6bb27a0a5ccb29ed8b2fd332e938f002ef"),
            "current page exposes the site infohash in the parsed row");
        check(liveRows.get(0).sizeBytes == 5430000000L, "current page size is parsed from its cell");
        List<SearchCore.Result> liveEmpty = new SexyPicsSource(url ->
            Files.readAllBytes(fixture.resolve("search-linux-empty.html"))).search("linux", 1);
        check(liveEmpty.isEmpty(), "current route returns a legitimate empty page for absent keywords");
        check(SexyPicsSource.searchUrl("bellesa", 1).equals(
            "https://www.sexy-pics.us/search/?q=bellesa&m=1"),
            "captured fixture URL matches the implemented contract");
    }
}