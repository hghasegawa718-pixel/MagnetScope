package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class BigfangroupSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path folder, String name) {
        try { return Files.readAllBytes(folder.resolve(name)); } catch (IOException e) { throw new RuntimeException(e); }
    }
    private static byte[] syntheticDetail(int id) {
        String hash = String.format(java.util.Locale.ROOT, "%040x", id);
        return ("<html><td>" + hash + "</td><a class='x' href='/download.php?id=" + id
            + "'>torrent</a></html>").getBytes(StandardCharsets.UTF_8);
    }
    private static byte[] syntheticTorrent(String name) {
        StringBuilder info = new StringBuilder();
        info.append("d4:name").append(name.length()).append(':').append(name)
            .append("6:lengthi123456e12:piece lengthi16384e6:pieces20:");
        for (int i = 0; i < 20; i++) info.append((char) 0);
        info.append('e');
        return ("d4:info" + info + "e").getBytes(StandardCharsets.ISO_8859_1);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("bigfangroup");
        BigfangroupSource source = new BigfangroupSource(url -> {
            if (url.contains("browse.php?ajax=1")) return read(fixtures, "search.html");
            if (url.contains("details.php?id=168675")) return read(fixtures, "detail.html");
            if (url.contains("download.php?id=168675")) return read(fixtures, "torrent.bin");
            if (url.contains("details.php?id=")) {
                String id = url.replaceAll(".*id=(\\d+).*", "$1");
                return syntheticDetail(Integer.parseInt(id));
            }
            if (url.contains("download.php?id=")) {
                String id = url.replaceAll(".*id=(\\d+).*", "$1");
                return syntheticTorrent("synthetic-" + id);
            }
            throw new IOException("unexpected " + url);
        }, true);
        check(source.id().equals("bigfangroup") && source.label().equals("BigFANGroup")
            && source.enabledByDefault() && !source.supportsPagination(),
            "BigFANGroup identity, default enable and single-page contract");

        List<SearchCore.Result> rows = source.search("ubuntu", 1);
        check(rows.size() >= 2, "archived search page yields real rows");
        SearchCore.Result head = null;
        for (SearchCore.Result row : rows) if (row.key.equals("urn:btih:905fcc484cdee685107b44632951ca95126ee5fb")) head = row;
        check(head != null, "publisher torrent metadata produces the real BTIH");
        check(head.title.contains("Ubuntu") && head.sizeBytes > 0 && head.fileNames.size() > 0,
            "published title, size and file list survive title=" + head.title + " size=" + head.sizeBytes + " files=" + head.fileNames.size());
        check(head.torrentUrl != null && head.torrentUrl.contains("/download.php?id=168675"),
            "publisher .torrent direct link is preserved");
        check(source.search("ubuntu", 2).isEmpty(), "page beyond one stays empty");
    }
}
