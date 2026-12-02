package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

public final class U3C3SourceTest {
    private static void check(boolean b, String d) { if (!b) throw new AssertionError(d); System.out.println("PASS " + d); }
    private static byte[] read(Path f, String name) { try { return Files.readAllBytes(f.resolve(name)); } catch (IOException e) { throw new RuntimeException(e); } }

    public static void main(String[] args) throws Exception {
        Path f = Path.of(args[0]).resolve("u3c3");
        List<String> urls = new ArrayList<>();
        U3C3Source source = new U3C3Source(url -> {
            urls.add(url);
            if (url.endsWith("/")) return read(f, "home.html");
            if (url.contains("search=ABP&p=2")) return read(f, "search-abp-page2.html");
            if (url.contains("search=ABP")) return read(f, "search-abp.html");
            if (url.contains("search=zzzzzzqqqqqqnotfound999")) return read(f, "search-empty.html");
            if (url.contains("search=ubuntu")) return read(f, "a056-ubuntu.html");
            throw new IOException("unexpected " + url);
        });
        check(source.id().equals("u3c3") && source.label().contains("成人"), "U3C3 identity and adult label");
        check(!source.enabledByDefault(), "adult source stays opt-in");
        List<SearchCore.Result> first = source.search("ABP", 1);
        List<SearchCore.Result> second = source.search("ABP", 2);
        check(first.size() >= 50 && second.size() >= 50, "two real U3C3 search pages parse");
        check(urls.get(1).contains("search2=djxcsvs3&search=ABP&p=1")
            && urls.get(3).contains("search2=djxcsvs3&search=ABP&p=2"), "home token reaches both page requests");
        check(java.util.Collections.disjoint(
            first.stream().map(r -> r.key).collect(Collectors.toList()),
            second.stream().map(r -> r.key).collect(Collectors.toList())), "pages carry distinct BTIH sets");
        SearchCore.Result head = first.get(0);
        check(head.key.equals("urn:btih:b02ba475208795ed4b91700f3da8882284876624"),
            "published magnet hash becomes the result identity");
        check(head.title.contains("ABP-147") && head.magnet.contains("dn=") && head.magnet.contains("&tr="),
            "real title and tracker set survive parsing");
        check(head.sizeBytes == 4800000000L, "site size feeds sorting");
        check(head.dateMs > 0 && head.page.endsWith("/view?id=b02ba475208795ed4b91700f3da8882284876624"),
            "site date and detail page are preserved");
        check(source.search("zzzzzzqqqqqqnotfound999", 1).isEmpty(),
            "no-hit fallback list becomes an honest empty page");
        check(source.search("ubuntu", 1).isEmpty(),
            "echoed keyword with unrelated rows is filtered to an empty page");
        U3C3Source live = new U3C3Source(url -> {
            if (url.endsWith("/")) return read(f, "home.html");
            if (url.contains("search=KIR-044")) return read(f, "live-kir044.html");
            throw new IOException("unexpected " + url);
        });
        List<SearchCore.Result> kir = live.search("KIR-044", 1);
        check(kir.size() == 2, "live KIR-044 page yields its two titled matches");
        for (SearchCore.Result row : kir) {
            check(U3C3Source.titleMatches(row.title, "KIR-044"), "live row title matches the submitted keyword");
        }
        List<String> stale = new ArrayList<>();
        U3C3Source rotated = new U3C3Source(url -> {
            stale.add(url);
            if (url.endsWith("/")) return read(f, "home.html");
            if (stale.size() == 2) return "<html>no keyword context</html>".getBytes(StandardCharsets.UTF_8);
            return read(f, "search-abp.html");
        });
        check(rotated.search("ABP", 1).size() >= 50 && stale.size() == 4, "one stale token is refreshed once");
        try {
            new U3C3Source(url -> {
            if (url.endsWith("/")) return read(f, "home.html");
            return "<html>no keyword context</html>".getBytes(StandardCharsets.UTF_8);
            }).search("ABP", 1);
            throw new AssertionError("stale token accepted");
        } catch (IOException expected) { check(true, "persistent stale token remains an error"); }
        try {
            new U3C3Source(url -> "<html>Just a moment...</html>".getBytes(StandardCharsets.UTF_8)).search("ABP", 1);
            throw new AssertionError("missing token accepted");
        } catch (IOException expected) { check(true, "missing home token remains an error"); }
    }
}
