package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class TorrentGalaxyInfoSourceTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        System.out.println("PASS " + message);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("torrentgalaxy-info");
        byte[] ubuntu = Files.readAllBytes(fixtures.resolve("ubuntu.html"));
        List<String> requests = new ArrayList<>();
        TorrentGalaxyInfoSource source = new TorrentGalaxyInfoSource(url -> { requests.add(url); return ubuntu; });
        List<SearchCore.Result> rows = source.search("ubuntu", 1);
        Set<String> hashes = new HashSet<>();
        for (SearchCore.Result row : rows) hashes.add(row.key);
        check(rows.size() >= 30 && hashes.size() == rows.size(), "real .info query page yields distinct magnet rows");
        check(requests.size() == 1 && requests.get(0).equals("https://torrentgalaxy.info/get-posts/?keywords=ubuntu"),
                "public query search route is used");
        check(rows.get(0).key.startsWith("urn:btih:") && !rows.get(0).title.isEmpty(), "title remains paired with BTIH");
        check(rows.get(0).magnet.contains("magnet:?xt=urn:btih:"), "magnet link is preserved");
        check(source.search("ubuntu", 2).isEmpty() && requests.size() == 1, "unsupported page stops without request");
        byte[] empty = Files.readAllBytes(fixtures.resolve("empty.html"));
        check(new TorrentGalaxyInfoSource(url -> empty).search("zzz-no-result", 1).isEmpty(), "explicit empty page succeeds");
    }
}
