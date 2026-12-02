package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jsoup.Jsoup;

public final class LinuxTrackerTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        System.out.println("PASS " + message);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("linuxtracker");
        List<String> requests = new ArrayList<>();
        LinuxTrackerSource source = new LinuxTrackerSource(url -> {
            requests.add(url);
            String file = url.endsWith("page=2") ? "page2.html" : url.endsWith("page=7") ? "last.html" : "page1.html";
            return Files.readAllBytes(fixtures.resolve(file));
        });
        List<SearchCore.Result> first = source.search("Ubuntu", 1);
        List<SearchCore.Result> second = source.search("Ubuntu", 2);
        Set<String> hashes = new HashSet<>();
        for (SearchCore.Result row : first) hashes.add(row.key);
        check(first.size() == 25 && second.size() == 25 && second.stream().noneMatch(row -> hashes.contains(row.key)),
                "two genuine LinuxTracker pages return 25 distinct hashes each without overlap");
        check(requests.size() == 2 && requests.get(1).equals("https://www.linuxtracker.org/torrents/?q=Ubuntu&category=&page=2"),
                "one published query request per page");
        SearchCore.Result obs = first.get(0);
        check(obs.title.equals("OBS-Studio-33.0.1-Ubuntu-26.04-x86_64")
                && obs.key.equals("urn:btih:e8cbdb334ffaa758d79ec634797b8c8b160a19d6"), "exact observed title and hash remain paired");
        check(obs.seeders == 5 && obs.note.contains("+225 ext"), "primary tracker seed count and external report stay distinct");
        check("https://linuxtracker.org/torrents/e8cbdb334ffaa758d79ec634797b8c8b160a19d6/download/".equals(obs.torrentUrl)
                && SearchCore.hasDirectTorrent(obs), "observed row carries the publisher's verified .torrent direct link");
        check(obs.sizeBytes == 541589504L && obs.dateMs == SearchCore.parseDateIso("2026-10-30"),
                "binary rounded size and published date feed sorting");
        SearchCore.Result ubuntu = SearchCore.torrent(Files.readAllBytes(fixtures.resolve("ubuntu-original.torrent")), "original");
        SearchCore.Result originalObs = SearchCore.torrent(Files.readAllBytes(fixtures.resolve("obs-original.torrent")), "original");
        String detailMagnet = Jsoup.parse(Files.readString(fixtures.resolve("detail.html")))
                .selectFirst("a[href^=magnet:]").attr("href");
        check(ubuntu.key.equals(SearchCore.identity(SearchCore.normalizeMagnet(detailMagnet)))
                && originalObs.key.equals(obs.key), "published detail magnet and both original torrents confirm URL hashes");
        check(ubuntu.sizeBytes == 6518974464L && originalObs.sizeBytes == 541621664L,
                "original metadata verifies binary display units for GB and MB");
        check(!source.search("Ubuntu", 7).isEmpty(), "published final page remains readable");
        int before = requests.size();
        check(source.search("Ubuntu", 8).isEmpty() && requests.size() == before, "terminal page stops further network requests");
        source.search("Ubuntu & page=99", 1);
        check(requests.get(requests.size()-1).contains("q=Ubuntu%20%26%20page%3D99&category=&page=1"),
                "query cannot inject a second page parameter");
        LinuxTrackerSource bridged = new LinuxTrackerSource(url -> Files.readAllBytes(fixtures.resolve("page1.html")));
        check(bridged.search("Ubuntu", 1).size() == 25,
                "bridge-supplied LinuxTracker body parses through the published infohash contract");
        LinuxTrackerSource single = new LinuxTrackerSource(url -> Files.readAllBytes(fixtures.resolve("single.html")));
        check(single.search("OBS-Studio-33.0.1-Ubuntu-26.04-x86_64", 1).size() == 1
                && single.search("OBS-Studio-33.0.1-Ubuntu-26.04-x86_64", 2).isEmpty(),
                "real single-result page needs no pagination control");
        reject(Files.readAllBytes(fixtures.resolve("unavailable.html")), 1);
        reject(Files.readAllBytes(fixtures.resolve("page1.html")), 2);
        reject(Files.readString(fixtures.resolve("page1.html")).replace("/torrents/e8cbdb334ffaa758d79ec634797b8c8b160a19d6/", "/torrents/unverified/")
                .getBytes(StandardCharsets.UTF_8), 1);
    }

    private static void reject(byte[] bytes, int page) throws Exception {
        LinuxTrackerSource source = new LinuxTrackerSource(url -> bytes);
        try {
            source.search("Ubuntu", page);
            throw new AssertionError("invalid page accepted");
        } catch (IOException expected) {
            check(true, "unavailable, wrong-page or malformed response remains a source error");
        }
    }
}
