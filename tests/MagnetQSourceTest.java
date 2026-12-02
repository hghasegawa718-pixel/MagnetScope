package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class MagnetQSourceTest {
    static void check(boolean b, String d) { if (!b) throw new AssertionError(d); System.out.println("PASS " + d); }
    static String read(Path dir, String name) throws Exception {
        return new String(Files.readAllBytes(dir.resolve(name)), StandardCharsets.UTF_8);
    }
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]).resolve("magnetq-source");
        String ubuntu = read(dir, "ubuntu-search.html");
        String debian = read(dir, "debian-search.html");
        check(MagnetQSource.parseLinks(ubuntu).size() == 20, "search fixture lists 20 download links");
        check(MagnetQSource.parseLinks(debian).size() == 20, "debian fixture lists 20 download links");
        SearchCore.Result a = MagnetQSource.parseDetail(read(dir, "ubuntu-detail-0.html"),
                "https://www.magnetq.com/download/z224ol8z.html");
        check(a != null && a.magnet.toLowerCase().contains("588149d617ee9061aa6a4ee946df7ab7d7bf1f76"),
                "Ubuntu detail yields the captured BTIH");
        SearchCore.Result b = MagnetQSource.parseDetail(read(dir, "debian-detail-0.html"),
                "https://www.magnetq.com/download/x.html");
        check(b != null && !b.key.equals(a.key), "keyword change produces a different BTIH");
        check(MagnetQSource.parseDetail("<html>x</html>", "https://www.magnetq.com/") == null,
                "page without magnet yields no row");
        List<String> requested = new ArrayList<>();
        MagnetQSource src = new MagnetQSource(url -> {
            requested.add(url);
            if (url.endsWith("/search.html?q=ubuntu")) return ubuntu.getBytes(StandardCharsets.UTF_8);
            if (url.endsWith("/search.html?q=debian")) return debian.getBytes(StandardCharsets.UTF_8);
            if (url.contains("/download/")) {
                Path f = dir.resolve("ubuntu-detail-0.html");
                if (Files.exists(f)) return Files.readAllBytes(f);
            }
            return "<html>x</html>".getBytes(StandardCharsets.UTF_8);
        });
        check("magnetq".equals(src.id()) && src.enabledByDefault() && !src.supportsPagination(),
                "source registration contract");
        check(src.search("ubuntu", 1).size() > 0, "live search fixture produces results");
        check(requested.size() <= 9, "detail fan-out is bounded");
        int before = requested.size();
        check(src.search("ubuntu", 2).isEmpty() && requested.size() == before, "page two is empty without a request");
    }
}
