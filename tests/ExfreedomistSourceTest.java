package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class ExfreedomistSourceTest {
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
        List<String> bodies = new ArrayList<>();
        ExfreedomistSource source = new ExfreedomistSource((url, body) -> {
            bodies.add(body);
            if (body.contains("debian")) return read(fixtureDir, "exfreedom-debian.html");
            if (body.contains("offset=20")) return read(fixtureDir, "exfreedom-ubuntu-p2.html");
            return read(fixtureDir, "exfreedom-ubuntu.html");
        }, url -> {
            if (url.contains("key=e0e324b2")) return read(fixtureDir, "exfreedom-detail-0.html");
            if (url.contains("key=8c913a40")) return read(fixtureDir, "exfreedom-detail-1.html");
            if (url.contains("key=c62e0776")) return read(fixtureDir, "exfreedom-detail-2.html");
            byte[] dg;
            try { dg = java.security.MessageDigest.getInstance("SHA-256").digest(url.getBytes("UTF-8")); }
            catch (java.security.NoSuchAlgorithmException e) { throw new java.io.IOException(e.getMessage()); }
            StringBuilder hb = new StringBuilder();
            for (byte b : dg) { hb.append(String.format("%02x", b & 0xff)); if (hb.length() >= 40) break; }
            return ("<html><a href=\"magnet:?xt=urn:btih:" + hb + "\">magnet</a></html>").getBytes("UTF-8");
        });
        List<SearchCore.Result> p1 = source.search("ubuntu", 1);
        List<SearchCore.Result> p2 = source.search("ubuntu", 2);
        List<SearchCore.Result> de = source.search("debian", 1);
        check(bodies.get(0).equals("query=ubuntu&offset=0&order_by=d")
                && bodies.get(1).equals("query=ubuntu&offset=20&order_by=d"),
                "ExFreedomist uses the published POST form and offset pagination");
        check(p1.size() == 8 && p2.size() == 8 && de.size() == 8
                && !keys(p1).equals(keys(p2)) && !keys(p1).equals(keys(de)),
                "ExFreedomist keyword and offset pages expose distinct BTIH sets");
        check(keys(p1).contains("urn:btih:6e513042680143ae47233e00899fcc7718e23779")
                && p1.get(0).sizeBytes > 0 && p1.get(0).dateMs > 0,
                "ExFreedomist keeps BTIH, size and date from real detail pages");
    }
}
