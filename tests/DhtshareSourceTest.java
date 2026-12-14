package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 0.1.988 contract for DHT分享.
 *
 * <p>The original dhtshare9.xyz origin answers 500 on both https and http (verified by fetching it
 * directly, bypassing every bridge), so {@code search()} now reads the live DHTSearch mirror
 * (bt.maxlv.net, which embeds its rows as a Next.js JSON payload) and never falls back to the dead
 * origin. The old server-rendered HTML contract is still exercised through {@code parse(...)} in
 * case that origin ever comes back.
 */
public final class DhtshareSourceTest {
    private static void check(boolean c, String d) {
        if (!c) throw new AssertionError(d);
        System.out.println("PASS " + d);
    }

    private static Set<String> keys(List<SearchCore.Result> rows) {
        Set<String> s = new HashSet<String>();
        for (SearchCore.Result r : rows) s.add(r.key);
        return s;
    }

    private static List<SearchCore.Result> parseFixture(Path dir, String name, String query, int page) throws IOException {
        String html = new String(Files.readAllBytes(dir.resolve(name + ".html")), StandardCharsets.UTF_8);
        return DhtshareSource.parse(html, DhtshareSource.searchUrl(query, page));
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);

        // ---- original server-rendered HTML contract (still supported by parse) ----
        List<SearchCore.Result> page1 = parseFixture(dir, "ubuntu-p1", "ubuntu", 1);
        check(page1.size() == 20, "DHT分享 ubuntu page one yields 20 BTIH from real HTML");
        check(page1.get(0).magnet.startsWith("magnet:?xt=urn:btih:"), "DHT分享 keeps the publisher magnet");
        check(page1.get(0).sizeBytes > 0, "DHT分享 preserves the reported size");
        check(!page1.get(0).sourceFileNames.isEmpty(), "DHT分享 keeps the file names published with the result");

        List<SearchCore.Result> page2 = parseFixture(dir, "ubuntu-p2", "ubuntu", 2);
        check(page2.size() == 20 && Collections.disjoint(keys(page1), keys(page2)),
            "DHT分享 page two returns a disjoint set");
        check(DhtshareSource.searchUrl("ubuntu", 1).contains("dhtshare9.xyz"),
            "the original route stays addressable for when that origin returns");

        boolean challengeRejected = false;
        try {
            DhtshareSource.parse("<html><body>Just a moment...</body></html>", DhtshareSource.searchUrl("ubuntu", 1));
        } catch (IOException expected) {
            challengeRejected = true;
        }
        check(challengeRejected, "DHT分享 rejects a challenge body");

        // ---- live DHTSearch mirror ----
        String liveJson = "<html><script>{\"name\":\"A\",\"magnet\":\"magnet:?xt=urn:btih:"
            + "2f86d4600e3d2a527c0bc88fc1997ffdc46fad16\\u0026dn=Ubuntu-24.04.iso\"}"
            + ",{\"name\":\"B\",\"magnet\":\"magnet:?xt=urn:btih:"
            + "9f9165d9a281a9b8e782cd5176bbcc8256fd1871\\u0026dn=Debian-12.iso\"}</script></html>";
        DhtshareSource live = new DhtshareSource(url -> liveJson.getBytes(StandardCharsets.UTF_8));
        List<SearchCore.Result> liveRows = live.search("ubuntu", 1);
        check(liveRows.size() == 2, "live DHTSearch mirror yields both embedded magnets");
        check(liveRows.get(0).key.equals("urn:btih:2f86d4600e3d2a527c0bc88fc1997ffdc46fad16"),
            "live mirror normalizes the first BTIH");
        check(liveRows.get(0).title.equals("Ubuntu-24.04.iso"),
            "live mirror derives the title from the dn parameter");

        // ---- a failing live mirror degrades to an empty page, not to the dead origin ----
        DhtshareSource deadMirror = new DhtshareSource(url -> {
            throw new IOException("bridge down");
        });
        check(deadMirror.search("ubuntu", 1).isEmpty(),
            "a failing live mirror returns an empty page instead of the dead origin error");
        check(DhtshareSource.maxlvUrl("ubuntu", 2).contains("page=2"),
            "live mirror URL carries the page number");
    }
}
