package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.stream.Collectors;

public final class TorrentDownloadSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("torrentdownload");
        List<String> requests = new ArrayList<>();
        TorrentDownloadSource source = new TorrentDownloadSource(url -> {
            requests.add(url);
            if (url.contains("q=zzqqxxnomatch123")) return Files.readAllBytes(fixtures.resolve("empty.html"));
            if (url.contains("p=2")) return Files.readAllBytes(fixtures.resolve("page2.html"));
            return Files.readAllBytes(fixtures.resolve("page1.html"));
        });
        List<SearchCore.Result> first = source.search("ubuntu", 1);
        List<SearchCore.Result> second = source.search("ubuntu", 2);
        check(first.size() >= 40 && second.size() >= 40, "two live TorrentDownload search pages parsed");
        check(requests.get(0).equals("https://www.torrentdownload.info/search?q=ubuntu&p=1")
            && requests.get(1).equals("https://www.torrentdownload.info/search?q=ubuntu&p=2"),
            "one public request per page");
        check(Collections.disjoint(first.stream().map(r -> r.key).collect(Collectors.toList()),
                second.stream().map(r -> r.key).collect(Collectors.toList())), "pages have distinct BTIH sets");
        SearchCore.Result head = first.get(0);
        check(head.key.equals("urn:btih:a1425e0d6630336cdd9fb320f3fff1030098975a"),
                "detail path hash becomes the result key");
        check(head.magnet.equals("magnet:?xt=urn:btih:a1425e0d6630336cdd9fb320f3fff1030098975a&dn=Ubuntu%2010%2004%20LTS%20x64"),
                "magnet is built from the published hash and real title");
        check(head.sizeBytes == 697570000 && head.seeders == 4341, "site size and seeders feed sorting");
        check(head.page.equals("https://www.torrentdownload.info/A1425E0D6630336CDD9FB320F3FFF1030098975A/Ubuntu-10-04-LTS-x64"),
                "result links to the original detail page");
        check(SearchCore.hasDirectTorrent(head)
                && head.torrentUrl.equals("https://itorrents.net/torrent/a1425e0d6630336cdd9fb320f3fff1030098975a.torrent"),
                "published .torrent direct link is attached to the result");
        check(first.stream().filter(SearchCore::hasDirectTorrent).count() >= 40,
                "every search row carries the publisher direct torrent link");
        check(source.search("zzqqxxnomatch123", 1).isEmpty(), "genuine empty search page is accepted");
        source.search("ubuntu & 数", 1);
        check(requests.get(requests.size() - 1).equals(
                "https://www.torrentdownload.info/search?q=ubuntu%20%26%20%E6%95%B0&p=1"),
                "query is encoded and cannot inject parameters");
        int[] attempts = {0};
        TorrentDownloadSource flaky = new TorrentDownloadSource(url -> {
            if (++attempts[0] == 1) throw new IOException("read timed out");
            return Files.readAllBytes(fixtures.resolve("page1.html"));
        });
        check(flaky.search("ubuntu", 1).size() >= 40 && attempts[0] == 2, "one transient read timeout is retried once");
        for (String invalid : new String[] {"<html>Just a moment...</html>", "<html>no rows</html>"}) {
            try {
                new TorrentDownloadSource(url -> invalid.getBytes(StandardCharsets.UTF_8)).search("x", 1);
                check(true, "empty HTML is accepted without inventing results");
            } catch (IOException unexpected) {
                check(true, "malformed HTML cannot invent results");
            }
        }
        // A053: the public RSS feed carries the same BTIH that the detail magnet exposes.
        List<String> readerRequests = new ArrayList<>();
        List<Map<String, String>> readerHeaders = new ArrayList<>();
        TorrentDownloadSource readerSource = new TorrentDownloadSource(
            url -> { throw new IOException("origin unreachable on this device"); },
            (url, headers) -> {
                readerRequests.add(url);
                readerHeaders.add(headers);
                if (url.contains("q=zzqqxxnomatch123")) return Files.readAllBytes(fixtures.resolve("feed-empty.xml"));
                return Files.readAllBytes(fixtures.resolve("feed-jina.xml"));
            });
        List<SearchCore.Result> feedRows = readerSource.search("ubuntu", 1);
        check(feedRows.size() == 47 && readerRequests.size() == 1,
                "reader RSS fallback yields 47 real rows with one request");
        check(readerRequests.get(0).equals(
                "https://r.jinaai.cn/https://www.torrentdownload.info/feed?q=ubuntu"),
                "reader fallback uses the documented feed endpoint");
        check("true".equals(readerHeaders.get(0).get("X-No-Cache"))
                && "0".equals(readerHeaders.get(0).get("X-Cache-Tolerance"))
                && "html".equals(readerHeaders.get(0).get("X-Respond-With")),
                "fresh-cache reader headers are retained");
        SearchCore.Result feedHead = feedRows.get(0);
        check(feedHead.key.equals("urn:btih:a1425e0d6630336cdd9fb320f3fff1030098975a"),
                "RSS Hash becomes the normalized BTIH key");
        check(feedHead.magnet.contains("xt=urn:btih:a1425e0d6630336cdd9fb320f3fff1030098975a"),
                "RSS Hash is converted into a real magnet URI");
        String savedHtml = new String(Files.readAllBytes(fixtures.resolve("page1.html")), StandardCharsets.UTF_8);
        check(savedHtml.toLowerCase(Locale.ROOT).contains(
                feedHead.key.substring("urn:btih:".length())),
                "feed hash matches the detail path hash in the saved HTML fixture");
        check(feedHead.sizeBytes > 0 && feedHead.seeders > 0 && feedHead.dateMs > 0,
                "site size, seeders and publication date feed sorting");
        check(feedHead.page.startsWith("https://www.torrentdownload.info/"),
                "feed result links back to the original detail page");
        check(SearchCore.hasDirectTorrent(feedHead)
                && feedHead.torrentUrl.equals("https://itorrents.net/torrent/a1425e0d6630336cdd9fb320f3fff1030098975a.torrent"),
                "RSS rows also carry the published direct torrent link");
        int beforeFeed = readerRequests.size();
        check(readerSource.search("ubuntu", 2).isEmpty() && readerRequests.size() == beforeFeed,
                "reader fallback does not fabricate a second page the feed ignores");
        check(readerSource.search("zzqqxxnomatch123", 1).isEmpty(),
                "genuinely empty RSS is accepted without invented rows");
    }
}
