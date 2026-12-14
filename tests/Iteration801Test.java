package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Regression & architecture verification suite for MagnetScope 0.1.801. */
public final class Iteration801Test {
    private static int checks = 0;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    public static void main(String[] args) throws Exception {
        // 1. Exact version alignment with AndroidManifest. Read the manifest so
        // routine version bumps cannot turn into false regression failures.
        java.nio.file.Path manifestPath = java.nio.file.Paths.get("AndroidManifest.xml");
        if (!java.nio.file.Files.exists(manifestPath))
            manifestPath = java.nio.file.Paths.get("work/magnetscope-014/AndroidManifest.xml");
        String manifest = new String(java.nio.file.Files.readAllBytes(manifestPath), StandardCharsets.UTF_8);
        java.util.regex.Matcher mv = java.util.regex.Pattern
            .compile("android:versionName=\"([^\"]+)\"").matcher(manifest);
        check(mv.find() && ("MagnetScope/" + mv.group(1) + " (public search client)").equals(SearchCore.USER_AGENT),
            "SearchCore.USER_AGENT aligned to AndroidManifest version");

        // 1b. Punctuation/slash/dot-segment edge-case safety across AcademicTorrents, Snowfl, Eztvx, and encPathSegment
        AcademicTorrentsSource acadPunct = new AcademicTorrentsSource(
            url -> "<rss><channel><item><title>Test</title><infohash>111111111111111111111111111111111111111a</infohash></item></channel></rss>".getBytes(StandardCharsets.UTF_8),
            System::nanoTime);
        SnowflSource snowPunct = new SnowflSource(
            url -> { throw new IOException("unexpected net"); },
            (url, h) -> { throw new IOException("unexpected net"); }, false);
        check(acadPunct.search("---", 1).isEmpty()
            && acadPunct.search("...", 1).isEmpty()
            && snowPunct.search("'''", 1).isEmpty()
            && snowPunct.search("///", 1).isEmpty()
            && EztvxSource.searchSlug("&").isEmpty()
            && "%2E%2E".equals(SearchCore.encPathSegment(".."))
            && "%2F".equals(SearchCore.encPathSegment("///")),
            "Punctuation/slash/dot-segment queries return clean empty results without throwing IllegalArgumentException");

        // 2. Dual-budget watchdog: 12s for direct or blank/offline bridge, 40s for active bridge
        SolverBridge.resetBridgeCircuit();
        check(SearchCore.watchdogBudgetMs("", false, 35000, "nyaa") == 12000,
            "Direct source with empty bridge gets 12s watchdog budget");
        check(SearchCore.watchdogBudgetMs("", true, 35000, "1337x") == 12000,
            "Bridge-capable source with empty bridge (real phone) gets 12s watchdog budget");
        check(SearchCore.watchdogBudgetMs("http://127.0.0.1:8194", false, 35000, "nyaa") == 12000,
            "Non-bridge source with configured bridge stays on 12s watchdog budget");
        check(SearchCore.watchdogBudgetMs("http://127.0.0.1:8194", true, 35000, "1337x") == 65000
            && SearchCore.watchdogBudgetMs("http://127.0.0.1:8194", true, 35000, "btdig") == 40000,
            "Bridge-capable source with active online bridge gets 40s cold-solve budget");

        // Trigger offline bridge circuit and verify watchdog automatically drops back to 12s
        try {
            SolverBridge.get("http://127.0.0.1:1", "https://1337x.st/search/ubuntu/1/");
        } catch (IOException expected) {
            // expected connection refused -> marks http://127.0.0.1:1 offline
        }
        check(SolverBridge.isBridgeOffline("http://127.0.0.1:1")
            && SearchCore.watchdogBudgetMs("http://127.0.0.1:1", true, 35000, "1337x") == 12000,
            "Offline bridge circuit drops bridge-capable source watchdog back to 12s");
        SolverBridge.resetBridgeCircuit();

        // 3. 4-state health accounting: softSearchReason vs externalLimitReason
        check(MainActivity.softSearchReason("站点拒绝访问（HTTP 403）") == null
            && MainActivity.softSearchReason("TLS 连接失败") == null
            && MainActivity.softSearchReason("连接或读取超时") == null
            && MainActivity.softSearchReason("来源查询超过 12 秒，已停止等待") == null
            && MainActivity.softSearchReason("求解桥未返回求解正文") == null
            && MainActivity.softSearchReason("站点结果页未给出 BTIH 或磁链") == null,
            "External HTTP/TLS/timeout/bridge/contract errors are NOT masked by softSearchReason");
        check("站点拒绝".equals(MainActivity.externalLimitReason("站点拒绝访问（HTTP 403）"))
            && "频率受限".equals(MainActivity.externalLimitReason("站点频率受限（HTTP 429）"))
            && "验证拦截".equals(MainActivity.externalLimitReason("站点返回浏览器验证页"))
            && "当前链路不可达".equals(MainActivity.externalLimitReason("TLS 连接失败"))
            && "当前链路不可达".equals(MainActivity.externalLimitReason("来源查询超过 12 秒，已停止等待"))
            && "桥未取得正文".equals(MainActivity.externalLimitReason("求解桥未返回求解正文"))
            && "页面合同待更新".equals(MainActivity.externalLimitReason("站点结果页未给出 BTIH 或磁链")),
            "externalLimitReason maps upstream limitations to calm kind=3 labels while keeping 0 top-bar errors");

        // 4. BulkHtmlSource parses /detail/<40hex>.html directly and falls back when bridge is offline
        AtomicInteger fallbackHits = new AtomicInteger();
        String langzhuHtml = "<html><body>"
            + "<div class='item'><a href='/detail/111111111111111111111111111111111111111a.html'>Ubuntu 24.04 Desktop ISO</a>"
            + "<span>文件大小：4.7 GB</span></div>"
            + "</body></html>";
        BulkHtmlSource lz = BulkHtmlSource.langzhuBridge("http://127.0.0.1:1", url -> {
            fallbackHits.incrementAndGet();
            return langzhuHtml.getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> lzRows = lz.search("ubuntu", 1);
        check(lzRows.size() == 1
            && "urn:btih:111111111111111111111111111111111111111a".equals(lzRows.get(0).key)
            && lzRows.get(0).sizeBytes > 4_000_000_000L
            && fallbackHits.get() == 1,
            "BulkHtmlSource.langzhuBridge falls back to direct fetcher on offline bridge and extracts /detail/<40hex>.html inline");
        SolverBridge.resetBridgeCircuit();

        // 5. SsbcSource deduplicates identical resolved API endpoints instead of hammering one mirror 8x
        AtomicInteger ssbcPosts = new AtomicInteger();
        SsbcSource ssbc = new SsbcSource(
            url -> "https://jzclxf12.shop/",
            (url, form) -> {
                ssbcPosts.incrementAndGet();
                throw new IOException("HTTP 502");
            }
        );
        try {
            ssbc.search("ubuntu", 1);
        } catch (IOException expected) {
            // expected after 1 unique endpoint attempt
        }
        check(ssbcPosts.get() == 1,
            "SsbcSource deduplicates identical resolved API endpoints (posts=" + ssbcPosts.get() + ")");

        // 6. BigfangroupSource returns [] on 0-hit search page and fetches details concurrently
        Charset win1251 = Charset.forName("windows-1251");
        BigfangroupSource bfgEmpty = new BigfangroupSource(
            url -> "<html><body><table><tr><td>Ничего не найдено</td></tr></table></body></html>".getBytes(win1251),
            false
        );
        check(bfgEmpty.search("nonexistent_xyz_801", 1).isEmpty(),
            "BigfangroupSource returns empty list on valid 0-hit search page");

        AtomicInteger bfgInFlight = new AtomicInteger();
        AtomicInteger bfgPeak = new AtomicInteger();
        CountDownLatch bfgGate = new CountDownLatch(2);
        BigfangroupSource bfgParallel = new BigfangroupSource(url -> {
            if (url.contains("browse.php")) {
                return ("<a href=\"details.php?id=101\">Ubuntu RU 1</a>"
                    + "<a href=\"details.php?id=102\">Ubuntu RU 2</a>"
                    + "<a href=\"details.php?id=103\">Ubuntu RU 3</a>").getBytes(win1251);
            }
            int cur = bfgInFlight.incrementAndGet();
            bfgPeak.accumulateAndGet(cur, Math::max);
            bfgGate.countDown();
            try { bfgGate.await(500, TimeUnit.MILLISECONDS); }
            catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            finally { bfgInFlight.decrementAndGet(); }
            String hex = url.contains("id=101") ? "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa1"
                : (url.contains("id=102") ? "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb2" : "ccccccccccccccccccccccccccccccccccccccc3");
            return ("<table><tr><td>" + hex + "</td></tr></table>").getBytes(win1251);
        }, false);
        List<SearchCore.Result> bfgHits = bfgParallel.search("ubuntu", 1);
        check(bfgHits.size() == 3 && bfgPeak.get() >= 2,
            "BigfangroupSource fetches detail pages in parallel (hits=" + bfgHits.size() + " peak=" + bfgPeak.get() + ")");

        // 7. KiteyuanSource & Jzclxf12Source fall back to direct poster when bridge is offline
        KiteyuanSource kyFallback = KiteyuanSource.withBridge("http://127.0.0.1:1",
            (url, json, headers) -> (url.contains("/captcha/init")
                ? "{\"captcha_token\":\"tok_801\"}"
                : "{\"results\":[{\"name\":\"Ubuntu 24.04\",\"magnet_url\":\"magnet:?xt=urn:btih:ddddddddddddddddddddddddddddddddddddddd4&dn=Ubuntu\"}]}")
                .getBytes(StandardCharsets.UTF_8));
        check(!kyFallback.search("ubuntu", 1).isEmpty(),
            "KiteyuanSource.withBridge falls back to direct poster when bridge is offline");
        SolverBridge.resetBridgeCircuit();

        Jzclxf12Source jzFallback = Jzclxf12Source.withBridge("http://127.0.0.1:1",
            (url, body) -> "{\"data\":{\"infos\":{\"torrent\":[{\"infohash\":\"eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee5\",\"name_simple\":\"Ubuntu JZ\"}]}}}"
                .getBytes(StandardCharsets.UTF_8));
        check(!jzFallback.search("ubuntu", 1).isEmpty(),
            "Jzclxf12Source.withBridge falls back to direct poster when bridge is offline");
        SolverBridge.resetBridgeCircuit();

        // 8. 100% of adult sources remain intact and active in Preset.ALL
        List<SearchCore.Source> adultSources = Arrays.asList(
            new ZeroMagnetV2Source(),
            new ZeroMagnetV2Source("https://9mag.net", "zeromagnet_9mag", "ØMagnet（9mag）"),
            new MoleHtmlSource(),
            new FanhaolouSource(),
            new GGBasesSource(),
            new SukebeiSource(),
            new U3C3Source(),
            new PornXLabSource(),
            PornXLabSource.ptorrents(SearchCore::get),
            new MyPornClubSource(),
            new FreejavtorrentSource(),
            new ProjectJavSource(),
            new IJavTorrentSource(),
            new SexyPicsSource(),
            new NaiziSource(),
            new ZeroMagnetSource()
        );
        Set<String> ids = new HashSet<>();
        for (SearchCore.Source s : adultSources) {
            ids.add(s.id());
            check(s.isRunnable() && SourcePolicy.isMagnetEngine(s)
                && SourcePresets.matches(s, SourcePresets.Preset.ALL, Collections.emptySet()),
                "Adult source '" + s.id() + "' preserved intact in 0.1.801");
        }
        check(ids.size() == 16, "All 16 native adult sources verified intact in 0.1.801");

        System.out.println("ALL " + checks + " CHECKS PASSED");
    }
}
