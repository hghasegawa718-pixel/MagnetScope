package org.magnetscope.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.GZIPOutputStream;

/** Comprehensive regression & architecture verification suite for MagnetScope 0.1.791. */
public final class Iteration791Test {
    private static int checks = 0;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    private static SearchCore.Source dummySource(final String id, final String label) {
        return new SearchCore.Source() {
            @Override public String id() { return id; }
            @Override public String label() { return label; }
            @Override public List<SearchCore.Result> search(String query, int page) {
                return Collections.emptyList();
            }
        };
    }

    private static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(baos)) {
            gz.write(raw);
        }
        return baos.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        // 1. Single source of truth version UA 0.1.791+
        check(SearchCore.USER_AGENT.startsWith("MagnetScope/0.1.") && SearchCore.USER_AGENT.endsWith(" (public search client)"),
            "SearchCore.USER_AGENT carries valid MagnetScope 0.1.x version");

        // 2. Tri-state softSearchReason classifier (restores RETRY, SourceHealth, and failover)
        check(MainActivity.softSearchReason(null) == null
            && MainActivity.softSearchReason("") == null
            && MainActivity.softSearchReason("来源查询超过 12 秒，已停止等待") == null
            && MainActivity.softSearchReason("HTTP 403") == null
            && MainActivity.softSearchReason("ConnectException: Connection refused") == null
            && MainActivity.softSearchReason("站点返回浏览器验证页") == null,
            "Genuine network, HTTP, challenge, and watchdog errors are NOT masked as soft skips");
        check(MainActivity.softSearchReason("该来源需要配置本机求解桥") != null
            && MainActivity.softSearchReason("OpenBT 家族来源需要配置本机 ALTCHA 求解桥") != null
            && MainActivity.softSearchReason("BitlordSearch 需在搜索源设置中开启浏览器验证") != null
            && MainActivity.softSearchReason("内置浏览器验证通道繁忙，跳过并发排队") != null,
            "Expected unconfigured-bridge and WebView-busy skips return soft reason");

        // 3. GGBasesSource parseCompact crash fix, size unit fix, & resilient fallback
        String ggCompact = "{\"hits\":["
            + "{\"id\":\"101\",\"hash\":\"111111111111111111111111111111111111111a\",\"title\":\"Game A\",\"size\":\"<span class='bc2'>1.70G</span>\",\"date\":\"1710000000\"},"
            + "{\"id\":\"102\",\"hash\":\"222222222222222222222222222222222222222b\",\"title\":\"Game B\",\"size\":\"631M\",\"date\":\"1710000000000\"}"
            + "]}";
        List<SearchCore.Result> ggRows = GGBasesSource.parseCompact(ggCompact);
        check(ggRows.size() == 2
            && ggRows.get(0).sizeBytes > 1_500_000_000L
            && ggRows.get(1).sizeBytes > 600_000_000L
            && "https://www.ggbases.com/down.so?id=101".equals(ggRows.get(0).torrentUrl)
            && ggRows.get(0).dateMs == 1710000000000L
            && ggRows.get(1).dateMs == 1710000000000L,
            "GGBasesSource.parseCompact parses 1-group HTML span & unitless 'G'/'M' sizes without IndexOutOfBoundsException");
        List<SearchCore.Result> ggBridgeRows = GGBasesSource.parseBridge(
            "{\"items\":[{\"id\":\"99\",\"hash\":\"333333333333333333333333333333333333333c\",\"title\":\"RPG\",\"size\":\"1.70G\",\"dateMs\":1710000000}]}",
            "https://www.ggbases.com/");
        check(ggBridgeRows.size() == 1 && ggBridgeRows.get(0).sizeBytes > 1_500_000_000L
            && ggBridgeRows.get(0).dateMs == 1710000000000L,
            "GGBasesSource.parseBridge parses unitless '1.70G' size and normalizes 10-digit epoch");

        // 4. ClttfourSource 0-hit vs challenge, clean sourceFileNames, & bridge fallback
        ClttfourSource clttEmpty = new ClttfourSource(
            url -> "<html><head><title>磁力天堂</title></head><body><form action='/search'></form></body></html>".getBytes(StandardCharsets.UTF_8));
        check(clttEmpty.search("nonexistent_xyz", 1).isEmpty(),
            "ClttfourSource returns empty list on valid 0-hit search page");
        ClttfourSource clttFallback = ClttfourSource.withBridge("http://127.0.0.1:1",
            url -> ("<html><body><div class='result'><h3><a href='/detail/444444444444444444444444444444444444444d.html'>Ubuntu ISO</a></h3>"
                + "<div class='result-info'><span>大小：2.5 GB</span></div></div></body></html>").getBytes(StandardCharsets.UTF_8));
        List<SearchCore.Result> clttRows = clttFallback.search("ubuntu", 1);
        check(clttRows.size() == 1 && clttRows.get(0).sourceFileNames.isEmpty() && clttRows.get(0).sizeBytes > 2_000_000_000L,
            "ClttfourSource falls back to direct fetcher when bridge is offline and keeps sourceFileNames clean");

        // 5. AcademicBridgeSource & ArchiveBridgeSource 0-hit + offline fallback
        AcademicTorrentsSource acadDirect = new AcademicTorrentsSource(url ->
            ("<rss><channel><item><title>Ubuntu Dataset</title><infohash>555555555555555555555555555555555555555e</infohash>"
                + "<link>https://academictorrents.com/details/555555555555555555555555555555555555555e</link><size>1048576</size>"
                + "<description>desc</description></item></channel></rss>").getBytes(StandardCharsets.UTF_8), System::nanoTime);
        AcademicBridgeSource acadBridge = new AcademicBridgeSource("http://127.0.0.1:1", acadDirect);
        check(acadBridge.search("dataset", 1).size() == 1 && acadBridge.search("nomatch_zzz", 1).isEmpty(),
            "AcademicBridgeSource falls back to AcademicTorrentsSource when bridge is offline and returns [] on 0-hit");

        check(ArchiveBridgeSource.parseCompact("{\"hits\":null}").isEmpty(),
            "ArchiveBridgeSource.parseCompact handles null hits gracefully");
        List<SearchCore.Result> archCompact = ArchiveBridgeSource.parseCompact(
            "{\"hits\":[{\"identifier\":\"ubuntu item\",\"hash\":\"666666666666666666666666666666666666666f\",\"title\":\"Ubuntu Archive\","
                + "\"torrentUrl\":\"https://archive.org/download/ubuntu/u.torrent\",\"files\":[\"u.iso\"],\"fileSizes\":{\"u.iso\":4096}}]}");
        check(archCompact.size() == 1
            && archCompact.get(0).sourceFileSizes.get("u.iso") == 4096L
            && "https://archive.org/details/ubuntu%20item".equals(archCompact.get(0).page),
            "ArchiveBridgeSource encodes fallback identifier and preserves fileSizes");

        // 6. EpubLibre & JTorrent compact resilience + SSRF guard
        List<SearchCore.Result> epubRows = EpubLibreSource.parseCompact(
            "{\"hits\":[{\"hash\":\"not_a_hash\"},{\"hash\":\"777777777777777777777777777777777777777a_bad\"},"
                + "{\"hash\":\"777777777777777777777777777777777777777a\",\"title\":\"Don Quijote\"}]}");
        check(epubRows.size() == 1, "EpubLibreSource.parseCompact anchors 40-hex BTIH and skips malformed hashes");
        List<SearchCore.Result> jtRows = JTorrentSource.parseCompact(
            "{\"hits\":[{\"hash\":\"888888888888888888888888888888888888888b\",\"title\":\"Linux\",\"magnet\":\"magnet:?bad=%ZZ\","
                + "\"torrentUrl\":\"http://127.0.0.1:8080/evil.torrent\",\"size\":\"1.2 GB\",\"seeders\":\"15\"}]}");
        check(jtRows.size() == 1 && jtRows.get(0).torrentUrl == null && jtRows.get(0).sizeBytes > 1_000_000_000L && jtRows.get(0).seeders == 15,
            "JTorrentSource.parseCompact recovers from malformed magnet and blocks cleartext/loopback torrentUrl");

        // 7. Adult sources 100% preserved in ALL while excluded from VERIFIED_FAST
        Set<String> observedFast = new HashSet<>(Arrays.asList("nyaa", "zeromagnetv2", "zeromagnet_9mag", "mole", "fanhaolou", "ggbases", "sukebei"));
        for (String adultId : new String[]{"zeromagnetv2", "zeromagnet_9mag", "mole", "fanhaolou", "ggbases", "sukebei"}) {
            SearchCore.Source s = dummySource(adultId, adultId);
            check(SourcePresets.matches(s, SourcePresets.Preset.ALL, observedFast),
                "Adult source '" + adultId + "' remains 100% enabled and available in Preset.ALL");
            check(!SourcePresets.matches(s, SourcePresets.Preset.VERIFIED_FAST, observedFast),
                "Adult source '" + adultId + "' does not leak into Preset.VERIFIED_FAST");
        }
        check(SourcePresets.matches(dummySource("nyaa", "Nyaa"), SourcePresets.Preset.VERIFIED_FAST, observedFast),
            "Non-adult fast source remains active in Preset.VERIFIED_FAST");

        // 8. SearchCore &#038;, readerOrigin, isHttpUrl, decompress cap, B64, SourceHealth
        String wpMag = SearchCore.normalizeMagnet("magnet:?xt=urn:btih:1234567890abcdef1234567890abcdef12345678&#038;dn=Ubuntu+24.04&#038;tr=udp%3A%2F%2Fa.example%3A80%2Fannounce");
        check(wpMag.contains("dn=Ubuntu%2024.04") && wpMag.contains("tr=udp%3A"),
            "normalizeMagnet unescapes WordPress &#038; entities before fragment stripping");
        check("https://site.example/a+b?page=2".equals(SearchCore.readerOrigin("https://r.jina.ai/https%3A%2F%2Fsite.example%2Fa+b?page=2")),
            "readerOrigin preserves literal '+' in path and appends query string");
        check(!SearchCore.isHttpUrl("https://site.example/path with space")
            && !SearchCore.isHttpUrl("https://site.example/path\u0007ctrl"),
            "isHttpUrl rejects spaces and control chars across full URL");

        byte[] bigPayload = new byte[4096];
        Arrays.fill(bigPayload, (byte) 'A');
        byte[] gzPayload = gzip(bigPayload);
        boolean capped = false;
        try {
            SearchCore.decompress(gzPayload, "gzip", 1024);
        } catch (IOException expected) {
            capped = true;
        }
        check(capped, "SearchCore.decompress enforces explicit maxOutBytes smaller than MAX_BYTES");

        boolean b64TruncRejected = false, b64MidPadRejected = false;
        try { B64.decode("abcde"); } catch (IllegalArgumentException expected) { b64TruncRejected = true; }
        try { B64.decode("YW==Yg=="); } catch (IllegalArgumentException expected) { b64MidPadRejected = true; }
        check(b64TruncRejected && b64MidPadRejected, "B64.decode rejects len%4==1 quantum and data after '=' padding");

        SourceHealth.clear();
        long t0 = 1_000_000L;
        SourceHealth.record("slow_src", false, t0);
        SourceHealth.record("slow_src", false, t0 + 100);
        SourceHealth.record("slow_src", false, t0 + 200);
        check(SourceHealth.cooling("slow_src", t0 + 1000) && SourceHealth.activeFailures("slow_src", t0 + 1000) == 3,
            "SourceHealth reports 3 active failures during cooldown");
        long afterCool = t0 + 200 + SourceHealth.COOLDOWN_MS + 1;
        check(!SourceHealth.cooling("slow_src", afterCool) && SourceHealth.activeFailures("slow_src", afterCool) == 0,
            "SourceHealth.activeFailures resets to 0 after cooldown expires so recovery probes get full timeout budget");
        SourceHealth.clear();

        // 9. EpisodeGrouper slash-franchise isolation & hardware/icon guard + MagnetToolkit @source
        SearchCore.Result fateZero = new SearchCore.Result("[Sub] Fate/Zero - 08 [1080p].mkv",
            "magnet:?xt=urn:btih:999999999999999999999999999999999999999a", "", "Nyaa", "");
        SearchCore.Result fateStay = new SearchCore.Result("[Sub] Fate/stay night - 08 [1080p].mkv",
            "magnet:?xt=urn:btih:888888888888888888888888888888888888888a", "", "Nyaa", "");
        List<EpisodeGrouper.Group> fateGroups = EpisodeGrouper.group(Arrays.asList(fateZero, fateStay));
        check(fateGroups.size() == 2, "EpisodeGrouper does NOT merge Fate/Zero and Fate/stay night on unspaced '/'");
        check(EpisodeGrouper.parseEpisodeTag("Samsung Galaxy S24.zip") == null
            && EpisodeGrouper.parseEpisodeTag("Material Icons 32x64.zip") == null,
            "EpisodeGrouper ignores hardware model S24 and icon dimension 32x64");

        MagnetToolkit.QuerySpec onlyTarget = MagnetToolkit.QuerySpec.parse("@nyaa");
        check(onlyTarget.targetSources.isEmpty() && "@nyaa".equals(onlyTarget.upstreamQuery),
            "Single-token @nyaa preserves Iteration735 fallback while MainActivity prompts for keyword");
        check("ubuntu -cam min:1GB".equals(MagnetToolkit.QuerySpec.stripTargetTokens("@nyaa ubuntu -cam min:1GB")),
            "stripTargetTokens removes @source while preserving inline operators");

        System.out.println("ALL " + checks + " CHECKS PASSED");
    }
}
