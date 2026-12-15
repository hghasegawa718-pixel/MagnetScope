package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Regression tests for MagnetScope 0.1.742 real-world search acquisition & loading fixes. */
public final class Iteration742Test {
    private static int checks = 0;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    private static SearchCore.Result result(String title, String hexSuffix) {
        String hex = String.format(Locale.ROOT, "%40s", hexSuffix).replace(' ', 'a');
        return new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hex, "", "TestSrc", "");
    }

    public static void main(String[] args) throws Exception {
        // 1. Version UA check
        check(SearchCore.USER_AGENT.startsWith("MagnetScope/0.1."), "SearchCore.USER_AGENT has valid version prefix");

        // 2. Traditional-to-Simplified CJK table integrity
        check(SearchCore.TRAD_SIMP_PAIRS.length() % 2 == 0 && SearchCore.TRAD_SIMP_PAIRS.length() >= 4000,
            "TRAD_SIMP_PAIRS has valid even length (" + SearchCore.TRAD_SIMP_PAIRS.length() + ")");
        Set<Character> seenTrad = new HashSet<>();
        Set<Character> seenSimp = new HashSet<>();
        boolean cleanPairs = true;
        for (int i = 0; i < SearchCore.TRAD_SIMP_PAIRS.length(); i += 2) {
            char t = SearchCore.TRAD_SIMP_PAIRS.charAt(i);
            char s = SearchCore.TRAD_SIMP_PAIRS.charAt(i + 1);
            if (t == s || t < 0x4E00 || t > 0x9FFF || s < 0x4E00 || s > 0x9FFF || !seenTrad.add(t)) {
                cleanPairs = false;
                break;
            }
            seenSimp.add(s);
        }
        check(cleanPairs, "TRAD_SIMP_PAIRS contains only unique valid CJK trad->simp pairs");
        boolean noChain = true;
        for (Character t : seenTrad) {
            if (seenSimp.contains(t)) { noChain = false; break; }
        }
        check(noChain, "TRAD_SIMP_PAIRS has zero chained/corrupting simp->other mappings");

        // 3. 0.1.1024 strict rule: a query unit must appear CONTIGUOUSLY (no CJK<->digit split,
        //    no Latin+digit split). "22岁" is one unit; "ubuntu 22" is two units ubuntu + 22.
        SearchCore.Result wandering2 = result("流浪地球.2.2023.2160p.WEB-DL.H265", "1");
        check(!SearchCore.matchesKeywordScope(wandering2, "流浪地球2", SearchCore.KEYWORD_SCOPE_TITLE),
            "Strict: '流浪地球2' does not match dotted '流浪地球.2.2023' (not contiguous)");
        SearchCore.Result wandering2Concat = result("流浪地球2 2023 2160p WEB-DL", "1b");
        check(SearchCore.matchesKeywordScope(wandering2Concat, "流浪地球2", SearchCore.KEYWORD_SCOPE_TITLE),
            "Strict: '流浪地球2' matches contiguous '流浪地球2'");
        SearchCore.Result qingYun2 = result("庆余年 第二季 2 4K 国语中字", "2");
        check(!SearchCore.matchesKeywordScope(qingYun2, "庆余年2", SearchCore.KEYWORD_SCOPE_TITLE),
            "Strict: '庆余年2' does not match spaced '庆余年 第二季 2'");
        SearchCore.Result gta5 = result("Grand Theft Auto V / GTA 5 Complete Edition", "3");
        check(!SearchCore.matchesKeywordScope(gta5, "GTA5", SearchCore.KEYWORD_SCOPE_TITLE),
            "Strict: 'GTA5' does not match spaced 'GTA 5'");
        SearchCore.Result gta5Concat = result("GTA5 Complete Edition", "3b");
        check(SearchCore.matchesKeywordScope(gta5Concat, "GTA5", SearchCore.KEYWORD_SCOPE_TITLE),
            "Strict: 'GTA5' matches contiguous 'GTA5'");
        SearchCore.Result win11 = result("Windows Win 11 24H2 Pro ISO", "4");
        check(!SearchCore.matchesKeywordScope(win11, "Win11", SearchCore.KEYWORD_SCOPE_TITLE),
            "Strict: 'Win11' does not match spaced 'Win 11'");
        SearchCore.Result win11Concat = result("Windows Win11 24H2 Pro ISO", "4b");
        check(SearchCore.matchesKeywordScope(win11Concat, "Win11", SearchCore.KEYWORD_SCOPE_TITLE),
            "Strict: 'Win11' matches contiguous 'Win11'");
        // Ensure codec/resolution/episode tokens are kept intact (whitespace split only)
        check(SearchCore.keywordTokens("x264 1080p 4K S01E02").equals(Arrays.asList("x264", "1080p", "4k", "s01e02")),
            "Codec/resolution/episode tokens stay intact without false splits");
        // Traditional <-> Simplified matching across DMHY/Nyaa/Mikan titles
        SearchCore.Result titanTrad = result("[字幕組] 進擊的巨人 The Final Season [1080p]", "5");
        check(SearchCore.matchesKeywordScope(titanTrad, "进击的巨人", SearchCore.KEYWORD_SCOPE_TITLE),
            "Simplified '进击的巨人' matches Traditional '進擊的巨人'");
        SearchCore.Result frierenTrad = result("[動畫瘋] 葬送的芙莉蓮 第01話 繁體中文", "6");
        check(SearchCore.matchesKeywordScope(frierenTrad, "葬送的芙莉莲", SearchCore.KEYWORD_SCOPE_TITLE),
            "Simplified '葬送的芙莉莲' matches Traditional '葬送的芙莉蓮'");
        SearchCore.Result slayerTrad = result("鬼滅之刃 柱訓練篇 4K HDR", "7");
        check(SearchCore.matchesKeywordScope(slayerTrad, "鬼灭之刃", SearchCore.KEYWORD_SCOPE_TITLE),
            "Simplified '鬼灭之刃' matches Traditional '鬼滅之刃'");
        SearchCore.Result avengersTrad = result("復仇者聯盟4：終局之戰 藍光原盤", "8");
        check(SearchCore.matchesKeywordScope(avengersTrad, "复仇者联盟4", SearchCore.KEYWORD_SCOPE_TITLE),
            "Simplified CJK+digit '复仇者联盟4' matches Traditional '復仇者聯盟4：終局之戰'");
        SearchCore.Result simpTitle = result("流浪地球2 4K 蓝光", "9");
        check(SearchCore.matchesKeywordScope(simpTitle, "流浪地球2 藍光", SearchCore.KEYWORD_SCOPE_TITLE),
            "Traditional query '藍光' also matches Simplified title '蓝光' (two units both present)");

        // 4. Thousands-comma handling in SearchCore.parseInt and SearchCore.parseSize
        check(SearchCore.parseInt("1,234") == 1234, "parseInt parses '1,234' -> 1234");
        check(SearchCore.parseInt("12,345,678 seeders") == 12345678, "parseInt parses multi-comma '12,345,678'");
        check(SearchCore.parseInt("Seeds: 1,50") == 1, "parseInt does not merge non-3-digit comma '1,50'");
        check(SearchCore.parseInt("2,147,483,647") == Integer.MAX_VALUE, "parseInt handles MAX_VALUE with commas");
        check(SearchCore.parseInt("2,147,483,648") == -1, "parseInt rejects overflow with commas");
        check(SearchCore.parseSize("1,234.56 MB") == 1_234_560_000L, "parseSize parses '1,234.56 MB'");
        check(SearchCore.parseSize("1,234,567 B") == 1_234_567L, "parseSize parses '1,234,567 B'");
        check(SearchCore.parseSize("1,024 KiB") == 1024L * 1024L, "parseSize parses '1,024 KiB'");
        check(SearchCore.parseSize("1,50 GiB") == (long) (1.5 * 1024 * 1024 * 1024),
            "parseSize preserves European decimal comma '1,50 GiB'");

        // 5. SourcePresets.effectiveVerifiedFast prevents 1-source collapse after single-source search
        Set<String> singleHit = Collections.singleton("eztvx");
        Set<String> effSingle = SourcePresets.effectiveVerifiedFast(singleHit);
        check(effSingle.contains("eztvx") && effSingle.contains("btdig") && effSingle.size() > 15,
            "effectiveVerifiedFast merges FAST_IDS when observed pool has < 8 sources (size=" + effSingle.size() + ")");
        Set<String> fullPool = new LinkedHashSet<>(Arrays.asList("s1", "s2", "s3", "s4", "s5", "s6", "s7", "s8"));
        Set<String> effFull = SourcePresets.effectiveVerifiedFast(fullPool);
        check(effFull.size() == 8 && !effFull.contains("btdig"),
            "effectiveVerifiedFast switches to pure observed pool once >= 8 verified fast sources exist");
        check(SourcePresets.effectiveVerifiedFast(Collections.emptySet()).isEmpty(),
            "effectiveVerifiedFast returns empty when no observed sources yet (falls back to FAST_IDS)");

        // 6. SourceHealth.clearCooldown unlocks cooled sources cleanly after offline/VPN recovery
        SourceHealth.clear();
        long t0 = 1_000_000L;
        for (int i = 0; i < SourceHealth.FAIL_THRESHOLD; i++) SourceHealth.record("test_cooled", false, t0);
        check(SourceHealth.cooling("test_cooled", t0 + 1000L), "source enters cooldown after 3 failures");
        SourceHealth.clearCooldown("test_cooled");
        check(!SourceHealth.cooling("test_cooled", t0 + 1000L), "clearCooldown immediately unlocks cooled source");
        SourceHealth.clear();

        // 7. WebFetcher origin matching prevents cross-origin jsFetch CORS breakage
        check("https://1337x.to".equals(WebFetcher.originOf("https://1337x.to:443/search/ubuntu/1/")),
            "originOf strips default HTTPS port 443");
        check("http://example.org".equals(WebFetcher.originOf("http://EXAMPLE.ORG:80/path")),
            "originOf lowercases host and strips default HTTP port 80");
        check("https://example.org:8443".equals(WebFetcher.originOf("https://example.org:8443/a")),
            "originOf retains non-default port");
        check(WebFetcher.canReuseJsFetch(true, "https://1337x.to", "https://1337x.to/search/ubuntu/2/"),
            "canReuseJsFetch allows same-origin request");
        check(!WebFetcher.canReuseJsFetch(true, "https://1337x.to", "https://nyaa.si/?q=ubuntu"),
            "canReuseJsFetch rejects cross-origin request so WebView navigates instead of hitting CORS");
        check(!WebFetcher.canReuseJsFetch(false, "https://1337x.to", "https://1337x.to/search/ubuntu/1/"),
            "canReuseJsFetch returns false when WebView is not ready");

        // 8. MagnetQSource parallel detail fetch runs concurrently and streams live hits
        StringBuilder searchHtml = new StringBuilder("<html><body>");
        for (int i = 0; i < 8; i++) {
            searchHtml.append("<a href='/download/item").append(i).append(".html'>Item ").append(i).append("</a>");
        }
        searchHtml.append("</body></html>");
        final byte[] searchBytes = searchHtml.toString().getBytes(StandardCharsets.UTF_8);
        final AtomicInteger active = new AtomicInteger(0);
        final AtomicInteger peak = new AtomicInteger(0);
        final List<SearchCore.Result> liveHits = Collections.synchronizedList(new ArrayList<>());
        MagnetQSource parallelMq = MagnetQSource.withParallel(url -> {
            if (url.contains("/search.html")) return searchBytes;
            int cur = active.incrementAndGet();
            peak.accumulateAndGet(cur, Math::max);
            try { Thread.sleep(25); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("interrupted"); }
            finally { active.decrementAndGet(); }
            int idx = Integer.parseInt(url.replaceAll(".*item(\\d+)\\.html", "$1"));
            String hash = String.format(Locale.ROOT, "%040x", idx + 100);
            return ("<html><h1>Ubuntu Item " + idx + "</h1><a href='magnet:?xt=urn:btih:" + hash + "'>m</a></html>")
                .getBytes(StandardCharsets.UTF_8);
        });
        ParallelFetch.setLive(liveHits::add);
        try {
            List<SearchCore.Result> mqRows = parallelMq.search("ubuntu", 1);
            check(mqRows.size() == 8, "MagnetQSource parallel fetch returns all 8 detail rows (got " + mqRows.size() + ")");
            check(peak.get() >= 2 && peak.get() <= 4,
                "MagnetQSource parallel fetch runs concurrently with bounded concurrency <= 4 (peak=" + peak.get() + ")");
            check(liveHits.size() == 8, "MagnetQSource streams detail rows live via ParallelFetch.LIVE");
        } finally {
            ParallelFetch.setLive(null);
        }

        System.out.println("ALL " + checks + " CHECKS PASSED");
    }
}
