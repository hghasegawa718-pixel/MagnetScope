package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

public final class MagnetCatSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path folder, String name) {
        try { return Files.readAllBytes(folder.resolve(name)); } catch (IOException e) { throw new RuntimeException(e); }
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("magnetcat");
        List<String> urls = Collections.synchronizedList(new ArrayList<>());
        MagnetCatSource source = new MagnetCatSource(Arrays.asList("https://mirror.invalid"), url -> {
            urls.add(url);
            if (url.contains("zzzzqqqqnotfound9251")) return read(fixtures, "search-empty.html");
            if (url.contains("-2.html")) return read(fixtures, "search-p2.html");
            if (url.contains("one%20piece")) return read(fixtures, "search-p1.html");
            if (url.contains("ubuntu")) return read(fixtures, "search-p1.html");
            throw new IOException("unexpected " + url);
        });
        check(source.id().equals("magnetcat") && source.label().contains("磁力猫"), "Magnet Cat identity");

        List<SearchCore.Result> first = source.search("ubuntu", 1);
        List<SearchCore.Result> second = source.search("ubuntu", 2);
        check(first.size() == 20 && second.size() == 20, "two archived real pages parse");
        check(urls.get(0).equals("https://mirror.invalid/search-ubuntu-0-2-1.html")
            && urls.get(1).contains("-0-2-2.html?pager_direction=next&time_range=all"),
            "page path and next-page query reach the request");
        check(Collections.disjoint(
            first.stream().map(r -> r.key).collect(Collectors.toList()),
            second.stream().map(r -> r.key).collect(Collectors.toList())),
            "pages carry distinct BTIH sets");

        SearchCore.Result head = first.get(0);
        check(head.key.equals("urn:btih:68905d9ad786a36ac55442868c7a2ae8ef77c6be"),
            "published /hash/ BTIH becomes the result identity");
        check(head.title.equals("ubuntu-startup-sound-nauimartin-95")
            && head.magnet.contains("dn=ubuntu-startup-sound-nauimartin-95"),
            "category label is removed from the title");
        check(head.sizeBytes == 706_000L, "site size feeds sorting");
        check(head.dateMs > 0 && head.page.endsWith("/hash/68905d9ad786a36ac55442868c7a2ae8ef77c6be.html"),
            "site date and hash page are preserved");
        check(head.seeders == -1, "unpublished seeder count stays unknown");

        source.search("one piece", 1);
        check(urls.get(urls.size() - 1).contains("/search-one%20piece-0-2-1.html"),
            "multiword keyword is encoded in the site path");
        check(source.search("zzzzqqqqnotfound9251", 1).isEmpty(), "empty response stays empty");

        List<String> visited = Collections.synchronizedList(new ArrayList<>());
        MagnetCatSource failover = new MagnetCatSource(
            Arrays.asList("https://blocked.invalid", "https://good.invalid"), url -> {
                visited.add(url);
                if (url.startsWith("https://blocked.invalid")) throw new IOException("connect failed");
                return read(fixtures, "search-p1.html");
            });
        check(failover.search("ubuntu", 1).size() == 20 && visited.size() == 2,
            "origin failover keeps the search alive");

        // Current live mirrors from the Jackett definition; archived pages are from those hosts.
        check(MagnetCatSource.DEFAULT_ORIGINS.contains("https://8ctnktjz.8800591.xyz")
                        && MagnetCatSource.DEFAULT_ORIGINS.stream().noneMatch(o -> o.contains("j2nd5a3g")),
                "default origins use the live mirrors now published by the public client definition");

        MagnetCatSource live = new MagnetCatSource(Arrays.asList("https://mirror.invalid"), url -> {
            urls.add(url);
            return url.contains("-0-2-2.html") ? read(fixtures, "search-live-p2.html")
                    : read(fixtures, "search-live-p1.html");
        });
        List<SearchCore.Result> liveFirst = live.search("ubuntu", 1);
        List<SearchCore.Result> liveSecond = live.search("ubuntu", 2);
        check(liveFirst.size() == 20 && liveSecond.size() == 20
                        && Collections.disjoint(
                            liveFirst.stream().map(r -> r.key).collect(Collectors.toList()),
                            liveSecond.stream().map(r -> r.key).collect(Collectors.toList())),
                "live current-mirror pages provide 40 distinct BTIHs");
        SearchCore.Result liveHead = liveFirst.get(0);
        check(liveHead.key.equals("urn:btih:38004ef4298956492b7893777630c301c2016560")
                        && liveHead.title.equals("Ubuntu 64-bit")
                        && liveHead.sizeBytes > 0 && liveHead.dateMs > 0,
                "live row keeps the published hash, title, size and date");

        MagnetCatSource challenged = new MagnetCatSource(Arrays.asList("https://mirror.invalid"),
            url -> read(fixtures, "challenge.html"));
        try {
            challenged.search("ubuntu", 1);
            throw new AssertionError("access verification page accepted");
        } catch (IOException expected) { check(true, "access verification page stays an error"); }
    }
}
