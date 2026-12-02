package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class XbtbtSourceTest {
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
        XbtbtSource source = new XbtbtSource(url -> {
            urls.add(url);
            if (url.contains("/search/ubuntu/all/relevance/any/2")) return read(dir, "ubuntu-p2.html");
            if (url.contains("/search/ubuntu/all/relevance/any/1")) return read(dir, "ubuntu.html");
            if (url.contains("/search/debian/all/relevance/any/1")) return read(dir, "debian.html");
            throw new java.io.IOException("unexpected URL " + url);
        });

        List<SearchCore.Result> ubuntu = source.search("ubuntu", 1);
        check(ubuntu.size() == 20, "xbtbt ubuntu search page has twenty real BTIH");
        check(ubuntu.get(0).key.equals("urn:btih:8e0c682f23e523e3dc948f0b0266caab9998ae10"),
                "xbtbt keeps the published first ubuntu BTIH");
        check(ubuntu.get(0).magnet.startsWith("magnet:?xt=urn:btih:8e0c682f23e523e3dc948f0b0266caab9998ae10&dn="),
                "xbtbt builds a real magnet from the result link");
        check(ubuntu.get(0).sizeBytes > 0 && ubuntu.get(0).dateMs > 0
                && !ubuntu.get(0).sourceFileNames.isEmpty(),
                "xbtbt parses size, indexed date and published title");
        check(urls.size() == 1 && urls.get(0).startsWith("https://xbtbt.com/search/ubuntu/all/relevance/any/1"),
                "xbtbt uses the real search route");

        List<SearchCore.Result> debian = source.search("debian", 1);
        check(debian.size() == 20, "xbtbt debian search page has twenty real BTIH");
        check(debian.get(0).key.equals("urn:btih:02ae1fb4d1f130072a22452c89491f128b793257"),
                "xbtbt keyword binding returns a different debian BTIH");
        check(!keys(ubuntu).isEmpty() && Collections.disjoint(keys(ubuntu), keys(debian)),
                "xbtbt ubuntu and debian result sets do not overlap");

        int before = urls.size();
        List<SearchCore.Result> page2 = source.search("ubuntu", 2);
        check(page2.size() == 20, "xbtbt page two has twenty real BTIH");
        check(Collections.disjoint(keys(ubuntu), keys(page2)), "xbtbt page two exposes new BTIH");
        check(urls.get(before).endsWith("/any/2"), "xbtbt page two uses the real page route");
        check(source.supportsPagination(), "xbtbt declares pagination");

        try {
            new XbtbtSource(url -> "Just a moment...".getBytes("UTF-8")).search("ubuntu", 1);
            throw new AssertionError("challenge accepted");
        } catch (java.io.IOException expected) {
            check(true, "xbtbt rejects a challenge page without BTIH");
        }
    }
}
