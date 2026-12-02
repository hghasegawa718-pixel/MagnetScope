package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class TokyoToshokanSourceTest {
    private static void check(boolean b, String d) { if (!b) throw new AssertionError(d); System.out.println("PASS " + d); }
    private static byte[] read(Path f, String name) throws IOException { return Files.readAllBytes(f.resolve(name)); }

    public static void main(String[] args) throws Exception {
        Path fixture = Path.of(args[0]).resolve("tokyotosho");
        check(TokyoToshokanSource.searchUrl("ubuntu", 1).equals(
            "https://tokyo-tosho.net/search.php?terms=ubuntu&cat=0"),
            "keyword search uses the published terms/cat contract");
        List<String> urls = new ArrayList<>();
        TokyoToshokanSource source = new TokyoToshokanSource(url -> {
            urls.add(url);
            if (url.contains("terms=ubuntu")) return read(fixture, "ubuntu.html");
            if (url.contains("terms=zzzznotarealterm")) return read(fixture, "no-results.html");
            throw new IOException("unexpected " + url);
        });
        List<SearchCore.Result> rows = source.search("ubuntu", 1);
        check(rows.size() == 13, "the real keyword page yields thirteen Base32 BTIH rows");
        check(urls.size() == 1, "one keyword page needs one direct request");
        SearchCore.Result head = rows.get(0);
        check(head.key.equals("urn:btih:05eed4a48b52e40fd48a729c3797c7d25ad5fe55"),
            "published Base32 BTIH becomes the dedup identity");
        check(head.title.equals("[Audio-4U] J-CORE 13 (flac)"), "real torrent title is preserved");
        check(head.torrentUrl != null && head.torrentUrl.startsWith("https://")
            && head.torrentUrl.endsWith(".torrent"), "publisher .torrent link is available for direct download");
        check(head.sizeBytes > 0 && head.dateMs > 0, "site size and UTC date feed sorting");
        check(head.seeders >= 0, "site seeder count is preserved");
        check(source.search("zzzznotarealterm", 1).isEmpty(), "a genuine zero-hit page stays empty");
    }
}
