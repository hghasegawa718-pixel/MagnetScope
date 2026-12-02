package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public final class BtsowSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("btsow");
        String page = "<html><head><meta name=\"csrf-token\" content=\"public-token\"></head></html>";
        final List<String> posts = new ArrayList<String>();
        final List<Map<String,String>> usedHeaders = new ArrayList<Map<String,String>>();
        BtsowSource source = new BtsowSource(
            url -> page.getBytes(StandardCharsets.UTF_8),
            (url, body, headers) -> {
                posts.add(url + " " + body);
                usedHeaders.add(headers);
                return Files.readAllBytes(fixtures.resolve(body.endsWith(",2]") ? "page2.json" : "page1.json"));
            });
        List<SearchCore.Result> first = source.search("ubuntu", 1);
        List<SearchCore.Result> second = source.search("ubuntu", 2);
        check(first.size() == 30 && second.size() == 30, "two real Btsow pages parsed");
        Map<String,String> btsowHeaders = BtsowSource.headers("public-token");
        check("https://btsow.live".equals(btsowHeaders.get("Origin"))
            && (btsowHeaders.get("Referer")+"").startsWith("https://btsow.live/")
            && btsowHeaders.get("User-Agent").contains("Edg/")
            && "XMLHttpRequest".equals(btsowHeaders.get("X-Requested-With"))
            && "public-token".equals(btsowHeaders.get("X-CSRF-Token")),
            "Btsow public POST carries the observed browser origin, AJAX and CSRF headers");
        check(usedHeaders.size() == 2 && "public-token".equals(usedHeaders.get(0).get("X-CSRF-Token"))
            && "https://btsow.live/search/ubuntu/".equals(usedHeaders.get(0).get("Referer")),
            "search page publishes the CSRF token used for each POST");
        check(Collections.disjoint(first.stream().map(r -> r.key).collect(Collectors.toList()),
            second.stream().map(r -> r.key).collect(Collectors.toList())), "page two has no overlapping BTIH");
        check(posts.size() == 2 && posts.get(0).contains("{\"search\":\"ubuntu\"},30,1]")
            && posts.get(1).contains("{\"search\":\"ubuntu\"},30,2]"),
            "page maps to the documented numeric page in the JSON POST payload");
        SearchCore.Result row = first.get(0);
        check(row.key.matches("urn:btih:[a-f0-9]{40}") && row.magnet.startsWith("magnet:?xt=urn:btih:"),
            "published hash normalizes to one BTIH magnet");
        check(!row.title.contains("<em>") && !row.title.contains("\u200b"),
            "highlight markup and zero-width characters are stripped from titles");
        check(row.sizeBytes == 6343219200L && row.dateMs > 0 && row.seeders == -1,
            "size and update time are retained, unknown seeders stay unknown");
        check(row.note.contains("未测做种状态"), "source note does not claim measured seeders");

        final String[] malformed = {"<html>challenge</html>", "{\"code\":500,\"data\":[]}"};
        for (String body : malformed) {
            try {
                new BtsowSource(url -> page.getBytes(StandardCharsets.UTF_8),
                    (url, ignored, headers) -> body.getBytes(StandardCharsets.UTF_8)).search("ubuntu", 1);
                throw new AssertionError("malformed response accepted");
            } catch (IOException expected) {
                check(true, "malformed response remains a source error");
            }
        }
    }
}
