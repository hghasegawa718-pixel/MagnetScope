package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public final class ByrutorSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path folder, String name) {
        try { return Files.readAllBytes(folder.resolve(name)); } catch (IOException e) { throw new RuntimeException(e); }
    }
    private static byte[] syntheticDetail(int id) {
        return ("<html><a class='itemdown_games' href='https://byrutgame.org/index.php?do=download&id=" + id + "'>"
            + "<span class='itemdown_size'>1.2 GB</span></a>"
            + "<a class='itemdown_magnet' href='https://byrutgame.org/index.php?do=download&id=" + id + "&magnet=1'></a></html>")
            .getBytes(StandardCharsets.UTF_8);
    }
    private static String syntheticMagnet(int id) {
        String hash = Integer.toHexString(id);
        while (hash.length() < 8) hash = "0" + hash;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 5; i++) b.append(hash);
        return "magnet:?xt=urn:btih:" + b + "&dn=synthetic";
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("byrutor");
        ByrutorSource source = new ByrutorSource((url, headers) -> {
            if (url.contains("action=suggest")) return read(fixtures, "suggest.json");
            if (url.contains("14439-the-sims-4.html")) return read(fixtures, "detail.html");
            if (url.contains("/index.php?do=download&id=")) {
                String number = url.replaceAll(".*id=(\\d+).*", "$1");
                return syntheticDetail(Integer.parseInt(number));
            }
            if (url.matches("https://byrutgame\\.org/\\d+-.*")) {
                String number = url.replaceAll("https://byrutgame\\.org/(\\d+)-.*", "$1");
                return syntheticDetail(Integer.parseInt(number));
            }
            throw new IOException("unexpected " + url);
        }, (url, headers) -> {
            if (url.contains("id=216352&magnet=1")) {
                return new String(read(fixtures, "magnet-location.txt"), StandardCharsets.UTF_8);
            }
            String number = url.replaceAll(".*id=(\\d+).*", "$1");
            return syntheticMagnet(Integer.parseInt(number));
        });
        check(source.id().equals("byrutor") && source.label().equals("Byrutor")
            && source.enabledByDefault() && !source.supportsPagination(),
            "Byrutor identity, default enable and single-page contract");
        check(ByrutorSource.magnetUrl(216352).endsWith("id=216352&magnet=1"),
            "magnet endpoint template carries the record id");

        List<SearchCore.Result> rows = source.search("the sims", 1);
        check(rows.size() >= 5, "archived suggestion JSON yields real rows");
        SearchCore.Result sims4 = null;
        for (SearchCore.Result row : rows) if (row.key.equals("urn:btih:1c47477f0f01c1ef1cff539b45c9eb94cf5ae7dd")) sims4 = row;
        check(sims4 != null, "browser-captured BTIH survives the adapter");
        check(sims4.title.equals("The Sims 4") && sims4.sizeBytes > 0,
            "published title and size survive title=" + sims4.title + " size=" + sims4.sizeBytes + " note=" + sims4.note);
        check(sims4.torrentUrl != null && sims4.torrentUrl.contains("do=download&id=216352"),
            "publisher torrent download link is preserved");
        check(source.search("the sims", 2).isEmpty(), "page beyond one stays empty");
        ByrutorSource empty = new ByrutorSource(
            (url, headers) -> "{\"items\":[],\"total\":0,\"capped\":false}".getBytes(StandardCharsets.UTF_8),
            (url, headers) -> { throw new AssertionError("no detail request for an empty page"); });
        check(empty.search("ubuntu", 1).isEmpty(), "explicit zero-total response is a valid empty page");
    }
}
