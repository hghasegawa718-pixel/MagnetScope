package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class TorrentZetaSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path dir, String name) throws java.io.IOException {
        return Files.readAllBytes(dir.resolve(name));
    }
    private static Set<String> keys(List<SearchCore.Result> rows) {
        Set<String> values = new HashSet<String>();
        for (SearchCore.Result row : rows) values.add(row.key);
        return values;
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        final List<String> urls = new ArrayList<String>();
        TorrentZetaSource source = new TorrentZetaSource((url, headers) -> {
            urls.add(url);
            if (url.contains("cse.js")) return read(dir, "cse.js");
            if (url.contains("start=10")) return read(dir, "ubuntu-p2.jsonp");
            if (url.contains("q=debian")) return read(dir, "debian.jsonp");
            if (url.contains("q=ubuntu")) return read(dir, "ubuntu.jsonp");
            throw new java.io.IOException("unexpected URL " + url);
        });

        List<SearchCore.Result> ubuntu = source.search("ubuntu", 1);
        check(ubuntu.size() == 10, "TorrentZeta CSE ubuntu page has ten real results");
        check(ubuntu.get(0).key.equals("urn:btih:a3b4136a174e30b121a6bb6ab75b577ea7eda5f3"),
                "TorrentZeta keeps the published first ubuntu BTIH");
        check(ubuntu.get(0).magnet.startsWith("magnet:?xt=urn:btih:a3b4136a174e30b121a6bb6ab75b577ea7eda5f3&dn="),
                "TorrentZeta builds a real magnet from the indexed BTIH");
        check(ubuntu.get(0).page.contains("linuxtracker.org/torrents/"), "TorrentZeta keeps the indexed detail URL");
        check(ubuntu.get(0).dateMs > 0 && !ubuntu.get(0).sourceFileNames.isEmpty(),
                "TorrentZeta preserves title, published file name and date");
        check(urls.size() == 2 && urls.get(0).contains("cse.js") && urls.get(1).contains("cse/element/v1")
                && urls.get(1).contains("q=ubuntu") && !urls.get(1).contains("start="),
                "TorrentZeta reads token then queries page one");

        List<SearchCore.Result> debian = source.search("debian", 1);
        check(debian.size() == 10, "TorrentZeta CSE debian page has ten real results");
        check(debian.get(0).key.equals("urn:btih:ed9d66b16a6cb3e7c8a67713889a72113561471b"),
                "TorrentZeta keyword binding returns a different debian BTIH");
        check(!keys(ubuntu).isEmpty() && !keys(debian).isEmpty()
                && java.util.Collections.disjoint(keys(ubuntu), keys(debian)),
                "TorrentZeta ubuntu and debian result sets do not overlap");

        int before = urls.size();
        List<SearchCore.Result> page2 = source.search("ubuntu", 2);
        check(page2.size() == 9, "TorrentZeta page two has nine indexed BTIH and one generic link");
        check(java.util.Collections.disjoint(keys(ubuntu), keys(page2)), "TorrentZeta page two exposes new BTIH");
        check(urls.subList(before, urls.size()).stream().anyMatch(u -> u.contains("start=10")),
                "TorrentZeta page two uses the CSE start offset");
        check(source.supportsPagination(), "TorrentZeta declares pagination");

        try {
            new TorrentZetaSource((url, headers) -> new byte[0]).search("ubuntu", 1);
            throw new AssertionError("missing CSE token accepted");
        } catch (java.io.IOException expected) {
            check(true, "TorrentZeta rejects an empty CSE token response");
        }
    }
}
