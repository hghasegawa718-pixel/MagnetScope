package org.magnetscope.app;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Verifies the live Snowfl contract through the public reader transport. */
public final class SnowflReaderTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static void clearKey() throws Exception {
        Field field = SnowflSource.class.getDeclaredField("cachedKey");
        field.setAccessible(true);
        field.set(null, null);
    }
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]).resolve("snowfl");
        String home = Files.readString(dir.resolve("home.html"), StandardCharsets.UTF_8);
        String bundle = Files.readString(dir.resolve("bundle-live.js"), StandardCharsets.UTF_8);
        String live = Files.readString(dir.resolve("reader-page.json"), StandardCharsets.UTF_8);
        clearKey();
        List<String> direct = new ArrayList<>();
        List<String> reader = new ArrayList<>();
        SnowflSource source = new SnowflSource(url -> {
            direct.add(url);
            if (url.equals("https://snowfl.com/")) return home.getBytes(StandardCharsets.UTF_8);
            if (url.startsWith("https://snowfl.com/b.min.js?")) return bundle.getBytes(StandardCharsets.UTF_8);
            return "unexpected direct request".getBytes(StandardCharsets.UTF_8);
        }, (url, headers) -> {
            reader.add(url);
            if (url.startsWith("https://r.jinaai.cn/https://snowfl.com/")) return live.getBytes(StandardCharsets.UTF_8);
            return "[]".getBytes(StandardCharsets.UTF_8);
        }, true);
        List<SearchCore.Result> rows = source.search("KIR-044", 1);
        check(rows.size() == 4, "live reader response yields four real BTIH rows");
        check(direct.size() == 2 && !direct.get(1).contains("KIR-044"),
            "search JSON is fetched through the reader, not the origin TCP path");
        check(reader.size() == 1 && reader.get(0).contains("KIR-044") && reader.get(0).contains("DH5kKsJw"),
            "reader request carries the live key, keyword and sort contract");
        SearchCore.Result head = rows.get(0);
        check(head.key.equals("urn:btih:f55c8d6b9a9e86b3f1ec742c9e0380dd17c6df34"),
            "uppercase publisher BTIH normalizes to the dedup identity");
        check(head.sizeBytes > 0 && head.seeders == 19 && head.dateMs > 0,
            "publisher size, seeder snapshot and relative age survive the reader path");
        check(SnowflSource.jsonBody("intro [" + live.trim() + "] tail").startsWith("["),
            "reader prose around a JSON array is stripped");
        try { SnowflSource.jsonBody("<html>challenge</html>"); throw new AssertionError("HTML accepted"); }
        catch (IOException expected) { check(true, "a challenge page is still rejected as non-JSON"); }

        clearKey();
        List<String> fallback = new ArrayList<>();
        SnowflSource noReader = new SnowflSource(url -> {
            fallback.add(url);
            if (url.equals("https://snowfl.com/")) return home.getBytes(StandardCharsets.UTF_8);
            if (url.startsWith("https://snowfl.com/b.min.js?")) return bundle.getBytes(StandardCharsets.UTF_8);
            if (url.contains("KIR-044")) return live.getBytes(StandardCharsets.UTF_8);
            return "[]".getBytes(StandardCharsets.UTF_8);
        });
        check(noReader.search("KIR-044", 1).size() == 4 && fallback.size() == 3,
            "fixture-only source keeps the direct path when no reader is configured");
    }
}
