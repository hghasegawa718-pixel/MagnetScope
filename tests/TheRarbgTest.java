package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class TheRarbgTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixture = Path.of(args[0]);
        Map<String, byte[]> bodies = new HashMap<>();
        bodies.put("https://therarbg.to/api/v1/search/?q=ubuntu&limit=50&page=1",
            Files.readAllBytes(fixture.resolve("ubuntu.json")));
        bodies.put("https://therarbg.to/api/v1/search/?q=ubuntu&limit=50&page=2",
            Files.readAllBytes(fixture.resolve("ubuntu-page2.json")));
        bodies.put("https://therarbg.to/api/v1/search/?q=zzzqqqxxnonexistent123&limit=50&page=1",
            Files.readAllBytes(fixture.resolve("empty.json")));
        List<String> requests = new ArrayList<>();
        TheRarbgSource source = new TheRarbgSource(url -> {
            requests.add(url);
            byte[] body = bodies.get(url);
            if (body == null) body = bodies.get("https://therarbg.to/api/v1/search/?q=ubuntu&limit=50&page=1");
            return body;
        });

        check(source.enabledByDefault(), "verified public source is enabled by default");
        List<SearchCore.Result> rows = source.search("ubuntu", 1);
        check(rows.size() == 50, "official JSON API returns 50 structured rows");
        check(requests.size() == 1
                && requests.get(0).equals(
                    "https://therarbg.to/api/v1/search/?q=ubuntu&limit=50&page=1"),
            "search uses one documented API request");
        SearchCore.Result first = rows.get(0);
        check(first.title.equals("ubuntu-24.04.1-desktop-amd64.iso"),
            "title is retained from the live response");
        check(first.key.equals("urn:btih:4a3f5e08bcef825718eda30637230585e3330599"),
            "infoHash becomes the normalized BTIH identity");
        check(first.sizeBytes == 6203355136L, "64-bit byte size is parsed exactly");
        check(first.seeders == 53, "site-reported seeders are retained");
        check(first.dateMs == 1776949010000L, "Unix added time is converted to epoch milliseconds");
        check(first.page.equals(
                "https://therarbg.to/post-detail/8a6ee9/ubuntu-24-04-1-desktop-amd64-iso/"),
            "record id and normalized title form a safe detail URL");
        check(first.magnet.contains("tracker.therarbg.to"),
            "published tracker list survives magnet normalization");

        List<SearchCore.Result> page2 = source.search("ubuntu", 2);
        check(page2.size() == 50 && requests.size() == 2, "page 2 is a distinct API request");
        check(page2.stream().noneMatch(row -> row.key.equals(first.key)),
            "page 2 carries different BTIH identities");
        check(source.search("zzzqqqxxnonexistent123", 1).isEmpty(),
            "an intact empty API response means no results");

        source.search("x & y", 1);
        check(requests.get(requests.size() - 1).contains("q=x%20%26%20y&limit=50"),
            "punctuation is encoded as part of the query parameter");
        source.search("非 ASCII", 1);
        check(requests.get(requests.size() - 1).contains("q=%E9%9D%9E%20ASCII&limit=50"),
            "Unicode query is UTF-8 encoded");

        for (String malformed : new String[] {
            "{}",
            "{\"page\":2,\"pages\":1,\"results\":[]}",
            "{\"page\":1,\"pages\":1,\"results\":[{\"name\":\"bad\",\"infoHash\":\"abc\"}]}",
            "[] trailing",
            "Just a moment...",
        }) {
            try {
                new TheRarbgSource(url -> malformed.getBytes(StandardCharsets.UTF_8))
                    .search("x", 1);
                throw new AssertionError("malformed response accepted");
            } catch (IOException expected) {
                check(true, "malformed or challenge response remains a source error");
            }
        }
    }
}