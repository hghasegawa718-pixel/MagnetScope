package org.magnetscope.app;

import java.util.*;

/** Comprehensive regression & feature unit tests for MagnetScope 0.1.738. */
public final class Iteration738Test {
    private static int checks = 0;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    public static void main(String[] args) throws Exception {
        // 1. Version UA check
        check(SearchCore.USER_AGENT.startsWith("MagnetScope/0.1."), "SearchCore.USER_AGENT has valid MagnetScope UA");

        // 2. Same-title archiving with dead-hash demotion
        SearchCore.Result rDead1 = new SearchCore.Result("Ubuntu 24.04 LTS", "magnet:?xt=urn:btih:1111111111111111111111111111111111111111", "", "SrcA", "");
        SearchCore.Result rAlive2 = new SearchCore.Result("ubuntu 24.04 lts", "magnet:?xt=urn:btih:2222222222222222222222222222222222222222", "", "SrcB", "");
        SearchCore.Result rAlive3 = new SearchCore.Result("Ubuntu 24.04 LTS", "magnet:?xt=urn:btih:3333333333333333333333333333333333333333", "", "SrcC", "");
        SearchCore.Result rOther = new SearchCore.Result("Fedora 41", "magnet:?xt=urn:btih:4444444444444444444444444444444444444444", "", "SrcD", "");

        List<SearchCore.Result> sorted = Arrays.asList(rDead1, rOther, rAlive2, rAlive3);

        // Without dead keys: rDead1 stays primary
        List<EpisodeGrouper.Group> noDead = EpisodeGrouper.groupByExactTitle(sorted, Collections.<String>emptySet());
        check(noDead.size() == 2 && noDead.get(0).primary == rDead1 && noDead.get(0).variants.size() == 3,
            "without dead keys, original top-ranked hash remains primary");
        check(sorted.size() - noDead.size() == EpisodeGrouper.sameTitleCollapsibleCount(sorted),
            "single-pass visible.size() - groups.size() matches exact collapsible count");

        // Mark rDead1 dead -> rAlive2 floats to primary, rAlive3 second, rDead1 demoted to tail (never dropped!)
        Set<String> deadSet = new HashSet<String>(Collections.singletonList(rDead1.key));
        List<EpisodeGrouper.Group> withDead = EpisodeGrouper.groupByExactTitle(sorted, deadSet);
        check(withDead.size() == 2, "dead demotion preserves archived card count");
        EpisodeGrouper.Group g0 = withDead.get(0);
        check(g0.sameTitleGroup && g0.primary == rAlive2, "alive variant floats to primary when first hash is marked dead");
        check(g0.variants.size() == 3
                && g0.variants.get(0) == rAlive2
                && g0.variants.get(1) == rAlive3
                && g0.variants.get(2) == rDead1,
            "relative order preserved among alive variants and dead hash demoted to end without deletion");

        // Mark ALL variants dead -> original order kept safely without crashing
        Set<String> allDead = new HashSet<String>(Arrays.asList(rDead1.key, rAlive2.key, rAlive3.key));
        List<EpisodeGrouper.Group> allDeadGroups = EpisodeGrouper.groupByExactTitle(sorted, allDead);
        check(allDeadGroups.get(0).primary == rDead1 && allDeadGroups.get(0).variants.size() == 3,
            "when all variants are marked dead, original order and all hashes remain intact");

        // 3. SearchCore.isHttpUrl guards used by WebFetcher.shouldOverrideUrlLoading
        check(SearchCore.isHttpUrl("https://example.org/search?q=a"), "isHttpUrl accepts clean HTTPS");
        check(!SearchCore.isHttpUrl("intent://scan/#Intent;end"), "isHttpUrl rejects intent:// scheme");
        check(!SearchCore.isHttpUrl("javascript:alert(1)"), "isHttpUrl rejects javascript: scheme");
        check(!SearchCore.isHttpUrl("file:///etc/passwd"), "isHttpUrl rejects file:// scheme");
        check(!SearchCore.isHttpUrl("https://user:pass@example.org/"), "isHttpUrl rejects embedded credentials");

        System.out.println("ALL " + checks + " CHECKS PASSED");
    }
}
