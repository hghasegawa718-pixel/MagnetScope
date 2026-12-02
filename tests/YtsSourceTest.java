package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class YtsSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("yts");
        String positive = new String(Files.readAllBytes(fixtures.resolve("page1.json")), StandardCharsets.UTF_8);
        String empty = new String(Files.readAllBytes(fixtures.resolve("empty.json")), StandardCharsets.UTF_8);
        List<String> requests = new ArrayList<>();
        YtsSource source = new YtsSource(url -> {
            requests.add(url);
            return (url.contains("query_term=avengers") ? positive : empty).getBytes(StandardCharsets.UTF_8);
        });
        check(source.enabledByDefault(), "YTS is enabled by default");
        List<SearchCore.Result> rows = source.search("avengers", 1);
        check(rows.size() == 13, "all 13 real torrent hashes parse");
        check(requests.size() == 1 && requests.get(0).equals(
            "https://movies-api.accel.li/api/v2/list_movies.json?query_term=avengers&limit=50&page=1&sort_by=date_added"),
            "one documented API request per page");
        SearchCore.Result first = rows.get(0);
        check(first.key.equals("urn:btih:bb36fca157b406a8c3bf70718478e94ce24ab6ac"), "API hash becomes normalized BTIH");
        check(first.title.contains("The Avenger") && first.title.contains("720p"), "title and quality are retained");
        check(first.sizeBytes == 775988183L, "byte size parsed exactly");
        check(first.seeders == 16, "seeders parsed exactly");
        check(first.dateMs == 1790188257000L, "upload time converted to epoch milliseconds");
        check(first.magnet.contains("xt=urn:btih:bb36fca157b406a8c3bf70718478e94ce24ab6ac"), "magnet from returned hash");
        check(source.search("ubuntu", 1).isEmpty(), "documented empty response is recognized");
        check(requests.get(1).contains("query_term=ubuntu"), "query is UTF-8 URL encoded");
        source.search("a & b", 1);
        check(requests.get(2).contains("query_term=a%20%26%20b"), "reserved characters cannot alter API parameters");
        for (String bad : new String[]{"{}", "{\"status\":\"error\"}", "not json"}) {
            try { new YtsSource(url -> bad.getBytes(StandardCharsets.UTF_8)).search("x", 1);
                throw new AssertionError("malformed accepted"); }
            catch (IOException expected) { check(true, "malformed response stays an error"); }
        }
    }
}
