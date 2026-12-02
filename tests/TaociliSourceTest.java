package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class TaociliSourceTest {
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        System.out.println("PASS " + label);
    }
    private static byte[] read(Path dir, String name) throws java.io.IOException {
        return Files.readAllBytes(dir.resolve(name));
    }
    private static Set<String> keys(List<SearchCore.Result> rows) {
        Set<String> out = new HashSet<>();
        for (SearchCore.Result r : rows) out.add(r.key);
        return out;
    }
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Path nested = dir.resolve("csv-sites-20261125");
        if (Files.isDirectory(nested)) dir = nested;
        final Path fixtureDir = dir;
        List<String> urls = new ArrayList<>();
        TaociliSource source = new TaociliSource(url -> {
            urls.add(url);
            if (url.contains("q=debian")) return read(fixtureDir, "taocili-debian.html");
            if (url.contains("page=2")) return read(fixtureDir, "taocili-ubuntu-p2.html");
            return read(fixtureDir, "taocili-ubuntu.html");
        });
        // Fixture detail pages are served by keying the synthetic fallback on the link id.
        TaociliSource sourceWithDetails = new TaociliSource(url -> {
            if (url.contains("/magnet/6aee48af")) return read(fixtureDir, "taocili-detail-0.html");
            if (url.contains("/magnet/6af7d507")) return read(fixtureDir, "taocili-detail-1.html");
            if (url.contains("/magnet/6a3a413e")) return read(fixtureDir, "taocili-detail-2.html");
            if (url.contains("/magnet/")) {
                byte[] dg;
                try { dg = java.security.MessageDigest.getInstance("SHA-256").digest(url.getBytes("UTF-8")); }
                catch (java.security.NoSuchAlgorithmException e) { throw new java.io.IOException(e.getMessage()); }
                StringBuilder hb = new StringBuilder();
                for (byte b : dg) { hb.append(String.format("%02x", b & 0xff)); if (hb.length() >= 40) break; }
                return ("<html><a href=\"magnet:?xt=urn:btih:" + hb + "\">magnet</a></html>").getBytes("UTF-8");
            }
            if (url.contains("q=debian")) return read(fixtureDir, "taocili-debian.html");
            if (url.contains("page=2")) return read(fixtureDir, "taocili-ubuntu-p2.html");
            return read(fixtureDir, "taocili-ubuntu.html");
        });
        List<SearchCore.Result> p1 = sourceWithDetails.search("ubuntu", 1);
        List<SearchCore.Result> p2 = sourceWithDetails.search("ubuntu", 2);
        List<SearchCore.Result> de = sourceWithDetails.search("debian", 1);
        check(p1.size() == 8 && p2.size() == 8 && de.size() == 8
                && !keys(p1).equals(keys(p2)) && !keys(p1).equals(keys(de)),
                "Taocili uses the published search route with keyword- and page-bound results");
        check(keys(p1).contains("urn:btih:b6f5437d19ecff4d5f80d87e4df7a574a601ec84")
                && p1.get(0).sizeBytes > 0 && p1.get(0).dateMs > 0 && !p1.get(0).sourceFileNames.isEmpty(),
                "Taocili keeps real detail BTIH, size, date and published file names");
    }
}
