package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.json.JSONObject;

public final class GGBasesSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("ggbases");
        List<String> requests = new ArrayList<>();
        Map<String, String> hashes = new HashMap<>();
        JSONObject manifest = new JSONObject(Files.readString(fixtures.resolve("manifest.json")));
        for (String query : new String[] {"RPG", "SLG"}) {
            for (Object item : manifest.getJSONArray(query)) {
                JSONObject row = (JSONObject) item;
                hashes.put(row.getString("id"), row.getString("hash"));
            }
        }
        GGBasesSource source = new GGBasesSource(url -> {
            requests.add(url);
            if (url.contains("title=RPG")) return Files.readAllBytes(fixtures.resolve("search-RPG.html"));
            if (url.contains("title=SLG")) return Files.readAllBytes(fixtures.resolve("search-SLG.html"));
            return Files.readAllBytes(fixtures.resolve("search-RPG.html"));
        }, hashes::get);
        List<SearchCore.Result> rpg = source.search("RPG", 1);
        List<SearchCore.Result> slg = source.search("SLG", 1);
        check(rpg.size() >= 4 && slg.size() >= 4, "two real search fixtures yield 4 normalized BTIH each");
        check(requests.get(0).equals("https://www.ggbases.com/search.so?qq=t&p=0&title=RPG")
            && requests.get(1).equals("https://www.ggbases.com/search.so?qq=t&p=0&title=SLG"),
            "published search.so route is used for both keywords");
        List<String> rpgKeys = rpg.stream().map(r -> r.key).collect(Collectors.toList());
        List<String> slgKeys = slg.stream().map(r -> r.key).collect(Collectors.toList());
        check(Collections.disjoint(rpgKeys, slgKeys), "keyword changes produce disjoint real BTIH sets");
        check(rpg.get(0).key.equals("urn:btih:f481645fc5c8a94ce6cb30244e35cd0103f97514"),
            "first RPG BTIH from the site JSON survives normalization");
        check(rpg.get(0).title.contains("Shadowfall") && rpg.get(0).sizeBytes > 0 && rpg.get(0).dateMs > 0,
            "published title, size and date survive from the result row");
        check("https://www.ggbases.com/down.so?id=131334".equals(rpg.get(0).torrentUrl),
            "publisher .torrent direct link is retained and preferred");
        source.search("RPG", 2);
        check(requests.get(requests.size() - 1).equals("https://www.ggbases.com/search.so?qq=t&p=1&title=RPG"),
            "p=0 based pagination maps app page 2 to site p=1");
        source.search("ubuntu & 数", 1);
        check(requests.get(requests.size() - 1).equals(
                "https://www.ggbases.com/search.so?qq=t&p=0&title=ubuntu%20%26%20%E6%95%B0"),
            "query is URL encoded and cannot inject parameters");
        GGBasesSource bridged = new GGBasesSource(null, null,
            url -> {
                check(url.startsWith("http://10.0.2.2:8298/?title="), "bridge URL carries the keyword");
                return Files.readAllBytes(fixtures.resolve("bridge-RPG.json"));
            }, "http://10.0.2.2:8298/");
        List<SearchCore.Result> bridgedRows = bridged.search("RPG", 1);
        check(bridgedRows.size() >= 8 && bridgedRows.get(0).key.equals(
                "urn:btih:f481645fc5c8a94ce6cb30244e35cd0103f97514"),
            "bridge returns the same real BTIH for eight rows");
        check(bridgedRows.get(0).torrentUrl.equals("https://www.ggbases.com/down.so?id=131334"),
            "bridge rows retain the publisher .torrent direct link");
        try {
            new GGBasesSource(url -> "<html>unrelated</html>".getBytes(StandardCharsets.UTF_8), hashes::get).search("RPG", 1);
            throw new AssertionError("malformed page accepted");
        } catch (java.io.IOException expected) {
            check(true, "malformed search page is a source error");
        }
    }
}
