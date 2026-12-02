package org.magnetscope.app;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Comprehensive regression & feature verification suite for MagnetScope 0.1.746. */
public final class Iteration746Test {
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

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder(s.length() * n);
        for (int i = 0; i < n; i++) sb.append(s);
        return sb.toString();
    }

    public static void main(String[] args) throws Exception {
        // 1. Version & User-Agent updated to 0.1.746+
        check(SearchCore.USER_AGENT.startsWith("MagnetScope/0.1."),
            "SearchCore.USER_AGENT carries valid MagnetScope 0.1.x version");

        // 2. IPv6 SSRF & Fake-IP TUN range hardening (isPrivateDnsIpv6 returns true when BLOCKED)
        check(!SearchCore.isPrivateDnsIpv6(InetAddress.getByName("fc00::1").getAddress())
            && !SearchCore.isPrivateDnsIpv6(InetAddress.getByName("fc3f:ffff::abcd").getAddress()),
            "isPrivateDnsIpv6 permits Clash/Sing-box fc00::/18 IPv6 Fake-IP TUN range on DNS answers");
        check(SearchCore.isPrivateDnsIpv6(InetAddress.getByName("fc40::1").getAddress())
            && SearchCore.isPrivateDnsIpv6(InetAddress.getByName("fd00::1").getAddress())
            && SearchCore.isPrivateDnsIpv6(InetAddress.getByName("fe80::1").getAddress())
            && SearchCore.isPrivateDnsIpv6(InetAddress.getByName("::1").getAddress()),
            "isPrivateDnsIpv6 blocks LAN ULA (fc40::..fdff::), link-local, and loopback");
        check(SearchCore.isBlockedHost("[fc00::1]")
            && SearchCore.isBlockedHost("[::1%eth0]")
            && SearchCore.isBlockedHost("[::1%25eth0]")
            && SearchCore.isBlockedHost("[evil.example.com]")
            && SearchCore.isBlockedHost("[2001:2::1]")
            && SearchCore.isBlockedHost("[2001:20::1]")
            && SearchCore.isBlockedHost("[3ffe::1]"),
            "isBlockedHost blocks literal Fake-IPv6, zone IDs, bracketed non-IPv6 domains, and special IANA IPv6 blocks");
        check(!SearchCore.isBlockedHost("[2606:4700:4700::1111]"),
            "isBlockedHost permits public global unicast IPv6 literals");

        // 3. Redirect status & cancellation tombstones & Okio timeout differentiation
        check(SearchCore.isRedirectStatus(301) && SearchCore.isRedirectStatus(302)
            && SearchCore.isRedirectStatus(303) && SearchCore.isRedirectStatus(307)
            && SearchCore.isRedirectStatus(308)
            && !SearchCore.isRedirectStatus(304) && !SearchCore.isRedirectStatus(300)
            && !SearchCore.isRedirectStatus(305),
            "isRedirectStatus restricts redirects to 301/302/303/307/308 only");
        check(!SearchCore.isCancellation(new InterruptedIOException("timeout"))
            && !SearchCore.isCancellation(new InterruptedIOException("deadline reached")),
            "Okio timeout/deadline InterruptedIOException is NOT misclassified as thread cancellation");
        SearchCore.cancelTask("746:pre-cancelled");
        try {
            SearchCore.setRequestScope(746, "746:pre-cancelled");
            check(SearchCore.isScopeCancelled(),
                "Pre-cancelled task tombstone is immediately visible via isScopeCancelled()");
        } finally {
            SearchCore.setRequestScope(0, null);
            SearchCore.clearTask("746:pre-cancelled");
        }

        // 4. Magnet normalization (#fragment strip + xt= first) & BEP-52 truncated-v2 upgrade & BEP-19 webseed
        String norm = SearchCore.normalizeMagnet(
            "magnet:?dn=Ubuntu+24.04&tr=https%3A%2F%2Ftracker.opentrackr.org%2Fannounce&xt=urn:btih:0123456789abcdef0123456789abcdef01234567#comment");
        check(norm.startsWith("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567")
            && !norm.contains("#comment"),
            "normalizeMagnet places xt= first and strips URI #fragment");

        String digestHex = repeat("ab", 32);
        String truncBtih = digestHex.substring(0, 40);
        SearchCore.Result v2TruncOnly = new SearchCore.Result(
            "Ubuntu 24.04 Desktop amd64 ISO Complete",
            "magnet:?xt=urn:btih:" + truncBtih,
            "https://example.org/1", "SrcA", "");
        SearchCore.Result v2FullBtmh = new SearchCore.Result(
            "Ubuntu",
            "magnet:?xt=urn:btmh:1220" + digestHex,
            "https://example.org/2", "SrcB", "");
        check(SearchCore.sameTorrent(v2TruncOnly, v2FullBtmh),
            "BEP-52 truncated v2 BTIH matches full v2 BTMH identity");
        SearchCore.MergeOutcome mergedV2 = SearchCore.mergePreferred(v2TruncOnly, v2FullBtmh, (a, b) -> -1);
        check(mergedV2.keep.key.startsWith("urn:btmh:1220"),
            "mergePreferred upgrades truncated-v2-only primary to incoming full BTMH identity");

        String wsUrl = "https://mirror.example/u.iso";
        String wsTorrent = "d8:announce27:https://tracker.example/ann"
            + "4:infod6:lengthi1048576e4:name10:ubuntu.iso12:piece lengthi262144e6:pieces20:01234567890123456789e"
            + "8:url-list" + wsUrl.length() + ":" + wsUrl + "e";
        SearchCore.Result parsedWs = SearchCore.torrent(wsTorrent.getBytes(StandardCharsets.ISO_8859_1), "test");
        check(parsedWs.magnet.contains("ws=https%3A%2F%2Fmirror.example%2Fu.iso"),
            "SearchCore.torrent extracts BEP-19 HTTPS url-list webseed as &ws=");

        // 5. Result.copySnapshot preserves prewarmed caches
        v2TruncOnly.addFileName("ubuntu-24.04-desktop-amd64.iso");
        v2TruncOnly.sourceFileSizes.put("ubuntu-24.04-desktop-amd64.iso", 5_000_000_000L);
        v2TruncOnly.prewarmSearchCaches();
        SearchCore.Result snap = v2TruncOnly.copySnapshot();
        check(snap.foldedTitle != null && snap.spamCheckVal != 0 && snap.mediaTagsCache != null
            && Long.valueOf(5_000_000_000L).equals(snap.sourceFileSizes.get("ubuntu-24.04-desktop-amd64.iso")),
            "Result.copySnapshot preserves prewarmed search/spam/media caches and file sizes");

        // 6. TPB 0{40} sentinel filtering & single-hit empty response in PeerZoneSource & TorrentZoneApiSource
        String tpbEmptyJson = "[{\"id\":\"0\",\"name\":\"No results returned\","
            + "\"info_hash\":\"0000000000000000000000000000000000000000\","
            + "\"leechers\":\"0\",\"seeders\":\"0\",\"num_files\":\"0\",\"size\":\"0\","
            + "\"username\":\"\",\"added\":\"0\",\"status\":\"member\",\"category\":\"0\",\"imdb\":\"\"}]";
        AtomicInteger pzCalls = new AtomicInteger(0);
        PeerZoneSource pz = new PeerZoneSource(url -> {
            pzCalls.incrementAndGet();
            return tpbEmptyJson.getBytes(StandardCharsets.UTF_8);
        });
        check(pz.search("nonexistent_xyz_746", 1).isEmpty() && pzCalls.get() == 1,
            "PeerZoneSource filters 0{40} TPB empty sentinel and does not double-hit mirror");
        AtomicInteger tzCalls = new AtomicInteger(0);
        TorrentZoneApiSource tz = TorrentZoneApiSource.withMirror(url -> {
            tzCalls.incrementAndGet();
            return tpbEmptyJson.getBytes(StandardCharsets.UTF_8);
        });
        check(tz.search("nonexistent_xyz_746", 1).isEmpty() && tzCalls.get() == 1,
            "TorrentZoneApiSource filters 0{40} TPB empty sentinel and does not double-hit mirror");

        // 7. TokyoToshokanSource mirror failover on IOException & JsonSearchApiSource &quot; preservation
        AtomicInteger ttCalls = new AtomicInteger(0);
        TokyoToshokanSource tt = new TokyoToshokanSource(url -> {
            if (ttCalls.incrementAndGet() == 1) throw new IOException("primary mirror down");
            String html = "<table class='listing'><tr class='category_0'><td class='desc-top'>"
                + "<a href='magnet:?xt=urn:btih:11223344556677889900aabbccddeeff00112233'>[M]</a>"
                + "<a type='application/x-bittorrent' href='https://nyaa.si/download/1.torrent'>Ubuntu Anime Test</a>"
                + "</td></tr><tr class='category_0'><td class='desc-bot'>Size: 1.5GiB | Date: 2026-05-01 12:00 UTC</td>"
                + "<td class='stats'><span>15</span><span>2</span></td></tr></table>";
            return html.getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> ttRes = tt.search("ubuntu", 1);
        check(ttCalls.get() == 2 && ttRes.size() == 1 && ttRes.get(0).sizeBytes > 1_500_000_000L,
            "TokyoToshokanSource fails over to second mirror on IOException");

        String rawJsonWithEntity = "{\"status\":\"ok\",\"page\":1,\"results\":[{\"name\":\"Say &quot;Hello&quot; 1080p\","
            + "\"infohash\":\"aabbccddeeff00112233445566778899aabbccdd\",\"size_bytes\":734003200,\"seeds\":9}]}";
        List<SearchCore.Result> jsRes = JsonSearchApiSource.yourBittorrent(
            url -> rawJsonWithEntity.getBytes(StandardCharsets.UTF_8)).search("hello", 1);
        check(jsRes.size() == 1 && jsRes.get(0).title.contains("Hello"),
            "JsonSearchApiSource preserves &quot; inside raw JSON strings without breaking JSON parsing");

        // 8. 10bit false-positive size fix & hyphen path encoding
        String mikanHtml = "<table><tr class='js-search-results-row'>"
            + "<td><a class='magnet-link-wrap'>[Sub] Anime 1080p HEVC 10bit AAC</a>"
            + "<a data-clipboard-text='magnet:?xt=urn:btih:fedcba9876543210fedcba9876543210fedcba98'>[M]</a></td>"
            + "<td>-</td><td>2026/05/01 12:00</td></tr></table>";
        List<SearchCore.Result> mkRes = new MikanSource(
            url -> mikanHtml.getBytes(StandardCharsets.UTF_8), null).search("anime", 1);
        check(mkRes.size() == 1 && mkRes.get(0).sizeBytes == -1L,
            "MikanSource does NOT misparse '10bit' in title as 10 Bytes");

        String reqUrl = CsvSiteRegistry.expandPlaceholders("https://mirror.example/s/{q}-{page}.html", "spider-man", "c3BpZGVyLW1hbg", 2, true);
        check("https://mirror.example/s/spider%2Dman-2.html".equals(reqUrl),
            "CsvSiteRegistry escapes query hyphens to %2D in hyphen-delimited path templates");

        // 9. SearchScheduling mirror families, cycle-free graph, and 4-arg nextScore
        check(SearchScheduling.CSV_BACKUP_TO_NATIVE_PRIMARY.size() == 8,
            "CSV_BACKUP_TO_NATIVE_PRIMARY retains exact 8-entry contract");
        check(SearchScheduling.MIRROR_FAMILY_PRIMARY.size() >= 65,
            "MIRROR_FAMILY_PRIMARY collapses 65+ redundant clone mirrors in Wave 1");
        for (Map.Entry<String, String> e : SearchScheduling.MIRROR_FAMILY_PRIMARY.entrySet()) {
            String sec = e.getKey();
            String pri = e.getValue();
            check(!sec.equals(pri)
                && !SearchScheduling.MIRROR_FAMILY_PRIMARY.containsKey(pri)
                && !SearchScheduling.CSV_BACKUP_TO_NATIVE_PRIMARY.containsKey(pri),
                "Mirror primary '" + pri + "' for '" + sec + "' has zero multi-hop chain");
        }
        check("csv_c0095".equals(SearchScheduling.primaryForBackup("csv_c0098"))
            && "limetorrents".equals(SearchScheduling.primaryForBackup("limetorrents_cc"))
            && "nyaa".equals(SearchScheduling.primaryForBackup("csv_c0020")),
            "primaryForBackup resolves both CSV backup mappings and mirror-family primaries");
        long healthyEmptyScore = SearchScheduling.nextScore(600L, 320L, true, false);
        long unhealthyScore = SearchScheduling.nextScore(600L, 320L, false, false);
        check(healthyEmptyScore < 1000L && unhealthyScore >= 5000L,
            "4-arg nextScore does not penalize fast healthy 0-hit vertical sources with 12s timeout score");

        // 10. SourcePresets adult guard, SearchRanking ascending/descending & phrase scan
        SearchCore.Source adultSrc = dummySource("sukebei", "Sukebei（成人）");
        check(!SourcePresets.matches(adultSrc, SourcePresets.Preset.ANIME, Collections.<String>emptySet())
            && !SourcePresets.matches(adultSrc, SourcePresets.Preset.FAST, Collections.<String>emptySet())
            && SourcePresets.matches(adultSrc, SourcePresets.Preset.ALL, Collections.<String>emptySet()),
            "SourcePresets excludes adult sources from non-ALL presets");

        SearchCore.Result sSmall = new SearchCore.Result("Ubuntu Small", "magnet:?xt=urn:btih:" + repeat("1", 40), "", "S", "");
        sSmall.sizeBytes = 100L;
        SearchCore.Result sLarge = new SearchCore.Result("Ubuntu Large", "magnet:?xt=urn:btih:" + repeat("2", 40), "", "S", "");
        sLarge.sizeBytes = 5000L;
        SearchCore.Result sUnknown = new SearchCore.Result("Ubuntu Unknown", "magnet:?xt=urn:btih:" + repeat("3", 40), "", "S", "");
        sUnknown.sizeBytes = -1L;
        SearchRanking rk = new SearchRanking("ubuntu");
        List<SearchCore.Result> asc = rk.sort(Arrays.asList(sLarge, sUnknown, sSmall), SearchRanking.Order.SIZE, false, true);
        List<SearchCore.Result> desc = rk.sort(Arrays.asList(sSmall, sUnknown, sLarge), SearchRanking.Order.SIZE, false, false);
        check(asc.get(0) == sSmall && asc.get(1) == sLarge && asc.get(2) == sUnknown,
            "Ascending sort places smallest known first while keeping unknown (-1) at bottom");
        check(desc.get(0) == sLarge && desc.get(1) == sSmall && desc.get(2) == sUnknown,
            "Descending sort places largest known first while keeping unknown (-1) at bottom");

        SearchRanking cjkRk = new SearchRanking("流浪地球 2");
        SearchCore.Result hitSecond = new SearchCore.Result("流浪地球 2019 与 流浪地球 2 合集", "magnet:?xt=urn:btih:" + repeat("4", 40), "", "S", "");
        SearchCore.Result partialOnly = new SearchCore.Result("流浪地球 2019 幕后特辑 第2部", "magnet:?xt=urn:btih:" + repeat("5", 40), "", "S", "");
        List<SearchCore.Result> cjkSorted = cjkRk.sort(Arrays.asList(partialOnly, hitSecond), SearchRanking.Order.RELEVANCE, false, false);
        check(cjkSorted.get(0) == hitSecond,
            "SearchRanking.containsPhrase scans past non-boundary first occurrence to find exact phrase later in title");

        // 11. EpisodeGrouper Chinese 千, anime [100]/[32], and Special/SP false-positive guards
        EpisodeGrouper.EpisodeTag ep1089 = EpisodeGrouper.parseEpisodeTag("凡人修仙传 第一千零八十九集 1080p.mp4");
        check(ep1089 != null && "EP1089".equals(ep1089.key) && "第1089集".equals(ep1089.label),
            "EpisodeGrouper parses Chinese thousand-episode 第一千零八十九集 -> EP1089 / 第1089集");
        EpisodeGrouper.EpisodeTag ep100 = EpisodeGrouper.parseEpisodeTag("[SubsPlease] One Piece - 100 [1080p].mkv");
        EpisodeGrouper.EpisodeTag ep32 = EpisodeGrouper.parseEpisodeTag("[Sakurato] Frieren [32][HEVC-10bit 1080p].mkv");
        check(ep100 != null && "EP100".equals(ep100.label) && ep32 != null && "EP32".equals(ep32.label),
            "EpisodeGrouper recognizes anime episodes 32 and 100 without false codec exclusion");
        check(EpisodeGrouper.parseEpisodeTag("Avatar Extended Special Edition 1080p BluRay") == null
            && EpisodeGrouper.parseEpisodeTag("Microsoft SQL Server 2019 SP2 x64 ISO") == null,
            "EpisodeGrouper rejects 'Special Edition' movies and 'SQL Server SP2' software ISOs");

        // 12. MagnetToolkit video-gated DV/CHS tags, multi-source @a,b, domain stem, and NavigationCatalog locateQuery
        check(!MagnetToolkit.extractMediaTags("Enterprise DV Toolkit v2.1.zip").contains("HDR")
            && MagnetToolkit.extractMediaTags("Dune.Part.Two.2024.2160p.WEB-DL.DV.MKV").contains("HDR"),
            "MagnetToolkit gates 'DV -> HDR' tag on video context");
        MagnetToolkit.QuerySpec multiSpec = MagnetToolkit.QuerySpec.parse("@nyaa,dmhy frieren");
        check(multiSpec.targetSources.equals(Arrays.asList("nyaa", "dmhy")) && "frieren".equals(multiSpec.upstreamQuery),
            "QuerySpec parses comma-separated @nyaa,dmhy multi-source targets");
        List<SearchCore.Source> sampleSrcs = Arrays.asList(dummySource("btdig", "BTDig"), dummySource("nyaa", "Nyaa"));
        check(MagnetToolkit.resolveTargetSource(sampleSrcs, "btdig.com") == sampleSrcs.get(0),
            "resolveTargetSource strips TLD from domain-style @btdig.com target");
        check("BTDig".equals(NavigationCatalog.locateQuery("BTDigg", "已接入 App：BTDig"))
            && "TorrentKitty".equals(NavigationCatalog.locateQuery("TorrentKitty 镜站", "已接入 App：TorrentKitty"))
            && "TorrentGalaxy".equals(NavigationCatalog.locateQuery("TorrentGalaxyClone", "待评估")),
            "NavigationCatalog.locateQuery maps BTDigg, status hints, and Clone suffixes cleanly");

        System.out.println("ALL " + checks + " Iteration746Test checks passed.");
    }
}
