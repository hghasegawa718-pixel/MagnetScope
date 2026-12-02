package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

public final class BitlordSearchSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("bitlordsearch");
        List<String> urls = new ArrayList<>();
        List<String> posts = new ArrayList<>();
        int[] challenges = {0};
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
            "{\"exp\":2000000000}".getBytes(StandardCharsets.UTF_8));
        String jwt = "eyJhbGciOiJIUzI1NiJ9." + payload + ".sig";
        BitlordSearchSource source = new BitlordSearchSource(() -> {
            challenges[0]++;
            return "turnstile-value";
        }, (url, access) -> {
            urls.add(url);
            if (!jwt.equals(access)) throw new IOException("wrong access token");
            if (url.contains("title=nonexistentzzz")) return Files.readAllBytes(fixtures.resolve("empty.json"));
            return Files.readAllBytes(fixtures.resolve(url.contains("offset=20") ? "anime-p2.json" : "anime-p1.json"));
        }, (url, body) -> {
            posts.add(url + " " + body);
            return ("{\"access\":\"" + jwt + "\"}").getBytes(StandardCharsets.UTF_8);
        });
        check(source.id().equals("bitlordsearch") && source.label().equals("BitlordSearch"), "identity");
        List<SearchCore.Result> first = source.search("anime", 1);
        List<SearchCore.Result> second = source.search("anime", 2);
        check(first.size() == 20 && second.size() == 14, "two live fixtures parsed");
        check(Collections.disjoint(first.stream().map(r -> r.key).collect(Collectors.toList()),
            second.stream().map(r -> r.key).collect(Collectors.toList())), "pages have disjoint BTIH sets");
        check(urls.get(0).equals("https://bls-api.bitlordsearch.com/api/list/?limit=20&offset=0"
            + "&is_verified=true&adult=false&title=anime")
            && urls.get(1).contains("offset=20"), "one documented API request per page with offset pagination");
        check(challenges[0] == 1 && posts.size() == 1, "access token obtained once and reused");
        check(posts.get(0).equals("https://bls-api.bitlordsearch.com/api/token/ "
            + "{\"turnstile_token\":\"turnstile-value\"}"), "turnstile token exchanged at documented endpoint");
        SearchCore.Result head = first.get(0);
        check(head.key.equals("urn:btih:0f71e9b2998702ff04572bd9226aa1aa70e23cd9"), "published infohash becomes BTIH");
        check(head.title.equals("Anime - Full Metal Alchemist (Dublado) Completo"), "fulltext title retained");
        check(head.sizeBytes == 3 && head.seeders == 8 && head.dateMs == 1372896000000L,
            "size, seeds and created_time retained");
        check(head.magnet.contains("tracker.leechers-paradise.org"), "published tracker list preserved");
        check(head.sources.contains("BitlordSearch") && head.note.contains("未测做种状态"),
            "source and honesty note retained");
        check(source.search("nonexistentzzz", 1).isEmpty(), "explicit empty response returns no rows");
        source.search("ubuntu & 数", 1);
        check(urls.get(urls.size() - 1).endsWith("title=ubuntu%20%26%20%E6%95%B0"),
            "query is encoded and cannot inject parameters");
        for (String invalid : new String[] {"<html>blocked</html>", "{}", "[{\"magnet_link\":\"not a magnet\"}]"}) {
            BitlordSearchSource bad = new BitlordSearchSource(() -> "t", (url, access) ->
                invalid.getBytes(StandardCharsets.UTF_8), (url, body) ->
                ("{\"access\":\"" + jwt + "\"}").getBytes(StandardCharsets.UTF_8));
            boolean failed = false;
            try { bad.search("ubuntu", 1); } catch (IOException e) { failed = true; }
            check(failed, "malformed payload rejected: " + invalid.substring(0, Math.min(18, invalid.length())));
        }
        BitlordSearchSource noToken = new BitlordSearchSource(() -> { throw new IOException("no challenge"); },
            (url, access) -> new byte[0], (url, body) -> new byte[0]);
        boolean failed = false;
        try { noToken.search("ubuntu", 1); } catch (IOException e) { failed = e.getMessage().contains("no challenge"); }
        check(failed, "challenge failure is surfaced");
    }
}




