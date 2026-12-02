package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

public final class JacRedSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("jacred");
        List<String> requests = new ArrayList<>();
        JacRedSource source = new JacRedSource(url -> {
            requests.add(url);
            if (url.endsWith("search=debian")) return Files.readAllBytes(fixtures.resolve("debian.json"));
            if (url.endsWith("search=linux")) return Files.readAllBytes(fixtures.resolve("linux.json"));
            if (url.endsWith("search=magnet")) return Files.readAllBytes(fixtures.resolve("magnet.json"));
            return Files.readAllBytes(fixtures.resolve("ubuntu-empty.json"));
        });
        List<SearchCore.Result> debian = source.search("debian", 1);
        List<SearchCore.Result> linux = source.search("linux", 1);
        List<SearchCore.Result> magnet = source.search("magnet", 1);
        check(requests.get(0).equals("https://api.jacred.su/api/v1.0/torrents?search=debian")
            && requests.get(1).equals("https://api.jacred.su/api/v1.0/torrents?search=linux")
            && requests.get(2).equals("https://api.jacred.su/api/v1.0/torrents?search=magnet"),
            "official native API route is used for every keyword");
        check(debian.size() == 25 && linux.size() == 3 && magnet.size() == 26,
            "three real response fixtures yield 25/3/26 normalized BTIH");
        List<String> debianKeys = debian.stream().map(r -> r.key).collect(Collectors.toList());
        List<String> linuxKeys = linux.stream().map(r -> r.key).collect(Collectors.toList());
        List<String> magnetKeys = magnet.stream().map(r -> r.key).collect(Collectors.toList());
        check(Collections.disjoint(debianKeys, linuxKeys)
            && Collections.disjoint(debianKeys, magnetKeys)
            && Collections.disjoint(linuxKeys, magnetKeys),
            "keyword changes produce disjoint real BTIH sets");
        SearchCore.Result head = debian.get(0);
        check(head.key.equals("urn:btih:0d29fbbe270f8e0c1af555d37caefdf477ec8772"),
            "uppercase published BTIH normalizes to the shared magnet identity");
        check(head.sizeBytes == 935749222 && head.dateMs > 0,
            "size and createTime survive from the API row");
        check(head.page.startsWith("https://") && head.note.contains("rutracker"),
            "original tracker page and tracker identity are retained");
        check(!source.supportsPagination(), "native API has no page parameter and exposes all matches in one call");
        int before = requests.size();
        check(source.search("debian", 1).size() == 25 && requests.size() == before + 1,
            "page 2 is unnecessary because one response already contains all matches");
        check(source.search("ubuntu", 1).isEmpty(), "explicit empty JSON object yields no results");
        source.search("ubuntu & 数", 1);
        check(requests.get(requests.size() - 1).equals(
                "https://api.jacred.su/api/v1.0/torrents?search=ubuntu%20%26%20%E6%95%B0"),
            "query is URL encoded and cannot inject parameters");
        for (String invalid : new String[] {
                "<html>Turnstile</html>",
                "{\"Results\":[],\"jacred\":true}",
                "{\"unexpected\":1}"}) {
            try {
                new JacRedSource(url -> invalid.getBytes(java.nio.charset.StandardCharsets.UTF_8)).search("debian", 1);
                throw new AssertionError("malformed response accepted: " + invalid);
            } catch (IOException expected) {
                check(true, "malformed JacRed response is a source error");
            }
        }
    }
}
