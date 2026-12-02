package org.magnetscope.app;

import java.util.*;

/** Comprehensive regression & feature unit tests for MagnetScope 0.1.739. */
public final class Iteration739Test {
    private static int checks = 0;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    public static void main(String[] args) throws Exception {
        // 1. Version UA check
        check(SearchCore.USER_AGENT.startsWith("MagnetScope/0.1."), "SearchCore.USER_AGENT has valid MagnetScope UA");

        // 2. MagnetToolkit.demoteDead stable partition across standalone results
        SearchCore.Result r1 = new SearchCore.Result("Alpha", "magnet:?xt=urn:btih:1111111111111111111111111111111111111111", "", "S1", "");
        SearchCore.Result r2 = new SearchCore.Result("Beta", "magnet:?xt=urn:btih:2222222222222222222222222222222222222222", "", "S2", "");
        SearchCore.Result r3 = new SearchCore.Result("Gamma", "magnet:?xt=urn:btih:3333333333333333333333333333333333333333", "", "S3", "");
        SearchCore.Result r4 = new SearchCore.Result("Delta", "magnet:?xt=urn:btih:4444444444444444444444444444444444444444", "", "S4", "");
        List<SearchCore.Result> list = Arrays.asList(r1, r2, r3, r4);

        // Zero-allocation fast path when no dead keys or none match
        check(MagnetToolkit.demoteDead(list, Collections.<String>emptySet()) == list,
            "demoteDead returns same list instance when deadKeys is empty");
        check(MagnetToolkit.demoteDead(list, Collections.singleton("urn:btih:ffffffffffffffffffffffffffffffffffffffff")) == list,
            "demoteDead returns same list instance when no entries match deadKeys");

        // Stable demotion preserves relative order among alive and dead items
        Set<String> dead = new HashSet<String>(Arrays.asList(r1.key, r3.key));
        List<SearchCore.Result> demoted = MagnetToolkit.demoteDead(list, dead);
        check(demoted.size() == 4
                && demoted.get(0) == r2
                && demoted.get(1) == r4
                && demoted.get(2) == r1
                && demoted.get(3) == r3,
            "demoteDead moves r1 and r3 to tail while preserving exact relative order [r2, r4, r1, r3]");

        // All-dead list keeps original order intact without loss
        Set<String> allDead = new HashSet<String>(Arrays.asList(r1.key, r2.key, r3.key, r4.key));
        List<SearchCore.Result> allDemoted = MagnetToolkit.demoteDead(list, allDead);
        check(allDemoted.size() == 4 && allDemoted.get(0) == r1 && allDemoted.get(3) == r4,
            "demoteDead preserves full list order when all items are marked dead");

        System.out.println("ALL " + checks + " CHECKS PASSED");
    }
}
