package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

public final class PornXLabTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("pornxlab");
        List<String> requests = Collections.synchronizedList(new ArrayList<>());
        PornXLabSource source = new PornXLabSource(url -> {
            requests.add(url);
            if (url.contains("search=zzqqxxvv") || url.contains("page=2")) return Files.readAllBytes(fixtures.resolve("empty.html"));
            if (url.contains("/s.php?search=")) return Files.readAllBytes(fixtures.resolve("search.html"));
            int at = url.lastIndexOf('.');
            String id = url.substring(url.lastIndexOf('.', at - 1) + 1, at);
            Path torrent = fixtures.resolve("pornxlab-" + id + ".torrent");
            if (!Files.isRegularFile(torrent)) throw new IOException("unexpected URL " + url);
            return Files.readAllBytes(torrent);
        });
        List<SearchCore.Result> rows = source.search("matrix", 1);
        check(rows.size() == 11, "eleven real PornXLab torrents publish valid BTIH");
        check(requests.get(0).equals("https://www.pornxlab.com/s.php?search=matrix"),
            "search term reaches the public search route");
        check(rows.stream().map(r -> r.key).distinct().count() == 11, "results are unique by BTIH");
        SearchCore.Result head = rows.get(0);
        check(head.key.equals("urn:btih:f439b132689fcf77f11b553088d1a03f3d42519f"),
            "first parsed BTIH comes from the first published torrent");
        check(head.torrentUrl.equals("https://dl.pornxlab.com/bt/[pornxlab.com].3127527.torrent"),
            "publisher's .torrent direct link is retained for preferred display");
        check(head.magnet.startsWith("magnet:?xt=urn:btih:f439b132689fcf77f11b553088d1a03f3d42519f&dn="),
            "magnet uses the verified BTIH");
        check(head.title.contains("The Matrix") && head.page.contains("valentina-nappi-the-25556.html"),
            "title and details come from the search page, not the bare torrent name");
        check(head.privateTorrent && head.note.contains("私有种子") && head.note.contains(".torrent 直链"),
            "private torrents warn about the magnet and keep the direct link");
        check(head.sizeBytes == 3602512649L, "torrent size feeds the size sort");
        check(!head.fileTypes.isEmpty(), "torrent file list feeds the file-type filter");
        check(rows.stream().anyMatch(r -> !r.privateTorrent && r.sizeBytes == 271702002L),
            "public torrents in the same result set remain available");
        check(requests.size() == 12, "one search request plus one direct request per candidate");

        requests.clear();
        check(source.search("zzqqxxvv", 1).isEmpty(), "control word returns no candidates");
        check(requests.equals(Collections.singletonList("https://www.pornxlab.com/s.php?search=zzqqxxvv")),
            "empty search does not fetch any torrent");
        check(source.search("matrix", 2).isEmpty(), "second page has no candidates for this term");
        check(requests.get(requests.size() - 1).equals("https://www.pornxlab.com/s.php?search=matrix&page=2"),
            "page parameter reaches the public search route");

        requests.clear();
        source.search("航海王 & 数", 1);
        check(requests.get(0).equals("https://www.pornxlab.com/s.php?search=%E8%88%AA%E6%B5%B7%E7%8E%8B%20%26%20%E6%95%B0"),
            "query is encoded so separators cannot inject parameters");
        check(requests.size() == 1, "unmatched query fetches no torrents");

        byte[] withNul = Files.readAllBytes(fixtures.resolve("pornxlab-1254277.torrent"));
        byte[] trimmed = PornXLabSource.trimTrailingNul(withNul);
        check(trimmed.length == withNul.length - 1 && trimmed[trimmed.length - 1] != 0,
            "trailing publisher NUL is trimmed before bencode parsing");
        SearchCore.Result fromTrimmed = PornXLabSource.parseTorrent(trimmed, "https://example.invalid/x.torrent");
        check(fromTrimmed != null && fromTrimmed.key.equals("urn:btih:6f8293bf68e032ed5ddc515db12714f6172874ce"),
            "trimmed torrent yields the published BTIH");
        check(PornXLabSource.parseTorrent("<html>Just a moment...</html>".getBytes("UTF-8"), "x") == null,
            "challenge HTML is not mistaken for a torrent");

        PornXLabSource partial = new PornXLabSource(url -> {
            if (url.contains("/s.php?")) return Files.readAllBytes(fixtures.resolve("search.html"));
            if (url.contains("3127527.torrent")) throw new IOException("temporary 503");
            String name = url.substring(url.lastIndexOf('.', url.lastIndexOf('.') - 1) + 1, url.lastIndexOf('.'));
            return Files.readAllBytes(fixtures.resolve("pornxlab-" + name + ".torrent"));
        });
        List<SearchCore.Result> kept = partial.search("matrix", 1);
        check(kept.size() == 10 && kept.stream().allMatch(r -> r.note.contains("1 项种子元数据读取失败")),
            "one failed direct link keeps the other verified torrents and records the gap");
    }
}
