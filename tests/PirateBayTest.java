package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class PirateBayTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("piratebay");
        byte[] positive = Files.readAllBytes(fixtures.resolve("page1.json"));
        byte[] empty = Files.readAllBytes(fixtures.resolve("empty.json"));
        List<String> requests = new ArrayList<>();
        PirateBaySource source = new PirateBaySource(url -> {
            requests.add(url);
            return url.contains("q=Big%20Buck%20Bunny&cat=") ? positive : empty;
        });
        check(source.enabledByDefault(), "verified public source is enabled by default");

        List<SearchCore.Result> rows = source.search("Big Buck Bunny", 1);
        check(rows.size() == 22, "all 22 real API result hashes parse");
        check(requests.size() == 1
                && requests.get(0).equals("https://apibay.org/q.php?q=Big%20Buck%20Bunny&cat="),
            "search uses one documented public API request");
        SearchCore.Result first = rows.get(0);
        check(first.title.equals("Big.Buck.Bunny.BDRip.XviD-MEDiC"),
            "title is retained without invented metadata");
        check(first.key.equals("urn:btih:c39fe3eefbdb62da9c27eb6398ff4a7d2e26e7ab"),
            "API infohash becomes the normalized BTIH identity");
        check(first.sizeBytes == 183567938L, "byte size is parsed exactly");
        check(first.seeders == 0, "zero seeders is retained instead of treated as unknown");
        check(first.dateMs == 1264712003000L, "Unix added time is converted to epoch milliseconds");
        check(first.page.equals("https://thepiratebay.org/description.php?id=5316077"),
            "numeric API id forms a safe public detail URL");
        check(first.magnet.contains("xt=urn:btih:c39fe3eefbdb62da9c27eb6398ff4a7d2e26e7ab")
                && first.magnet.contains("dn=Big.Buck.Bunny.BDRip.XviD-MEDiC"),
            "magnet is generated only from the returned title and infohash");

        check(source.search("no such result", 1).isEmpty(), "documented id=0 empty response is recognized");
        check(requests.get(1).contains("q=no%20such%20result&cat="),
            "empty query is encoded without parameter injection");
        List<String> partyRequests = new ArrayList<>();
        PirateBaySource paged = new PirateBaySource(url -> {
            partyRequests.add(url);
            if (url.startsWith("https://tpb.party/search/")) return Files.readAllBytes(fixtures.resolve("party-page2.html"));
            return positive;
        });
        List<SearchCore.Result> second = paged.search("ubuntu", 2);
        check(partyRequests.size() == 1
                && partyRequests.get(0).equals("https://tpb.party/search/ubuntu/2/99/0"),
            "page two uses the public HTML mirror's numbered route");
        check(second.size() == 30 && second.get(0).note.contains("tpb.party"),
            "HTML mirror yields 30 real magnets with an honest source note");
        check(second.get(0).sizeBytes > 0 && second.get(0).seeders >= 0
                && second.get(0).page.startsWith("https://tpb.party/torrent/"),
            "mirror row carries size, seeders and a public detail URL");
        List<String> recoveredRequests = new ArrayList<>();
        PirateBaySource recovered = new PirateBaySource(url -> {
            recoveredRequests.add(url);
            if (url.startsWith("https://apibay.org/")) throw new IOException("apibay timeout");
            return Files.readAllBytes(fixtures.resolve("party-page1.html"));
        });
        List<SearchCore.Result> recoveredRows = recovered.search("ubuntu", 1);
        check(recoveredRows.size() == 30 && recoveredRequests.size() == 2
                && recoveredRequests.get(1).equals("https://tpb.party/search/ubuntu/1/99/0"),
            "failed JSON API falls back to the public HTML mirror on page one");
        PirateBaySource unrelated = new PirateBaySource(url -> {
            if (url.startsWith("https://apibay.org/")) throw new IOException("apibay timeout");
            return Files.readAllBytes(fixtures.resolve("party-unrelated.html"));
        });
        try {
            unrelated.search("zzzznotarealterm", 1);
            throw new AssertionError("unrelated popular rows accepted");
        } catch (IOException expected) {
            check(true, "mirror popular rows for an unknown term are rejected");
        }

        source.search("x & cat=500", 1);
        check(requests.get(requests.size() - 1).contains("q=x%20%26%20cat%3D500&cat="),
            "reserved query characters cannot alter API parameters");
        source.search("非 ASCII", 1);
        check(requests.get(requests.size() - 1).contains("q=%E9%9D%9E%20ASCII&cat="),
            "Unicode query is UTF-8 encoded");

        for (String malformed : new String[] {
            "{}",
            "[{\"id\":\"1\",\"name\":\"bad\",\"info_hash\":\"abc\"}]",
            "[] trailing",
        }) {
            try {
                new PirateBaySource(url -> malformed.getBytes(StandardCharsets.UTF_8)).search("x", 1);
                throw new AssertionError("malformed response accepted");
            } catch (IOException expected) {
                check(true, "malformed response remains a source error");
            }
        }
    }
}
