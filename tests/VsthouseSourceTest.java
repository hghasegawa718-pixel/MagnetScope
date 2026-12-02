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

public final class VsthouseSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path folder, String name) {
        try { return Files.readAllBytes(folder.resolve(name)); } catch (IOException e) { throw new RuntimeException(e); }
    }
    private static byte[] syntheticDetail(int index) {
        return ("<html><a title='Скачать: synthetic' href='/torrent/synthetic-" + index + ".torrent'></a></html>")
            .getBytes(StandardCharsets.UTF_8);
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
        Path fixtures = Path.of(args[0]).resolve("vsthouse");
        List<String> urls = Collections.synchronizedList(new ArrayList<>());
        VsthouseSource source = new VsthouseSource(url -> {
            urls.add(url);
            if (url.contains("q=drummer&t=0&p=2")) return read(fixtures, "page2.html");
            if (url.contains("q=drummer")) return read(fixtures, "page1.html");
            if (url.contains("_ld/193/19347_Toontrack-Super.torrent")) return read(fixtures, "torrent.bin");
            if (url.contains("/load/0-0-0-19347-20")) return read(fixtures, "torrent.bin");
            if (url.contains("/torrent/synthetic-")) return syntheticTorrent("synthetic-" + url.hashCode());
            if (url.contains("/load/0-0-0-")) return syntheticTorrent("synthetic-download-" + url.hashCode());
            if (url.contains("21-1-0-19347")) return read(fixtures, "detail.html");
            if (url.contains("/load/")) {
                String number = url.replaceAll(".*-(\\d+)$", "$1");
                try { return syntheticDetail(Integer.parseInt(number)); }
                catch (NumberFormatException ignored) { }
            }
            throw new IOException("unexpected " + url);
        });
        check(source.id().equals("vsthouse") && source.label().equals("VSTHouse")
            && source.enabledByDefault() && source.supportsPagination(),
            "VSTHouse identity, default enable and pagination contract");
        check(VsthouseSource.searchUrl("drummer", 2).contains("p=2;md=load"),
            "page two uses the published uCoz page parameter");

        List<SearchCore.Result> first = source.search("drummer", 1);
        List<SearchCore.Result> second = source.search("drummer", 2);
        check(first.size() >= 5 && second.size() >= 5, "archived pages each yield 8 bounded real rows");
        Set<String> keys = new HashSet<>();
        for (SearchCore.Result row : first) keys.add(row.key);
        boolean disjoint = true;
        for (SearchCore.Result row : second) disjoint &= !keys.contains(row.key);
        check(disjoint, "page 1 and page 2 publish disjoint BTIH sets");
        SearchCore.Result head = first.get(0);
        check(head.key.equals("urn:btih:f3d69f42b57c315ab2596f3d4bfc3dd2fcce4b81"),
            "publisher torrent metadata produces the real BTIH");
        check(head.title.contains("Toontrack") && head.dateMs > 0 && head.sizeBytes > 0,
            "published title, date and size survive");
        check(head.torrentUrl != null && head.torrentUrl.contains("/load/0-0-0-19347-20"),
            "publisher .torrent direct link is preserved");
        check(head.fileNames.size() > 0, "torrent file list feeds file-type filtering");

        List<String> batchUrls = new ArrayList<String>();
        VsthouseSource batchSource = new VsthouseSource(
            url -> read(fixtures, "page1.html"), null,
            batch -> {
                batchUrls.addAll(batch);
                List<byte[]> bodies = new ArrayList<byte[]>();
                for (String url : batch) bodies.add(syntheticTorrent("batch-" + url.hashCode()));
                return bodies;
            });
        List<SearchCore.Result> batchRows = batchSource.search("drummer", 1);
        check(batchRows.size() >= 5 && batchUrls.size() >= 5,
            "binary bridge batch yields five VSTHouse rows in one call");
        check(batchRows.get(0).torrentUrl != null && batchRows.get(0).key.startsWith("urn:btih:"),
            "binary bridge batch keeps the publisher torrent direct link and BTIH");

        VsthouseSource.PageInfo last = VsthouseSource.parse(
            "<html><table class='eBlock'><tr><td><div class='eTitle'><a href='https://vsthouse.ru/load/x'>last</a></div></td></tr></table></html>",
            "https://vsthouse.ru/search/?q=x");
        check(last.rows.size() == 1 && last.maxPage == 1, "no next-page link ends pagination rows=" + last.rows.size() + " max=" + last.maxPage);
    }
}




