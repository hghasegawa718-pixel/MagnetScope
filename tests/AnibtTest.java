package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

public final class AnibtTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("anibt");
        List<String> requests = new ArrayList<>();
        AnibtSource source = new AnibtSource(url -> {
            requests.add(url);
            if (url.contains("q=zzqqxxvv")) return Files.readAllBytes(fixtures.resolve("empty.xml"));
            return Files.readAllBytes(fixtures.resolve("one-piece.xml"));
        });
        List<SearchCore.Result> rows = source.search("one piece", 1);
        check(rows.size() == 67, "real AniBT RSS yields 67 keyword rows");
        check(requests.equals(Collections.singletonList("https://anibt.net/rss/magnets.xml?q=one%20piece")),
            "one keyword search takes one RSS request");
        SearchCore.Result head = rows.get(0);
        check(head.key.equals("urn:btih:8d42195e556edf84c6ea55919ffc30b82a83ba63"),
            "published infohash becomes the dedupe key");
        check(head.magnet.equals("magnet:?xt=urn:btih:8d42195e556edf84c6ea55919ffc30b82a83ba63&dn="
            + SearchCore.enc(head.title)), "magnet carries the published infohash and encoded title");
        check(head.torrentUrl != null && head.torrentUrl.equals(
            "https://anibt.net/api/torrent/rel_FMmkmp7mOsa_.torrent"),
            "public .torrent direct link is retained for preferred display");
        check(head.sizeBytes == 1433862552L && head.dateMs > 0,
            "published byte size and RFC822 date feed the four sort modes");
        check(head.page.equals("https://anibt.net/release/rel_FMmkmp7mOsa_"),
            "result opens the original release page");
        check(rows.stream().map(r -> r.key).distinct().count() == rows.size(),
            "magnet dedupe leaves unique BTIH rows");
        check(!source.supportsPagination() && source.search("one piece", 2).isEmpty(),
            "ignored page parameter is exposed as a single source page");
        check(requests.size() == 1, "page 2 makes no upstream request");
        check(source.search("zzqqxxvv", 1).isEmpty(), "control word returns a valid empty RSS page");
        source.search("航海王 & 数", 1);
        check(requests.get(requests.size() - 1).equals(
            "https://anibt.net/rss/magnets.xml?q=%E8%88%AA%E6%B5%B7%E7%8E%8B%20%26%20%E6%95%B0"),
            "query is encoded and cannot inject parameters");
        check(AnibtSource.relevant("[ToonsHub] One Piece - 1160", "one piece"),
            "ASCII query tokens survive title variation");
        check(AnibtSource.relevant("[ToonsHub] \u822A\u6D77\u738B - 1160", "\u822A\u6D77\u738B"),
            "Chinese title tokens are accepted");
        check(!AnibtSource.relevant("One Piece", "zzqqxxvv"), "unrelated term is rejected locally");
        AnibtSource broken = new AnibtSource(url -> Files.readAllBytes(fixtures.resolve("no-hash.xml")));
        try {
            broken.search("one piece", 1);
            throw new AssertionError("missing infohash must fail");
        } catch (IOException expected) {
            check(true, "RSS rows without infohash are rejected");
        }
        AnibtSource challenge = new AnibtSource(url -> "<html><body>Just a moment...</body></html>".getBytes("UTF-8"));
        try {
            challenge.search("one piece", 1);
            throw new AssertionError("challenge page must fail");
        } catch (IOException expected) {
            check(true, "challenge HTML is rejected");
        }
    }
}
