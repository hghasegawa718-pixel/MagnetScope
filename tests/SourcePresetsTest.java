package org.magnetscope.app;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Unit tests for SourcePresets classification and deterministic filtering. */
public final class SourcePresetsTest {
    private static int checks = 0;

    private static void ok(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    private static SearchCore.Source stub(final String id, final String label, final boolean runnable) {
        return new SearchCore.Source() {
            @Override public String id() { return id; }
            @Override public String label() { return label; }
            @Override public boolean isRunnable() { return runnable; }
            @Override public List<SearchCore.Result> search(String query, int page) { return Collections.emptyList(); }
        };
    }

    public static void main(String[] args) {
        List<SearchCore.Source> sample = Arrays.asList(
            stub("btdig", "BTDig", true),
            stub("nyaa", "Nyaa RSS", true),
            stub("dmhy", "动漫花园", true),
            stub("yts", "YTS", true),
            stub("btcltt_zsky", "BT磁力天堂（zSky）", true),
            stub("linuxtracker", "LinuxTracker", true),
            stub("epublibre", "EpubLibre", true),
            stub("dead_catalog", "未接入目录站", false)
        );
        ok(SourcePresets.count(sample, SourcePresets.Preset.ALL) == 7, "ALL excludes non-runnable sources");
        ok(SourcePresets.count(sample, SourcePresets.Preset.FAST) == 6, "FAST selects curated top fast engines");
        ok(SourcePresets.matches(sample.get(1), SourcePresets.Preset.ANIME), "Nyaa belongs to ANIME preset");
        ok(SourcePresets.matches(sample.get(2), SourcePresets.Preset.ANIME)
            && SourcePresets.matches(sample.get(2), SourcePresets.Preset.CHINESE), "DMHY belongs to ANIME and CHINESE");
        ok(SourcePresets.matches(sample.get(3), SourcePresets.Preset.VIDEO), "YTS belongs to VIDEO preset");
        ok(SourcePresets.matches(sample.get(4), SourcePresets.Preset.CHINESE), "BT磁力天堂 belongs to CHINESE preset");
        ok(SourcePresets.matches(sample.get(5), SourcePresets.Preset.SOFTWARE), "LinuxTracker belongs to SOFTWARE preset");
        ok(SourcePresets.matches(sample.get(6), SourcePresets.Preset.BOOKS_AUDIO), "EpubLibre belongs to BOOKS_AUDIO preset");
        ok(!SourcePresets.matches(sample.get(7), SourcePresets.Preset.CHINESE), "non-runnable source never matches any preset");
        ok(SourcePresets.Preset.fromId("anime") == SourcePresets.Preset.ANIME, "Preset.fromId resolves valid id");
        ok(SourcePresets.Preset.fromId("unknown") == SourcePresets.Preset.ALL, "Preset.fromId falls back to ALL");
        System.out.println("ALL " + checks + " CHECKS PASSED");
    }
}
