package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class TorlockSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixture = Path.of(args[0]);
        Map<String, byte[]> bodies = new HashMap<>();
        bodies.put("https://www.torlock.com/torznab/api?t=search&q=ubuntu&limit=100&offset=0",
            Files.readAllBytes(fixture.resolve("ubuntu.xml")));
        bodies.put("https://www.torlock.com/torznab/api?t=search&q=ubuntu&limit=100&offset=100",
            Files.readAllBytes(fixture.resolve("ubuntu-page2.xml")));
        bodies.put("https://www.torlock.com/torznab/api?t=search&q=ubuntu&limit=100&offset=1000",
            Files.readAllBytes(fixture.resolve("empty.xml")));
        List<String> requests = new ArrayList<>();
        TorlockSource source = new TorlockSource(url -> {
            requests.add(url);
            byte[] body = bodies.get(url);
            if (body == null) body = bodies.get("https://www.torlock.com/torznab/api?t=search&q=ubuntu&limit=100&offset=0");
            return body;
        });

        String bridged = new String(Files.readAllBytes(fixture.resolve("bridge-ubuntu.body")), StandardCharsets.UTF_8);
        List<SearchCore.Result> bridgedRows = TorlockSource.parse(TorlockSource.unwrapPre(bridged),
            "https://www.torlock.com/torznab/api?t=search&q=ubuntu&limit=100&offset=0");
        check(bridgedRows.size() == 100, "browser-bridge pre-wrapped Torznab body yields 100 rows");
        check(source.enabledByDefault(), "verified public source is enabled by default");
        List<SearchCore.Result> rows = source.search("ubuntu", 1);
        check(rows.size() == 100, "Torznab API returns 100 structured rows");
        check(requests.size() == 1
                && requests.get(0).equals(
                    "https://www.torlock.com/torznab/api?t=search&q=ubuntu&limit=100&offset=0"),
            "search uses one documented key-free Torznab request");
        SearchCore.Result first = rows.get(0);
        check(first.title.equals("[ WebToolTip.com ] Udemy - Ubuntu Linux Users, Groups and Permissions - Complete Guide"),
            "title is retained from the live feed");
        check(first.key.equals("urn:btih:a6baddd076ee717935156c385ce9da3e7f48a1f7"),
            "torznab infohash becomes the normalized BTIH identity");
        check(first.sizeBytes == 1141536878L, "64-bit byte size is parsed exactly");
        check(first.seeders == 35, "site-reported seeders are retained");
        check(first.dateMs > 0, "RFC 822 publication date is converted to epoch milliseconds");
        check(first.page.startsWith("https://www.torlock.com/torrent/68379709/"),
            "detail URL is taken from the feed");
        check(first.magnet.contains("dn=%5B%20WebToolTip.com"),
            "published magnet preserves the feed display name");

        List<SearchCore.Result> page2 = source.search("ubuntu", 2);
        check(page2.size() == 100 && requests.size() == 2, "page 2 uses a distinct offset");
        check(page2.stream().noneMatch(row -> row.key.equals(first.key)),
            "page 2 carries different BTIH identities");
        check(source.search("ubuntu", 11).isEmpty(), "an exhausted offset returns no rows");

        source.search("x & y", 1);
        check(requests.get(requests.size() - 1).contains("q=x%20%26%20y&limit=100"),
            "punctuation is encoded as part of the query parameter");
        source.search("非 ASCII", 1);
        check(requests.get(requests.size() - 1).contains("q=%E9%9D%9E%20ASCII&limit=100"),
            "Unicode query is UTF-8 encoded");

        for (String malformed : new String[] {
            "{}",
            "<html>Just a moment...</html>",
            "<rss><channel><item><title>x</title></item></channel></rss>",
        }) {
            try {
                new TorlockSource(url -> malformed.getBytes(StandardCharsets.UTF_8))
                    .search("x", 1);
                throw new AssertionError("malformed response accepted");
            } catch (IOException expected) {
                check(true, "malformed or challenge response remains a source error");
            }
        }
    }
}