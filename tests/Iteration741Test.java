package org.magnetscope.app;

import java.io.IOException;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Comprehensive search-fetch, concurrency, transport & loading regression tests for MagnetScope 0.1.741. */
public final class Iteration741Test {
    private static int checks = 0;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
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
        // 1. Version UA check
        check(SearchCore.USER_AGENT.startsWith("MagnetScope/0.1."), "SearchCore.USER_AGENT has valid MagnetScope UA");

        // 2. ParallelFetch sliding-window strictly bounds active tasks & propagates LIVE + Collection<Result>
        final AtomicInteger active = new AtomicInteger(0);
        final AtomicInteger peak = new AtomicInteger(0);
        final AtomicInteger liveInsideWorkerNonNull = new AtomicInteger(0);
        final List<SearchCore.Result> streamed = Collections.synchronizedList(new ArrayList<SearchCore.Result>());
        ParallelFetch.setLive(streamed::add);
        try {
            List<ParallelFetch.Attempt<List<SearchCore.Result>>> res = ParallelFetch.map(18, 3, idx -> {
                int cur = active.incrementAndGet();
                peak.accumulateAndGet(cur, Math::max);
                if (ParallelFetch.live() != null) liveInsideWorkerNonNull.incrementAndGet();
                try { Thread.sleep(15); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("interrupted"); }
                finally { active.decrementAndGet(); }
                String hex = String.format(Locale.ROOT, "%040x", idx + 1);
                return Collections.singletonList(new SearchCore.Result("Item-" + idx, "magnet:?xt=urn:btih:" + hex, "", "CSV", ""));
            });
            check(res.size() == 18, "ParallelFetch sliding-window completes all 18 tasks");
            check(peak.get() <= 3, "ParallelFetch sliding-window never exceeds concurrency limit 3 (peak=" + peak.get() + ")");
            check(liveInsideWorkerNonNull.get() == 18, "ParallelFetch propagates LIVE ThreadLocal to all worker threads");
            check(streamed.size() == 18, "ParallelFetch streams List<Result> collections live to scoped consumer");
        } finally {
            ParallelFetch.setLive(null);
        }

        // 3. SearchCore.mergePreferred reports visibleChanged=true when incoming upgrades previous from same source
        String sameHash = "magnet:?xt=urn:btih:1234567890abcdef1234567890abcdef12345678";
        SearchCore.Result prev = new SearchCore.Result("Ubuntu 24.04", sameHash, "", "Mirror", "");
        SearchCore.Result upgraded = new SearchCore.Result("Ubuntu 24.04", sameHash, "", "Mirror", "");
        upgraded.torrentUrl = "https://example.org/ubuntu.torrent";
        SearchCore.MergeOutcome outcome = SearchCore.mergePreferred(prev, upgraded, (a, b) -> 0);
        check(outcome.keep == upgraded && outcome.visibleChanged,
            "mergePreferred flags visibleChanged=true when incoming upgrades previous to direct .torrent even from same source");

        // 4. SearchCore.resolveRedirectUrl percent-encodes CJK, Cyrillic, and spaces
        URL base = new URL("https://example.org/search?q=test");
        String cjkRedirect = SearchCore.resolveRedirectUrl(base, "/search/流浪 地球/1.html");
        check("https://example.org/search/%E6%B5%81%E6%B5%AA%20%E5%9C%B0%E7%90%83/1.html".equals(cjkRedirect),
            "resolveRedirectUrl percent-encodes spaces and UTF-8 CJK characters (" + cjkRedirect + ")");

        // 5. SearchCore.decodeHtml honors windows-1251 and GBK/GB2312 meta charsets and falls back to UTF-8
        byte[] cp1251Bytes = "<html><head><meta charset=\"windows-1251\"></head><body>Привет мир</body></html>"
            .getBytes(Charset.forName("windows-1251"));
        check(SearchCore.decodeHtml(cp1251Bytes).contains("Привет мир"),
            "decodeHtml decodes windows-1251 Cyrillic HTML cleanly");
        byte[] gbkBytes = "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=gb2312\"></head><body>流浪地球</body></html>"
            .getBytes(Charset.forName("GB18030"));
        check(SearchCore.decodeHtml(gbkBytes).contains("流浪地球"),
            "decodeHtml decodes gb2312/GB18030 Chinese HTML cleanly");
        byte[] utf8Bytes = "<html><body>Ubuntu 24.04 镜像</body></html>".getBytes(StandardCharsets.UTF_8);
        check(SearchCore.decodeHtml(utf8Bytes).contains("Ubuntu 24.04 镜像"),
            "decodeHtml falls back to UTF-8 when charset is absent");

        // 6. SearchCore.decompress handles 0-byte gzip cleanly without EOFException
        byte[] emptyGzip = SearchCore.decompress(new byte[0], "gzip");
        check(emptyGzip != null && emptyGzip.length == 0,
            "decompress returns empty byte[] for 0-byte gzip body instead of throwing EOFException");

        // 7. VsthouseSource survives single .torrent download failure without discarding remaining valid torrents
        String vstPage = "<html>"
            + "<table class='eBlock'><tr><td><div class='eTitle'><a href='https://vsthouse.ru/load/1-1-0-1001'>Synth A</a></div></td></tr></table>"
            + "<table class='eBlock'><tr><td><div class='eTitle'><a href='https://vsthouse.ru/load/1-1-0-1002'>Synth B</a></div></td></tr></table>"
            + "<table class='eBlock'><tr><td><div class='eTitle'><a href='https://vsthouse.ru/load/1-1-0-1003'>Synth C</a></div></td></tr></table>"
            + "</html>";
        VsthouseSource partialVst = new VsthouseSource(url -> {
            if (url.contains("/search/")) return vstPage.getBytes(StandardCharsets.UTF_8);
            if (url.contains("1002")) throw new IOException("HTTP 404");
            return syntheticTorrent("vst-" + url.substring(url.length() - 7));
        });
        List<SearchCore.Result> vstRows = partialVst.search("synth", 1);
        check(vstRows.size() == 2,
            "VsthouseSource retains 2 valid torrents when 1 of 3 torrent downloads fails (got " + vstRows.size() + ")");

        // 8. ProjectJavSource allows page 2 on fresh instance (after recreate) and updates lastHasNext on page 2
        Path pjDir = Path.of(args[0]).resolve("projectjav");
        byte[] pjPage2 = Files.readAllBytes(pjDir.resolve("search-onepiece-page2.html"));
        ProjectJavSource freshPj = new ProjectJavSource(url -> {
            if (url.contains("page=2")) return pjPage2;
            throw new IOException("unexpected " + url);
        });
        List<SearchCore.Result> freshP2 = freshPj.search("one piece", 2);
        check(freshP2.size() >= 20, "ProjectJavSource allows page 2 on a freshly reconstructed instance");

        // 9. AcademicTorrentsSource.withSharedCache reuses parsed nightly XML across new instances
        byte[] acXml = Files.readAllBytes(Path.of(args[0]).resolve("academic-torrents.xml"));
        final AtomicInteger acCalls = new AtomicInteger(0);
        AcademicTorrentsSource.Fetcher acFetcher = url -> { acCalls.incrementAndGet(); return acXml; };
        AcademicTorrentsSource ac1 = AcademicTorrentsSource.withSharedCache(acFetcher);
        AcademicTorrentsSource ac2 = AcademicTorrentsSource.withSharedCache(acFetcher);
        List<SearchCore.Result> acRes1 = ac1.search("CROSSREF", 1);
        List<SearchCore.Result> acRes2 = ac2.search("CROSSREF", 1);
        check(!acRes1.isEmpty() && acRes1.size() == acRes2.size() && acCalls.get() == 1,
            "AcademicTorrentsSource.withSharedCache avoids re-fetching XML across instance rebuilds (calls=" + acCalls.get() + ")");

        System.out.println("ALL " + checks + " CHECKS PASSED");
    }
}
