package org.magnetscope.app;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Equivalence and performance verification for optimized pure-Java SearchCore hot paths. */
public final class PureJavaPerfTest {
    private static int checks = 0;
    private static final Pattern LEGACY_SIZE = Pattern.compile(
        "(?i)(?<![\\p{L}\\p{N}.,+\\-])([0-9]+(?:[.,][0-9]+)?)\\s*(B|[KMGTPE](?:i)?B)(?![\\p{L}\\p{N}])");

    private static void ok(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    private static long legacyParseSize(String text) {
        if (text == null) return -1;
        Matcher m = LEGACY_SIZE.matcher(text.replace('\u00a0', ' ').replace('\u202f', ' '));
        if (!m.find()) return -1;
        String quantity = m.group(1);
        String unit = m.group(2).toUpperCase(Locale.ROOT);
        if (m.find()) return -1;
        int power = unit.equals("B") ? 0 : "KMGTPE".indexOf(unit.charAt(0)) + 1;
        int base = unit.length() == 3 ? 1024 : 1000;
        try {
            return new BigDecimal(quantity.replace(',', '.')).multiply(BigDecimal.valueOf(base).pow(power))
                .setScale(0, RoundingMode.DOWN).longValueExact();
        } catch (ArithmeticException | NumberFormatException e) { return -1; }
    }

    public static void main(String[] args) {
        String[] samples = {
            null, "", "   ", "0 B", "1 B", "512B", "1.5 KB", "1.5 KiB", "1,50 GiB",
            "181.26 GB", "713.2\u00a0MB", "4.7\u202fGiB", "2.345678901234 TB",
            "10.5 PB", "8 EB", "999999999999999999999 GB", "100 MB + 200 MB",
            "v2.0 1.2 GB file", "foo10MB", "10MBbar", "-5 GB", "+5 GB", "size: 00042.500 MiB",
            "中文 3.75 GiB 完成", "999999999999999999 B", "1234567890.123456789 KB"
        };
        for (String s : samples) {
            long legacy = legacyParseSize(s);
            long fast = SearchCore.parseSize(s);
            ok(legacy == fast, "parseSize matches legacy for [" + s + "] -> " + fast + " (legacy=" + legacy + ")");
        }

        // Verify parseInt edge cases
        ok(SearchCore.parseInt(null) == -1, "parseInt null -> -1");
        ok(SearchCore.parseInt("no digits") == -1, "parseInt no digits -> -1");
        ok(SearchCore.parseInt("Seeds: 4341 peers") == 4341, "parseInt extracts first int");
        ok(SearchCore.parseInt("2147483647") == Integer.MAX_VALUE, "parseInt MAX_VALUE");
        ok(SearchCore.parseInt("2147483648") == -1, "parseInt overflow -> -1");

        // Quick desktop speedup sanity log
        String[] benchInputs = {"Size: 1.52 GB", "713.2 MiB", "4.7 GiB", "181.26 GB", "950 KB"};
        for (int w = 0; w < 5000; w++) {
            legacyParseSize(benchInputs[w % benchInputs.length]);
            SearchCore.parseSize(benchInputs[w % benchInputs.length]);
        }
        long t0 = System.nanoTime();
        long s1 = 0;
        for (int i = 0; i < 50000; i++) s1 += legacyParseSize(benchInputs[i % benchInputs.length]);
        long legNs = System.nanoTime() - t0;
        long t1 = System.nanoTime();
        long s2 = 0;
        for (int i = 0; i < 50000; i++) s2 += SearchCore.parseSize(benchInputs[i % benchInputs.length]);
        long fastNs = System.nanoTime() - t1;
        ok(s1 == s2, "50k parseSize checksum matches (" + String.format(Locale.US, "legacy=%.2fms fast=%.2fms speedup=%.2fx", legNs / 1e6, fastNs / 1e6, (double) legNs / Math.max(1, fastNs)) + ")");
        System.out.println("ALL " + checks + " CHECKS PASSED");
    }
}
