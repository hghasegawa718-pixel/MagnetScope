package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

public final class TorrentsCsvTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("torrents-csv");
        List<String> requests = new ArrayList<>();
        TorrentsCsvSource source = new TorrentsCsvSource(url -> {
            requests.add(url);
            if (url.endsWith("&after=774785")) return Files.readAllBytes(fixtures.resolve("ubuntu-2.json"));
            if (url.endsWith("&q=ubuntu")) return Files.readAllBytes(fixtures.resolve("ubuntu-1.json"));
            if (url.endsWith("&q=sintel")) return Files.readAllBytes(fixtures.resolve("sintel-1.json"));
            return Files.readAllBytes(fixtures.resolve("empty.json"));
        });
        List<SearchCore.Result> first = source.search("ubuntu", 1);
        List<SearchCore.Result> second = source.search("ubuntu", 2);
        check(first.size() == 25 && second.size() == 15, "two live Ubuntu response fixtures parsed");
        check(requests.size() == 2 && requests.get(1).endsWith("&after=774785"), "page two uses returned cursor once");
        check(Collections.disjoint(first.stream().map(r -> r.key).collect(Collectors.toList()),
                second.stream().map(r -> r.key).collect(Collectors.toList())), "pages have disjoint BTIH sets");

        SearchCore.Result sintel = source.search("sintel", 1).get(0);
        check(sintel.title.equals("Sintel") && sintel.key.equals("urn:btih:08ada5a7a6183aae1e09d831df6748d566095a10"),
                "public Sintel result uses the published hash");
        check(sintel.sizeBytes == 129302391 && sintel.seeders == 192 && sintel.dateMs == 1682871531000L,
                "sorting fields preserve bytes, snapshot seeder count, and milliseconds");
        check(source.search("missing & non-ASCII 数", 1).isEmpty(), "explicit empty response returns no results");
        check(requests.get(requests.size() - 1).endsWith("&q=missing%20%26%20non-ASCII%20%E6%95%B0"),
                "encoded search cannot add query parameters");
        int count = requests.size();
        check(source.search("missing & non-ASCII 数", 2).isEmpty() && requests.size() == count,
                "terminal page avoids another request");

        for (String invalid : new String[] {"<html>blocked</html>", "{\"torrents\":[],\"next\":\"garbage\"}"}) {
            try {
                new TorrentsCsvSource(url -> invalid.getBytes(StandardCharsets.UTF_8)).search("sintel", 1);
                throw new AssertionError("malformed response accepted");
            } catch (IOException expected) {
                check(true, "malformed response is a source error");
            }
        }
    }
}
