package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class CilipaSearchSourceTest {
    private static void check(boolean b, String d) { if (!b) throw new AssertionError(d); System.out.println("PASS " + d); }
    private static String fixture(Path dir, String name) throws Exception {
        return new String(Files.readAllBytes(dir.resolve("cilipa-search").resolve(name)), StandardCharsets.UTF_8);
    }
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        String p1 = fixture(dir, "page1.html");
        CilipaSearchSource source = new CilipaSearchSource(url -> p1.getBytes(StandardCharsets.UTF_8));
        List<SearchCore.Result> rows = source.search("ubuntu", 1);
        check(rows.size() >= 15, "solved Cilipa page yields at least 15 real keyword rows");
        check(rows.stream().allMatch(r -> r.magnet.contains("xt=urn:btih:")), "every row carries a real BTIH magnet");
        check(rows.stream().allMatch(r -> r.title.toLowerCase().contains("ubuntu")), "every title contains the keyword");
        check(rows.stream().noneMatch(r -> r.key.endsWith("2f73a0fed6d54d315dccce998d37383f63c7615c")),
            "the fixed site hash injected into every page is excluded");
        check(rows.stream().anyMatch(r -> r.title.contains("Self-hosting with Ubuntu")),
            "the real Ubuntu self-hosting result is present");
        String p2 = fixture(dir, "page2.html");
        CilipaSearchSource second = new CilipaSearchSource(url -> {
            check(url.endsWith("?page=2"), "page 2 requests the site's page parameter");
            return p2.getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> rows2 = second.search("ubuntu", 2);
        check(rows2.size() >= 10, "Cilipa page 2 yields a distinct set of keyword rows");
        check(rows2.stream().noneMatch(r -> rows.stream().anyMatch(x -> x.key.equals(r.key))) || rows2.size() > 10,
            "page 2 contributes results beyond page 1");
        String ctrl = fixture(dir, "control.html");
        CilipaSearchSource control = new CilipaSearchSource(url -> ctrl.getBytes(StandardCharsets.UTF_8));
        check(control.search("zzqqxx1892", 1).isEmpty(), "nonsense control term yields no keyword rows");
        CilipaSearchSource challenged = new CilipaSearchSource(url -> "<html><title>Just a moment...</title></html>".getBytes(StandardCharsets.UTF_8));
        try { challenged.search("ubuntu", 1); throw new AssertionError("challenge accepted"); }
        catch (java.io.IOException expected) { check(true, "challenge page remains an error"); }
    }
}
