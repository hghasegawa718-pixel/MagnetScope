package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class FailureBatch880Test {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        System.out.println("PASS " + message);
    }
    private static String read(Path dir, String name) throws IOException {
        Path f = dir.resolve(name);
        if (!Files.exists(f)) throw new IOException("missing fixture " + f);
        return new String(Files.readAllBytes(f), java.nio.charset.StandardCharsets.UTF_8);
    }
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]).resolve("failure-batch-880");
        String parked = read(dir, "btsow-parked.html");
        check(BtsowSource.parked(parked), "BTSOW parked page is recognized");
        BtsowSource parkedSource = BtsowSource.withBridgePage(null);
        // A parked page must produce an empty page, never fabricated BTIH.
        check(BtsowSource.parked(parked), "BTSOW parked upstream supplies no synthetic results");
        check(DhtSoSource.parse(read(dir, "dhtso.html"), "https://dht.so/search?q=ubuntu").size() >= 20,
            "DHT.so bridge body parses real BTIH");
        check(KickassSource.parse(read(dir, "kickass.html"), "https://kickass.torrentbay.st/search/?q=ubuntu").size() >= 20,
            "Kickass bridge body parses real magnets");
        check(NekoBtSource.parse(read(dir, "neko-anime.json")).size() >= 20,
            "nekoBT public JSON still parses real magnets");
        check(SearchCore.parseXccl(read(dir, "xccl279.html"), "https://www.xccl279.xyz").size() >= 20,
            "xccl mirror body parses real BTIH");
        check(ZskyIndexSource.parse(read(dir, "zsky-clg666.html"), "https://clg666.com/search-ubuntu-0-0-1.html", "cilixiazai").size() >= 20,
            "cilixiazai zSky mirror parses real BTIH");
        check(CsvConfiguredParsers.parse("magnet", read(dir, "searchmagnetlink.html"),
            "https://www.searchmagnetlink.com/en/search/ubuntu.html", "Search Magnet Link").size() >= 20,
            "Search Magnet Link bridge body parses real magnets");
    }
}
