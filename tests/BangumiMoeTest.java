package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

public final class BangumiMoeTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("bangumimoe");
        List<String> requests = new ArrayList<>();
        BangumiMoeSource source = new BangumiMoeSource(url -> {
            requests.add(url);
            if (url.contains("query=nomatch123456789")) return Files.readAllBytes(fixtures.resolve("empty.json"));
            if (url.contains("p=2")) return Files.readAllBytes(fixtures.resolve("page2.json"));
            return Files.readAllBytes(fixtures.resolve("page1.json"));
        });
        List<SearchCore.Result> first = source.search("1080p", 1);
        List<SearchCore.Result> second = source.search("1080p", 2);
        check(first.size() == 50 && second.size() == 50, "two live Bangumi Moe JSON pages parsed");
        check(requests.get(0).equals("https://bangumi.moe/api/v2/torrent/search?query=1080p&p=1&limit=50")
            && requests.get(1).equals("https://bangumi.moe/api/v2/torrent/search?query=1080p&p=2&limit=50"),
            "one public JSON request per page with site paging parameter");
        check(Collections.disjoint(first.stream().map(r -> r.key).collect(Collectors.toList()),
                second.stream().map(r -> r.key).collect(Collectors.toList())), "pages have distinct BTIH sets");
        SearchCore.Result head = first.get(0);
        String publishedHash = new org.json.JSONObject(new String(Files.readAllBytes(fixtures.resolve("page1.json")), java.nio.charset.StandardCharsets.UTF_8))
                .getJSONArray("torrents").getJSONObject(0).getString("infoHash").toLowerCase();
        check(head.key.equals("urn:btih:" + publishedHash), "published infohash becomes the result key");
        check(head.magnet.startsWith("magnet:?xt=urn:btih:"), "published magnet or a safe synthesized magnet is used");
        org.json.JSONObject firstItem = new org.json.JSONObject(new String(Files.readAllBytes(fixtures.resolve("page1.json")), java.nio.charset.StandardCharsets.UTF_8))
                .getJSONArray("torrents").getJSONObject(0);
        check(head.sizeBytes == SearchCore.parseSize(firstItem.getString("size")) && head.dateMs > 0,
                "site size and publish time feed sorting");
        check(head.page.startsWith("https://bangumi.moe/torrent/")
                && head.page.length() == "https://bangumi.moe/torrent/".length() + 24,
                "result links to the original site record");
        check(source.search("nomatch123456789", 1).isEmpty(), "explicit empty page is accepted");
        source.search("ubuntu & 数", 1);
        check(requests.get(requests.size() - 1).equals(
                "https://bangumi.moe/api/v2/torrent/search?query=ubuntu%20%26%20%E6%95%B0&p=1&limit=50"),
                "query is encoded and cannot inject parameters");
        for (String invalid : new String[] {"<html>blocked</html>", "{\"torrents\":[{\"title\":\"x\"}]}",
                "{\"torrents\":[{\"infoHash\":\"notahash\",\"title\":\"x\"}]}"}) {
            try {
                new BangumiMoeSource(url -> invalid.getBytes(java.nio.charset.StandardCharsets.UTF_8)).search("x", 1);
                throw new AssertionError("invalid feed accepted");
            } catch (IOException expected) {
                check(true, "challenge or unusable row is a source error");
            }
        }
    }
}
