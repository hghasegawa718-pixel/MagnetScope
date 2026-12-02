package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

public final class Torrent911SourceTest {
    static void check(boolean b, String d) { if (!b) throw new AssertionError(d); System.out.println("PASS " + d); }
    static String read(Path dir, String name) throws Exception {
        return new String(Files.readAllBytes(dir.resolve(name)), StandardCharsets.UTF_8);
    }
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]).resolve("torrent911-source");
        check(Torrent911Source.parseLinks(read(dir, "ubuntu-search.html")).size() == 3,
                "ubuntu search fixture lists three detail links");
        check(Torrent911Source.parseLinks(read(dir, "windows-search.html")).size() == 50,
                "windows search fixture lists fifty detail links");
        SearchCore.Result a = Torrent911Source.parseDetail(read(dir, "ubuntu-detail-0.html"),
                "https://www.torrent911.app/torrent/49542/ubuntu-ultimate-edition-1-4-dvd");
        check(a != null && a.magnet.toLowerCase().contains("febd9a2cb755ec82e6e7a015a8dc497fde9dd507"),
                "first magnet is the current torrent BTIH");
        check(a.magnet.contains("tr="), "publisher trackers retained");
        SearchCore.Result b = Torrent911Source.parseDetail(read(dir, "windows-detail-0.html"),
                "https://www.torrent911.app/torrent/x");
        check(b != null && !b.key.equals(a.key), "keyword change produces a different BTIH");
        check(Torrent911Source.parseDetail("<html>x</html>", "https://www.torrent911.app/") == null,
                "page without magnet yields no row");
        final int[] calls = {0};
        final byte[] searchBytes = read(dir, "ubuntu-search.html").getBytes(StandardCharsets.UTF_8);
        final byte[] detailBytes = read(dir, "ubuntu-detail-0.html").getBytes(StandardCharsets.UTF_8);
        Torrent911Source src = new Torrent911Source(url -> {
            calls[0]++;
            return url.endsWith("/recherche/ubuntu") ? searchBytes : detailBytes;
        });
        check("torrent911".equals(src.id()) && src.enabledByDefault() && !src.supportsPagination(),
                "source registration contract");
        check(src.search("ubuntu", 1).size() > 0, "live search fixture produces results");
        check(calls[0] <= 4, "detail fan-out is bounded");
        int before = calls[0];
        check(src.search("ubuntu", 2).isEmpty() && calls[0] == before, "page two is empty without a request");
    }
}
