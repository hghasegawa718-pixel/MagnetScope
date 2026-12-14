package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Regression tests for 0.1.898 / 0.1.899.
 *
 * <p>0.1.898 added the empty-solve cache guard after a live 8205 probe showed a
 * blocked round writing `[]` into THATCDN::heimamo.top::ubuntu with a one-hour
 * TTL (later calls replayed it in 1 ms with elapsedMs=1).</p>
 *
 * <p>0.1.899 keeps the 30 gated labels parked — Round 46 proved unmasking them
 * turns a clean round into 24 "站点拒绝 / 当前线路不可达" rows — but stops
 * QuietLimitSource from swallowing failures silently: every degradation is now
 * recorded with its concrete cause and timestamp.</p>
 */
public final class Iteration898Test {
    private static void check(boolean cond, String desc) {
        if (!cond) throw new AssertionError("FAILED: " + desc);
        System.out.println("PASS " + desc);
    }

    public static void main(String[] args) throws Exception {
        Path app = Path.of(args[0]).getParent().getParent();

        // 1. The label list is gone: 0.1.1020 removed VERIFIED_QUIET_LABELS because
        // applyVerifiedQuietSources() now wraps every source unconditionally (0.1.932), so a
        // hand-maintained label set no longer decides which sources are quiet-gated.
        // The behaviour the list used to gate is covered by section 2 below.

        // 2. QuietLimitSource is transparent, not silent.
        QuietLimitSource.clearLimitReasons();
        QuietLimitSource degraded = new QuietLimitSource(source("gated", new IOException("站点拒绝访问（HTTP 403）")));
        check(degraded.search("ubuntu", 1).isEmpty(), "gated source degrades to an empty page");
        String reason = QuietLimitSource.lastLimitReason("gated");
        check(reason != null && reason.contains("站点拒绝访问"),
            "QuietLimitSource records the concrete cause instead of swallowing it: " + reason);
        check(reason != null && reason.contains("seen "), "recorded cause carries a timestamp: " + reason);
        check(QuietLimitSource.limitCount("gated") == 1, "degradation counter tracks the swallow");
        check(QuietLimitSource.limitSnapshot().containsKey("gated"), "snapshot exposes the degraded label");
        check(QuietLimitSource.lastLimitReason("never-degraded") == null, "clean labels have no recorded reason");

        // 3. A source that returns real rows is never degraded.
        QuietLimitSource healthy = new QuietLimitSource(source("ok", null));
        check(healthy.search("ubuntu", 1).size() == 1, "healthy source passes rows through the wrapper");
        check(QuietLimitSource.lastLimitReason("ok") == null, "healthy label records no reason");

        // 4. Non-external failures still propagate (no over-swallowing).
        boolean threw = false;
        try {
            new QuietLimitSource(source("bug", new IllegalStateException("unexpected"))).search("ubuntu", 1);
        } catch (IllegalStateException expected) {
            threw = true;
        }
        check(threw, "non-external failures still propagate out of QuietLimitSource");

        // 5. Empty solves are no longer memoised by either scrapling bridge variant.
        String guard = "if results:\n            self._cache_put(cache_key, 200, payload)";
        Path bridge = app.resolve("bridge").resolve("scrapling-bridge.py");
        check(Files.exists(bridge), "scrapling-bridge.py present at " + bridge);
        String py = read(bridge);
        check(py.contains("0.1.898: never memoise an empty solve"),
            "ThatCdn walker refuses to cache an empty solve");
        check(count(py, guard) == 3,
            "ThatCdn / BT1207 / Panda walkers all guard the cache write, got " + count(py, guard));
        check(py.contains("if hits:\n            MAXLV_CACHE[key] = (time.monotonic(), hits)"),
            "DHTSearch walker only memoises non-empty hit lists");

        Path bridgeTd = app.resolve("bridge").resolve("scrapling-bridge-td.py");
        check(Files.exists(bridgeTd), "scrapling-bridge-td.py present at " + bridgeTd);
        String td = read(bridgeTd);
        check(count(td, guard) == 5,
            "td variant guards both ThatCdn walkers, BT1207, Panda and heimacili, got " + count(td, guard));
        check(!td.contains("state[\"bytes\"] > 10000"),
            "td variant no longer treats a 45 kB Cloudflare 403 body as a solved page");
        check(td.contains("if hits:\n            MAXLV_CACHE[key] = (time.monotonic(), hits)"),
            "td variant DHTSearch walker only memoises non-empty hit lists");
    }

    private static SearchCore.Source source(final String label, final Exception failure) {
        return new SearchCore.Source() {
            @Override public String id() { return label; }
            @Override public String label() { return label; }
            @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
                if (failure != null) throw failure;
                return java.util.Collections.singletonList(
                    new SearchCore.Result("row", "magnet:?xt=urn:btih:75ae90e8a04bbf34914ef0496e27bd39363b408e",
                        "https://example.invalid/d", label, "note"));
            }
        };
    }

    private static String read(Path p) throws Exception {
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static int count(String haystack, String needle) {
        int n = 0, at = 0;
        while ((at = haystack.indexOf(needle, at)) >= 0) {
            n++;
            at += needle.length();
        }
        return n;
    }
}
