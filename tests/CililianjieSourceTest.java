package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class CililianjieSourceTest {
    static void check(boolean b, String d) { if (!b) throw new AssertionError(d); System.out.println("PASS " + d); }
    static String read(Path dir, String name) throws Exception {
        return new String(Files.readAllBytes(dir.resolve(name)), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]).resolve("cililianjie-source");
        String ubuntu = read(dir, "ubuntu-search.html");
        String debian = read(dir, "debian-search.html");
        List<String> links = CililianjieSource.parseLinks(ubuntu);
        check(links.size() == 30, "search fixture lists 30 detail links");
        check(CililianjieSource.parseLinks(debian).size() == 7, "different keyword has a different result set");

        SearchCore.Result a = CililianjieSource.parseDetail(read(dir, "ubuntu-detail-0.html"),
                "https://cililianjie.cc/magnet/cFVm");
        check(a != null && a.magnet.toLowerCase().contains("e4be9e4db876e3e3179778b03e906297be5c8dbe"),
                "detail page yields the captured BTIH");
        check("ubuntu-18.04-desktop-amd64.iso".equals(a.title), "detail page title");
        check(a.sizeBytes == 1921843200L, "xl= size converted to bytes");
        check(a.magnet.contains("tr="), "publisher trackers retained");
        SearchCore.Result b = CililianjieSource.parseDetail(read(dir, "debian-detail-0.html"),
                "https://cililianjie.cc/magnet/4fcx");
        check(b != null && !b.key.equals(a.key), "keyword change produces a different BTIH");
        check(CililianjieSource.parseDetail("<html><body>x</body></html>", "https://cililianjie.cc/") == null,
                "page without magnet yields no row");

        List<String> requested = new ArrayList<>();
        CililianjieSource src = new CililianjieSource(url -> {
            requested.add(url);
            if (url.equals("https://cililianjie.cc/search?q=ubuntu")) return ubuntu.getBytes(StandardCharsets.UTF_8);
            if (url.equals("https://cililianjie.cc/search?q=debian")) return debian.getBytes(StandardCharsets.UTF_8);
            if (url.contains("/magnet/")) {
                int idx = Math.max(0, requested.size() - 2);
                String name = url.contains("debian") ? "debian-detail-" : "ubuntu-detail-";
                Path f = dir.resolve(name + Math.min(idx, 7) + ".html");
                if (Files.exists(f)) return Files.readAllBytes(f);
            }
            return "<html><body>x</body></html>".getBytes(StandardCharsets.UTF_8);
        });
        check("cililianjie".equals(src.id()) && src.enabledByDefault() && !src.supportsPagination(),
                "source registration contract");
        List<SearchCore.Result> rows = src.search("ubuntu", 1);
        check(rows.size() > 0, "live search fixture produces results");
        check(requested.size() <= 11, "detail fan-out is bounded to ten pages plus the search page");
        int before = requested.size();
        check(src.search("ubuntu", 2).isEmpty() && requested.size() == before, "page two is empty without a request");
    }
}
