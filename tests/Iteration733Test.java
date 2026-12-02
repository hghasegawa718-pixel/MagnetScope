package org.magnetscope.app;

import java.util.*;

/** Comprehensive JVM unit tests for MagnetScope 0.1.733 upgrades. */
public final class Iteration733Test {
    private static int checks = 0;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    private static SearchCore.Result makeResult(String title, int hexSeed, long sizeBytes, int seeders, long dateMs, String torrentUrl) {
        String hex = String.format(Locale.ROOT, "%040x", hexSeed);
        SearchCore.Result r = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hex, "https://example.org/item/" + hexSeed, "TestSrc", "");
        r.sizeBytes = sizeBytes;
        r.seeders = seeders;
        r.dateMs = dateMs;
        r.torrentUrl = torrentUrl;
        return r;
    }

    private static SearchCore.Source stub(final String id, final String label, final boolean runnable, final boolean defaultOn) {
        return new SearchCore.Source() {
            @Override public String id() { return id; }
            @Override public String label() { return label; }
            @Override public boolean isRunnable() { return runnable; }
            @Override public boolean enabledByDefault() { return defaultOn; }
            @Override public List<SearchCore.Result> search(String query, int page) { return Collections.emptyList(); }
        };
    }

    public static void main(String[] args) {
        // 1. SearchSessionCache: LRU eviction, TTL expiration, deep-copy isolation, active recreate one-shot
        SearchSessionCache cache = new SearchSessionCache(2, 60_000L);
        String k1 = SearchSessionCache.makeKey("  Ubuntu  ", "ALL", "");
        String k2 = SearchSessionCache.makeKey("ubuntu", "all", "");
        check(k1.equals(k2), "cache key normalizes whitespace and case");

        Map<String, SearchCore.Result> map1 = new LinkedHashMap<>();
        SearchCore.Result u1 = makeResult("Ubuntu 24.04", 1, 5_000_000_000L, 40, 1710000000000L, null);
        map1.put(u1.key, u1);
        MagnetToolkit.ResultFilter rf = new MagnetToolkit.ResultFilter();
        rf.minSizeBytes = 1_000_000_000L;
        rf.inlineExcludes.add("beta");

        SearchPages pages = new SearchPages();
        pages.record("btdig", 1, SearchPages.Outcome.NEXT_PAGE);
        pages.record("nyaa", 1, SearchPages.Outcome.FAILED);
        SearchPages.Snapshot pSnap = pages.snapshot();

        long now = 1_000_000L;
        cache.put(new SearchSessionCache.Snapshot(
            k1, "Ubuntu", "Ubuntu", "all", "", false, "", now, 2, "镜像",
            SearchCore.KEYWORD_SCOPE_TITLE, 1, true, 12, -24, map1,
            Collections.singletonMap("alias", u1.key),
            Collections.singletonMap("btdig", new HashSet<>(Collections.singletonList(u1.key))),
            Collections.singletonMap("BTDig", 10), pSnap, rf
        ));
        // Mutating caller state must not corrupt snapshot
        map1.clear();
        rf.reset();
        SearchSessionCache.Snapshot got1 = cache.get(k1, now + 1000L);
        check(got1 != null && got1.results.size() == 1 && got1.page == 2 && got1.scrollIndex == 12 && got1.scrollTop == -24,
            "cache restores results, pagination, and scroll offset safely");
        check(got1.filterCopy.minSizeBytes == 1_000_000_000L && got1.filterCopy.inlineExcludes.contains("beta"),
            "cache deep-copies ResultFilter independently of later mutations");

        // Restore SearchPages from snapshot
        SearchPages restoredPages = new SearchPages();
        restoredPages.restore(got1.pagesSnapshot);
        check(Integer.valueOf(2).equals(restoredPages.requestPage("btdig", false))
            && Integer.valueOf(1).equals(restoredPages.requestPage("nyaa", true))
            && restoredPages.hasNext(), "SearchPages snapshot/restore preserves next and retry cursors");

        // LRU eviction (maxEntries = 2)
        Map<String, SearchCore.Result> map2 = Collections.singletonMap("k2", makeResult("Debian", 2, 100, 1, 0, null));
        Map<String, SearchCore.Result> map3 = Collections.singletonMap("k3", makeResult("Arch", 3, 100, 1, 0, null));
        String kDeb = SearchSessionCache.makeKey("debian", "all", "");
        String kArch = SearchSessionCache.makeKey("arch", "all", "");
        cache.put(new SearchSessionCache.Snapshot(kDeb, "debian", "debian", "all", "", false, "", now + 10, 1, "", 0, 0, false, 0, 0, map2, null, null, null, null, null));
        // Touch k1 so kDeb becomes LRU
        check(cache.get(k1, now + 20) != null, "touching k1 refreshes its LRU recency");
        cache.put(new SearchSessionCache.Snapshot(kArch, "arch", "arch", "all", "", false, "", now + 30, 1, "", 0, 0, false, 0, 0, map3, null, null, null, null, null));
        check(cache.size() == 2 && cache.get(k1, now + 40) != null && cache.get(kArch, now + 40) != null && cache.get(kDeb, now + 40) == null,
            "LRU cache evicts least-recently-used query when capacity exceeded");

        // TTL expiry
        check(cache.get(k1, now + 70_000L) == null, "expired cache entry is rejected and evicted after TTL");

        // One-shot active snapshot for recreate()
        cache.putActive(got1);
        check(cache.takeActive(now + 5000L) == got1 && cache.takeActive(now + 5000L) == null,
            "putActive/takeActive delivers recreate snapshot once and clears");

        // 2. SearchScheduling native-vs-CSV domain primary/backup dedup
        check(SearchScheduling.CSV_BACKUP_TO_NATIVE_PRIMARY.size() == 8, "all 8 native-vs-CSV overlapping domains mapped");
        check("u3c3".equals(SearchScheduling.nativePrimaryForBackup("csv_c0114")), "csv_c0114 maps to native primary u3c3");
        Set<String> activeWithU3c3 = new HashSet<>(Arrays.asList("btdig", "u3c3", "magnetq"));
        check(SearchScheduling.shouldDeferBackup("csv_c0114", activeWithU3c3, false),
            "CSV backup deferred on Page 1 when native primary is active");
        check(!SearchScheduling.shouldDeferBackup("csv_c0114", activeWithU3c3, true),
            "CSV backup NOT deferred on RETRY batch");
        check(!SearchScheduling.shouldDeferBackup("csv_c0114", Collections.singleton("btdig"), false),
            "CSV backup runs on Page 1 when native primary is disabled/cooling");
        check(!SearchScheduling.shouldDeferBackup("csv_c0001", activeWithU3c3, false),
            "non-duplicate CSV source is never deferred");

        // 3. SearchRanking configurable directFirst
        SearchCore.Result smallDirect = makeResult("Ubuntu Small Direct", 10, 500_000_000L, 5, 1700000000000L, "https://example.org/small.torrent");
        SearchCore.Result bigMagnet = makeResult("Ubuntu Big Magnet", 11, 8_000_000_000L, 250, 1720000000000L, null);
        SearchRanking ranking = new SearchRanking("Ubuntu");
        check(ranking.sort(Arrays.asList(bigMagnet, smallDirect), SearchRanking.Order.SIZE).get(0) == smallDirect,
            "default 2-arg sort preserves direct-torrent-first pinning");
        check(ranking.sort(Arrays.asList(bigMagnet, smallDirect), SearchRanking.Order.SIZE, false).get(0) == bigMagnet,
            "directFirst=false sorts SIZE strictly by byte size");
        check(ranking.sort(Arrays.asList(bigMagnet, smallDirect), SearchRanking.Order.SEEDERS, false).get(0) == bigMagnet,
            "directFirst=false sorts SEEDERS strictly by seeder count");
        check(ranking.sort(Arrays.asList(bigMagnet, smallDirect), SearchRanking.Order.DATE, false).get(0) == bigMagnet,
            "directFirst=false sorts DATE strictly by timestamp");

        // 4. SourcePresets.VERIFIED_FAST + probeCandidates
        List<SearchCore.Source> sampleSources = Arrays.asList(
            stub("btdig", "BTDig", true, true),
            stub("custom_fast", "Custom Fast", true, true),
            stub("slow_site", "Slow Site", true, true),
            stub("dead_site", "Dead Site", false, true)
        );
        check(SourcePresets.matches(sampleSources.get(0), SourcePresets.Preset.VERIFIED_FAST, Collections.<String>emptySet())
            && !SourcePresets.matches(sampleSources.get(1), SourcePresets.Preset.VERIFIED_FAST, Collections.<String>emptySet()),
            "VERIFIED_FAST gracefully falls back to curated FAST_IDS when no observed fast pool yet");
        Set<String> observed = new HashSet<>(Arrays.asList("custom_fast", "dead_site"));
        check(SourcePresets.count(sampleSources, SourcePresets.Preset.VERIFIED_FAST, observed) == 1
            && SourcePresets.matches(sampleSources.get(1), SourcePresets.Preset.VERIFIED_FAST, observed)
            && !SourcePresets.matches(sampleSources.get(3), SourcePresets.Preset.VERIFIED_FAST, observed),
            "VERIFIED_FAST uses observed fast pool and excludes non-runnable sources");
        check(SourcePresets.Preset.fromId("local_fast") == SourcePresets.Preset.VERIFIED_FAST,
            "Preset.fromId resolves local_fast");
        List<SearchCore.Source> probes = SourcePresets.probeCandidates(sampleSources, 2);
        check(probes.size() == 2 && "btdig".equals(probes.get(0).id()),
            "probeCandidates prioritizes fast runnable sources and enforces cap");

        // 5. EpisodeGrouper parsing & grouping
        check("S01E01".equals(EpisodeGrouper.parseEpisodeTag("Severance.S01E01.2160p.WEB-DL.H265").key), "detects S01E01");
        check("S02E12".equals(EpisodeGrouper.parseEpisodeTag("Show.s2.e12.1080p.mkv").key), "detects dotted s2.e12");
        check("S01E04".equals(EpisodeGrouper.parseEpisodeTag("Drama 1x04 HDTV").key), "detects 1x04");
        check("EP05".equals(EpisodeGrouper.parseEpisodeTag("三体 第05集 4K 中字").key), "detects CJK 第05集");
        check("EP12".equals(EpisodeGrouper.parseEpisodeTag("Anime EP12 1080p").key), "detects EP12");
        check("EP08".equals(EpisodeGrouper.parseEpisodeTag("[SubGroup] Frieren [08v2][1080p].mkv").key), "detects anime [08v2]");
        check("SEASON01".equals(EpisodeGrouper.parseEpisodeTag("Breaking.Bad.S01.Complete.BluRay").key), "detects season pack S01");
        check(EpisodeGrouper.parseEpisodeTag("ubuntu-24.04.1-desktop-amd64.iso") == null, "does not falsely tag Linux ISO");
        check(EpisodeGrouper.parseEpisodeTag("Ubuntu 20.04 - 64 bit Desktop") == null, "does not falsely tag OS bit-width as episode");
        check(EpisodeGrouper.parseEpisodeTag("Ubuntu 18.04 - 16 GB USB Image") == null, "does not falsely tag storage capacity as episode");
        check(EpisodeGrouper.parseEpisodeTag("Movie.Title.[2024].[1080p].[x265].mkv") == null, "does not falsely tag year/resolution/codec");

        SearchCore.Result ep1_4k = makeResult("Severance S01E01 2160p HDR", 20, 4_000_000_000L, 90, 100, null);
        SearchCore.Result ep1_1080 = makeResult("Severance S01E01 1080p HEVC", 21, 1_500_000_000L, 60, 100, null);
        SearchCore.Result ep1_720 = makeResult("Severance S01E01 720p", 22, 600_000_000L, 30, 100, null);
        SearchCore.Result movie = makeResult("Severance Behind The Scenes Doc", 23, 800_000_000L, 20, 100, null);
        SearchCore.Result ep2_4k = makeResult("Severance S01E02 2160p", 24, 4_200_000_000L, 80, 100, null);
        SearchCore.Result ep2_1080 = makeResult("Severance S01E02 1080p", 25, 1_400_000_000L, 50, 100, null);
        List<SearchCore.Result> mixed = Arrays.asList(ep1_4k, ep1_1080, movie, ep2_4k, ep1_720, ep2_1080);
        check(EpisodeGrouper.collapsibleCount(mixed) == 3, "collapsibleCount detects 3 duplicate episode rows");
        List<EpisodeGrouper.Group> grouped = EpisodeGrouper.group(mixed);
        check(grouped.size() == 3, "groups 6 mixed rows into 3 display groups");
        check(grouped.get(0).primary == ep1_4k && grouped.get(0).variants.size() == 3 && grouped.get(0).extraCount() == 2,
            "S01E01 group preserves top-ranked primary and collects all 3 variants");
        check(grouped.get(1).primary == movie && grouped.get(1).episode == null && grouped.get(1).variants.size() == 1,
            "non-episodic row stays intact in its original position");
        check(grouped.get(2).primary == ep2_4k && grouped.get(2).variants.size() == 2,
            "S01E02 group collects both variants cleanly");

        // 6. MagnetToolkit.formatExportText round-trip & private-torrent protection
        SearchCore.Result priv = makeResult("Private Release", 30, 1_000_000L, 5, 100, null);
        priv.privateTorrent = true;
        String exported = MagnetToolkit.formatExportText(Arrays.asList(ep1_4k, priv, ep2_4k), null, true);
        check(exported.contains("Severance S01E01 2160p HDR") && !exported.contains("Private Release"),
            "formatExportText includes public torrents and excludes private torrents");
        check(exported.contains("opentrackr.org"), "formatExportText applies tracker enrichment when requested");
        List<SearchCore.Result> reimported = MagnetToolkit.extractMagnetsFromText(exported);
        check(reimported.size() == 2, "exported .txt round-trips cleanly back through extractMagnetsFromText");

        System.out.println("ALL " + checks + " ITERATION 733 CHECKS PASSED");
    }
}
