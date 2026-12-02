package org.magnetscope.app;

import org.json.JSONObject;
import java.util.*;

/** Comprehensive functional regression tests for MagnetScope 0.1.740. */
public final class Iteration740Test {
    private static int checks = 0;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    public static void main(String[] args) throws Exception {
        // 1. Version UA check
        check(SearchCore.USER_AGENT.startsWith("MagnetScope/0.1."), "SearchCore.USER_AGENT has valid MagnetScope UA");

        // 2. Leading -exclude operator support in MagnetToolkit.QuerySpec.parse
        MagnetToolkit.QuerySpec qLeading = MagnetToolkit.QuerySpec.parse("-beta -cam ubuntu 24.04");
        check("ubuntu 24.04".equals(qLeading.upstreamQuery), "Leading -exclude strips exclusions cleanly from upstreamQuery");
        check(qLeading.excludeTerms.size() == 2
                && qLeading.excludeTerms.contains("beta")
                && qLeading.excludeTerms.contains("cam"),
            "Leading -exclude captures all excluded terms");

        MagnetToolkit.QuerySpec qSourceLeading = MagnetToolkit.QuerySpec.parse("@nyaa -720p frieren min:1GB");
        check("nyaa".equals(qSourceLeading.targetSource)
                && "frieren".equals(qSourceLeading.upstreamQuery)
                && qSourceLeading.excludeTerms.equals(Collections.singletonList("720p"))
                && qSourceLeading.minSizeBytes == 1_000_000_000L,
            "@source + leading -exclude + min: parses all operators cleanly");

        MagnetToolkit.QuerySpec qOnlyExclude = MagnetToolkit.QuerySpec.parse("-onlyflag");
        check("-onlyflag".equals(qOnlyExclude.upstreamQuery) && qOnlyExclude.excludeTerms.isEmpty(),
            "Standalone -word without positive keyword falls back safely without empty query");

        MagnetToolkit.QuerySpec qDoubleDash = MagnetToolkit.QuerySpec.parse("--version ubuntu");
        check("--version ubuntu".equals(qDoubleDash.upstreamQuery) && qDoubleDash.excludeTerms.isEmpty(),
            "Double-dash token is not falsely stripped as an exclude operator");

        // 3. MagnetToolkit.extractDisplayName for incoming magnet: links
        String normWithDn = SearchCore.normalizeMagnet(
            "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Ubuntu+24.04.1+Desktop.iso");
        check("Ubuntu 24.04.1 Desktop.iso".equals(MagnetToolkit.extractDisplayName(normWithDn)),
            "extractDisplayName decodes dn= from normalized magnet URI");
        String normNoDn = SearchCore.normalizeMagnet(
            "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567");
        check("".equals(MagnetToolkit.extractDisplayName(normNoDn)),
            "extractDisplayName returns empty string when dn= is absent");

        // 4. SearchCore.matchesKeywordScope handles titles with colons instead of bypassing
        SearchCore.Result dune = new SearchCore.Result(
            "Dune Part Two 2024 2160p BluRay", "magnet:?xt=urn:btih:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "", "S1", "");
        SearchCore.Result unrelated = new SearchCore.Result(
            "Ubuntu 24.04 Desktop ISO", "magnet:?xt=urn:btih:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", "", "S2", "");
        check(SearchCore.matchesKeywordScope(dune, "Dune: Part Two", SearchCore.KEYWORD_SCOPE_TITLE),
            "Colon-containing title query matches matching title");
        check(!SearchCore.matchesKeywordScope(unrelated, "Dune: Part Two", SearchCore.KEYWORD_SCOPE_TITLE),
            "Colon-containing title query rejects unrelated title under TITLE scope");
        check(!SearchCore.matchesKeywordScope(dune, "Dune: Part Two", SearchCore.KEYWORD_SCOPE_FILES),
            "Colon-containing title query rejects title-only result under FILES scope");
        check(SearchCore.matchesKeywordScope(unrelated, "eztv:latest", SearchCore.KEYWORD_SCOPE_TITLE),
            "Synthetic eztv:latest operator still bypasses keyword scope");
        check(SearchCore.matchesKeywordScope(unrelated, "urn:btih:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", SearchCore.KEYWORD_SCOPE_FILES),
            "urn: identity query still bypasses keyword scope");
        check(SearchCore.matchesKeywordScope(unrelated, "MFRGGZDFMZTWQ2LKNNWG23TPOBYXE43U", SearchCore.KEYWORD_SCOPE_FILES),
            "32-char Base32 infohash query bypasses keyword scope");

        // 5. Favorites multi-source round-trip preserves individual source elements without duplication
        SearchCore.Result multi = new SearchCore.Result(
            "Multi Source Release", "magnet:?xt=urn:btih:cccccccccccccccccccccccccccccccccccccccc", "", "Nyaa", "note");
        multi.sources.add("SolidTorrents");
        multi.sources.add("Bitsearch");
        JSONObject savedObj = SearchCore.savedJson(multi);
        SearchCore.Result restored = SearchCore.fromSavedJson(savedObj);
        check(restored.sources.size() == 3
                && restored.sources.contains("Nyaa")
                && restored.sources.contains("SolidTorrents")
                && restored.sources.contains("Bitsearch"),
            "fromSavedJson restores comma-joined sources as distinct Set elements");
        SearchCore.Result freshFromNyaa = new SearchCore.Result(
            "Multi Source Release", "magnet:?xt=urn:btih:cccccccccccccccccccccccccccccccccccccccc", "", "Nyaa", "note");
        restored.merge(freshFromNyaa);
        check(restored.sources.size() == 3,
            "Merging a restored multi-source favorite with an existing source does not duplicate source names");

        // 6. NavigationCatalog.locateQuery strips domain & parenthetical suffixes cleanly
        check("TorrentKitty".equals(NavigationCatalog.locateQuery("TorrentKitty | torrentkitty.best")),
            "locateQuery strips ' | domain' suffix");
        check("BTHub".equals(NavigationCatalog.locateQuery("BTHub（小草磁力） | bthub.work")),
            "locateQuery strips CJK parenthetical and domain suffix");
        check("Academic Torrents".equals(NavigationCatalog.locateQuery("Academic Torrents | academictorrents.com")),
            "locateQuery preserves clean base name for multi-word sites");
        check("Nyaa".equals(NavigationCatalog.locateQuery("Nyaa")),
            "locateQuery keeps plain names unchanged");

        System.out.println("ALL " + checks + " CHECKS PASSED");
    }
}
