package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

public final class PublicMirrorSourcesTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path folder, String name) {
        try { return Files.readAllBytes(folder.resolve(name)); } catch (IOException e) { throw new RuntimeException(e); }
    }
    private static Set<String> keys(List<SearchCore.Result> rows) {
        return rows.stream().map(r -> r.key).collect(Collectors.toSet());
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Path extra = root.resolve("extratorrent");
        List<String> extraUrls = Collections.synchronizedList(new ArrayList<>());
        ExtraTorrentSource source = new ExtraTorrentSource(url -> {
            extraUrls.add(url);
            if (url.contains("zzqqxxnomatch123")) return read(extra, "search-empty.html");
            if (url.contains("page=2")) return read(extra, "search-p2.html");
            return read(extra, "search-p1.html");
        });
        check(source.id().equals("extratorrent") && source.label().equals("ExtraTorrent"), "ExtraTorrent identity");
        List<SearchCore.Result> first = source.search("ubuntu", 1);
        List<SearchCore.Result> second = source.search("ubuntu", 2);
        check(first.size() == 50 && second.size() == 50, "two archived real ExtraTorrent pages parse");
        check(extraUrls.get(0).equals("https://extratorrent.st/search/?srt=added&order=desc&search=ubuntu&new=1&x=0&y=0")
            && extraUrls.get(1).contains("page=2&"), "ExtraTorrent page URLs reach the fetcher");
        check(Collections.disjoint(keys(first), keys(second)), "ExtraTorrent pages carry distinct BTIH");
        SearchCore.Result head = first.get(0);
        check(head.key.equals("urn:btih:a6baddd076ee717935156c385ce9da3e7f48a1f7"), "ExtraTorrent BTIH identity");
        check(head.title.equals("Udemy - Ubuntu Linux Users, Groups and Permissions - Complete Guide"),
            "ExtraTorrent title removes site wrapper text");
        check(head.sizeBytes == 1_100_000_000L && head.seeders == 0, "ExtraTorrent size and reported seeders feed sorting");
        source.search("one piece", 1);
        check(extraUrls.get(extraUrls.size() - 1).contains("search=one%20piece"), "ExtraTorrent encodes multiword queries");
        check(source.search("zzqqxxnomatch123", 1).isEmpty(), "ExtraTorrent empty page stays empty");
        ExtraTorrentSource challenged = new ExtraTorrentSource(url -> read(extra, "search-empty.html"));
        try { ExtraTorrentSource.parse("<html><title>Just a moment...</title></html>", "https://extratorrent.st/");
            throw new AssertionError("challenge page accepted"); }
        catch (IOException expected) { check(true, "ExtraTorrent challenge page is rejected"); }

        Path kickass = root.resolve("kickass");
        List<String> kickassUrls = Collections.synchronizedList(new ArrayList<>());
        KickassSource mirror = new KickassSource(url -> {
            kickassUrls.add(url);
            if (url.contains("zzqqxxnomatch123")) return read(kickass, "search-empty.html");
            if (url.contains("page=2")) return read(kickass, "search-p2.html");
            return read(kickass, "search-p1.html");
        });
        check(mirror.id().equals("kickass") && mirror.label().equals("Kickass Torrents"), "Kickass identity");
        List<SearchCore.Result> k1 = mirror.search("ubuntu", 1);
        List<SearchCore.Result> k2 = mirror.search("ubuntu", 2);
        check(k1.size() == 50 && k2.size() == 50, "two archived real Kickass pages parse");
        check(kickassUrls.get(0).equals("https://kickass.torrentbay.st/search/?q=ubuntu")
            && kickassUrls.get(1).equals("https://kickass.torrentbay.st/search/?page=2&q=ubuntu"),
            "Kickass page URLs reach the fetcher");
        check(Collections.disjoint(keys(k1), keys(k2)), "Kickass pages carry distinct BTIH");
        SearchCore.Result khead = k1.get(0);
        check(khead.key.equals("urn:btih:a49adcdc2df3c70241648995d1e5bab1058343e4"), "Kickass BTIH identity");
        check(khead.title.equals("Ubuntu: The Complete Guide, 11th Edition (2021) PDF"), "Kickass title from result row");
        check(khead.sizeBytes == 11_400_000L && khead.seeders == 46, "Kickass size and reported seeders feed sorting");
        mirror.search("one piece", 1);
        check(kickassUrls.get(kickassUrls.size() - 1).contains("q=one%20piece"), "Kickass encodes multiword queries");
        check(mirror.search("zzqqxxnomatch123", 1).isEmpty(), "Kickass empty page stays empty");
        try { KickassSource.parse("<html><title>Just a moment...</title></html>", "https://kickass.torrentbay.st/");
            throw new AssertionError("challenge page accepted"); }
        catch (IOException expected) { check(true, "Kickass challenge page is rejected"); }
    }
}

