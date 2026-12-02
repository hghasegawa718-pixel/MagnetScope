package org.magnetscope.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Comprehensive regression suite for MagnetScope 0.1.743 security, ranking, grouping, QR V40, and parser fixes. */
public final class Iteration743Test {
    private static int checks = 0;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    private static SearchCore.Result makeResult(String title, int id, long size, int seeds) {
        String hex = String.format(Locale.ROOT, "%040x", id);
        SearchCore.Result r = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hex, "https://example.org/" + id, "SrcA", "");
        r.sizeBytes = size;
        r.seeders = seeds;
        return r;
    }

    private static void writeBencodeBytes(ByteArrayOutputStream out, byte[] raw) throws IOException {
        out.write((raw.length + ":").getBytes(StandardCharsets.US_ASCII));
        out.write(raw);
    }

    private static void writeBencodeUtf8(ByteArrayOutputStream out, String s) throws IOException {
        writeBencodeBytes(out, s.getBytes(StandardCharsets.UTF_8));
    }

    public static void main(String[] args) throws Exception {
        // 1. Version UA
        check(SearchCore.USER_AGENT.startsWith("MagnetScope/0.1."), "SearchCore.USER_AGENT has valid MagnetScope UA");

        // 2. SSRF & Private/Loopback Host Blocking (including decimal/hex/octal/IPv6-mapped forms)
        for (String badHost : new String[]{
            "", "localhost", "api.localhost", "nas.local", "127.0.0.1", "127.0.53.53",
            "10.0.2.2", "10.255.0.1", "172.16.0.1", "172.31.255.254", "192.168.1.1",
            "169.254.169.254", "100.64.0.1", "0.0.0.0", "224.0.0.1",
            "2130706433", "0x7f000001", "0177.0.0.1",
            "[::1]", "[::]", "[fe80::1]", "[fc00::1]", "[fd12:3456::1]", "[::ffff:127.0.0.1]", "[::ffff:7f00:1]"
        }) {
            check(SearchCore.isBlockedHost(badHost), "isBlockedHost blocks restricted target: " + badHost);
        }
        for (String okHost : new String[]{"nyaa.si", "btdig.com", "example.test", "1.1.1.1", "8.8.8.8"}) {
            check(!SearchCore.isBlockedHost(okHost), "isBlockedHost allows public target: " + okHost);
        }
        check(!SearchCore.canFetchUrl("https://127.0.0.1/search?q=a")
            && !SearchCore.canFetchUrl("https://192.168.1.1/s")
            && !SearchCore.canFetchUrl("https://169.254.169.254/latest/meta-data")
            && SearchCore.canFetchUrl("https://nyaa.si/?page=rss&q=ubuntu"),
            "canFetchUrl enforces SSRF private/loopback protection");
        check(!WebFetcher.isAllowedWebUrl("http://127.0.0.1:8194/v1")
            && !WebFetcher.isAllowedWebUrl("http://10.0.2.2:8192/?url=https://nyaa.si")
            && WebFetcher.isAllowedWebUrl("https://1337x.to/search/ubuntu/1/"),
            "WebFetcher blocks local bridge/LAN origins inside WebView");

        // 3. CustomSource (MagnetPage) authority injection & empty dn= protection
        for (String badTpl : new String[]{
            "https://{q}.evil.org/search",
            "https://example.org:{page}/?q={q}",
            "https://127.0.0.1/?q={q}",
            "https://192.168.0.1/?q={q}",
            "https://user:pass@example.org/?q={q}"
        }) {
            boolean rejected = false;
            try { new SearchCore.MagnetPage("c1", "Custom", badTpl); }
            catch (IllegalArgumentException expected) { rejected = true; }
            check(rejected, "MagnetPage rejects unsafe template: " + badTpl);
        }
        String emptyDnHtml = "<div class='row'><h3 class='title'>Real Scraped Title</h3>"
            + "<a href='magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&amp;dn='>Magnet</a></div>";
        List<SearchCore.Result> parsedEmptyDn = SearchCore.parseMagnetPage(emptyDnHtml, "https://example.org/s", "Custom", false);
        check(parsedEmptyDn.size() == 1 && "Real Scraped Title".equals(parsedEmptyDn.get(0).title),
            "parseMagnetPage preserves HTML title when magnet dn= is empty");

        // 4. SolverBridge strict URI normalization, LRU cap, and whitespace Base64
        for (String badBridge : new String[]{
            "http://127.0.0.1:8191@evil.com:80",
            "http://127.0.0.1:8191/admin/secret",
            "http://127.0.0.1:8191?redirect=evil",
            "https://127.0.0.1:8191",
            "http://192.168.1.5:8191"
        }) {
            boolean rejected = false;
            try { SolverBridge.normalize(badBridge); }
            catch (IOException expected) { rejected = true; }
            check(rejected, "SolverBridge.normalize rejects malformed/spoofed bridge: " + badBridge);
        }
        check("http://127.0.0.1:8191".equals(SolverBridge.normalize("http://127.0.0.1:8191/"))
            && "http://10.0.2.2:8194".equals(SolverBridge.normalize("http://10.0.2.2:8194,http://127.0.0.1:8191")),
            "SolverBridge.normalize canonicalizes loopback and emulator endpoints");

        SolverBridge.clearSolvedCache();
        SolverBridge lruBridge = new SolverBridge("http://127.0.0.1:8191",
            u -> new byte[0],
            (u, b) -> "{\"status\":\"ok\",\"solution\":{\"status\":200,\"response\":\"<html><a href='magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567'>m</a></html>\"}}".getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 35; i++) {
            lruBridge.get("https://example.org/page/" + i);
        }
        check(SolverBridge.cachedSolvedCount() <= 24, "SolverBridge SOLVED cache enforces 24-entry LRU cap");
        SolverBridge.clearSolvedCache();

        List<byte[]> wsB64 = SolverBridge.parseBytesBatch("{\"status\":\"ok\",\"solution\":{\"response\":[\"aGVs\\r\\nbG8=\"]}}");
        check(wsB64.size() == 1 && "hello".equals(new String(wsB64.get(0), StandardCharsets.UTF_8)),
            "SolverBridge.parseBytesBatch tolerates MIME line breaks in base64");

        // 5. BridgeDetector HTTP relay contract check
        check(BridgeDetector.isRelayOk(502, "ValueError: only https upstream")
            && BridgeDetector.isRelayOk(400, "missing url parameter")
            && !BridgeDetector.isRelayOk(200, "<html>Router Admin</html>")
            && !BridgeDetector.isRelayOk(404, "Not Found"),
            "BridgeDetector.isRelayOk distinguishes real relay from unrelated open port 8192");

        // 6. BEP-52 v2 UTF-8 file tree + 600-tracker v1 .torrent import cap
        ByteArrayOutputStream v2Out = new ByteArrayOutputStream();
        v2Out.write('d');
        writeBencodeUtf8(v2Out, "info");
        v2Out.write('d');
        writeBencodeUtf8(v2Out, "file tree");
        v2Out.write('d');
        writeBencodeUtf8(v2Out, "..");
        v2Out.write("d0:d6:lengthi99eee".getBytes(StandardCharsets.US_ASCII));
        writeBencodeUtf8(v2Out, "剧集目录");
        v2Out.write('d');
        writeBencodeUtf8(v2Out, "第01集 简繁字幕.mkv");
        v2Out.write("d0:d6:lengthi1048576eeee".getBytes(StandardCharsets.US_ASCII));
        v2Out.write('e');
        writeBencodeUtf8(v2Out, "meta version");
        v2Out.write("i2e".getBytes(StandardCharsets.US_ASCII));
        writeBencodeUtf8(v2Out, "name");
        writeBencodeUtf8(v2Out, "测试剧集");
        writeBencodeUtf8(v2Out, "piece length");
        v2Out.write("i16384ee".getBytes(StandardCharsets.US_ASCII));
        v2Out.write('e');
        SearchCore.Result v2Parsed = SearchCore.torrent(v2Out.toByteArray(), "LocalTest");
        check(v2Parsed.sourceFileNames.contains("剧集目录/第01集 简繁字幕.mkv")
            && !v2Parsed.sourceFileNames.contains("..")
            && v2Parsed.sizeBytes == 1048576L,
            "BEP-52 v2 file tree decodes UTF-8 CJK path segments cleanly and skips '..'");

        ByteArrayOutputStream manyTr = new ByteArrayOutputStream();
        manyTr.write('d');
        writeBencodeUtf8(manyTr, "announce-list");
        manyTr.write('l');
        for (int i = 0; i < 600; i++) {
            manyTr.write('l');
            writeBencodeUtf8(manyTr, "udp://tracker" + i + ".example.org:6969/announce");
            manyTr.write('e');
        }
        manyTr.write('e');
        writeBencodeUtf8(manyTr, "creation date");
        manyTr.write("i1700000000e".getBytes(StandardCharsets.US_ASCII));
        writeBencodeUtf8(manyTr, "info");
        manyTr.write('d');
        writeBencodeUtf8(manyTr, "length");
        manyTr.write("i4096e".getBytes(StandardCharsets.US_ASCII));
        writeBencodeUtf8(manyTr, "name");
        writeBencodeUtf8(manyTr, "mega-trackers.iso");
        writeBencodeUtf8(manyTr, "piece length");
        manyTr.write("i16384e".getBytes(StandardCharsets.US_ASCII));
        writeBencodeUtf8(manyTr, "pieces");
        writeBencodeBytes(manyTr, new byte[20]);
        manyTr.write("ee".getBytes(StandardCharsets.US_ASCII));
        SearchCore.Result trCapped = SearchCore.torrent(manyTr.toByteArray(), "LocalTest");
        check(MagnetToolkit.countTrackers(trCapped.magnet) == 64 && trCapped.magnet.length() <= 28000,
            "600-tracker .torrent imports cleanly with 64-tracker cap instead of failing 32KB magnet limit");

        // 7. SearchRanking Simplified <-> Traditional relevance
        SearchRanking rankCjk = new SearchRanking("药屋少女");
        SearchCore.Result rUnrelated = makeResult("普通动作电影 1080p", 1, 2_000_000_000L, 50);
        SearchCore.Result rTradMatch = makeResult("藥屋少女的呢喃 第01集 1080p", 2, 1_000_000_000L, 50);
        List<SearchCore.Result> rankedCjk = rankCjk.sort(Arrays.asList(rUnrelated, rTradMatch), SearchRanking.Order.RELEVANCE);
        check(rankedCjk.get(0) == rTradMatch, "SearchRanking scores Traditional CJK title as full match for Simplified query");

        // 8. EpisodeGrouper multi-series separation
        SearchCore.Result sevA = makeResult("Severance S01E01 2160p HDR", 10, 4_000_000_000L, 100);
        SearchCore.Result sevB = makeResult("Severance S01E01 1080p WEB-DL", 11, 1_500_000_000L, 80);
        SearchCore.Result falA = makeResult("Fallout S01E01 2160p HDR", 12, 4_100_000_000L, 95);
        List<EpisodeGrouper.Group> multiShow = EpisodeGrouper.group(Arrays.asList(sevA, sevB, falA));
        check(multiShow.size() == 2 && multiShow.get(0).variants.size() == 2 && multiShow.get(1).primary == falA,
            "EpisodeGrouper keeps Severance S01E01 and Fallout S01E01 in separate groups");

        SearchCore.Result friA = makeResult("[NC-Raws] 葬送的芙莉莲 - 08 [1080p].mkv", 13, 800_000_000L, 50);
        SearchCore.Result friB = makeResult("[LoliHouse] 葬送的芙莉莲 [08][WebRip 1080p].mkv", 14, 750_000_000L, 45);
        SearchCore.Result dunA = makeResult("[ANi] 迷宫饭 - 08 [1080P].mp4", 15, 600_000_000L, 40);
        List<EpisodeGrouper.Group> multiAnime = EpisodeGrouper.group(Arrays.asList(friA, friB, dunA));
        check(multiAnime.size() == 2 && multiAnime.get(0).variants.size() == 2 && multiAnime.get(1).primary == dunA,
            "EpisodeGrouper merges same anime across fansub groups while separating different anime EP08");

        // 9. SourcePresets.CHINESE excludes non-Chinese parenthetical annotations & adult labels
        SearchCore.Source esSrc = new SearchCore.Source() {
            public String id() { return "dontorrent"; }
            public String label() { return "DonTorrent（西班牙语）"; }
            public List<SearchCore.Result> search(String q, int p) { return Collections.emptyList(); }
        };
        SearchCore.Source adultSrc = new SearchCore.Source() {
            public String id() { return "fanhaolou"; }
            public String label() { return "粉丝番号楼（成人）"; }
            public List<SearchCore.Result> search(String q, int p) { return Collections.emptyList(); }
        };
        SearchCore.Source cnSrc = new SearchCore.Source() {
            public String id() { return "custom_cn"; }
            public String label() { return "极速磁力站（镜像）"; }
            public List<SearchCore.Result> search(String q, int p) { return Collections.emptyList(); }
        };
        check(!SourcePresets.matches(esSrc, SourcePresets.Preset.CHINESE)
            && !SourcePresets.matches(adultSrc, SourcePresets.Preset.CHINESE)
            && SourcePresets.matches(cnSrc, SourcePresets.Preset.CHINESE),
            "SourcePresets.CHINESE filters out Spanish/adult annotations while keeping genuine Chinese labels");

        // 10. SourceHealth natural cooldown expiry resets strike count
        SourceHealth.clear();
        long t0 = 50_000L;
        SourceHealth.record("flaky_src", false, t0);
        SourceHealth.record("flaky_src", false, t0);
        SourceHealth.record("flaky_src", false, t0);
        check(SourceHealth.cooling("flaky_src", t0 + 1000L), "3 strikes trigger cooldown");
        long afterExpiry = t0 + SourceHealth.COOLDOWN_MS + 100L;
        SourceHealth.record("flaky_src", false, afterExpiry);
        check(!SourceHealth.cooling("flaky_src", afterExpiry + 10L) && SourceHealth.failures("flaky_src") == 1,
            "single failure after natural cooldown expiry starts at strike 1 instead of immediately re-locking");
        SourceHealth.clear();

        // 11. SearchSessionCache deep snapshot isolation
        SearchSessionCache cache = new SearchSessionCache(4, 60_000L);
        SearchCore.Result origRow = makeResult("Ubuntu 24.04 LTS", 30, 5_000_000_000L, 42);
        Map<String, SearchCore.Result> mapIn = new LinkedHashMap<>();
        mapIn.put(origRow.key, origRow);
        String cKey = SearchSessionCache.makeKey("ubuntu", "all", "");
        cache.put(new SearchSessionCache.Snapshot(cKey, "ubuntu", "ubuntu", "all", "", false, "", t0,
            1, "", 0, 0, false, 0, 0, mapIn, null, null, null, null, null));
        origRow.seeders = 9999;
        origRow.title = "MUTATED_OUTSIDE";
        SearchSessionCache.Snapshot snap1 = cache.get(cKey, t0 + 100L);
        check(snap1 != null && snap1.results.get(origRow.key).seeders == 42
            && "Ubuntu 24.04 LTS".equals(snap1.results.get(origRow.key).title),
            "SearchSessionCache isolates stored snapshot from external Result mutation");
        snap1.results.get(origRow.key).seeders = 7777;
        SearchSessionCache.Snapshot snap2 = cache.get(cKey, t0 + 200L);
        check(snap2 != null && snap2.results.get(origRow.key).seeders == 42,
            "SearchSessionCache.get returns isolated Result copies across repeated reads");

        // 12. MagnetToolkit: >30-file blocklist, bracketed anime cleanSearchTitle, seeds:N & "exact phrase"
        SearchCore.Result pack50 = makeResult("Clean Pack Name", 40, 8_000_000_000L, 10);
        for (int i = 1; i <= 44; i++) pack50.addFileName("episode_" + i + ".mkv");
        pack50.addFileName("episode_45_加微信领福利.txt");
        check(MagnetToolkit.matchesBlocklist(pack50, MagnetToolkit.parseBlocklist("加微信")),
            "matchesBlocklist inspects file #45 without 30-file truncation");

        String rescuedAnime = MagnetToolkit.cleanSearchTitle("[桜都字幕组][葬送的芙莉莲 / Sousou no Frieren][08][1080P][简繁内嵌].mkv");
        check("葬送的芙莉莲".equals(rescuedAnime),
            "cleanSearchTitle rescues core title from fully-bracketed CJK anime release: got '" + rescuedAnime + "'");
        String completeBook = MagnetToolkit.cleanSearchTitle("The Complete Works of William Shakespeare.epub");
        check("The Complete Works of William Shakespeare".equals(completeBook),
            "cleanSearchTitle preserves 'The Complete Works...' without chopping at 'Complete': got '" + completeBook + "'");

        MagnetToolkit.QuerySpec powerSpec = MagnetToolkit.QuerySpec.parse("ubuntu \"desktop amd64\" seeds:15 min:5G max:1G -beta -!");
        check("ubuntu desktop amd64".equals(powerSpec.upstreamQuery)
            && powerSpec.minSeeders == 15
            && powerSpec.exactPhrases.equals(Collections.singletonList("desktop amd64"))
            && powerSpec.excludeTerms.equals(Collections.singletonList("beta")),
            "QuerySpec parses quoted phrase, seeds:15, and ignores punctuation-only '-!'");
        MagnetToolkit.ResultFilter rf = new MagnetToolkit.ResultFilter();
        rf.applyQueryOperators(powerSpec);
        check(rf.minSizeBytes == 1_000_000_000L && rf.maxSizeBytes == 5_000_000_000L && rf.minSeeders == 15,
            "ResultFilter.applyQueryOperators auto-normalizes inverted min:5G max:1G bounds");
        check(rf.matches(makeResult("Ubuntu 24.04 Desktop AMD64 Official", 41, 3_000_000_000L, 20))
            && !rf.matches(makeResult("Ubuntu 24.04 AMD64 Desktop Official", 42, 3_000_000_000L, 20))
            && !rf.matches(makeResult("Ubuntu 24.04 Desktop AMD64 Official", 43, 3_000_000_000L, 8)),
            "ResultFilter enforces exact quoted phrase order and minimum seeders");

        // 13. MiniQrCode ISO/IEC 18004 V21..V40 (up to 2,953 bytes)
        check(MiniQrCode.dataCapacityBytes(40) == 2956, "QR V40-L data codewords equal 2956 (2953 payload bytes)");
        check(Arrays.equals(MiniQrCode.alignmentPositions(32), new int[]{6, 34, 60, 86, 112, 138}),
            "QR V32 special alignment pattern step=26 matches ISO/IEC 18004 Annex E");
        StringBuilder hugeMag = new StringBuilder("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Ubuntu_24.04_LTS_Full_Archive");
        for (int i = 0; i < 38; i++) {
            hugeMag.append("&tr=udp%3A%2F%2Ftracker").append(i).append(".opentrackr.example.org%3A1337%2Fannounce");
        }
        check(hugeMag.length() > 1800 && hugeMag.length() < 2900, "test magnet exceeds old 858B V20 limit (" + hugeMag.length() + "B)");
        MiniQrCode qrHuge = MiniQrCode.encode(hugeMag.toString());
        check(qrHuge.version >= 28 && qrHuge.version <= 40 && qrHuge.size == 17 + 4 * qrHuge.version,
            "MiniQrCode encodes 2KB+ multi-tracker magnet cleanly into V" + qrHuge.version);

        // 14. Metadata & encoding fixes across MagnetSearchApi, ClgouApi, Nnmclub
        MagnetSearchApiSource msSrc = new MagnetSearchApiSource("ms_test", "Magnet-Search", "https://magnet-search.com", url -> {
            if (url.contains("/api/searchByKeyword/")) {
                return ("{\"items\":[{\"_source\":{\"infohash\":\"fedcba9876543210fedcba9876543210fedcba98\",\"name\":\"Ubuntu ISO\",\"createTime\":1700000000}}]}").getBytes(StandardCharsets.UTF_8);
            }
            return "var searchSalt = 'salt123';".getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> msRows = msSrc.search("ubuntu", 1);
        check(msRows.size() == 1 && msRows.get(0).sizeBytes == -1L && msRows.get(0).dateMs == 1_700_000_000_000L,
            "MagnetSearchApiSource defaults missing size to -1L and converts 10-digit Unix seconds to ms");

        String clgouJson = "{\"code\":\"SUCCESS\",\"data\":{\"list\":[{\"hash\":\"fedcba9876543210fedcba9876543210fedcba98\",\"name\":\"Test\",\"size\":2097152,\"created_at\":\"2026-04-15\"}]}}";
        List<SearchCore.Result> clgouRows = ClgouApiSource.parse(clgouJson.getBytes(StandardCharsets.UTF_8), "test");
        check(clgouRows.size() == 1 && clgouRows.get(0).sizeBytes == 2097152L && clgouRows.get(0).dateMs > 0,
            "ClgouApiSource populates sizeBytes and dateMs");
        boolean clgouLanBlocked = false;
        try { ClgouApiSource.forceHttps("https://clgou.com/search/?q=a", "http://192.168.1.1/x"); }
        catch (IOException expected) { clgouLanBlocked = true; }
        check(clgouLanBlocked, "ClgouApiSource.forceHttps blocks RFC1918 LAN redirect");

        String nnmRu = NnmclubSource.searchUrl("матрица", 1);
        check(nnmRu.contains("%EC%E0%F2%F0%E8%F6%E0") && !nnmRu.contains("%D0%BC"),
            "NnmclubSource encodes Cyrillic queries in Windows-1251: " + nnmRu);

        System.out.println("ALL " + checks + " ITERATION 743 CHECKS PASSED");
    }
}
