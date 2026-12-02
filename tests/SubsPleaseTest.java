package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class SubsPleaseTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("subsplease");
        String positive = new String(Files.readAllBytes(fixtures.resolve("page1.json")), StandardCharsets.UTF_8);
        String empty = new String(Files.readAllBytes(fixtures.resolve("empty.json")), StandardCharsets.UTF_8);
        List<String> requests = new ArrayList<>();
        SubsPleaseSource source = new SubsPleaseSource(url -> {
            requests.add(url);
            return (url.contains("s=frieren") ? positive : empty).getBytes(StandardCharsets.UTF_8);
        });
        check(source.enabledByDefault(), "SubsPlease is enabled by default");
        check(!source.supportsPagination(), "one documented API response carries the whole result set");
        List<SearchCore.Result> rows = source.search("frieren", 1);
        check(rows.size() == 90, "all 90 real public downloads parse");
        check(requests.size() == 1 && requests.get(0).equals(
            "https://subsplease.org/api/?f=search&s=frieren&tz=UTC"),
            "exactly one documented API request per keyword");
        SearchCore.Result first = rows.get(0);
        check(first.key.equals("urn:btih:aad3bb9916796597945bb46a85ea82240a705b41"),
            "base32 BTIH is normalized to the same identity as hex BTIH");
        check(first.magnet.contains("xt=urn:btih:aad3bb9916796597945bb46a85ea82240a705b41"),
            "returned magnet is normalized");
        check(first.title.contains("Sousou no Frieren S2") && first.title.contains("480p"),
            "show, episode and resolution are retained in the title");
        check(first.sizeBytes == 3895551825L, "xl byte size parsed exactly");
        check(first.dateMs == 1780074335000L, "published time converted to epoch milliseconds");
        check(source.search("zzqqxxvv", 1).isEmpty(), "documented empty JSON array is recognized");
        check(requests.get(1).contains("s=zzqqxxvv"), "new query reaches a new request");
        int before = requests.size();
        check(source.search("frieren", 2).isEmpty() && requests.size() == before,
            "page beyond the single API response performs no request");
        source.search("a & b", 1);
        check(requests.get(requests.size() - 1).contains("s=a%20%26%20b"),
            "reserved characters cannot alter API parameters");
        check(new SubsPleaseSource(url -> "{}".getBytes(StandardCharsets.UTF_8)).search("x", 1).isEmpty(),
            "empty JSON object is recognized as an empty result set");
        for (String bad : new String[]{"{\"items\":[{\"downloads\":[]}]}", "not json"}) {
            try { new SubsPleaseSource(url -> bad.getBytes(StandardCharsets.UTF_8)).search("x", 1);
                throw new AssertionError("malformed accepted: " + bad); }
            catch (IOException expected) { check(true, "malformed response stays an error"); }
        }
    }
}
