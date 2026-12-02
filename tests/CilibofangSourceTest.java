package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class CilibofangSourceTest {
    private static void check(boolean b, String d) { if (!b) throw new AssertionError(d); System.out.println("PASS " + d); }
    private static String read(Path dir, String name) throws IOException {
        return new String(Files.readAllBytes(dir.resolve(name)), StandardCharsets.UTF_8);
    }
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        List<String> bodies = new ArrayList<>();
        List<String> urls = new ArrayList<>();
        CilibofangSource source = new CilibofangSource((url, body) -> {
            urls.add(url); bodies.add(body);
            return (body.contains("from=2") ? read(dir, "page2.json") : read(dir, "page1.json")).getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> first = source.search("ubuntu", 1);
        check(first.size() == 19, "Cilipa API page one yields 19 unique public rows (duplicate BTIH merged)");
        check(first.get(0).magnet.contains("916a247a5352dfa39aa59de84988c81946044b0b"), "published infohash becomes BTIH");
        check(first.get(0).sizeBytes == 122855424L, "published byte size survives");
        check(first.get(0).dateMs > 0, "published index date feeds time sorting");
        check(first.get(0).page.endsWith("/info/975505689478698497.html"), "detail page keeps the site record id");
        check(urls.get(0).equals("https://www.cilibofang.shop/api/ssbc"), "documented public API endpoint is used");
        check(bodies.get(0).equals("key=ubuntu&type=all&from=1"), "search form uses key, type and page");
        List<SearchCore.Result> second = source.search("ubuntu", 2);
        check(bodies.get(1).endsWith("from=2"), "second request changes only the page");
        check(second.size() == 10 && !first.get(0).key.equals(second.get(0).key), "Cilipa page two yields 10 unique BTIH, disjoint from page one lead");
        check("application/x-www-form-urlencoded".equals(CilibofangSource.bridgeHeaders().get("Content-Type")),
                "bridge POST keeps the form header required by the public DHT endpoint");
        check(source.supportsPagination(), "site has documented page pagination");
        CilibofangSource empty = new CilibofangSource((u, b) -> read(dir, "empty.json").getBytes(StandardCharsets.UTF_8));
        check(empty.search("zzqqxxnonexistent", 1).isEmpty(), "explicit empty API result is valid");
        try { new CilibofangSource((u, b) -> "<html>blocked</html>".getBytes(StandardCharsets.UTF_8)).search("ubuntu", 1); throw new AssertionError("bad JSON accepted"); }
        catch (IOException expected) { check(true, "malformed API response is a source error"); }
        List<String> fallbackUrls = new ArrayList<>();
        CilibofangSource fallback = new CilibofangSource((u, b) -> {
            fallbackUrls.add(u);
            if (u.startsWith("https://www.")) throw new IOException("www host unreachable");
            return read(dir, "page1.json").getBytes(StandardCharsets.UTF_8);
        });
        check(fallback.search("ubuntu", 1).size() == 19, "apex host fallback keeps results");
        check(fallbackUrls.size() == 2 && fallbackUrls.get(1).equals("https://cilibofang.shop/api/ssbc"), "apex API is tried after the www host fails");
        IOException[] failures = new IOException[1];
        try { new CilibofangSource((u, b) -> { throw new IOException("offline"); }).search("ubuntu", 1); }
        catch (IOException e) { failures[0] = e; }
        check(failures[0] != null && failures[0].getSuppressed().length == 1, "network failure after both hosts retains the first cause");
        List<String> encoded = new ArrayList<>();
        new CilibofangSource((u, b) -> { encoded.add(b); return read(dir, "empty.json").getBytes(StandardCharsets.UTF_8); }).search("a b&c", 1);
        check(encoded.get(0).equals("key=a%20b%26c&type=all&from=1"), "query is encoded inside the form body");
    }
}




