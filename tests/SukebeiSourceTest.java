package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class SukebeiSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("sukebei");
        List<String> requests = new ArrayList<>();
        SukebeiSource source = new SukebeiSource(url -> {
            requests.add(url);
            return Files.readAllBytes(fixtures.resolve(
                url.contains("q=anime") ? "anime.xml" : "empty.xml"));
        });
        check(source.id().equals("sukebei") && source.label().contains("成人") && !source.enabledByDefault()
            && !source.supportsPagination(), "Sukebei identity, adult label, default-off and RSS pagination contract");
        List<SearchCore.Result> rows = source.search("anime", 1);
        check(rows.size() == 75, "live Sukebei RSS fixture parsed 75 BTIH rows: " + rows.size());
        check(rows.get(0).key.startsWith("urn:btih:") && rows.get(0).sources.contains(source.label()),
            "rows carry BTIH identity and the distinct Sukebei source label");
        check(requests.get(0).equals("https://sukebei.nyaa.si/?page=rss&q=anime"), "one public RSS request");
        check(source.search("nonexistentzzz1234567890", 1).isEmpty(), "explicit empty RSS stays empty");
        check(source.search("anime", 2).isEmpty() && requests.size() == 2, "RSS does not claim numbered pages");
        source.search("ubuntu & 数", 1);
        check(requests.get(requests.size() - 1).equals(
                "https://sukebei.nyaa.si/?page=rss&q=ubuntu%20%26%20%E6%95%B0"), "query is encoded");
        try {
            new SukebeiSource(url -> "<html>not rss</html>".getBytes(StandardCharsets.UTF_8)).search("anime", 1);
            throw new AssertionError("malformed RSS accepted");
        } catch (IOException expected) {
            check(true, "malformed RSS rejected");
        }
    }
}