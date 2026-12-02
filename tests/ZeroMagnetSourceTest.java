package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ZeroMagnetSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path folder, String name) {
        try { return Files.readAllBytes(folder.resolve(name)); } catch (IOException e) { throw new RuntimeException(e); }
    }
    private static String syntheticDetail(String url) {
        String hash = Integer.toHexString(url.hashCode());
        while (hash.length() < 8) hash = "0" + hash;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 5; i++) b.append(hash);
        return "<html><input id='input-magnet' value='magnet:?xt=urn:btih:" + b + "&amp;dn=synthetic'/></html>";
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("zeromagnet");
        List<String> urls = Collections.synchronizedList(new ArrayList<>());
        ZeroMagnetSource source = new ZeroMagnetSource(url -> {
            urls.add(url);
            if (url.contains("zzzzqqqqnotfound9251")) return read(fixtures, "search-empty.html");
            if (url.contains("/search?q=jav&page=2")) return read(fixtures, "search-jav-p2.html");
            if (url.contains("/search?q=jav")) return read(fixtures, "search-jav-p1.html");
            if (url.contains("/search?q=ubuntu")) return read(fixtures, "search-p1.html");
            if (url.contains("/!lFvU")) return read(fixtures, "detail-lFvU.html");
            if (url.contains("/!m6GE")) return read(fixtures, "detail-m6GE.html");
            if (url.contains("/!lP5v")) return read(fixtures, "detail-lP5v.html");
            if (url.contains("/!")) return syntheticDetail(url).getBytes(StandardCharsets.UTF_8);
            throw new IOException("unexpected " + url);
        });
        check(source.id().equals("zeromagnet") && source.label().contains("成人")
            && !source.enabledByDefault() && source.supportsPagination(),
            "0Magnet identity, adult default and multi-page contract");

        List<SearchCore.Result> rows = source.search("ubuntu", 1);
        check(rows.size() == 29, "archived search page yields 29 real rows");
        check(urls.get(0).equals("https://16mag.net/search?q=ubuntu"), "keyword reaches the site search path");
        SearchCore.Result head = rows.get(0);
        check(head.key.equals("urn:btih:01c137287d6f0ed05a56742dae794f632c79ff3d"),
            "published detail magnet becomes the result identity");
        check(head.title.equals("ubuntu-24.04.4-desktop-amd64.iso"), "search row title survives");
        check(head.sizeBytes == 6_200_000_000L, "site size feeds sorting");
        check(head.dateMs > 0 && head.page.endsWith("/!lFvU"), "detail date and page are preserved");
        check(head.magnet.contains("tr=https%3A%2F%2Ftorrent.ubuntu.com%2Fannounce"),
            "published trackers survive normalization");

        List<SearchCore.Result> jav1 = source.search("jav", 1);
        List<SearchCore.Result> jav2 = source.search("jav", 2);
        check(jav1.size() == 50 && jav2.size() == 50, "archived jav pages each yield 50 real rows");
        java.util.Set<String> firstKeys = new java.util.HashSet<>();
        for (SearchCore.Result row : jav1) firstKeys.add(row.key);
        boolean disjoint = true;
        for (SearchCore.Result row : jav2) disjoint &= !firstKeys.contains(row.key);
        check(disjoint, "jav page 1 and page 2 publish disjoint BTIH sets");
        check(jav1.get(0).key.equals("urn:btih:ab190dd8d7793f545f4ab324bb7c89c6d8b6c8c4"),
            "page 1 head keeps the published BTIH");
        check(jav2.get(0).key.startsWith("urn:btih:") && !firstKeys.contains(jav2.get(0).key),
            "page 2 head keeps its own published BTIH");
        check(jav1.get(0).fileNames.size() > 0, "detail file list feeds file-type filtering");
        check(urls.stream().anyMatch(u -> u.contains("q=jav&page=2")), "page request reaches the site page parameter");
        check(source.search("jav", 6).isEmpty(), "site five-page cap stops page six");
        check(source.search("zzzzqqqqnotfound9251", 1).isEmpty(), "empty response stays empty");

        ZeroMagnetSource partial = new ZeroMagnetSource(url -> {
            if (url.contains("/search?q=ubuntu")) return read(fixtures, "search-p1.html");
            if (url.contains("/!lFvU")) return read(fixtures, "detail-lFvU.html");
            throw new IOException("detail unavailable");
        });
        try {
            partial.search("ubuntu", 1);
            throw new AssertionError("detail failures were silently discarded");
        } catch (ArchiveSource.PartialResults expected) {
            check(expected.results.size() == 1 && expected.getMessage().contains("28 个详情页"),
                "partial detail failures keep successful rows and report the count");
        }

        ZeroMagnetSource invalid = new ZeroMagnetSource(url -> {
            if (url.contains("/search?q=ubuntu")) return read(fixtures, "search-p1.html");
            return "<html><body>no magnet here</body></html>".getBytes(StandardCharsets.UTF_8);
        });
        try {
            invalid.search("ubuntu", 1);
            throw new AssertionError("pages without magnet accepted");
        } catch (IOException expected) { check(true, "details without magnet stay an error"); }
    }
}

