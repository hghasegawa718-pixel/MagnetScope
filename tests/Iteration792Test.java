package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** Regression & diagnostic verification suite for MagnetScope 0.1.792+. */
public final class Iteration792Test {
    private static int checks = 0;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]);

        // 1. Version alignment 0.1.792+
        check(SearchCore.USER_AGENT.startsWith("MagnetScope/0.1.")
            && SearchCore.USER_AGENT.endsWith(" (public search client)"),
            "SearchCore.USER_AGENT carries valid MagnetScope 0.1.x version");

        // 2. SolverBridge falls back to direct on status != ok or null solution, but NEVER on 403 challenge
        String validRss = "<rss><channel><item><title>Ubuntu 24.04</title></item></channel></rss>";
        AtomicInteger directHits = new AtomicInteger();
        SolverBridge statusErrBridge = new SolverBridge(
            "http://127.0.0.1:8194",
            url -> { directHits.incrementAndGet(); return validRss.getBytes(StandardCharsets.UTF_8); },
            (u, b) -> "{\"status\":\"error\",\"message\":\"host not in allowlist\"}".getBytes(StandardCharsets.UTF_8)
        );
        String recovered = new String(statusErrBridge.get("https://nyaa.si/?page=rss&q=ubuntu"), StandardCharsets.UTF_8);
        check(recovered.contains("Ubuntu 24.04") && directHits.get() == 1,
            "SolverBridge falls back to direct HTTPS when bridge returns JSON status != ok");

        AtomicInteger nullSolHits = new AtomicInteger();
        SolverBridge nullSolBridge = new SolverBridge(
            "http://127.0.0.1:8194",
            url -> { nullSolHits.incrementAndGet(); return validRss.getBytes(StandardCharsets.UTF_8); },
            (u, b) -> "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8)
        );
        check(new String(nullSolBridge.get("https://animetosho.org/feed/json?q=ubuntu"), StandardCharsets.UTF_8).contains("Ubuntu")
            && nullSolHits.get() == 1,
            "SolverBridge falls back to direct HTTPS when bridge returns null solution");

        AtomicInteger challengeHits = new AtomicInteger();
        SolverBridge challengeBridge = new SolverBridge(
            "http://127.0.0.1:8194",
            url -> { challengeHits.incrementAndGet(); return validRss.getBytes(StandardCharsets.UTF_8); },
            (u, b) -> "{\"status\":\"ok\",\"solution\":{\"status\":403,\"response\":\"<html><title>Just a moment...</title></html>\"}}".getBytes(StandardCharsets.UTF_8)
        );
        boolean threwOnChallenge = false;
        try {
            challengeBridge.get("https://1337x.st/search/ubuntu/1/");
        } catch (IOException expected) {
            threwOnChallenge = true;
        }
        check(threwOnChallenge && challengeHits.get() == 0,
            "SolverBridge still refuses direct fallback on 403 Cloudflare challenge response");

        // 3. Offline bridge soft-skip & partial-result classification
        check("求解桥未连接".equals(MainActivity.softSearchReason("本机求解桥未连接，自动降级直连"))
            && "求解桥未连接".equals(MainActivity.softSearchReason("本机求解桥离线冷却中，自动降级直连")),
            "Pure-bridge sources cleanly soft-skip when local bridge is offline");
        check(MainActivity.softSearchReason("求解桥未返回求解正文") == null
            && MainActivity.softSearchReason("站点拒绝访问（HTTP 403）") == null,
            "Genuine bridge solve misses and HTTP 403 errors remain hard failures for failover & RETRY");
        check(!MainActivity.isHardFailure("来源查询超过 12 秒，已停止等待", 6, false)
            && MainActivity.isHardFailure("来源查询超过 12 秒，已停止等待", 0, false)
            && !MainActivity.isHardFailure(null, 0, false)
            && !MainActivity.isHardFailure("正在后台建立索引", 0, true)
            && MainActivity.isHardFailure("站点拒绝访问（HTTP 403）", 0, false),
            "Partial tail timeouts with >0 hits are classified as productive rather than hard failures");

        // 4. MyPornClub dual-Reader fallback (r.jinaai.cn blocked -> r.jina.ai succeeds)
        Path mpDir = fixtures.resolve("mypornclub");
        List<String> triedReaders = Collections.synchronizedList(new ArrayList<>());
        MyPornClubSource mpFallback = new MyPornClubSource(
            url -> { throw new IOException("HTTP 403"); },
            url -> {
                triedReaders.add(url);
                if (url.startsWith("https://r.jinaai.cn/")) {
                    throw new IOException("Reader r.jinaai.cn 已拒绝本机匿名访问，尝试下一个 Reader 入口");
                }
                if (url.contains("myporn.club%2Fs%2Fjav")) {
                    return Files.readAllBytes(mpDir.resolve("jina-jav-page1.body"));
                }
                return Files.readAllBytes(mpDir.resolve("jina-detail.body"));
            }
        );
        List<SearchCore.Result> mpRows = mpFallback.search("jav", 1);
        check(!mpRows.isEmpty()
            && triedReaders.get(0).startsWith("https://r.jinaai.cn/")
            && triedReaders.get(1).startsWith("https://r.jina.ai/"),
            "MyPornClub falls back to backup Reader r.jina.ai when r.jinaai.cn rejects anonymous access");

        // 5. UindexSource.withClearedSearch falls back on offline bridge, returns [] on clean empty solved page
        String uiPage = "<html><head><title>UIndex</title></head><body><table class=\"sr-table\"><tbody>"
            + "<tr><td class=\"sr-col-cat\"><a class=\"sr-cat-badge\">Apps</a></td><td class=\"sr-col-name\">"
            + "<a class=\"sr-magnet\" href=\"magnet:?xt=urn:btih:2C6B6858D61DA9543D4231A71DB4B1C9264B0685&amp;dn=Ubuntu\">m</a>"
            + "<a class=\"sr-torrent-link\" href=\"/details.php?id=327025\">Ubuntu 24.04 LTS</a></td></tr>"
            + "</tbody></table></body></html>";
        UindexSource uiWithFallback = UindexSource.withClearedSearch("http://127.0.0.1:1",
            url -> uiPage.getBytes(StandardCharsets.UTF_8));
        List<SearchCore.Result> uiRecovered = uiWithFallback.search("ubuntu", 1);
        check(uiRecovered.size() == 1 && "urn:btih:2c6b6858d61da9543d4231a71db4b1c9264b0685".equals(uiRecovered.get(0).key),
            "UindexSource.withClearedSearch falls back to direct/Reader path when bridge is offline");

        // 6. TorrentzotaSource parallel detail fetching & live streaming via ParallelFetch.LIVE
        AtomicInteger zotaInFlight = new AtomicInteger();
        AtomicInteger zotaPeak = new AtomicInteger();
        java.util.concurrent.CountDownLatch zotaGate = new java.util.concurrent.CountDownLatch(2);
        List<SearchCore.Result> zotaStreamed = Collections.synchronizedList(new ArrayList<>());
        TorrentzotaSource zota = new TorrentzotaSource(url -> {
            if (url.contains("/search/index")) {
                return ("<a href=\"/torrent/a1.html\">Ubuntu A</a>"
                    + "<a href=\"/torrent/a2.html\">Ubuntu B</a>"
                    + "<a href=\"/torrent/a3.html\">Ubuntu C</a>").getBytes(StandardCharsets.UTF_8);
            }
            int cur = zotaInFlight.incrementAndGet();
            zotaPeak.accumulateAndGet(cur, Math::max);
            zotaGate.countDown();
            try { zotaGate.await(500, java.util.concurrent.TimeUnit.MILLISECONDS); }
            catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            finally { zotaInFlight.decrementAndGet(); }
            String hex = url.contains("/a1.") ? "111111111111111111111111111111111111111a"
                : (url.contains("/a2.") ? "222222222222222222222222222222222222222b" : "333333333333333333333333333333333333333c");
            return ("<a href=\"magnet:?xt=urn:btih:" + hex + "&dn=Ubuntu\">mag</a>").getBytes(StandardCharsets.UTF_8);
        });
        ParallelFetch.setLive(zotaStreamed::add);
        List<SearchCore.Result> zotaSink;
        try {
            zotaSink = zota.search("ubuntu", 1);
        } finally {
            ParallelFetch.setLive(null);
        }
        check(zotaSink.size() == 3 && zotaStreamed.size() == 3 && zotaPeak.get() >= 2,
            "TorrentzotaSource fetches detail pages concurrently and streams live hits (sink="
                + zotaSink.size() + " streamed=" + zotaStreamed.size() + " peak=" + zotaPeak.get() + ")");

        // 7. 100% of adult sources preserved intact and active in Preset.ALL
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
        Set<String> expectedAdultIds = new HashSet<>(Arrays.asList(
            "zeromagnetv2", "zeromagnet_9mag", "mole", "fanhaolou", "ggbases", "sukebei",
            "u3c3", "pornxlab", "ptorrents", "mypornclub", "freejavtorrent", "projectjav",
            "ijavtorrent", "sexypics", "naizi", "zeromagnet"
        ));
        Set<String> actualAdultIds = new HashSet<>();
        for (SearchCore.Source s : adultSources) {
            actualAdultIds.add(s.id());
            check(s.isRunnable() && SourcePolicy.isMagnetEngine(s)
                && SourcePresets.matches(s, SourcePresets.Preset.ALL, Collections.emptySet()),
                "Adult source '" + s.id() + "' (" + s.label() + ") is 100% intact and active in Preset.ALL");
        }
        check(actualAdultIds.equals(expectedAdultIds), "All 16 native adult sources are accounted for without omission");

        System.out.println("ALL " + checks + " CHECKS PASSED");
    }
}
