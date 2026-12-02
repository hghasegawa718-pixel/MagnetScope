package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

public final class TorrentProject2SourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path folder, String name) {
        try { return Files.readAllBytes(folder.resolve(name)); } catch (IOException e) { throw new RuntimeException(e); }
    }
    private static String syntheticDetail(String url) {
        String hash = Integer.toHexString(url.hashCode());
        while (hash.length() < 8) hash = "0" + hash;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 5; i++) b.append(hash);
        return "<html><span class='download_magnet' title='" + b + " magnet link'></span></html>";
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("torrentproject2");
        List<String> urls = Collections.synchronizedList(new ArrayList<>());
        TorrentProject2Source source = new TorrentProject2Source(url -> {
            urls.add(url);
            if (url.contains("zzzzqqqqnotfound9251")) return read(fixtures, "search-empty.html");
            if (url.contains("p=2")) return read(fixtures, "search-p3.html");
            if (url.contains("p=1")) return read(fixtures, "search-p2.html");
            if (url.contains("t=ubuntu")) return read(fixtures, "search-p1.html");
            if (url.contains("/t3-6300307/")) return read(fixtures, "detail-357b547d.html");
            if (url.contains("/t3-")) return syntheticDetail(url).getBytes(StandardCharsets.UTF_8);
            throw new IOException("unexpected " + url);
        });
        check(source.id().equals("torrentproject2") && source.label().equals("TorrentProject2"),
            "TorrentProject2 identity");

        List<SearchCore.Result> first = source.search("ubuntu", 1);
        List<SearchCore.Result> second = source.search("ubuntu", 2);
        check(first.size() == 20 && second.size() == 20, "two archived real search pages parse");
        check(urls.get(0).equals("https://torrentproject.cc/?t=ubuntu&orderby=latest")
            && urls.get(21).contains("&p=1"), "search keyword and zero-based page reach the request");
        check(Collections.disjoint(
            first.stream().map(r -> r.key).collect(Collectors.toList()),
            second.stream().map(r -> r.key).collect(Collectors.toList())),
            "pages carry distinct BTIH sets");

        SearchCore.Result head = first.get(0);
        check(head.key.equals("urn:btih:357b547d828ab8daa31c032e578e13cb71e2585d"),
            "published detail hash becomes the result identity");
        check(head.title.toUpperCase(Locale.ROOT).contains("UBUNTU SERVER BOOK")
            && head.magnet.contains("&dn="), "real title survives the list page");
        check(head.sizeBytes == 5_900_000L, "site size feeds sorting");
        check(head.seeders == 45, "site seeder count is preserved");
        check(head.dateMs > 0 && head.page.startsWith("https://torrentproject.cc/t3-6300307/"),
            "site date and detail page are preserved");

        String p1 = new String(read(fixtures, "search-p1.html"), StandardCharsets.UTF_8);
        String empty = new String(read(fixtures, "search-empty.html"), StandardCharsets.UTF_8);
        check(TorrentProject2Source.hasNextPage(p1) && !TorrentProject2Source.hasNextPage(empty),
            "full page has next, empty page does not");
        check(source.search("zzzzqqqqnotfound9251", 1).isEmpty(), "empty response stays empty");

        TorrentProject2Source partial = new TorrentProject2Source(url -> {
            if (url.contains("t=ubuntu") && !url.contains("p=")) return read(fixtures, "search-p1.html");
            if (url.contains("/t3-6300307/")) return read(fixtures, "detail-357b547d.html");
            throw new IOException("detail unavailable");
        });
        try {
            partial.search("ubuntu", 1);
            throw new AssertionError("detail failures were silently discarded");
        } catch (ArchiveSource.PartialResults expected) {
            check(expected.results.size() == 1 && expected.getMessage().contains("19 个详情页"),
                "partial detail failures keep successful rows and report the count");
        }

        Map<String, String> jinaDetails = new LinkedHashMap<>();
        String jinaList = new String(read(fixtures, "jina-search.html"), StandardCharsets.UTF_8);
        java.util.regex.Matcher ids = java.util.regex.Pattern.compile("/t3-(\\d+)").matcher(jinaList);
        int detailIndex = 0;
        while (ids.find() && detailIndex < 8) {
            jinaDetails.put(ids.group(1), new String(read(fixtures,
                String.format(Locale.ROOT, "jina-detail-%02d.html", detailIndex)), StandardCharsets.UTF_8));
            detailIndex++;
        }
        List<String> readerUrls = Collections.synchronizedList(new ArrayList<>());
        List<String> readerHeaders = Collections.synchronizedList(new ArrayList<>());
        TorrentProject2Source readerSource = new TorrentProject2Source(
            url -> { throw new IOException("origin unreachable"); },
            (url, headers) -> {
                readerUrls.add(url); readerHeaders.add(headers.toString());
                if (url.startsWith("https://r.jinaai.cn/https://torrentproject.cc/?t=")) return read(fixtures, "jina-search.html");
                java.util.regex.Matcher detail = java.util.regex.Pattern.compile("/t3-(\\d+)").matcher(url);
                if (detail.find() && jinaDetails.containsKey(detail.group(1)))
                    return jinaDetails.get(detail.group(1)).getBytes(StandardCharsets.UTF_8);
                return syntheticDetail(url).getBytes(StandardCharsets.UTF_8);
            });
        List<SearchCore.Result> relayed = readerSource.search("ubuntu", 1);
        check(relayed.size() == 20, "reader HTML list keeps all twenty detail links");
        check(relayed.get(0).key.equals("urn:btih:357b547d828ab8daa31c032e578e13cb71e2585d"),
            "reader detail selector recovers the published BTIH");
        check(readerUrls.get(0).equals("https://r.jinaai.cn/https://torrentproject.cc/?t=ubuntu&orderby=latest"),
            "origin failure falls back to the official reader mirror");
        check(readerHeaders.stream().anyMatch(h -> h.contains("X-Target-Selector=.download_magnet")),
            "detail requests ask for the hash-bearing node");

        List<String> fallbackModes = Collections.synchronizedList(new ArrayList<>());
        TorrentProject2Source plainFallback = new TorrentProject2Source(
            url -> { throw new IOException("origin unreachable"); },
            (url, headers) -> {
                fallbackModes.add(url + " " + headers);
                if (url.startsWith("https://r.jinaai.cn/https://torrentproject.cc/?t=")) return read(fixtures, "jina-search.html");
                if (headers.containsKey("X-Target-Selector")) return new byte[0];
                return syntheticDetail(url).getBytes(StandardCharsets.UTF_8);
            });
        check(plainFallback.search("ubuntu", 1).size() == 20,
            "full reader HTML is used when the targeted node is unavailable");
        check(fallbackModes.stream().anyMatch(h -> h.contains("X-Respond-With=html") && !h.contains("X-Target-Selector")),
            "a second reader request omits the selector");

        try {
            new TorrentProject2Source(url -> "<html>Just a moment...</html>".getBytes(StandardCharsets.UTF_8))
                .search("ubuntu", 1);
            throw new AssertionError("challenge accepted");
        } catch (IOException expected) { check(true, "Cloudflare challenge stays an error"); }

        // Real, freshly captured direct bodies: the published BTIH must survive the shipped parser.
        String realDetail = new String(read(fixtures, "detail-real-direct.html"), StandardCharsets.UTF_8);
        check("357b547d828ab8daa31c032e578e13cb71e2585d".equals(
                TorrentProject2Source.extractHash(realDetail)),
            "fresh real detail page yields the published BTIH");
        TorrentProject2Source realSource = new TorrentProject2Source(url -> {
            if (url.contains("t=ubuntu")) return read(fixtures, "search-real-direct.html");
            if (url.contains("/t3-6300307/")) return read(fixtures, "detail-real-direct.html");
            return syntheticDetail(url).getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> realRows = realSource.search("ubuntu", 1);
        check(realRows.size() == 20, "fresh real direct search page yields twenty rows");
        check(realRows.get(0).key.equals("urn:btih:357b547d828ab8daa31c032e578e13cb71e2585d"),
            "fresh real direct page keeps the published BTIH as identity");

        int[] batchCalls = {0};
        TorrentProject2Source batched = new TorrentProject2Source(null, null, batchUrls -> {
            batchCalls[0]++;
            List<byte[]> bodies = new ArrayList<>();
            for (String url : batchUrls) {
                if (url.contains("t=ubuntu")) bodies.add(read(fixtures, "bridge-search-ubuntu.body"));
                else if (url.contains("t3-6300307/")) bodies.add(read(fixtures, "bridge-detail-0.body"));
                else if (url.contains("t3-6056317/")) bodies.add(read(fixtures, "bridge-detail-1.body"));
                else if (url.contains("t3-6032505/")) bodies.add(read(fixtures, "bridge-detail-2.body"));
                else bodies.add("<html></html>".getBytes(StandardCharsets.UTF_8));
            }
            return bodies;
        }, 1000L, 1000L);
        List<SearchCore.Result> batchRows = batched.search("ubuntu", 1);
        check(batchCalls[0] == 2, "one bridge batch fetches TorrentProject2 search and bounded details");
        check(batchRows.size() == 3, "combined batch publishes three real BTIH from current site pages");
        check(batchRows.get(0).key.equals("urn:btih:357b547d828ab8daa31c032e578e13cb71e2585d")
            && batchRows.get(1).key.equals("urn:btih:d83624d047049a5f65102ff83439e9a03f33fa7a")
            && batchRows.get(2).key.equals("urn:btih:8edaaa1fc05d59056646399bb2e541ac59b2442f"),
            "combined batch keeps the publisher detail hashes");
        check(batchRows.get(0).seeders == 45, "combined batch preserves the list seeder count");

        long slowStart = System.nanoTime();
        TorrentProject2Source slow = new TorrentProject2Source(url -> {
            if (url.contains("t=ubuntu")) return read(fixtures, "search-p1.html");
            if (url.contains("/t3-6300307/")) return read(fixtures, "detail-357b547d.html");
            try { Thread.sleep(700); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            throw new IOException("slow detail");
        }, null, 300L, 1500L);
        try {
            slow.search("ubuntu", 1);
            throw new AssertionError("slow detail pages should become partial results");
        } catch (ArchiveSource.PartialResults expected) {
            long elapsed = (System.nanoTime() - slowStart) / 1_000_000L;
            check(expected.results.size() == 1 && expected.getMessage().contains("19 个详情页"),
                "internal detail deadline keeps the successful BTIH and counts the rest");
            check(expected.getMessage().contains("内部预算") && elapsed < 5000L,
                "internal detail deadline returns before the outer 120s source budget");
        }
    }
}

