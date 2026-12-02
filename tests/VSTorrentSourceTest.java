package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class VSTorrentSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path folder, String name) {
        try { return Files.readAllBytes(folder.resolve(name)); } catch (IOException e) { throw new RuntimeException(e); }
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("vstorrent");
        List<String> urls = new ArrayList<>();
        VSTorrentSource source = new VSTorrentSource(url -> {
            urls.add(url);
            if (url.contains("s=lair&") && url.contains("paged=2")) return read(fixtures, "search-p2.html");
            if (url.contains("s=lair&")) return read(fixtures, "search-p1.html");
            if (url.contains("s=zzqqxxvv&")) return read(fixtures, "search-control.html");
            if (url.contains("aberrant-dsp-lair")) return read(fixtures, "detail-lair.html");
            if (url.contains("into-the-lair-tutorial")) return read(fixtures, "detail-tutorial.html");
            throw new IOException("unexpected " + url);
        });
        check(source.id().equals("vstorrent") && source.label().equals("VSTorrent"), "VSTorrent identity");

        List<SearchCore.Result> first = source.search("lair", 1);
        check(urls.size() == 2 && urls.get(0).contains("s=lair")
            && urls.get(1).contains("aberrant-dsp-lair"), "whole-word hit fetches its real detail page");
        check(first.size() == 1 && first.get(0).key.equals("urn:btih:8d7e018162a142d39e33f2ce088f48e215ebc4dc"),
            "detail page publishes the BTIH used as the result key");
        check(first.get(0).magnet.contains("&dn=") && first.get(0).magnet.contains("&tr="),
            "publisher magnet keeps title and trackers");
        check(first.get(0).note.contains("未测做种状态"), "seeder state is not claimed as measured");

        List<SearchCore.Result> second = source.search("lair", 2);
        check(urls.get(urls.size() - 1).contains("into-the-lair-tutorial"), "page two uses paged=2 and a distinct hit");
        check(second.size() == 1 && second.get(0).key.equals("urn:btih:84788fbd1f71c36b5eca47512cdeceaae0d92871"),
            "page two adds a distinct real BTIH");

        int before = urls.size();
        check(source.search("zzqqxxvv", 1).isEmpty() && urls.size() == before + 1,
            "unmatched keyword stops after one search request");
        check(VSTorrentSource.matchesWord("Aberrant DSP - Lair v.1.5.0", "lair"), "exact word matches");
        check(!VSTorrentSource.matchesWord("Shopbyblair - AntiChroma", "lair"), "substring does not match Blair");
        check(!VSTorrentSource.matchesWord("Native Instruments Claire 1.1.0", "lair"), "substring does not match Claire");

        String search = new String(read(fixtures, "search-p1.html"), StandardCharsets.UTF_8);
        List<VSTorrentSource.Hit> hits = VSTorrentSource.parseSearch(search, "lair", "https://vstorrent.org/?s=lair");
        check(hits.size() >= 1 && hits.get(0).url.contains("aberrant-dsp-lair"), "search title and link are parsed");
        check(VSTorrentSource.parseDetail("<html><body>no magnet</body></html>", hits.get(0), "https://vstorrent.org/") == null,
            "detail without a magnet is rejected");
    }
}


