package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class NnmclubSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path folder, String name) {
        try { return Files.readAllBytes(folder.resolve(name)); } catch (IOException e) { throw new RuntimeException(e); }
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("nnmclub");
        NnmclubSource source = new NnmclubSource(url -> {
            if (url.contains("start=50")) return read(fixtures, "page2.html");
            if (url.contains("tracker.php?nm=")) return read(fixtures, "page1.html");
            if (url.contains("viewtopic.php?t=134581")) return read(fixtures, "detail-134581.html");
            if (url.contains("viewtopic.php?t=1891599")) return read(fixtures, "detail-1891599.html");
            if (url.contains("viewtopic.php?t=1706984")) return read(fixtures, "detail-1706984.html");
            if (url.contains("viewtopic.php?t=1706983")) return read(fixtures, "detail-1706983.html");
            if (url.contains("download.php?id=")) {
                for (String id : new String[]{"133304", "1433127", "1313437", "1313436"}) {
                    if (url.contains("download.php?id=" + id)) return read(fixtures, "torrent-" + id + ".bin");
                }
            }
            throw new IOException("unexpected " + url);
        });
        check(source.id().equals("nnmclub") && source.label().equals("NoNameClub")
            && source.enabledByDefault() && source.supportsPagination(),
            "NoNameClub identity, default enable and pagination contract");
        check(NnmclubSource.searchUrl("ubuntu", 2).contains("&start=50"),
            "page two uses the published offset start=50");

        List<SearchCore.Result> first = source.search("ubuntu", 1);
        List<SearchCore.Result> second = source.search("ubuntu", 2);
        check(first.size() == 2 && second.size() == 2, "archived pages each yield two real rows");
        Set<String> keys = new HashSet<>();
        for (SearchCore.Result row : first) keys.add(row.key);
        boolean disjoint = true;
        for (SearchCore.Result row : second) disjoint &= !keys.contains(row.key);
        check(disjoint, "page 1 and page 2 publish disjoint BTIH sets");
        SearchCore.Result head = first.get(0);
        check(head.key.equals("urn:btih:4e4961a19180c3c082d29f357cd6c22606e9cd20"),
            "detail-page magnet produces the real BTIH");
        check(head.title.contains("Ubuntu") && head.sizeBytes > 0 && head.seeders >= 0 && head.dateMs > 0,
            "published title, size, seeders and date survive");
        check(head.torrentUrl != null && head.torrentUrl.endsWith("/forum/download.php?id=133304"),
            "publisher .torrent direct link is preserved");
        check(head.note.contains("详情磁链"), "source note identifies the published magnet contract");
        check(first.get(1).key.equals("urn:btih:df1f5ca98deb5f6821453edc6e9357c1f0be40aa"),
            "a second real row hashes independently");
        check(second.get(0).key.equals("urn:btih:657ba7f1172ae8eea47c2bee0f45cba15603efef"),
            "page two first row hashes independently");

        NnmclubSource sourceWithFallback = new NnmclubSource(url -> {
            if (url.contains("tracker.php?nm=")) return read(fixtures, "page1.html");
            if (url.contains("viewtopic.php?t=134581"))
                return "<html>no published magnet</html>".getBytes(StandardCharsets.UTF_8);
            if (url.contains("download.php?id=133304")) return read(fixtures, "torrent-133304.bin");
            if (url.contains("viewtopic.php?t=1891599")) return read(fixtures, "detail-1891599.html");
            throw new IOException("unexpected " + url);
        });
        List<SearchCore.Result> fallback = sourceWithFallback.search("ubuntu", 1);
        check(fallback.size() == 2 && fallback.get(0).key.equals(head.key)
            && fallback.get(0).note.contains(".torrent"),
            "missing detail magnet falls back to the publisher's real .torrent");
    }
}
