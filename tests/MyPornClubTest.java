package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

public final class MyPornClubTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("mypornclub");
        List<String> requests = Collections.synchronizedList(new ArrayList<>());
        MyPornClubSource source = new MyPornClubSource(url -> {
            requests.add(url);
            if (url.contains("/s/zzqqxxvv") || url.endsWith("/s/jav/2") || url.contains("/s/one-piece-tv"))
                return Files.readAllBytes(fixtures.resolve("s-control.body"));
            if (url.endsWith("/s/jav"))
                return Files.readAllBytes(fixtures.resolve("search-two.html"));
            if (url.contains("fgcAynDw"))
                return Files.readAllBytes(fixtures.resolve("detail2.body"));
            if (url.contains("fgcn6BHZ"))
                return Files.readAllBytes(fixtures.resolve("detail3.body"));
            throw new IOException("unexpected URL " + url);
        });

        List<SearchCore.Result> rows = source.search("jav", 1);
        int[] batchCalls = {0};
        MyPornClubSource batched = new MyPornClubSource(
            url -> { throw new IOException("batch path must not use single fetch"); },
            url -> { throw new IOException("batch path must not use reader"); },
            urls -> {
                batchCalls[0]++;
                List<byte[]> bodies = new ArrayList<>();
                for (String url : urls) {
                    if (url.contains("/s/jav")) bodies.add(Files.readAllBytes(fixtures.resolve("search-two.html")));
                    else if (url.contains("fgcAynDw")) bodies.add(Files.readAllBytes(fixtures.resolve("detail2.body")));
                    else if (url.contains("fgcn6BHZ")) bodies.add(Files.readAllBytes(fixtures.resolve("detail3.body")));
                    else bodies.add("<html>unknown</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                return bodies;
            });
        List<SearchCore.Result> batchRows = batched.search("jav", 1);
        check(batchCalls[0] == 2, "one batch call fetches the search page and one detail batch");
        check(batchRows.size() == 2 && batchRows.stream().map(r -> r.key).distinct().count() == 2,
            "combined batch returns two real publisher magnets");
        check(batchRows.stream().allMatch(r -> r.torrentUrl != null && r.torrentUrl.startsWith("https://ct1.myporn.club/download.php?")),
            "combined batch keeps publisher .torrent direct links");
        check(requests.get(0).equals("https://www.myporn.club/s/jav"),
            "keyword reaches the public MyPornClub route");
        check(rows.size() == 2, "two real detail pages produce two results");
        check(rows.stream().map(r -> r.key).distinct().count() == 2, "results are unique by BTIH");
        SearchCore.Result head = rows.get(0);
        check(head.key.equals("urn:btih:d85f3b6086d67c7e51a55b6de8a7ef70f501fe8b"),
            "first BTIH comes from the publisher magnet and matches the real torrent");
        check(rows.get(1).key.equals("urn:btih:2bc404831e4d7693d06f817f6a9e97e60a13b8af"),
            "second BTIH comes from the second real detail page");
        check(head.torrentUrl.startsWith("https://ct1.myporn.club/download.php?"),
            "publisher .torrent direct link is retained");
        check(head.sizeBytes == 524453870, "magnet xl supplies the file size");
        check(head.seeders >= 0 && !head.fileTypes.isEmpty(),
            "site seeder count and file types feed sorting and filtering");
        check(head.note.contains(".torrent 直链"), "direct link is disclosed in the result note");
        check(requests.size() == 3, "one search request plus one detail request per result");

        String full = new String(Files.readAllBytes(fixtures.resolve("s-jav.body")), "UTF-8");
        MyPornClubSource.PageInfo first = MyPornClubSource.parseSearch(full,
            "https://www.myporn.club/s/Jav", "jav");
        check(first.candidates.size() == 40, "live first page exposes forty distinct rows");
        check(first.hasNext, "live first page reports a next page");
        String second = new String(Files.readAllBytes(fixtures.resolve("s-jav-2.body")), "UTF-8");
        MyPornClubSource.PageInfo page2 = MyPornClubSource.parseSearch(second,
            "https://www.myporn.club/s/Jav/2", "jav");
        check(page2.candidates.size() == 40 && page2.hasNext, "live second page also has forty rows and a next page");
        check(Collections.disjoint(
                first.candidates.stream().map(c -> c.id).collect(Collectors.toSet()),
                page2.candidates.stream().map(c -> c.id).collect(Collectors.toSet())),
            "pages one and two contain different torrents");
        check(!first.candidates.get(0).id.isEmpty() && first.candidates.get(0).seeders >= 0,
            "candidate carries a stable id and site seeder count");

        requests.clear();
        check(source.search("zzqqxxvv", 1).isEmpty(), "control word returns no results");
        check(requests.equals(Collections.singletonList("https://www.myporn.club/s/zzqqxxvv")),
            "empty search does not fetch any detail page");
        source.search("jav", 2);
        check(requests.contains("https://www.myporn.club/s/jav/2"), "page number reaches the public route");

        requests.clear();
        source.search("one piece tv", 1);
        check(requests.get(0).equals("https://www.myporn.club/s/one-piece-tv"),
            "spaces become path-safe hyphens and the keyword is encoded");

        boolean rejected = false;
        try {
            MyPornClubSource.parseDetail("<html>Just a moment...</html>", "https://www.myporn.club/t/x");
        } catch (IOException expected) { rejected = true; }
        check(rejected, "challenge HTML is not mistaken for a detail page");

        List<String> readerUrls = Collections.synchronizedList(new ArrayList<>());
        MyPornClubSource fallback = new MyPornClubSource(
            url -> { throw new IOException("origin blocked"); },
            url -> {
                readerUrls.add(url);
                if (url.contains("myporn.club%2Fs%2Fjav") && !url.contains("%2F2")) return Files.readAllBytes(fixtures.resolve("jina-jav-page1.body"));
                return Files.readAllBytes(fixtures.resolve("jina-detail.body"));
            });
        List<SearchCore.Result> viaReader = fallback.search("jav", 1);
        check(viaReader.size() == 1, "Jina HTML fallback turns the real search body into a result");
        check(readerUrls.get(0).equals(MyPornClubSource.readerUrl("https://www.myporn.club/s/jav")),
            "reader fallback requests the exact public keyword route through r.jinaai.cn");
        check(readerUrls.stream().anyMatch(u -> u.contains("%2Ft%2F")),
            "reader detail URL is requested when the origin detail fails");
        SearchCore.Result readerHead = viaReader.get(0);
        check(readerHead.key.equals("urn:btih:d85f3b6086d67c7e51a55b6de8a7ef70f501fe8b"),
            "reader detail keeps the publisher BTIH");
        check(readerHead.torrentUrl.contains("download.php"), "reader detail keeps the direct torrent link");

        MyPornClubSource.PageInfo jinaFirst = MyPornClubSource.parseSearch(
            new String(Files.readAllBytes(fixtures.resolve("jina-jav-page1.body")), "UTF-8"),
            "https://www.myporn.club/s/jav", "jav");
        MyPornClubSource.PageInfo jinaSecond = MyPornClubSource.parseSearch(
            new String(Files.readAllBytes(fixtures.resolve("jina-jav-page2.body")), "UTF-8"),
            "https://www.myporn.club/s/jav/2", "jav");
        check(jinaFirst.candidates.size() == 40 && jinaFirst.hasNext,
            "reader page 1 retains forty candidates and a next page");
        check(jinaSecond.candidates.size() == 40 && jinaSecond.hasNext,
            "reader page 2 retains forty different candidates and a next page");
        check(Collections.disjoint(
                jinaFirst.candidates.stream().map(c -> c.id).collect(Collectors.toSet()),
                jinaSecond.candidates.stream().map(c -> c.id).collect(Collectors.toSet())),
            "reader pages contain different torrent ids");
        List<String> cappedUrls = Collections.synchronizedList(new ArrayList<>());
        MyPornClubSource capped = new MyPornClubSource(
            url -> { throw new IOException("origin blocked"); },
            url -> {
                cappedUrls.add(url);
                if (url.contains("myporn.club%2Fs%2Fjav"))
                    return Files.readAllBytes(fixtures.resolve("jina-jav-page1.body"));
                return Files.readAllBytes(fixtures.resolve("jina-detail.body"));
            });
        List<SearchCore.Result> cappedRows = capped.search("jav", 1);
        long detailCalls = cappedUrls.stream().filter(u -> u.contains("%2Ft%2F")).count();
        check(detailCalls == 4, "reader fallback resolves four details in parallel (got " + detailCalls + ")");
        check(!cappedRows.isEmpty() && cappedRows.get(0).key.startsWith("urn:btih:"),
            "bounded reader detail pass still returns real BTIH");
        check(cappedRows.get(0).note.contains("前 4 项"), "reader detail budget is disclosed in the result");    }
}

