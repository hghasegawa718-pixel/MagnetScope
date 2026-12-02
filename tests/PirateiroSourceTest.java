package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

public final class PirateiroSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]).resolve("pirateiro");
        JSONObject manifest = new JSONObject(Files.readString(dir.resolve("manifest.json")));
        JSONObject searches = manifest.getJSONObject("searches");
        JSONObject details = manifest.getJSONObject("details");
        List<String> requested = Collections.synchronizedList(new ArrayList<>());

        PirateiroSource.Fetcher fetcher = url -> {
            requested.add(url);
            for (String key : searches.keySet()) {
                if (url.equals(searches.getJSONObject(key).getString("url"))) {
                    return Files.readAllBytes(dir.resolve(searches.getJSONObject(key).getString("file")));
                }
            }
            throw new java.io.IOException("unexpected search url " + url);
        };
        PirateiroSource.DetailFetcher detailFetcher = urls -> {
            List<byte[]> pages = new ArrayList<>();
            for (String url : urls) {
                if (!details.has(url)) {
                    // The real source reads up to eight rows; fixtures cover the first three.
                    pages.add(new byte[0]);
                    continue;
                }
                pages.add(Files.readAllBytes(dir.resolve(details.getJSONObject(url).getString("file"))));
            }
            return pages;
        };
        PirateiroSource source = new PirateiroSource(fetcher, detailFetcher);

        List<SearchCore.Result> p1 = source.search("ubuntu", 1);
        List<SearchCore.Result> p2 = source.search("ubuntu", 2);
        List<SearchCore.Result> linux = source.search("linux", 1);
        check(p1.size() == 3 && p2.size() == 3 && linux.size() == 3,
            "three real Pirateiro search fixtures yield three BTIH each");
        String first = searches.getJSONObject("ubuntu-p1").getJSONArray("links").getString(0);
        String expected = details.getJSONObject(first).getJSONArray("hashes").getString(0);
        check(p1.get(0).key.equals("urn:btih:" + expected),
            "first real Pirateiro BTIH survives normalization");
        List<String> a = new ArrayList<>();
        List<String> b = new ArrayList<>();
        for (SearchCore.Result r : p1) a.add(r.key);
        for (SearchCore.Result r : p2) b.add(r.key);
        check(Collections.disjoint(a, b), "page change produces disjoint real BTIH sets");
        check(!p1.get(0).key.equals(linux.get(0).key),
            "keyword change produces a different real BTIH set");
        check(requested.contains("https://pirateiro.io/search?query=ubuntu&page=1")
            && requested.contains("https://pirateiro.io/search?query=linux&page=1"),
            "published query and page parameters are used");
        check(p1.get(0).sourceFileNames.contains(p1.get(0).title),
            "published search title is retained as torrent-name field");
        check(p1.get(0).seeders >= 0 && p1.get(0).note.contains("未测本机做种状态"),
            "site snapshot seeders are kept without claiming a live seed test");
        try {
            source.search("missing-fixture", 1);
            throw new AssertionError("unknown keyword unexpectedly succeeded");
        } catch (java.io.IOException expectedError) {
            check(true, "missing fixture is reported as a source error");
        }
    }
}
