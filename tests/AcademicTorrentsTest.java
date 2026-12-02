package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class AcademicTorrentsTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        byte[] sample = Files.readAllBytes(Path.of(args[0]).resolve("academic-torrents.xml"));
        AtomicInteger requests = new AtomicInteger();
        AtomicLong time = new AtomicLong();
        AcademicTorrentsSource source = new AcademicTorrentsSource(url -> {
            requests.incrementAndGet();
            if (!url.equals("https://academictorrents.com/database.xml")) throw new AssertionError(url);
            return sample;
        }, time::get);

        List<SearchCore.Result> crossref = source.search("CROSSREF", 1);
        SearchCore.Result first = crossref.get(0);
        check(first.title.equals("Crossref Event Data Archive"), "actual catalog title matches case-insensitive query");
        check(first.key.equals("urn:btih:16396475b640d8487a6b723eada8a440fb33d3ce"), "published BTIH is preserved");
        check(first.sizeBytes == 107590238836L && first.dateMs == -1 && first.seeders == -1,
                "catalog payload bytes are retained and unavailable metadata stays unknown");

        List<SearchCore.Result> page1 = source.search("dataset", 1);
        List<SearchCore.Result> page2 = source.search("dataset", 2);
        Set<String> seen = new HashSet<>();
        for (SearchCore.Result result : page1) seen.add(result.key);
        check(page1.size() == 25 && page2.size() >= 14 && page2.stream().noneMatch(row -> seen.contains(row.key)),
                "local pages use distinct keys from real catalog entries");
        check(source.search("magnet_scope_missing_7e803e9a", 1).isEmpty() && requests.get() == 1,
                "no match and second page have no extra network requests");
        time.set(TimeUnit.DAYS.toNanos(1));
        source.search("Crossref", 1);
        check(requests.get() == 2, "nightly catalog cache expires in one day");

        verifyRejected("<html><p>Denied</p></html>".getBytes(StandardCharsets.UTF_8));
        verifyRejected("<rss><channel><item><title>missing hash</title></item></channel></rss>"
                .getBytes(StandardCharsets.UTF_8));
        verifyRejected(new byte[SearchCore.MAX_BYTES + 1]);
    }

    private static void verifyRejected(byte[] payload) throws Exception {
        AcademicTorrentsSource source = new AcademicTorrentsSource(url -> payload, System::nanoTime);
        try {
            source.search("Crossref", 1);
            throw new AssertionError("invalid catalog accepted");
        } catch (IOException expected) {
            check(true, "unrecognized or oversized catalog is a source failure");
        }
    }
}
