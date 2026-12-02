package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.regex.*;

public final class AniRenaSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path folder, String name) {
        try { return Files.readAllBytes(folder.resolve(name)); } catch (IOException e) { throw new RuntimeException(e); }
    }
    private static String text(Path folder, String name) {
        return new String(read(folder, name), StandardCharsets.UTF_8);
    }
    private static String hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : digest) out.append(String.format(Locale.ROOT, "%02x", b));
            return out.toString();
        } catch (Exception e) { throw new RuntimeException(e); }
    }
    private static final String READER = "https://r.jinaai.cn/";

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("anirena");
        String rss = text(fixtures, "rss-onepiece.md");
        String rssEmpty = text(fixtures, "rss-empty.md");
        String detail = text(fixtures, "detail-1.md");
        List<String> urls = Collections.synchronizedList(new ArrayList<>());
        AniRenaSource source = new AniRenaSource(url -> {
            urls.add(url);
            if (!url.startsWith(READER)) throw new IOException("origin timeout");
            if (url.contains("www.anirena.com/?q=")) {
                return (url.contains("zzqqxxnomatch9251") ? text(fixtures, "search-empty.html")
                    : text(fixtures, "search-html-p1.html")).getBytes(StandardCharsets.UTF_8);
            }
            if (url.startsWith(READER + "https://www.anirena.com/rss?")) {
                return (url.contains("zzqqxxnomatch9251") ? rssEmpty : rss).getBytes(StandardCharsets.UTF_8);
            }
            Matcher id = Pattern.compile("/torrent/([0-9a-f-]{36})").matcher(url);
            if (!id.find()) throw new IOException("unexpected " + url);
            return detail.replace("f4bd19e2bfcae3f554f5138ccddaedd997c8be3a", hex(id.group(1)).substring(0, 40))
                .getBytes(StandardCharsets.UTF_8);
        });
        check(source.id().equals("anirena") && source.label().equals("AniRena"), "AniRena identity");
        check(source.supportsPagination(), "HTML ?q=&page= contract makes AniRena paginated");
        List<SearchCore.Result> first = source.search("one piece", 1);
        check(first.size() >= 12, "Jina RSS markdown yields a bounded first page");
        check(urls.get(0).equals("https://www.anirena.com/?q=one%20piece&page=1"),
            "first page uses the official HTML search route");
        check(urls.stream().filter(u -> u.startsWith(READER) && u.contains("/torrent/")).count() >= 12,
            "one bounded Reader detail request per candidate row");
        SearchCore.Result head = first.get(0);
        check(head.key.startsWith("urn:btih:") && head.key.length() == 49,
            "detail Info Hash (SHA-1) becomes a normalized BTIH identity");
        check(head.title.length() > 0 && head.magnet.contains("xt=urn:btih:"),
            "RSS title and detail hash form a real magnet");
        check(head.note.contains("AniRena") && head.note.contains("未测做种状态"),
            "note states where the hash came from without claiming a seed check");
        check(AniRenaSource.searchUrl("one piece", 2)
                .equals("https://www.anirena.com/?q=one%20piece&page=2"),
            "page two uses the observed ?q=&page= HTML route");
        check(source.search("zzqqxxnomatch9251", 1).isEmpty(),
            "empty HTML search page stays an empty result");
        source.search("a & b", 1);
        check(urls.contains("https://www.anirena.com/?q=a%20%26%20b&page=1"),
            "query is encoded and cannot inject parameters");

        // The original HTML contract remains supported when the origin is reachable.
        List<String> htmlUrls = Collections.synchronizedList(new ArrayList<>());
        AniRenaSource html = new AniRenaSource(url -> {
            htmlUrls.add(url);
            if (url.contains("zzqqxxnomatch9251")) return read(fixtures, "search-empty.html");
            if (url.contains("www.anirena.com/?q=") || url.contains("rss?q=")) return read(fixtures, "search-p1.html");
            if (url.contains("01a0e4b6-73e3-705f-a463-adbb35038c4b")) return read(fixtures, "detail-2.html");
            if (url.contains("01a1d5e5-2433-7613-bed9-a511803c9846")) return read(fixtures, "detail-1.html");
            Matcher id = Pattern.compile("/torrent/([0-9a-f-]+)").matcher(url);
            if (!id.find()) throw new IOException("unexpected " + url);
            return new String(read(fixtures, "detail-1.html"), StandardCharsets.UTF_8)
                .replace("f4bd19e2bfcae3f554f5138ccddaedd997c8be3a", hex(id.group(1)).substring(0, 40))
                .getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> legacy = html.search("one piece", 1);
        check(legacy.size() >= 12 && htmlUrls.get(0).equals("https://www.anirena.com/?q=one%20piece&page=1"),
            "archived origin HTML rows still parse through the HTML search entry point");
        check(legacy.get(0).key.equals("urn:btih:f4bd19e2bfcae3f554f5138ccddaedd997c8be3a"),
            "archived detail SHA-1 is unchanged");
        check(legacy.get(0).sizeBytes == 400_900_000L && legacy.get(0).seeders == 3,
            "origin HTML keeps site size and seeders for sorting");

        // FlareSolverr renders RSS inside Chrome's XML viewer; the <item> elements remain readable.
        List<String> xmlUrls = Collections.synchronizedList(new ArrayList<>());
        AniRenaSource xml = new AniRenaSource(url -> {
            xmlUrls.add(url);
            if (url.contains("www.anirena.com/?q=") || url.contains("/rss?q=")) return read(fixtures, "rss-solved-xml.xml");
            Matcher id = Pattern.compile("/torrent/([0-9a-f-]{36})").matcher(url);
            if (!id.find()) throw new IOException("unexpected " + url);
            return new String(read(fixtures, "detail-1.html"), StandardCharsets.UTF_8)
                .replace("f4bd19e2bfcae3f554f5138ccddaedd997c8be3a", hex(id.group(1)).substring(0, 40))
                .getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> xmlRows = xml.search("one piece", 1);
        check(xmlRows.size() >= 12, "solved RSS XML viewer yields twelve real rows");
        check(xmlRows.get(0).torrentUrl != null && xmlRows.get(0).torrentUrl.endsWith(".torrent"),
            "RSS enclosure becomes the publisher .torrent direct link");
        check(xmlRows.get(0).dateMs > 0 && xmlRows.get(0).sizeBytes > 0,
            "RSS pubDate and size survive the XML viewer path");

        // Real reader HTML from the current site: both pages carry publisher .torrent links.
        List<String> pageUrls = Collections.synchronizedList(new ArrayList<>());
        AniRenaSource paged = new AniRenaSource(url -> {
            pageUrls.add(url);
            if (url.contains("page=2")) return read(fixtures, "search-html-p2.html");
            if (url.contains("www.anirena.com/?q=")) return read(fixtures, "search-html-p1.html");
            if (url.contains("/rss?q=")) return read(fixtures, "search-html-p1.html");
            Matcher id = Pattern.compile("/torrent/([0-9a-f-]{36})").matcher(url);
            if (!id.find()) throw new IOException("unexpected " + url);
            return new String(read(fixtures, "detail-1.html"), StandardCharsets.UTF_8)
                .replace("f4bd19e2bfcae3f554f5138ccddaedd997c8be3a", hex(id.group(1)).substring(0, 40))
                .getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> htmlPage1 = paged.search("one piece", 1);
        check(htmlPage1.size() >= 12, "current HTML search page yields a bounded first page");
        SearchCore.Result htmlHead = htmlPage1.get(0);
        check(htmlHead.torrentUrl != null && htmlHead.torrentUrl.startsWith("https://")
                && htmlHead.torrentUrl.endsWith(".torrent"),
            "publisher .torrent link is preserved for direct-link priority");
        check(SearchCore.hasDirectTorrent(htmlHead), "direct-link row is recognized by the shared dedup rule");
        List<SearchCore.Result> htmlPage2 = paged.search("one piece", 2);
        check(htmlPage2.size() >= 12 && pageUrls.contains(
                "https://www.anirena.com/?q=one%20piece&page=2"),
            "page two fetches the observed HTML route and yields real rows");
        check(!htmlPage1.get(0).key.equals(htmlPage2.get(0).key),
            "page two has distinct BTIH rows rather than a repeated first page");

        AniRenaSource challenged = new AniRenaSource(url -> {
            if (!url.startsWith(READER)) throw new IOException("origin timeout");
            return "Title: Just a moment...".getBytes(StandardCharsets.UTF_8);
        });
        try { challenged.search("zzqqxxnomatch9251", 1); throw new AssertionError("challenge accepted"); }
        catch (IOException expected) { check(true, "reader challenge page stays an error"); }
        checkBatching(fixtures);
        checkCompact(fixtures);
    }

    private static void checkBatching(Path fixtures) throws Exception {
        // One bridge batch call replaces twelve serial detail requests when a solver is configured.
    List<String> batchUrls = new ArrayList<>();
    List<String> singleUrls = new ArrayList<>();
    AniRenaSource batched = new AniRenaSource(url -> {
        singleUrls.add(url);
        if (url.contains("www.anirena.com/?q=") || url.contains("/rss?q=")) return read(fixtures, "search-html-p1.html");
        throw new IOException("detail must come from batch: " + url);
    }, (AniRenaSource.DetailBatch) urls -> {
        batchUrls.addAll(urls);
        List<byte[]> bodies = new ArrayList<>();
        for (String url : urls) {
            Matcher id = Pattern.compile("/torrent/([0-9a-f-]{36})").matcher(url);
            if (!id.find()) throw new IOException("unexpected batch url " + url);
            bodies.add(new String(read(fixtures, "detail-1.html"), StandardCharsets.UTF_8)
                .replace("f4bd19e2bfcae3f554f5138ccddaedd997c8be3a", hex(id.group(1)).substring(0, 40))
                .getBytes(StandardCharsets.UTF_8));
        }
        return bodies;
    });
    List<SearchCore.Result> batchRows = batched.search("one piece", 1);
    check(batchRows.size() >= 12 && batchUrls.size() >= 12,
        "one batched bridge request resolves all twelve AniRena details");
    check(singleUrls.stream().noneMatch(u -> u.contains("/torrent/")),
        "detail pages are not requested one by one when a batch bridge is available");
    check(batchRows.stream().allMatch(r -> r.key.startsWith("urn:btih:") && r.key.length() == 49),
        "batched details still produce normalized BTIH identities");
}

    private static void checkCompact(Path fixtures) throws Exception {
        List<String> compactUrls = new ArrayList<>();
        AniRenaSource compact = new AniRenaSource(url -> {
            if (url.contains("www.anirena.com/?q=") || url.contains("/rss?q=")) return read(fixtures, "rss-solved-xml.xml");
            throw new IOException("compact mode must not fetch detail bodies: " + url);
        }, (AniRenaSource.CompactBatch) urls -> {
            compactUrls.addAll(urls);
            List<AniRenaSource.CompactDetail> out = new ArrayList<>();
            for (String url : urls) {
                Matcher id = Pattern.compile("/torrent/([0-9a-f-]{36})").matcher(url);
                if (!id.find()) throw new IOException("unexpected url " + url);
                out.add(new AniRenaSource.CompactDetail(hex(id.group(1)).substring(0, 40),
                    "https://www.anirena.com/torrents/" + id.group(1) + ".torrent"));
            }
            return out;
        });
        List<SearchCore.Result> rows = compact.search("one piece", 1);
        check(rows.size() >= 12 && compactUrls.size() >= 12,
            "compact bridge batch yields twelve AniRena results without detail bodies");
        check(rows.stream().allMatch(r -> r.torrentUrl != null && r.torrentUrl.endsWith(".torrent")),
            "compact AniRena metadata keeps publisher .torrent direct links");
    }
}

