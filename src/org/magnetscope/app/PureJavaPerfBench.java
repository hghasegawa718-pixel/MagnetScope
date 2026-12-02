package org.magnetscope.app;

import android.os.Build;
import android.util.Log;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** Lightweight on-device API 24 ART benchmark for pure-Java 0.1.728 hot-path verification. */
final class PureJavaPerfBench {
    private static final String TAG = "MagnetScopeJavaPerf";
    private PureJavaPerfBench() {}

    static void runAsync() {
        new Thread(() -> {
            try {
                String json = runAll();
                Log.i(TAG, "JAVA_PERF_JSON=" + json);
            } catch (Throwable t) {
                Log.e(TAG, "JAVA_PERF_FAILED", t);
            }
        }, "JavaPerfBench").start();
    }

    private static long measureNs(int warmup, int iters, Runnable r) {
        for (int i = 0; i < warmup; i++) r.run();
        long start = System.nanoTime();
        for (int i = 0; i < iters; i++) r.run();
        return System.nanoTime() - start;
    }

    private static JSONObject row(String name, int opsPerIter, int iters, long ns) throws Exception {
        double ms = ns / 1_000_000.0;
        double perUs = (ns / 1000.0) / (opsPerIter * (double) iters);
        JSONObject o = new JSONObject();
        o.put("name", name);
        o.put("totalMs", Math.round(ms * 100.0) / 100.0);
        o.put("perOpUs", Math.round(perUs * 1000.0) / 1000.0);
        return o;
    }

    static String runAll() throws Exception {
        final int N = 1000;
        final String[] magnets = new String[N];
        final String[] sizeTexts = new String[N];
        final String[] intTexts = new String[N];
        final String[] titles = new String[N];
        String[] exts = {".mkv", ".mp4", ".iso", ".flac", ".pdf", ".zip", ".jpg", ".bin"};
        for (int i = 0; i < N; i++) {
            String h = String.format(Locale.US, "%040x", 0xABCDEF000L + i * 97L);
            magnets[i] = "magnet:?xt=urn:btih:" + h.toUpperCase(Locale.ROOT)
                + "&dn=Ubuntu+24.04+LTS+" + i + "&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce";
            sizeTexts[i] = String.format(Locale.US, "Size: %.2f %s", 1.5 + (i % 40) * 0.25, (i % 2 == 0) ? "GiB" : "MB");
            intTexts[i] = "Seeds: " + ((i * 37) % 9999);
            titles[i] = "Ubuntu 24.04 LTS 2160p BluRay x265 HDR 中字合集 #" + i + exts[i % exts.length];
        }
        JSONArray arr = new JSONArray();
        arr.put(row("java_normalizeMagnet", N, 3, measureNs(1, 3, () -> {
            for (String m : magnets) SearchCore.normalizeMagnet(m);
        })));
        arr.put(row("java_parseSize", N, 5, measureNs(1, 5, () -> {
            for (String s : sizeTexts) SearchCore.parseSize(s);
        })));
        arr.put(row("java_parseInt", N, 5, measureNs(1, 5, () -> {
            for (String s : intTexts) SearchCore.parseInt(s);
        })));
        arr.put(row("java_extractMediaTags", N, 5, measureNs(1, 5, () -> {
            for (String t : titles) MagnetToolkit.extractMediaTags(t);
        })));
        JSONObject root = new JSONObject();
        root.put("sdkInt", Build.VERSION.SDK_INT);
        root.put("abi", Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "unknown");
        root.put("benchmarks", arr);
        return root.toString();
    }
}
