package org.magnetscope.app;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Unit tests for MagnetToolkit: trackers, batch extraction, media tags, spam filter, power queries, local filters. */
public final class MagnetToolkitTest {
    private static int checks = 0;
    private static final String H1 = "0123456789abcdef0123456789abcdef01234567";
    private static final String H2 = "fedcba9876543210fedcba9876543210fedcba98";

    private static void ok(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    public static void main(String[] args) {
        // 1. Tracker extraction, stripping, enrichment
        String bare = "magnet:?xt=urn:btih:" + H1 + "&dn=Ubuntu%2024.04";
        ok(MagnetToolkit.extractTrackers(bare).isEmpty(), "bare magnet has 0 trackers");
        ok(MagnetToolkit.extractInfoHash(bare).equals(H1), "extractInfoHash returns 40-hex btih");

        String enriched = MagnetToolkit.enrichWithTrackers(bare, null);
        List<String> trs = MagnetToolkit.extractTrackers(enriched);
        ok(trs.size() == MagnetToolkit.DEFAULT_PUBLIC_TRACKERS.size(), "enrichWithTrackers adds all curated public trackers");
        ok(MagnetToolkit.countTrackers(enriched) == trs.size(), "zero-alloc countTrackers matches extractTrackers size");
        String enrichedTwice = MagnetToolkit.enrichWithTrackers(enriched, null);
        ok(MagnetToolkit.extractTrackers(enrichedTwice).size() == trs.size(), "double enrichment does not duplicate trackers");

        String stripped = MagnetToolkit.stripTrackers(enriched);
        ok(MagnetToolkit.extractTrackers(stripped).isEmpty() && stripped.contains("dn=Ubuntu%2024.04"),
            "stripTrackers removes tr= while keeping xt= and dn=");

        List<String> custom = MagnetToolkit.parseCustomTrackers("udp://a.example:80/announce\ninvalid://bad\nhttps://b.example/announce");
        ok(custom.size() == 2, "parseCustomTrackers keeps only valid tracker schemes");

        // 2. Batch clipboard magnet & 40-hex hash extraction
        String dump = "Forum post:\nmagnet:?xt=urn:btih:" + H1 + "&dn=Movie.1080p.\n"
            + "Duplicate hash: " + H1.toUpperCase() + "\n"
            + "Standalone hash: " + H2 + "\n"
            + "Noise zeros: 0000000000000000000000000000000000000000";
        List<SearchCore.Result> extracted = MagnetToolkit.extractMagnetsFromText(dump);
        ok(extracted.size() == 2, "extractMagnetsFromText deduplicates magnet+hash and ignores all-zero noise");
        ok(extracted.get(0).key.equals("urn:btih:" + H1) && extracted.get(0).title.equals("Movie.1080p"),
            "trailing sentence dot trimmed and dn preserved");
        ok(extracted.get(1).key.equals("urn:btih:" + H2), "standalone 40-hex hash converted to magnet result");

        // 3. Media quality tag extraction
        List<String> t1 = MagnetToolkit.extractMediaTags("Dune.Part.Two.2024.2160p.UHD.BluRay.REMUX.DV.HDR.HEVC.中字.mkv");
        ok(t1.contains("4K") && t1.contains("HDR") && t1.size() == 3, "4K + HDR + BluRay capped at 3 micro-tags");
        List<String> t2 = MagnetToolkit.extractMediaTags("剧场版 1080p x265 简繁中字");
        ok(t2.contains("1080P") && t2.contains("HEVC") && t2.contains("中字"), "1080P + HEVC + 中字 detected");
        ok(MagnetToolkit.extractMediaTags("ubuntu-24.04-desktop-amd64.iso").isEmpty(), "Linux ISO produces no spurious media tags");

        // 4. Anti-spam heuristic
        SearchCore.Result fake = new SearchCore.Result("复仇者联盟 完整版 1080p.mkv", bare, "", "src", "");
        fake.sizeBytes = 42_000L;
        ok(MagnetToolkit.isLikelySpam(fake), "42 KB 1080p mkv flagged as likely spam");
        SearchCore.Result legit = new SearchCore.Result("Ubuntu 24.04 LTS 1080p Wallpaper Pack", bare, "", "src", "");
        legit.sizeBytes = 5_000_000L;
        ok(!MagnetToolkit.isLikelySpam(legit), "5 MB normal torrent not flagged as spam");
        SearchCore.Result decoy = new SearchCore.Result("Movie.2024.1080p.BluRay", bare, "", "src", "");
        decoy.sizeBytes = 2_000_000_000L;
        decoy.addFileName("Watch_Movie.exe");
        ok(MagnetToolkit.isLikelySpam(decoy), "1080p BluRay containing .exe flagged as spam");

        // 5. Inline power-query parser
        MagnetToolkit.QuerySpec qs1 = MagnetToolkit.QuerySpec.parse("ubuntu-24.04 LTS -beta -snap min:1GB max:10GB");
        ok(qs1.upstreamQuery.equals("ubuntu-24.04 LTS"), "hyphen inside word preserved while -beta/-snap extracted");
        ok(qs1.excludeTerms.equals(Arrays.asList("beta", "snap")), "exclude terms folded and extracted");
        ok(qs1.minSizeBytes == 1_000_000_000L && qs1.maxSizeBytes == 10_000_000_000L, "min:/max: size bounds parsed");
        MagnetToolkit.QuerySpec qs2 = MagnetToolkit.QuerySpec.parse("eztv:latest");
        ok(qs2.upstreamQuery.equals("eztv:latest") && !qs2.hasOperators(), "special operator eztv:latest untouched");

        // 6. Local ResultFilter
        MagnetToolkit.ResultFilter rf = new MagnetToolkit.ResultFilter();
        rf.applyQueryOperators(qs1);
        rf.tagFilter = "1080P";
        rf.directOnly = true;
        rf.seedersOnly = true;
        rf.hideSpam = true;
        ok(rf.activeCount() >= 5, "activeCount reflects all active filters");

        SearchCore.Result good = new SearchCore.Result("Ubuntu 24.04 1080p Tour", bare, "", "BTDig", "");
        good.sizeBytes = 2_000_000_000L;
        good.seeders = 42;
        good.torrentUrl = "https://example.test/u.torrent";
        ok(rf.matches(good), "matching result passes combined ResultFilter");

        SearchCore.Result excluded = new SearchCore.Result("Ubuntu 24.04 beta 1080p", bare, "", "BTDig", "");
        excluded.sizeBytes = 2_000_000_000L;
        excluded.seeders = 42;
        excluded.torrentUrl = "https://example.test/u.torrent";
        ok(!rf.matches(excluded), "-beta inline exclusion filters out beta result");

        rf.reset();
        ok(rf.activeCount() == 0 && rf.matches(excluded), "reset clears all filter constraints");
        System.out.println("ALL " + checks + " CHECKS PASSED");
    }
}
