package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import org.json.JSONObject;

public final class BitsearchApiTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("bitsearch-api");
        List<String> requests = new ArrayList<>();
        BitsearchApiSource source = new BitsearchApiSource(url -> {
            requests.add(url);
            if (!url.contains("q=ubuntu&")) return Files.readAllBytes(fixtures.resolve("empty.json"));
            return Files.readAllBytes(fixtures.resolve(url.endsWith("page=2") ? "page2.json" : "page1.json"));
        });
        List<SearchCore.Result> first = source.search("ubuntu", 1);
        List<SearchCore.Result> second = source.search("ubuntu", 2);
        check(first.size() == 5 && second.size() == 5, "two real positive API pages parsed");
        check(Collections.disjoint(first.stream().map(row -> row.key).collect(Collectors.toList()),
            second.stream().map(row -> row.key).collect(Collectors.toList())), "page hashes are disjoint");
        check(requests.size() == 2 && requests.get(1).equals("https://bitsearch.eu/api/v1/search?q=ubuntu&limit=20&page=2"),
            "documents one request per page on the official endpoint");
        SearchCore.Result ubuntu = first.get(0);
        JSONObject detail = new JSONObject(Files.readString(fixtures.resolve("detail.json"))).getJSONObject("torrent");
        check(ubuntu.title.equals("ubuntu-19.04-desktop-amd64.iso") && ubuntu.key.equals("urn:btih:d540fc48eb12f2833163eed6421d449dd8f1ce1f"),
            "bit-identical association between API title and normalized BTIH");
        check(ubuntu.key.equals(SearchCore.identity(SearchCore.normalizeMagnet(detail.getString("magnetUri")))),
            "published detail magnet independently confirms the search BTIH");
        check(ubuntu.sizeBytes == 2097152000L && ubuntu.seeders == 28 && ubuntu.dateMs == -1,
            "bytes and seeds retained while the missing publish date stays unknown");

        String missing = "missing + 非 ASCII";
        check(source.search(missing, 1).isEmpty(), "real zero-result API response recognized");
        check(requests.get(2).contains("q=missing%20%2B%20%E9%9D%9E%20ASCII&"), "query cannot inject parameters");
        check(source.search(missing, 2).isEmpty() && requests.size() == 3, "finite API quota preserved after terminal page");
        check(source.search("ubuntu", 1).size() == 5 && requests.size() == 4, "next search starts a fresh pagination session");

        String fixture = Files.readString(fixtures.resolve("page1.json"));
        JSONObject dateCase = new JSONObject(fixture);
        dateCase.getJSONArray("results").getJSONObject(0).put("createdAt", "2024-01-15T10:30:00.123Z");
        BitsearchApiSource dated = new BitsearchApiSource(url -> dateCase.toString().getBytes(StandardCharsets.UTF_8));
        check(dated.search("ubuntu", 1).get(0).dateMs == 1705314600123L, "documented ISO publication date parses in UTC");

        for (String malformed : new String[] {"<html>blocked</html>", "{\"success\":false,\"results\":[]}",
            "{\"success\":true,\"pagination\":{\"page\":1,\"hasNext\":true},\"results\":[]}",
            Files.readString(fixtures.resolve("page2.json"))}) {
            try {
                new BitsearchApiSource(url -> malformed.getBytes(StandardCharsets.UTF_8)).search("ubuntu", 1);
                throw new AssertionError("malformed or wrong-page response accepted");
            } catch (IOException expected) {
                check(true, "malformed or wrong-page response remains a source error");
            }
        }
    }
}
