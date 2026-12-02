package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class ExtToTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static String fixture(Path dir, String name) throws IOException {
        return Files.readString(dir.resolve(name), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("ext-to");
        final List<String> requests = new ArrayList<>();
        ExtToSource source = new ExtToSource(url -> {
            requests.add(url);
            String name;
            if (url.contains("keywords:ubuntu%20%2F%20%E6%95%B0/")) name = "json-encoded-query.json";
            else if (!url.contains("keywords:ubuntu/")) name = "json-linux-page" + (url.endsWith("page=25") ? "25" : "1") + ".json";
            else name = url.endsWith("page=2") ? "json-ubuntu-page2.json" : "json-ubuntu-page1.json";
            return fixture(fixtures, name).getBytes(StandardCharsets.UTF_8);
        });

        List<SearchCore.Result> rows = source.search("ubuntu", 1);
        check(rows.size() == 41, "all 41 live JSON results parsed");
        check(requests.size() == 1 && requests.get(0).equals(
                "https://extto.org/get-posts/order:-a:keywords:ubuntu/?format=json&page=1"),
                "one direct JSON request per page with encoded keyword");
        SearchCore.Result head = rows.get(0);
        check(head.key.equals("urn:btih:8586fe65d6b589aca262dbbc164570c335bd7d37"),
                "site infohash becomes the canonical BTIH");
        check(head.sizeBytes == 5659195392L && head.seeders == 19 && head.dateMs > 0,
                "site size, seeder snapshot and indexed time retained for sorting");
        check(head.title.equals("ubuntucinnamon-26.04-desktop-amd64.iso"), "site title retained");
        check(head.page.equals("https://extto.org/post-detail/8a715c/trb/"),
                "result links to the Prowlarr-defined detail route");
        check(head.note.contains("未测做种状态"), "result note does not claim live seed verification");

        check(source.search("ubuntu", 2).isEmpty(), "out-of-range page returns empty");
        final int[] flaky = new int[] { 0 };
        ExtToSource retried = new ExtToSource(url -> {
            if (flaky[0]++ == 0) throw new IOException("transient timeout");
            return fixture(fixtures, "json-ubuntu-page1.json").getBytes(StandardCharsets.UTF_8);
        });
        check(retried.search("ubuntu", 1).size() == 41 && flaky[0] == 2,
                "one transient page error is retried before surfacing a failure");
        ExtToSource persistent = new ExtToSource(url -> { throw new IOException("persistent timeout"); });
        try {
            persistent.search("ubuntu", 1);
            throw new AssertionError("persistent failure accepted");
        } catch (IOException expected) {
            check(true, "persistent page error still fails after one retry");
        }
        source.search("ubuntu / 数", 1);
        check(requests.get(requests.size() - 1).equals(
                "https://extto.org/get-posts/order:-a:keywords:ubuntu%20%2F%20%E6%95%B0/?format=json&page=1"),
                "slashes and Chinese stay encoded inside the path segment");
        List<SearchCore.Result> linux = source.search("linux", 25);
        check(linux.size() == 50, "last full page with null links.next still yields results");

        String wrapped = "<html><body><pre>" + fixture(fixtures, "json-ubuntu-page1.json") + "</pre></body></html>";
        ExtToSource relayed = new ExtToSource(url -> wrapped.getBytes(StandardCharsets.UTF_8));
        check(relayed.search("ubuntu", 1).size() == 41, "relay-wrapped JSON parses the same 41 results");

        ExtToSource broken = new ExtToSource(url -> "<html>no json</html>".getBytes(StandardCharsets.UTF_8));
        try {
            broken.search("ubuntu", 1);
            throw new AssertionError("non-JSON response accepted");
        } catch (IOException expected) {
            check(true, "non-JSON response is a source error");
        }
        ExtToSource invalid = new ExtToSource(url ->
                ("{\"links\":{\"next\":null},\"count\":1,\"total\":1,\"results\":[{\"h\":\"bad\",\"n\":\"x\"}]}")
                .getBytes(StandardCharsets.UTF_8));
        try {
            invalid.search("ubuntu", 1);
            throw new AssertionError("response without valid BTIH accepted");
        } catch (IOException expected) {
            check(true, "non-empty response without valid BTIH is a source error");
        }
        String emptyQueryError = "";
        try { source.search("   ", 1); } catch (IllegalArgumentException expected) { emptyQueryError = expected.getMessage(); }
        check(emptyQueryError.contains("搜索词"), "empty query is rejected before any request");
    }
}

