package org.magnetscope.app;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

/** Verifies 0.1.725 performance, correctness, security, and filtering optimizations. */
public final class OptimizationTest {
    private static int checks = 0;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError(label);
        System.out.println("PASS " + label);
    }

    private static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) { gz.write(raw); }
        return out.toByteArray();
    }

    private static byte[] deflate(byte[] raw) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream df = new DeflaterOutputStream(out)) { df.write(raw); }
        return out.toByteArray();
    }

    private static String bstr(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        return b.length + ":" + s;
    }

    public static void main(String[] args) throws Exception {
        // 1. O(1) fileTypesFromName & primaryFileType coverage
        check(SearchCore.fileTypesFromName("video/movie.m2ts").contains("视频"), "extended video ext m2ts");
        check(SearchCore.fileTypesFromName("audio/track.ape").contains("音频"), "extended audio ext ape");
        check(SearchCore.fileTypesFromName("book/manual.djvu").contains("文档"), "extended doc ext djvu");
        check(SearchCore.fileTypesFromName("photo/img.heic").contains("图片"), "extended image ext heic");
        check(SearchCore.fileTypesFromName("archive/data.zst").contains("压缩包"), "extended archive ext zst");
        check(SearchCore.fileTypesFromName("os/installer.dmg").contains("镜像"), "extended disc image ext dmg");
        check("镜像".equals(SearchCore.primaryFileType("ubuntu.iso")), "primaryFileType without set allocation");
        check("其他".equals(SearchCore.primaryFileType("README")), "primaryFileType fallback for extensionless");
        check(SearchCore.fileTypesFromName(".hidden").isEmpty(), "dotfile without ext is empty");

        // 2. Decompress gzip/deflate + >4MiB zip-bomb protection
        byte[] sample = "MagnetScope gzip payload verification 测试".getBytes(StandardCharsets.UTF_8);
        check(Arrays.equals(SearchCore.decompress(gzip(sample), "gzip"), sample), "gzip decompression round-trip");
        check(Arrays.equals(SearchCore.decompress(gzip(sample), "x-gzip"), sample), "x-gzip decompression round-trip");
        check(Arrays.equals(SearchCore.decompress(deflate(sample), "deflate"), sample), "deflate decompression round-trip");
        byte[] zeros = new byte[SearchCore.MAX_BYTES + 65536];
        byte[] bomb = gzip(zeros);
        check(bomb.length < 32768, "zip-bomb fixture is compact on wire (" + bomb.length + " bytes)");
        boolean rejected = false;
        try {
            SearchCore.decompress(bomb, "gzip");
        } catch (IOException expected) {
            rejected = expected.getMessage().contains("4 MiB");
        }
        check(rejected, "gzip zip-bomb exceeding MAX_BYTES is rejected safely");

        // 3. Multi-file BEP-3 .torrent path list + creation date + BEP-52 v2 file tree
        String multiInfo = "d5:filesl"
            + "d6:lengthi1024e4:pathl" + bstr("season1") + bstr("ep01.mkv") + "ee"
            + "d6:lengthi2048e4:pathl" + bstr("subs") + bstr("ep01.srt") + "e10:path.utf-8l" + bstr("字幕") + bstr("第一集.pdf") + "ee"
            + "e4:name" + bstr("SamplePack")
            + "12:piece lengthi16384e6:pieces20:01234567890123456789e";
        String multiTorrent = "d13:creation datei1700000000e4:info" + multiInfo + "e";
        SearchCore.Result multi = SearchCore.torrent(multiTorrent.getBytes(StandardCharsets.UTF_8), "test");
        check(multi.sizeBytes == 3072L, "multi-file BEP-3 total size summed accurately");
        check(multi.dateMs == 1700000000000L, "torrent creation date populates dateMs");
        check(multi.sourceFileNames.contains("season1/ep01.mkv") && multi.sourceFileNames.contains("字幕/第一集.pdf"),
            "BEP-3 List<byte[]> multi-file paths are decoded with UTF-8 preference");
        check(multi.fileTypes.contains("视频") && multi.fileTypes.contains("文档"),
            "multi-file torrent paths populate file type filters");

        // BEP-52 v2 torrent file tree
        String v2Info = "d9:file treed4:docsd9:guide.pdfd0:d6:lengthi4096eeee9:video.mkvd0:d6:lengthi8192eeee"
            + "12:meta versioni2e4:name" + bstr("V2Bundle") + "12:piece lengthi16384ee";
        SearchCore.Result v2 = SearchCore.torrent(("d4:info" + v2Info + "e").getBytes(StandardCharsets.UTF_8), "v2");
        check(v2.sizeBytes == 12288L, "BEP-52 v2 file tree sums total size");
        check(v2.sourceFileNames.contains("docs/guide.pdf") && v2.sourceFileNames.contains("video.mkv"),
            "BEP-52 v2 file tree extracts nested file paths");
        check(v2.fileTypes.contains("文档") && v2.fileTypes.contains("视频"),
            "BEP-52 v2 file tree populates file types");

        // 4. Saved favorites metadata persistence + merge max seeders
        String h1 = "1234567890abcdef1234567890abcdef12345678";
        SearchCore.Result r1 = new SearchCore.Result("Ubuntu 24.04", "magnet:?xt=urn:btih:" + h1, "https://a.test", "A", "note");
        r1.sizeBytes = 5_000_000_000L;
        r1.seeders = 12;
        r1.dateMs = 1710000000000L;
        r1.addFileName("ubuntu-24.04.iso");
        SearchCore.Result r2 = new SearchCore.Result("Ubuntu 24.04", "magnet:?xt=urn:btih:" + h1 + "&tr=udp%3A%2F%2Ft.test", "https://b.test", "B", "note");
        r2.seeders = 85;
        r1.merge(r2);
        check(r1.seeders == 85, "merge preserves higher known seeder count");
        JSONObject fav = SearchCore.savedJson(r1);
        SearchCore.Result restored = SearchCore.fromSavedJson(fav);
        check(restored.sizeBytes == 5_000_000_000L && restored.seeders == 85 && restored.dateMs == 1710000000000L,
            "favorite round-trip preserves size, seeders and date");
        check(restored.sourceFileNames.contains("ubuntu-24.04.iso") && restored.fileTypes.contains("镜像"),
            "favorite round-trip preserves file list and type badges");
        SearchCore.Result reSaved = SearchCore.fromSavedJson(SearchCore.savedJson(restored));
        check(!reSaved.note.startsWith("本地收藏（未刷新） · 本地收藏（未刷新）"),
            "re-saving a restored favorite does not duplicate status prefix");

        // 5. SearchRanking ASCII fast-path, CJK accuracy, cache invalidation, and speed
        SearchRanking rank = new SearchRanking("Ubuntu 24.04 LTS");
        List<SearchCore.Result> batch = new ArrayList<>(2000);
        for (int i = 0; i < 2000; i++) {
            String hex = String.format(Locale.ROOT, "%040x", i + 1);
            String title = (i % 50 == 0) ? "Ubuntu 24.04 LTS Desktop amd64 #" + i : "Linux distro release bundle item " + i;
            SearchCore.Result item = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hex, "", "bench", "");
            item.seeders = i % 100;
            batch.add(item);
        }
        rank.sort(batch, SearchRanking.Order.RELEVANCE); // warm cache
        long t0 = System.nanoTime();
        List<SearchCore.Result> sorted = rank.sort(batch, SearchRanking.Order.RELEVANCE);
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        check(sorted.size() == 2000 && sorted.get(0).title.startsWith("Ubuntu 24.04 LTS"),
            "ranking top match accurate across 2000 items (" + elapsedMs + "ms)");
        check(elapsedMs < 150, "cached ranking of 2000 items stays well under 150ms (" + elapsedMs + "ms)");
        // Verify title mutation invalidates cached rankTitle
        SearchCore.Result mutable = batch.get(1);
        mutable.title = "Ubuntu 24.04 LTS";
        List<SearchCore.Result> resorted = rank.sort(Arrays.asList(batch.get(0), mutable), SearchRanking.Order.RELEVANCE);
        check(resorted.get(0) == mutable, "mutating title invalidates cached rank normalization");

        // 6. CsvSiteRegistry runnable filtering & SourcePolicy integration
        String fakeCsv = "{\"schema\":\"magnetscope-csv-sites-v1\",\"entries\":["
            + "{\"id\":\"E1\",\"name\":\"Unverified\",\"domain\":\"unv.test\",\"adapter\":\"\",\"template\":\"\",\"default_on\":true},"
            + "{\"id\":\"E2\",\"name\":\"BadTpl\",\"domain\":\"bad.test\",\"adapter\":\"SsbcSource.java\",\"template\":\"POST /api/ssbc key={q}\",\"default_on\":true},"
            + "{\"id\":\"E3\",\"name\":\"DupBuiltIn\",\"domain\":\"btdig.com\",\"adapter\":\"btdig\",\"template\":\"https://btdig.com/search?q={q}\",\"default_on\":true},"
            + "{\"id\":\"E4\",\"name\":\"GoodMagnet\",\"domain\":\"good.test\",\"adapter\":\"magnet\",\"template\":\"https://good.test/s?q={q}\",\"default_on\":true},"
            + "{\"id\":\"E5\",\"name\":\"GoodPost\",\"domain\":\"rintor.net\",\"adapter\":\"postdetail:rintor\",\"template\":\"https://rintor.net/index.php?do=search\",\"post_body\":\"search_start={start}&story={q}\",\"default_on\":true}"
            + "]}";
        List<CsvSiteRegistry.Entry> parsedCsv = CsvSiteRegistry.load(fakeCsv);
        check(parsedCsv.size() == 5, "all 5 CSV catalog entries loaded");
        check(!parsedCsv.get(0).runnable() && !SourcePolicy.isEnabled(new CsvSiteRegistry.RegisteredSource(parsedCsv.get(0)), null),
            "empty-template CSV entry is non-runnable and excluded by SourcePolicy");
        check(!parsedCsv.get(1).runnable() && !SourcePolicy.isEnabled(new CsvSiteRegistry.RegisteredSource(parsedCsv.get(1)), null),
            "malformed non-HTTP template CSV entry is non-runnable");
        check(!parsedCsv.get(2).runnable() && !SourcePolicy.isEnabled(new CsvSiteRegistry.RegisteredSource(parsedCsv.get(2)), null),
            "dedicated-adapter CSV duplicate is non-runnable in generic CsvSiteRegistry");
        check(parsedCsv.get(3).runnable() && SourcePolicy.isEnabled(new CsvSiteRegistry.RegisteredSource(parsedCsv.get(3)), null),
            "valid magnet CSV entry remains runnable and enabled");
        CsvSiteRegistry.RegisteredSource postSrc = new CsvSiteRegistry.RegisteredSource(parsedCsv.get(4));
        check(parsedCsv.get(4).runnable() && postSrc.supportsPagination(),
            "postdetail CSV entry with {start} is runnable and supports pagination");

        // Verify actual bundled assets/csv-sites.json
        Path assetsCsv = Path.of(args[0]).getParent().getParent().resolve("assets/csv-sites.json");
        if (Files.isRegularFile(assetsCsv)) {
            List<CsvSiteRegistry.Entry> realEntries = CsvSiteRegistry.load(new String(Files.readAllBytes(assetsCsv), StandardCharsets.UTF_8));
            int runnableCount = 0;
            for (CsvSiteRegistry.Entry e : realEntries) if (e.runnable()) runnableCount++;
            System.out.println("INFO csv totals: rows=" + realEntries.size() + " runnable=" + runnableCount);
            check(realEntries.size() == 463,
                "real assets/csv-sites.json keeps every catalog row (got " + realEntries.size() + ")");
        }

        // 7. Cleartext host alignment with network_security_config.xml
        check(SearchCore.cleartextAllowed("m0m0m0m.mnmnmnmnmn.com") && SearchCore.cleartextAllowed("m0m0m1m.mnmnmnmnmn.com"),
            "whitelisted HTTP-only U3C3 mirrors allowed in SearchCore");
        check(!SearchCore.cleartextAllowed("evil.example.com"), "unlisted cleartext hosts remain blocked");

        // 8. ParallelFetch shared daemon pool respects per-call worker cap
        AtomicInteger active = new AtomicInteger(0);
        AtomicInteger maxActive = new AtomicInteger(0);
        List<ParallelFetch.Attempt<Integer>> pf = ParallelFetch.map(12, 3, idx -> {
            int cur = active.incrementAndGet();
            maxActive.accumulateAndGet(cur, Math::max);
            try { Thread.sleep(25); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("cancelled"); }
            finally { active.decrementAndGet(); }
            return idx * 2;
        });
        check(pf.size() == 12 && pf.get(11).value == 22 && maxActive.get() <= 3,
            "ParallelFetch shared pool preserves order and enforces per-call worker cap (max=" + maxActive.get() + ")");

        System.out.println("ALL " + checks + " OPTIMIZATION CHECKS PASSED");
    }
}
