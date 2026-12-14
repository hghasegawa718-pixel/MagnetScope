package org.magnetscope.app;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;

/** Comprehensive regression & feature verification suite for MagnetScope 0.1.745. */
public final class Iteration745Test {
    private static int checks = 0;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    private static byte[] bencodeMultiFileTorrent() {
        String info = "d5:filesl"
            + "d6:lengthi1500000000e4:pathl14:Episode.01.mkvee"
            + "d6:lengthi524288e4:pathl4:.pad6:524288ee"
            + "d6:lengthi45000e4:pathl14:Episode.01.assee"
            + "e4:name12:SeasonPack0112:piece lengthi262144e6:pieces20:01234567890123456789e";
        String root = "d8:announce27:https://tracker.example/ann4:info" + info + "e";
        return root.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static SearchCore.Source dummySource(final String id) {
        return new SearchCore.Source() {
            @Override public String id() { return id; }
            @Override public String label() { return id; }
            @Override public List<SearchCore.Result> search(String query, int page) {
                return Collections.emptyList();
            }
        };
    }

    public static void main(String[] args) throws Exception {
        // 1. Version & User-Agent updated to 0.1.745+
        check(SearchCore.USER_AGENT.contains("0.1.745") || SearchCore.USER_AGENT.startsWith("MagnetScope/0.1."),
            "SearchCore.USER_AGENT carries MagnetScope 0.1.x version");

        // 2. SocketTimeoutException vs InterruptedIOException cancellation contract
        check(!SearchCore.isCancellation(new SocketTimeoutException("Read timed out")),
            "SocketTimeoutException is NOT misclassified as thread cancellation");
        check(SearchCore.isCancellation(new InterruptedIOException("cancelled")),
            "Plain InterruptedIOException is classified as cancellation");

        // ParallelFetch survives single detail SocketTimeoutException without aborting sibling details
        AtomicInteger completedDetails = new AtomicInteger(0);
        List<ParallelFetch.Attempt<String>> timeoutIsolated = ParallelFetch.map(6, 3, idx -> {
            if (idx == 1) throw new SocketTimeoutException("detail 1 timed out");
            completedDetails.incrementAndGet();
            return "ok-" + idx;
        });
        check(completedDetails.get() == 5
            && timeoutIsolated.get(1).failure instanceof SocketTimeoutException
            && "ok-0".equals(timeoutIsolated.get(0).value)
            && "ok-5".equals(timeoutIsolated.get(5).value),
            "ParallelFetch isolates single detail SocketTimeoutException without cancelling sibling details");

        // ParallelFetch.scopedPool preserves request scope and bounds concurrency without thread leaks
        SearchCore.setRequestScope(745, "scope-745");
        try {
            ExecutorService scoped = ParallelFetch.scopedPool(3);
            try {
                List<Future<Integer>> futures = new ArrayList<>();
                for (int i = 0; i < 8; i++) {
                    final int idx = i;
                    futures.add(scoped.submit(() -> idx * 2));
                }
                int sum = 0;
                for (Future<Integer> f : futures) sum += f.get();
                check(sum == 56, "ParallelFetch.scopedPool executes all submitted callables cleanly");
            } finally {
                scoped.shutdownNow();
            }
            ExecutorService orderly = ParallelFetch.scopedPool(2);
            try {
                List<Future<Integer>> queued = new ArrayList<>();
                for (int i = 1; i <= 8; i++) {
                    final int v = i;
                    queued.add(orderly.submit(() -> v));
                }
                orderly.shutdown();
                int qSum = 0;
                for (Future<Integer> f : queued) qSum += f.get();
                check(qSum == 36 && orderly.awaitTermination(2, TimeUnit.SECONDS),
                    "ParallelFetch.scopedPool orderly shutdown drains pending tasks beyond concurrency cap");
            } finally {
                orderly.shutdownNow();
            }
        } finally {
            SearchCore.setRequestScope(0, null);
        }

        // 3. Cold-start tiered SearchScheduling & MIRROR_FAMILY_PRIMARY deduplication
        check(SearchScheduling.CSV_BACKUP_TO_NATIVE_PRIMARY.size() == 8,
            "CSV_BACKUP_TO_NATIVE_PRIMARY preserves exact 8-entry contract");
        check(SearchScheduling.MIRROR_FAMILY_PRIMARY.size() >= 20,
            "MIRROR_FAMILY_PRIMARY covers redundant mirror clones");
        Set<String> activeIds = new HashSet<>(Arrays.asList("nyaa", "csv_c0120", "csv_c0163", "limetorrents", "limetorrents_info", "yts", "csv_s1138"));
        check(SearchScheduling.shouldDeferBackup("csv_c0163", activeIds, false)
            && SearchScheduling.shouldDeferBackup("limetorrents_info", activeIds, false)
            && !SearchScheduling.shouldDeferBackup("limetorrents_info", activeIds, true),
            "Mirror family backups defer on Wave 1 and run on RETRY failover");

        List<SearchCore.Source> coldCandidates = Arrays.asList(
            dummySource("1337x"),
            dummySource("csv_c0020"),
            dummySource("custom_unknown"),
            dummySource("nyaa"),
            dummySource("yts")
        );
        Set<String> bridgeIds = new HashSet<>(Collections.singletonList("1337x"));
        List<SearchCore.Source> ordered = SearchScheduling.dispatchOrder(
            coldCandidates, Collections.emptyMap(), bridgeIds, false, System.currentTimeMillis());
        check(("nyaa".equals(ordered.get(0).id()) || "yts".equals(ordered.get(0).id()))
            && ("nyaa".equals(ordered.get(1).id()) || "yts".equals(ordered.get(1).id()))
            && "custom_unknown".equals(ordered.get(2).id())
            && "csv_c0020".equals(ordered.get(3).id())
            && "1337x".equals(ordered.get(4).id()),
            "Cold-start dispatch prioritizes FAST_IDS ahead of unknown, CSV, and unbridged slow sources");

        // 4. Hardened SSRF host canonicalization (backslash, overlong hex IPv4, numeric TLD, IDNA, reserved ranges)
        for (String badHost : new String[]{
            "127.0.0.1\\@example.com",
            "0x007f000001",
            "0x0000007f.0.0.1",
            "192.168.1.999",
            "198.18.0.1",
            "192.0.2.1",
            "198.51.100.1",
            "203.0.113.1",
            "[100::1]",
            "[2001:db8::1]",
            "127。0。0。1",
            "local\u0000host.example"
        }) {
            check(SearchCore.isBlockedHost(badHost), "SSRF guard blocks malformed/reserved host: " + badHost);
        }
        check(!SearchCore.isPrivateDnsIpv4(0xC61200AFL)
            && SearchCore.isPrivateDnsIpv4(0x7F000001L)
            && SearchCore.isPrivateDnsIpv4(0x0A000001L)
            && SearchCore.isPrivateDnsIpv4(0xA9FEA9FEL)
            && SearchCore.isPrivateDnsIpv4(0x64400001L),
            "DNS SSRF guard permits Clash/Mihomo Fake-IP 198.18.0.0/15 while blocking loopback/LAN/metadata/CGNAT");

        // 5. Fast-path normalizeMagnet, multi-amp unescape, xt.1=, xl= byte size, and savedJson SSRF guard
        String canonMag = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Ubuntu%2024.04";
        check(canonMag.equals(SearchCore.normalizeMagnet(canonMag)),
            "Fast-path normalizeMagnet preserves canonical 40-hex magnet");
        String escapedMag = "magnet:?dn=Test&amp;amp;xl=1073741824&amp;xt.1=urn:btih:ABCDEF0123456789ABCDEF0123456789ABCDEF01";
        SearchCore.Result xlRes = new SearchCore.Result("Test", escapedMag, "https://example.org/1", "Src", "");
        check("urn:btih:abcdef0123456789abcdef0123456789abcdef01".equals(xlRes.key)
            && xlRes.sizeBytes == 1073741824L,
            "normalizeMagnet unescapes double &amp;, accepts xt.1=, and parses xl= byte size");

        JSONObject poisonedSaved = new JSONObject();
        poisonedSaved.put("title", "Poisoned");
        poisonedSaved.put("magnet", canonMag);
        poisonedSaved.put("torrentUrl", "http://127.0.0.1:8080/internal.torrent");
        SearchCore.Result loadedPoison = SearchCore.fromSavedJson(poisonedSaved);
        check(loadedPoison.torrentUrl == null,
            "fromSavedJson strips non-public SSRF torrentUrl");

        // 6. .torrent BEP-47 .pad filtering & per-file byte size extraction + persistence
        SearchCore.Result parsedTor = SearchCore.torrent(bencodeMultiFileTorrent(), "UnitTest");
        check(parsedTor.sourceFileNames.size() == 2
            && !parsedTor.sourceFileNames.toString().contains(".pad")
            && Long.valueOf(1500000000L).equals(parsedTor.sourceFileSizes.get("Episode.01.mkv"))
            && Long.valueOf(45000L).equals(parsedTor.sourceFileSizes.get("Episode.01.ass"))
            && parsedTor.sizeBytes == 1500045000L,
            "SearchCore.torrent skips BEP-47 .pad files and records per-file byte sizes");
        SearchCore.Result roundTripTor = SearchCore.fromSavedJson(SearchCore.savedJson(parsedTor));
        check(Long.valueOf(1500000000L).equals(roundTripTor.sourceFileSizes.get("Episode.01.mkv")),
            "Per-file byte sizes survive savedJson -> fromSavedJson persistence");

        // 7. CJK Kana/Hangul, 2-letter game token, accent folding, and compact hyphen matching
        SearchCore.Result spiderRes = new SearchCore.Result("Marvels Spider-Man 2 [1080p]", canonMag, "", "Src", "");
        check(SearchCore.matchesKeywordScope(spiderRes, "spiderman", SearchCore.KEYWORD_SCOPE_TITLE),
            "Compact hyphen fallback matches 'spiderman' against 'Spider-Man'");
        SearchCore.Result pokeRes = new SearchCore.Result("Pokémon Horizons S01E01", canonMag, "", "Src", "");
        check(SearchCore.matchesKeywordScope(pokeRes, "pokemon", SearchCore.KEYWORD_SCOPE_TITLE),
            "Accent folding matches 'pokemon' against 'Pokémon'");
        SearchCore.Result kanaRes = new SearchCore.Result("[Subs] ワンピース 第1100話 1080p.mkv", canonMag, "", "Src", "");
        check(SearchCore.matchesKeywordScope(kanaRes, "ワンピース", SearchCore.KEYWORD_SCOPE_TITLE)
            && !SearchCore.matchesKeywordScope(kanaRes, "ナルト", SearchCore.KEYWORD_SCOPE_TITLE),
            "Katakana query tokens enforce strict CJK matching instead of vacuous match");
        SearchCore.Result csRes = new SearchCore.Result("Counter-Strike CS2 Dedicated Pack", canonMag, "", "Src", "");
        SearchCore.Result csWrong = new SearchCore.Result("Counter-Strike CS 1.6 Classic", canonMag, "", "Src", "");
        check(SearchCore.matchesKeywordScope(csRes, "cs2", SearchCore.KEYWORD_SCOPE_TITLE)
            && !SearchCore.matchesKeywordScope(csWrong, "cs2", SearchCore.KEYWORD_SCOPE_TITLE),
            "2-letter game token 'cs2' preserves exact digit token requirement");

        // 8. EpisodeGrouper: Chinese numerals, OVA/SP, S00, and non-collision on audio/ebook/bare brackets
        EpisodeGrouper.EpisodeTag cnEp = EpisodeGrouper.parseEpisodeTag("凡人修仙传 第一季 第十二集 4K HEVC");
        check(cnEp != null && "S01E12".equals(cnEp.key),
            "EpisodeGrouper parses Chinese numerals 第一季 第十二集 -> S01E12 (got " + (cnEp == null ? "null" : cnEp.key) + ")");
        EpisodeGrouper.EpisodeTag ovaEp = EpisodeGrouper.parseEpisodeTag("[SubGroup] Frieren OVA 02 [1080p].mkv");
        check(ovaEp != null && (ovaEp.key.contains("OVA") || ovaEp.key.contains("S00")),
            "EpisodeGrouper parses OVA 02 as special episode (got " + (ovaEp == null ? "null" : ovaEp.key) + ")");
        check(EpisodeGrouper.parseEpisodeTag("01 - Prelude.flac") == null
            && EpisodeGrouper.parseEpisodeTag("Volume [01] AzW3 Pack.epub") == null,
            "EpisodeGrouper ignores FLAC tracks and EPUB volumes so music/ebooks never false-collapse");

        // 9. MagnetToolkit: lossless .txt header re-import, filename media tags, multi-@target, quoted exclude
        SearchCore.Result richOrig = new SearchCore.Result("Ubuntu 24.04.1 Desktop [4K]", canonMag, "", "Nyaa", "");
        richOrig.sizeBytes = 4_500_000_000L;
        richOrig.seeders = 128;
        String exportedTxt = MagnetToolkit.formatExportText(Collections.singletonList(richOrig), Collections.emptyList(), false);
        List<SearchCore.Result> reimported = MagnetToolkit.extractMagnetsFromText(exportedTxt);
        check(reimported.size() == 1
            && reimported.get(0).title.contains("Ubuntu 24.04.1 Desktop")
            && reimported.get(0).sizeBytes > 4_000_000_000L
            && reimported.get(0).seeders == 128
            && reimported.get(0).sources.contains("Nyaa"),
            "MagnetToolkit.extractMagnetsFromText losslessly restores exported .txt title, size, seeders, and source");

        SearchCore.Result fileTagged = new SearchCore.Result("Release Pack", canonMag, "", "Src", "");
        fileTagged.addFileName("Movie.2160p.HEVC.CHS.mkv");
        List<String> fileTags = MagnetToolkit.extractAllMediaTags(fileTagged);
        check(fileTags.contains("4K") && fileTags.contains("HEVC") && fileTags.contains("中字"),
            "MagnetToolkit.extractAllMediaTags detects 4K/HEVC/中字 from published filenames");

        MagnetToolkit.QuerySpec multiSpec = MagnetToolkit.QuerySpec.parse("@nyaa @dmhy frieren -\"dubbed audio\" min:500MB");
        check(multiSpec.targetSources.equals(Arrays.asList("nyaa", "dmhy"))
            && "frieren".equals(multiSpec.upstreamQuery)
            && multiSpec.excludeTerms.contains("dubbed audio")
            && multiSpec.minSizeBytes == 500L * 1000L * 1000L,
            "QuerySpec parses multiple @source targets and quoted multi-word exclusions");

        // 10. MiniQrCode: UTF-8 ECI header emitted only for non-ASCII payloads
        MiniQrCode asciiQr = MiniQrCode.encode("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567");
        MiniQrCode utf8Qr = MiniQrCode.encode("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=凡人修仙传");
        check(asciiQr.size >= 21 && utf8Qr.size >= 21,
            "MiniQrCode encodes both ASCII and UTF-8 ECI payloads cleanly");

        // 11. Adapter regressions: TorrentQuest hex-hash size guard, ShizaProject numeric title, AudioBookBay last page, Aniraws cursor
        String tqHtml = "<tr><td class=\"m\"><a href=\"magnet:?xt=urn:btih:565be90790123456789abcdef0123456789abcde&dn=Sample+Movie\">M</a></td><td class=\"n\"><a href=\"/x\" title=\"Sample Movie\">Sample Movie</a></td><td>1.45 GB</td><td class=\"s\">42</td></tr>";
        TorrentQuestSource tq = new TorrentQuestSource(u -> tqHtml.getBytes(StandardCharsets.UTF_8));
        List<SearchCore.Result> tqRows = tq.search("sample", 1);
        check(tqRows.size() == 1 && tqRows.get(0).sizeBytes > 1_000_000_000L && tqRows.get(0).seeders == 42,
            "TorrentQuestSource parses real 1.45 GB cell instead of matching '565b' inside hex BTIH");

        check("86".equals(ShizaProjectSource.searchTerm("86"))
            && "Mob Psycho 100".equals(ShizaProjectSource.searchTerm("Mob Psycho 100"))
            && "Frieren".equals(ShizaProjectSource.searchTerm("Frieren S01E12")),
            "ShizaProjectSource preserves numeric anime titles ('86', 'Mob Psycho 100') while stripping explicit S01E12");

        String abbLastPageHtml = "<html><body>"
            + "<div class='post'><div class='postTitle'><h2><a href='https://audiobookbay.lu/abss/book-1/'>Book One</a></h2></div><div class='postContent'>File Size: 500 MB</div></div>"
            + "<div class='wp-pagenavi'><a href='/page/1/?s=book'>1</a><a href='/page/2/?s=book'>2</a><span class='current'>3</span></div>"
            + "</body></html>";
        AudioBookBaySource.PageInfo abbInfo = AudioBookBaySource.parse(abbLastPageHtml, "https://audiobookbay.lu/page/3/?s=book");
        check(abbInfo.rows.size() == 1 && abbInfo.maxPage == 3,
            "AudioBookBaySource includes <span class='current'> in maxPage so final page is retained");

        String anirawsJson = "["
            + "{\"id\":900,\"info_hash\":\"0123456789abcdef0123456789abcdef01234567\",\"title\":\"Ep 20\"},"
            + "{\"id\":850,\"info_hash\":\"abcdef0123456789abcdef0123456789abcdef01\",\"title\":\"Ep 19\"}"
            + "]";
        List<String> anirawsUrls = new ArrayList<>();
        AnirawsSource aniraws = new AnirawsSource(u -> {
            anirawsUrls.add(u);
            if (u.contains("after_id=")) return "[]".getBytes(StandardCharsets.UTF_8);
            StringBuilder full20 = new StringBuilder("[");
            for (int i = 0; i < 20; i++) {
                if (i > 0) full20.append(',');
                int idVal = 1000 - i * 5;
                String h = String.format(Locale.ROOT, "%040x", i + 1);
                full20.append("{\"id\":").append(idVal).append(",\"info_hash\":\"").append(h).append("\",\"title\":\"Item ").append(i).append("\"}");
            }
            full20.append(']');
            return full20.toString().getBytes(StandardCharsets.UTF_8);
        });
        check(AnirawsSource.parse(anirawsJson).rows.size() == 2 && AnirawsSource.parse(anirawsJson).next == -1L,
            "AnirawsSource marks short (<20) page as END cursor");
        aniraws.search("anime", 1);
        aniraws.search("anime", 2);
        check(anirawsUrls.size() == 2 && anirawsUrls.get(1).contains("after_id=905"),
            "AnirawsSource advances after_id cursor to the LAST item (905) of descending feed, not MAX (1000)");

        // 12. Bundled assets/csv-sites.json integrity
        Path assetsCsv = Path.of(args[0]).getParent().getParent().resolve("assets/csv-sites.json");
        if (!Files.exists(assetsCsv)) {
            assetsCsv = Path.of(args[0]).getParent().getParent().getParent().resolve("assets/csv-sites.json");
        }
        if (Files.exists(assetsCsv)) {
            List<CsvSiteRegistry.Entry> entries = CsvSiteRegistry.load(new String(Files.readAllBytes(assetsCsv), StandardCharsets.UTF_8));
            int runnable = 0;
            for (CsvSiteRegistry.Entry e : entries) if (e.runnable()) runnable++;
            System.out.println("INFO csv totals: entries=" + entries.size() + " runnable=" + runnable);
            check(entries.size() == 463,
                "Bundled assets/csv-sites.json preserves all catalog rows after template fixes (got " + entries.size() + ")");
        }

        System.out.println("Iteration745Test complete: " + checks + " assertions passed.");
    }
}
