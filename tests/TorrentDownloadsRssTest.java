package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class TorrentDownloadsRssTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixture = Path.of(args[0]).resolve("ubuntu.xml");
        byte[] positive = Files.readAllBytes(fixture);
        List<String> requests = new ArrayList<>();
        TorrentDownloadsRssSource source = new TorrentDownloadsRssSource(url -> {
            requests.add(url);
            return positive;
        });

        check(source.enabledByDefault(), "verified public source is enabled by default");
        List<SearchCore.Result> rows = source.search("ubuntu", 1);
        check(rows.size() == 50, "public search RSS yields 50 structured rows");
        check(requests.size() == 1
                && requests.get(0).equals(
                    "https://www.torrentdownloads.pro/rss.xml?type=search&search=ubuntu"),
            "search uses one documented RSS request");
        SearchCore.Result first = rows.get(0);
        check(first.title.equals("Ubuntu 12 10 Server 64 Bit"),
            "title is retained from the live feed");
        check(first.key.equals("urn:btih:19987310611f0fae3b2c9678601b92967d938aff"),
            "RSS info_hash becomes the normalized BTIH identity");
        check(first.sizeBytes == 24898149L, "64-bit byte size is parsed exactly");
        check(first.seeders == 978, "site-reported seeders are retained");
        check(first.dateMs > 0, "RFC 822 publication date is converted to epoch milliseconds");
        check(first.page.equals("https://www.torrentdownloads.pro/torrent/1656525368/Ubuntu-12-10-Server-64-Bit"),
            "relative detail path is resolved against the observed origin");
        check(first.magnet.contains("dn=Ubuntu%2012%2010%20Server%2064%20Bit"),
            "magnet is built from the published hash and title");

        int before = requests.size();
        check(source.search("ubuntu", 2).isEmpty() && requests.size() == before,
            "the single-page RSS contract does not fabricate a second-page request");
        source.search("x & y", 1);
        check(requests.get(requests.size() - 1).contains("search=x%20%26%20y"),
            "punctuation is encoded as part of the query parameter");
        source.search("非 ASCII", 1);
        check(requests.get(requests.size() - 1).contains("search=%E9%9D%9E%20ASCII"),
            "Unicode query is UTF-8 encoded");

        for (String malformed : new String[] {
            "{}",
            "<html>Just a moment...</html>",
            "<rss><channel><item><title>x</title></item></channel></rss>",
        }) {
            try {
                new TorrentDownloadsRssSource(url -> malformed.getBytes(StandardCharsets.UTF_8))
                    .search("x", 1);
                throw new AssertionError("malformed response accepted");
            } catch (IOException expected) {
                check(true, "malformed or challenge response remains a source error");
            }
        }
    }
}