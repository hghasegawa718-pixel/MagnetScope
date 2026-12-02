package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class Clg66SourceTest {
    private static void check(boolean c, String d) { if (!c) throw new AssertionError(d); System.out.println("PASS " + d); }
    private static Set<String> keys(List<SearchCore.Result> rows) {
        Set<String> out = new HashSet<String>();
        for (SearchCore.Result r : rows) out.add(r.key);
        return out;
    }
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]).resolve("clg66");
        final List<String> urls = new ArrayList<String>();
        final boolean[] challenged = { false };
        Clg66Source source = new Clg66Source(url -> {
            urls.add(url);
            String name;
            if (url.contains("word=" + B64.urlEncodeNoPad("debian".getBytes(StandardCharsets.UTF_8)))) name = "search-debian-p1.html";
            else if (url.contains("p=2")) name = "search-ubuntu-p2.html";
            else name = challenged[0] ? "search-ubuntu-p1.html" : "challenge.html";
            return Files.readAllBytes(dir.resolve(name));
        }, url -> challenged[0] = true);

        List<SearchCore.Result> p1 = source.search("ubuntu", 1);
        check(challenged[0], "clg66 solves the one-button verification page before reading results");
        check(p1.size() == 12, "clg66 ubuntu fixture yields 12 real results");
        check(p1.get(0).key.equals("urn:btih:cc051371b3f18ca28584c58227fcaa8acb91e275"),
                "clg66 decodes the published Base32 slug to a real 40-hex BTIH");
        check(p1.get(0).magnet.startsWith("magnet:?xt=urn:btih:"), "clg66 emits a usable magnet link");
        check(p1.get(0).sizeBytes > 0 && p1.get(0).dateMs > 0 && !p1.get(0).sourceFileNames.isEmpty(),
                "clg66 keeps published title, size and date");
        check(urls.get(0).equals(Clg66Source.searchUrl("ubuntu", 1)), "clg66 uses base64url word and p parameters");

        List<SearchCore.Result> p2 = source.search("ubuntu", 2);
        check(p2.size() == 12 && Collections.disjoint(keys(p1), keys(p2)), "clg66 page two has a distinct BTIH set");
        List<SearchCore.Result> debian = source.search("debian", 1);
        check(debian.size() == 12 && Collections.disjoint(keys(p1), keys(debian)),
                "changing the clg66 keyword changes the BTIH set");
        check(Clg66Source.base32Hex("zqcrg4nt6ggkfbmeywbcp7fkrlfzdytv").equals("cc051371b3f18ca28584c58227fcaa8acb91e275"),
                "base32 slug decoder matches the live detail page magnet");
        check(source.supportsPagination(), "clg66 declares server-side pagination");
    }
}
