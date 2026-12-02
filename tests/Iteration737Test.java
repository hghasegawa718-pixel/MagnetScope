package org.magnetscope.app;

import java.util.*;

/** Comprehensive regression & feature unit tests for MagnetScope 0.1.737. */
public final class Iteration737Test {
    private static int checks = 0;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    public static void main(String[] args) throws Exception {
        // 1. Version UA check
        check(SearchCore.USER_AGENT.startsWith("MagnetScope/0.1."), "SearchCore.USER_AGENT has valid MagnetScope UA");

        // 2. EpisodeGrouper.exactTitleKey normalization rules
        check("ubuntu 24.04 lts".equals(EpisodeGrouper.exactTitleKey("  Ubuntu   24.04\tLTS  ")),
            "exactTitleKey trims, collapses whitespace, and lowercases");
        check(!EpisodeGrouper.exactTitleKey("Ubuntu 24.04").equals(EpisodeGrouper.exactTitleKey("Ubuntu 24.04.1")),
            "exactTitleKey never merges distinct titles");
        check("".equals(EpisodeGrouper.exactTitleKey("urn:btih:0123456789abcdef0123456789abcdef01234567")),
            "exactTitleKey ignores urn:btih fallback titles");
        check("".equals(EpisodeGrouper.exactTitleKey("0123456789abcdef0123456789abcdef01234567")),
            "exactTitleKey ignores bare 40-hex fallback titles");
        check("".equals(EpisodeGrouper.exactTitleKey("   ")), "exactTitleKey ignores blank titles");

        // 3. Exact same-title archiving preserves every InfoHash & primary sort order
        SearchCore.Result r1 = new SearchCore.Result("Ubuntu 24.04 LTS Desktop", "magnet:?xt=urn:btih:1111111111111111111111111111111111111111", "", "SourceA", "");
        r1.seeders = 120;
        SearchCore.Result r2 = new SearchCore.Result("Debian 12 Netinst", "magnet:?xt=urn:btih:2222222222222222222222222222222222222222", "", "SourceB", "");
        SearchCore.Result r3 = new SearchCore.Result("  ubuntu  24.04 lts desktop ", "magnet:?xt=urn:btih:3333333333333333333333333333333333333333", "", "SourceC", "");
        r3.seeders = 5;
        SearchCore.Result r4 = new SearchCore.Result("Ubuntu 24.04 LTS Desktop", "magnet:?xt=urn:btih:4444444444444444444444444444444444444444", "", "SourceD", "");
        r4.torrentUrl = "https://example.org/ubuntu.torrent";
        SearchCore.Result r5 = new SearchCore.Result("urn:btih:5555555555555555555555555555555555555555", "magnet:?xt=urn:btih:5555555555555555555555555555555555555555", "", "SourceE", "");
        SearchCore.Result r6 = new SearchCore.Result("urn:btih:6666666666666666666666666666666666666666", "magnet:?xt=urn:btih:6666666666666666666666666666666666666666", "", "SourceF", "");

        List<SearchCore.Result> sorted = Arrays.asList(r1, r2, r3, r4, r5, r6);
        check(EpisodeGrouper.sameTitleCollapsibleCount(sorted) == 2,
            "sameTitleCollapsibleCount counts exactly 2 duplicate same-title hashes");

        List<EpisodeGrouper.Group> archived = EpisodeGrouper.groupByExactTitle(sorted);
        check(archived.size() == 4, "groupByExactTitle archives 6 rows into 4 cards (3 same-title + 1 Debian + 2 bare-hash)");
        check(archived.get(0).sameTitleGroup && archived.get(0).primary == r1,
            "archived card keeps highest-ranked primary in original slot 0");
        check(archived.get(0).variants.size() == 3
                && archived.get(0).variants.get(0) == r1
                && archived.get(0).variants.get(1) == r3
                && archived.get(0).variants.get(2) == r4,
            "archived card retains all 3 distinct InfoHashes in sorted order for liveness switching");
        check(!archived.get(1).sameTitleGroup && archived.get(1).primary == r2 && archived.get(1).variants.size() == 1,
            "unique title stays ungrouped singleton in slot 1");
        check(!archived.get(2).sameTitleGroup && !archived.get(3).sameTitleGroup,
            "bare hash fallback titles are never falsely merged");

        // 4. Backward compatibility: 3-arg Group constructor keeps sameTitleGroup=false
        EpisodeGrouper.Group epGrp = new EpisodeGrouper.Group(r1, null, Collections.singletonList(r1));
        check(!epGrp.sameTitleGroup && epGrp.extraCount() == 0, "3-arg Group constructor preserves sameTitleGroup=false");

        // 5. Empty/singleton edge cases
        check(EpisodeGrouper.sameTitleCollapsibleCount(Collections.singletonList(r1)) == 0,
            "singleton list has 0 same-title duplicates");
        check(EpisodeGrouper.groupByExactTitle(Collections.<SearchCore.Result>emptyList()).isEmpty(),
            "empty list returns empty archived groups");

        System.out.println("ALL " + checks + " CHECKS PASSED");
    }
}
