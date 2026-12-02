package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class BtbotSourceTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        System.out.println("PASS " + message);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("btbot");
        byte[] page = Files.readAllBytes(fixtures.resolve("snos473.html"));
        List<String> requests = new ArrayList<>();
        BtbotSource source = new BtbotSource(url -> { requests.add(url); return page; });
        List<SearchCore.Result> rows = source.search("SNOS-473", 1);
        Set<String> hashes = new HashSet<>();
        for (SearchCore.Result row : rows) hashes.add(row.key);
        check(rows.size() >= 10 && hashes.size() == rows.size(), "real BTBOT search page yields distinct magnet rows");
        check(requests.size() == 1 && requests.get(0).equals("https://btbot.net/zh/torrent/search?k=SNOS-473"),
                "public k keyword search route is used");
        check(rows.get(0).key.startsWith("urn:btih:") && !rows.get(0).title.isEmpty(), "title remains paired with BTIH");
        check(rows.get(0).magnet.contains("magnet:?xt=urn:btih:"), "magnet link is preserved");
        check(rows.get(0).page.contains("/zh/torrent/"), "detail URL is resolved against the public origin");
        check(source.search("SNOS-473", 2).isEmpty() && requests.size() == 1, "unsupported page stops without request");
        byte[] empty = Files.readAllBytes(fixtures.resolve("empty.html"));
        check(new BtbotSource(url -> empty).search("ubuntu", 1).isEmpty(), "no-result search page is empty success");
    }
}
