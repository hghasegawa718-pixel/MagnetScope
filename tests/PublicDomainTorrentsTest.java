package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class PublicDomainTorrentsTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("public-domain-torrents");
        byte[] catalog = Files.readAllBytes(fixtures.resolve("catalog.html"));
        byte[] night = Files.readAllBytes(fixtures.resolve("night.html"));
        byte[] torrent = Files.readAllBytes(fixtures.resolve("night.original.torrent"));
        List<String> urls = new ArrayList<>();
        PublicDomainTorrentsSource source = new PublicDomainTorrentsSource(url -> {
            urls.add(url);
            if (url.endsWith("/nshowcat.html?category=ALL")) return catalog;
            if (url.endsWith("/nshowmovie.html?movieid=192")) return night;
            if (url.endsWith("/bt/btdownload.php?type=torrent&file=Night_of_the_Living_Dead.avi.torrent")) return torrent;
            throw new AssertionError("unexpected request " + url);
        });
        List<SearchCore.Result> results = source.search("night.of.the.living.dead", 1);
        check(results.size() == 1 && results.get(0).title.equals("Night of the Living Dead"),
                "catalog title matches punctuation-normalized query");
        check(results.get(0).key.equals(SearchCore.torrent(torrent, "fixture").key),
                "BTIH from original downloaded torrent metadata");
        check(urls.size() == 3 && urls.get(2).startsWith("https://www.publicdomaintorrents.com/"),
                "one catalog, one detail, one confirmed HTTPS torrent route");
        check(source.search("Night of the Living Dead", 2).isEmpty() && urls.size() == 4,
                "exhausted page does not fetch details");
        check(source.search("magnet_scope_no_such_result_7e803e9a", 1).isEmpty() && urls.size() == 5,
                "recognized catalog with no match returns empty");

        String altered = new String(night, StandardCharsets.UTF_8).replace("www.publicdomaintorrents.com/bt/",
                "elsewhere.invalid/bt/");
        PublicDomainTorrentsSource unsafe = new PublicDomainTorrentsSource(url -> {
            if (url.endsWith("/nshowcat.html?category=ALL")) return catalog;
            if (url.endsWith("/nshowmovie.html?movieid=192")) return altered.getBytes(StandardCharsets.UTF_8);
            throw new AssertionError("unrecognized host was contacted " + url);
        });
        try {
            unsafe.search("Night of the Living Dead", 1);
            throw new AssertionError("foreign torrent URL accepted");
        } catch (ArchiveSource.PartialResults failure) {
            check(failure.results.isEmpty(), "foreign torrent URL becomes a recoverable source failure");
        }
    }
}
