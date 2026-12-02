package org.magnetscope.app;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SnowflTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static void clearKey() throws Exception {
        Field field = SnowflSource.class.getDeclaredField("cachedKey");
        field.setAccessible(true);
        field.set(null, null);
    }
    private static String fixture(Path dir, String name) throws IOException {
        return Files.readString(dir.resolve(name), StandardCharsets.UTF_8);
    }
    private static String keyOf(String bundle) {
        Matcher m = Pattern.compile("var\\s+[A-Za-z0-9_$]{4,}=\"([A-Za-z0-9]{24,64})\";\\s*\\$\\(").matcher(bundle);
        return m.find() ? m.group(1) : "";
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("snowfl");
        String home = fixture(fixtures, "home.html");
        String bundle = fixture(fixtures, "bundle.js");
        String page0 = fixture(fixtures, "page0.json");
        String page1 = fixture(fixtures, "page1.json");
        String key = keyOf(bundle);
        check(key.length() >= 24, "live bundle fixture contains the published public key");
        clearKey();

        List<String> requests = new ArrayList<>();
        SnowflSource source = new SnowflSource(url -> {
            requests.add(url);
            if (url.equals("https://snowfl.com/")) return home.getBytes(StandardCharsets.UTF_8);
            if (url.startsWith("https://snowfl.com/b.min.js?")) return bundle.getBytes(StandardCharsets.UTF_8);
            if (url.contains("/ubuntu/DH5kKsJw/0/SEED/NONE/0")) return page0.getBytes(StandardCharsets.UTF_8);
            if (url.contains("/emptywordzzz/DH5kKsJw/0/SEED/NONE/0")) return page1.getBytes(StandardCharsets.UTF_8);
            return "[]".getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> rows = source.search("ubuntu", 1);
        check(rows.size() == 94, "live Snowfl Ubuntu response fixture parsed");
        check(requests.size() == 3 && requests.get(0).equals("https://snowfl.com/")
                && requests.get(1).startsWith("https://snowfl.com/b.min.js?")
                && requests.get(2).equals("https://snowfl.com/" + key + "/ubuntu/DH5kKsJw/0/SEED/NONE/0"),
                "homepage bundle then exactly one public key search request");
        SearchCore.Result head = rows.get(0);
        check(head.key.equals("urn:btih:4a3f5e08bcef825718eda30637230585e3330599"),
                "uppercase live BTIH normalizes to the published identity");
        check(head.sizeBytes == 5780000000L && head.seeders == 51,
                "human size and site seeder snapshot retained for sorting");
        check(head.dateMs > 0 && head.dateMs < System.currentTimeMillis() - 365L * 86400000,
                "relative age is converted to an approximate timestamp");
        check(head.page.equals("https://snowfl.com/#q=ubuntu"), "result points back to the site query");
        int count = requests.size();
        check(source.search("ubuntu", 2).isEmpty() && requests.size() == count,
                "single-page source returns no second page without a request");
        check(source.search("emptywordzzz", 1).isEmpty(), "explicit empty JSON returns no results");

        clearKey();
        requests.clear();
        source.search("ubuntu/'\\ 数", 1);
        check(requests.get(2).equals("https://snowfl.com/" + key + "/ubuntu%20%E6%95%B0/DH5kKsJw/0/SEED/NONE/0"),
                "path separators and quotes are stripped, remaining query encoded once");

        clearKey();
        String rotated = bundle.replace(key, "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");
        List<String> rotations = new ArrayList<>();
        SnowflSource rotating = new SnowflSource(url -> {
            rotations.add(url);
            if (url.equals("https://snowfl.com/")) return home.getBytes(StandardCharsets.UTF_8);
            if (url.startsWith("https://snowfl.com/b.min.js?")) {
                return (rotations.size() == 2 ? rotated : bundle).getBytes(StandardCharsets.UTF_8);
            }
            if (url.contains("/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA/")) return "<html>stale key</html>".getBytes(StandardCharsets.UTF_8);
            return page0.getBytes(StandardCharsets.UTF_8);
        });
        check(rotating.search("ubuntu", 1).size() == 94 && rotations.size() == 6,
                "stale key is discarded and the fresh public retries the same search");

        check(SnowflSource.parseAge("2 years") > 0 && SnowflSource.parseAge("unknown") == -1,
                "relative ages parse only when units are explicit");
        try {
            new SnowflSource(url -> home.getBytes(StandardCharsets.UTF_8)).search("ubuntu", 1);
            throw new AssertionError("HTML accepted as JSON");
        } catch (IOException expected) {
            check(true, "non-JSON search response is a source error");
        }
    }
}