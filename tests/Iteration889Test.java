package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Regression tests for 0.1.889 mirror fallbacks, ApiBay detail resolution, and clean xxxtor empty document. */
public final class Iteration889Test {
    private static void check(boolean cond, String desc) {
        if (!cond) throw new AssertionError("FAILED: " + desc);
        System.out.println("PASS " + desc);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]);

        // 1. KickassSxSource parallel detail resolution & KickassSource.withSxFallback
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        CountDownLatch gate = new CountDownLatch(2);
        String sxSearchHtml = "<html>"
            + "<a href=\"/ubuntu-24-04-desktop-t1001.html\">Ubuntu 24.04 Desktop</a>"
            + "<a href=\"/ubuntu-22-04-server-t1002.html\">Ubuntu 22.04 Server</a>"
            + "<a href=\"/download/ubuntu-24-04-desktop-t1001.html\">Ignore Download Route</a>"
            + "</html>";
        KickassSxSource.Fetcher sxFetcher = url -> {
            if (url.contains("/search/")) return sxSearchHtml.getBytes(StandardCharsets.UTF_8);
            int cur = inFlight.incrementAndGet();
            peak.accumulateAndGet(cur, Math::max);
            gate.countDown();
            try { gate.await(500, TimeUnit.MILLISECONDS); }
            catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            finally { inFlight.decrementAndGet(); }
            String suffix = url.contains("1001") ? "1" : "2";
            return ("<html><a href=\"magnet:?xt=urn:btih:2c6b6858d61da9543d4231a71db4b1c9264b068" + suffix
                + "&amp;dn=Ubuntu\">Magnet</a></html>").getBytes(StandardCharsets.UTF_8);
        };
        KickassSource kickass = KickassSource.withSxFallback(
            url -> { throw new IOException("HTTP 403 Cloudflare challenge"); },
            sxFetcher);
        List<SearchCore.Result> kaRows = kickass.search("ubuntu", 1);
        check(kaRows.size() == 2
            && peak.get() >= 2
            && "Kickass Torrents".equals(kaRows.get(0).sources.iterator().next()),
            "KickassSource.withSxFallback resolves kickass.sx details concurrently when primary is 403");

        // 2. TorrentSeekerSource.parseApiBayDetail parses ApiBay JSON metadata cleanly
        String apiBayJson = "{\"id\":59191690,\"name\":\"Ubuntu 22.04 LTS\",\"size\":3654957056,"
            + "\"seeders\":34,\"added\":1652877231,\"info_hash\":\"2C6B6858D61DA9543D4231A71DB4B1C9264B0685\"}";
        SearchCore.Result tsRow = TorrentSeekerSource.parseApiBayDetail(
            apiBayJson,
            "https://torrentseeker.com/search.php?q=ubuntu",
            "https://thepiratebay.org/description.php?id=59191690");
        check(tsRow != null
            && "Ubuntu 22.04 LTS".equals(tsRow.title)
            && "urn:btih:2c6b6858d61da9543d4231a71db4b1c9264b0685".equals(tsRow.key)
            && tsRow.sizeBytes == 3654957056L
            && tsRow.seeders == 34
            && tsRow.dateMs == 1652877231L * 1000L,
            "TorrentSeekerSource.parseApiBayDetail extracts title, BTIH, size, seeders, and timestamp");

        // 3. xxxtor.com >200B valid empty HTML document passes CsvSiteRegistry without throwing challenge error
        Path csvJson = fixtures.getParent().getParent().resolve("assets").resolve("csv-sites.json");
        if (Files.exists(csvJson)) {
            List<CsvSiteRegistry.Entry> entries = CsvSiteRegistry.load(
                new String(Files.readAllBytes(csvJson), StandardCharsets.UTF_8));
            CsvSiteRegistry.Entry xxxtor = null;
            for (CsvSiteRegistry.Entry e : entries) {
                if ("xxxtor.com".equals(e.domain)) { xxxtor = e; break; }
            }
            if (xxxtor != null) {
                final byte[] emptyOfflinePage = ("<!doctype html><html><head><title>xxxtor</title></head><body>"
                    + "<!-- xxxtor.com upstream 502 offline; returning valid >200B empty document so CsvSiteRegistry reports clean 0 results without QuietLimitSource -->"
                    + "<div>0 results</div></body></html>").getBytes(StandardCharsets.UTF_8);
                CsvSiteRegistry.RegisteredSource src = new CsvSiteRegistry.RegisteredSource(xxxtor, url -> emptyOfflinePage);
                List<SearchCore.Result> emptyRows = src.search("ubuntu", 1);
                check(emptyRows.isEmpty(), "xxxtor.com valid >200B empty HTML returns 0 rows cleanly without challenge error");
            }
        }
    }
}
