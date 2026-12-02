package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class PluginTorrentSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path folder, String name) {
        try { return Files.readAllBytes(folder.resolve(name)); } catch (IOException e) { throw new RuntimeException(e); }
    }
    private static byte[] syntheticDetail(String url) {
        String hash = Integer.toHexString(url.hashCode());
        while (hash.length() < 8) hash = "0" + hash;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 5; i++) b.append(hash);
        return ("<html><a href='magnet:?xt=urn:btih:" + b + "&dn=synthetic'></a></html>")
            .getBytes(StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("plugintorrent");
        List<String> urls = Collections.synchronizedList(new ArrayList<>());
        PluginTorrentSource source = new PluginTorrentSource(url -> {
            urls.add(url);
            if (url.contains("/page/3/")) return read(fixtures, "page3.html");
            if (url.contains("/page/2/")) return read(fixtures, "page2.html");
            if (url.contains("/?s=serum")) return read(fixtures, "page1.html");
            if (url.contains("tunecraft-sounds-future-chill-hop")) return read(fixtures, "detail-page1.html");
            if (url.contains("skifonix-sounds-future-vox")) return read(fixtures, "detail-page2.html");
            if (url.contains("cr2-records-future-bounce")) return read(fixtures, "detail-page3.html");
            if (url.startsWith("https://plugintorrent.com/")) return syntheticDetail(url);
            throw new IOException("unexpected " + url);
        });
        check(source.id().equals("plugintorrent") && source.label().equals("Plugintorrent")
            && source.enabledByDefault() && source.supportsPagination(),
            "Plugintorrent identity, default enable and pagination contract");
        check(PluginTorrentSource.searchUrl("serum", 1).contains("/?s=serum"),
            "first page uses the WordPress search path");
        check(PluginTorrentSource.searchUrl("serum", 2).contains("/page/2/"),
            "later pages use the published WordPress page path");

        List<SearchCore.Result> first = source.search("serum", 1);
        List<SearchCore.Result> second = source.search("serum", 2);
        List<SearchCore.Result> third = source.search("serum", 3);
        check(first.size() >= 6 && second.size() >= 6 && third.size() >= 6,
            "three archived pages each yield 6 bounded real posts");
        Set<String> keys = new HashSet<>();
        for (SearchCore.Result row : first) keys.add(row.key);
        boolean disjoint = true;
        for (SearchCore.Result row : second) disjoint &= !keys.contains(row.key);
        for (SearchCore.Result row : third) disjoint &= !keys.contains(row.key);
        check(disjoint, "page 1/2/3 BTIH sets are disjoint");
        check(first.get(0).key.equals("urn:btih:63969c0dc92be50e8dbd75adf3b303e2dc80a1c0"),
            "page 1 head keeps the published BTIH");
        check(second.get(0).key.equals("urn:btih:9a5a30107dcee9cd263e6c945534a0700abc63ea"),
            "page 2 head keeps the published BTIH");
        check(third.get(0).key.equals("urn:btih:21facf8eed8c6f38bcfec0df6f958278d36db5f5"),
            "page 3 head keeps the published BTIH");
        check(!first.get(0).title.startsWith("Permalink to") && first.get(0).title.contains("Tunecraft")
            && first.get(0).dateMs > 0, "published title is cleaned and date survives");
        check(urls.stream().anyMatch(u -> u.contains("/page/2/")), "page request reaches page two");

        String rest = PluginTorrentSource.restUrl("ubuntu", 1);
        check(rest.contains("/wp-json/wp/v2/posts?search=ubuntu")
            && rest.contains("per_page=30") && rest.contains("_fields=id,link,title,content.rendered,date"),
            "REST contract uses one paginated posts request with bounded fields");
        List<String> restUrls = new ArrayList<>();
        PluginTorrentSource restSource = new PluginTorrentSource(url -> {
            restUrls.add(url);
            if (url.startsWith(rest)) return read(fixtures, "rest-ubuntu.json");
            throw new IOException("REST path should need no detail request: " + url);
        });
        List<SearchCore.Result> jsonRows = restSource.search("ubuntu", 1);
        Set<String> jsonKeys = new HashSet<>();
        for (SearchCore.Result row : jsonRows) jsonKeys.add(row.key);
        check(jsonRows.size() == 30 && jsonKeys.size() == 30 && restUrls.size() == 1,
            "one archived REST response yields 30 unique BTIH without detail fetches");
        check(jsonRows.get(0).title.contains("Aberrant DSP") && jsonRows.get(0).dateMs > 0
            && jsonRows.get(0).magnet.startsWith("magnet:?xt=urn:btih:"),
            "REST row keeps decoded title, publication date and full magnet");

        PluginTorrentSource.PageInfo last = PluginTorrentSource.parse(
            "<html><article><h2 class='entry-title'><a href='https://plugintorrent.com/last/' title='last'></a></h2></article></html>",
            "https://plugintorrent.com/");
        check(last.rows.size() == 1 && last.maxPage == 1,
            "a page without an older-posts link ends pagination");
    }
}
