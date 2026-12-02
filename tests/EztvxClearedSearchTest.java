package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public final class EztvxClearedSearchTest {
    private static void check(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
        System.out.println("PASS " + detail);
    }
    public static void main(String[] args) throws Exception {
        String html = new String(Files.readAllBytes(Path.of(args[0], "eztvx", "south-park-cleared.html")), StandardCharsets.UTF_8);
        Map<String, SearchCore.Result> rows = EztvxSource.searchPage(html, "https://eztv.wf/search/south-park");
        System.out.println("ROWS " + rows.size());
        check(rows.size() >= 20, "cleared EZTV search page yields real BTIH rows");
        boolean magnets = rows.values().stream().allMatch(r -> r.magnet.contains("xt=urn:btih:"));
        check(magnets, "every cleared-page row carries the site BTIH");
        boolean provenance = rows.values().stream().allMatch(r -> r.page.startsWith("https://eztv.wf/"));
        check(provenance, "cleared-page rows keep EZTV provenance");
        check(rows.values().stream().map(r -> r.key).distinct().count() == rows.size(),
            "cleared-page rows are unique by BTIH");
    }
}
