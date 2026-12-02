package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

public final class DmhySourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("dmhy");
        List<String> requests = new ArrayList<>();
        DmhySource source = new DmhySource(url -> {
            requests.add(url);
            if (url.contains("keyword=zzqqxx")) return Files.readAllBytes(fixtures.resolve("empty.xml"));
            if (url.contains("keyword=one%20piece")) return Files.readAllBytes(fixtures.resolve("onepiece.xml"));
            return Files.readAllBytes(fixtures.resolve("ubuntu.xml"));
        });

        List<SearchCore.Result> rows = source.search("ubuntu", 1);
        check(requests.size() == 1, "one RSS request per query");
        check(requests.get(0).equals("https://share.dmhy.org/topics/rss/rss.xml?keyword=ubuntu"), "public RSS endpoint");
        check(rows.size() == 2, "two real Ubuntu enclosures parsed");
        check(rows.get(0).magnet.startsWith("magnet:?xt=urn:btih:"), "magnet from enclosure");
        check(rows.get(0).page.startsWith("https://share.dmhy.org/topics/view/"), "detail link upgraded to https");
        check(rows.get(0).dateMs > 0, "RFC822 pubDate parsed");
        check(rows.get(0).note.contains("DMHY"), "source note preserved");
        check(rows.stream().allMatch(r -> r.key.matches("(?i)urn:btih:[a-f0-9]{40}")), "base32 enclosure hash normalizes to 40-hex identity");

        check(source.search("zzqqxx-nonexistent-20261119", 1).isEmpty(), "valid empty RSS yields no rows");
        int before = requests.size();
        check(source.search("ubuntu", 2).isEmpty(), "second page is empty");
        check(requests.size() == before, "second page makes no request");
        check(!source.supportsPagination(), "RSS source declares no pagination");

        List<SearchCore.Result> anime = source.search("one piece", 1);
        check(requests.get(requests.size() - 1).contains("keyword=one%20piece"), "space encoded as %20");
        check(anime.size() == 4, "four real anime items parsed from saved response");
        check(anime.stream().map(r -> r.key).distinct().count() == 4, "four distinct info hashes");

        DmhySource longSource = new DmhySource(url -> {
            check(url.contains("keyword=long-trackers"), "long tracker fixture request");
            return Files.readAllBytes(fixtures.resolve("long-trackers.xml"));
        });
        List<SearchCore.Result> longRows = longSource.search("long-trackers", 1);
        check(longRows.size() == 1, "RSS item with repeated trackers is accepted");
        check(longRows.get(0).magnet.length() < 4096, "magnet is compacted below the client limit");
        check(longRows.get(0).magnet.contains("&tr="), "real publisher trackers are retained");
        check(longRows.get(0).key.matches("(?i)urn:btih:[a-f0-9]{40}"), "long tracker item keeps the publisher hash");

        try {
            new DmhySource(url -> "<html>blocked</html>".getBytes(StandardCharsets.UTF_8)).search("x", 1);
            throw new AssertionError("non-RSS response accepted");
        } catch (IOException expected) {
            check(true, "non-RSS response remains a source error");
        }
    }
}
