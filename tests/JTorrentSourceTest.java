package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class JTorrentSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path dir, String name) throws java.io.IOException {
        return Files.readAllBytes(dir.resolve(name));
    }
    private static Set<String> keys(List<SearchCore.Result> rows) {
        Set<String> values = new HashSet<String>();
        for (SearchCore.Result row : rows) values.add(row.key);
        return values;
    }
    private static String fixtureFor(String url) {
        if (url.endsWith("/tokens/ub-001.json")) return "bucket-ub-ub-001.json";
        if (url.endsWith("/tokens/de-001.json")) return "bucket-de-de-001.json";
        if (url.endsWith("/tokens/de-002.json")) return "bucket-de-de-002.json";
        if (url.endsWith("/tokens/de-003.json")) return "bucket-de-de-003.json";
        if (url.endsWith("/tokens/de-004.json")) return "bucket-de-de-004.json";
        if (url.endsWith("/tokens/de-005.json")) return "bucket-de-de-005.json";
        if (url.endsWith("/tokens/de-006.json")) return "bucket-de-de-006.json";
        if (url.endsWith("/tokens/de-007.json")) return "bucket-de-de-007.json";
        if (url.endsWith("/tokens/de-008.json")) return "bucket-de-de-008.json";
        if (url.endsWith("/tokens/on-001.json")) return "bucket-on-on-001.json";
        if (url.endsWith("/tokens/zz-001.json")) return "bucket-zz-zz-001.json";
        if (url.endsWith("/docs/docs-00881.json")) return "doc-docs-00881.json";
        if (url.endsWith("/docs/docs-01003.json")) return "doc-docs-01003.json";
        if (url.endsWith("/docs/docs-01115.json")) return "doc-docs-01115.json";
        if (url.endsWith("/docs/docs-01833.json")) return "doc-docs-01833.json";
        if (url.endsWith("/docs/docs-01892.json")) return "doc-docs-01892.json";
        if (url.endsWith("/docs/docs-01900.json")) return "doc-docs-01900.json";
        if (url.endsWith("/docs/docs-02447.json")) return "doc-docs-02447.json";
        if (url.endsWith("/docs/docs-03096.json")) return "doc-docs-03096.json";
        if (url.endsWith("/docs/docs-03102.json")) return "doc-docs-03102.json";
        if (url.endsWith("/docs/docs-03319.json")) return "doc-docs-03319.json";
        if (url.endsWith("/docs/docs-00067.json")) return "doc-docs-00067.json";
        if (url.endsWith("/docs/docs-01023.json")) return "doc-docs-01023.json";
        if (url.endsWith("/docs/docs-02767.json")) return "doc-docs-02767.json";
        if (url.endsWith("/docs/docs-03497.json")) return "doc-docs-03497.json";
        if (url.endsWith("/docs/docs-03976.json")) return "doc-docs-03976.json";
        if (url.endsWith("/docs/docs-05468.json")) return "doc-docs-05468.json";
        return null;
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        final List<String> urls = Collections.synchronizedList(new ArrayList<String>());
        JTorrentSource source = new JTorrentSource((url, headers) -> {
            urls.add(url);
            if (url.endsWith("/data/status.json")) return read(dir, "status.json");
            if (url.contains("/data/v4/current.json")) return read(dir, "current.json");
            if (url.endsWith("/manifest.json")) return read(dir, "manifest.json");
            String fixture = fixtureFor(url);
            if (fixture == null) throw new java.io.IOException("unexpected URL " + url);
            return read(dir, fixture);
        });
        List<SearchCore.Result> ubuntu = source.search("ubuntu", 1);
        check(ubuntu.size() == 10, "JTorrent ubuntu has ten third-party BTIH");
        check(ubuntu.get(0).key.equals("urn:btih:232cd67eb3ffbd7c37bf9ec3ee887417e5ae1ee6"), "JTorrent keeps the published first ubuntu BTIH");
        check(ubuntu.get(0).magnet.startsWith("magnet:?xt=urn:btih:"), "JTorrent results are real magnets");
        check(ubuntu.get(0).sizeBytes > 0 && ubuntu.get(0).seeders > 0 && ubuntu.get(0).dateMs > 0,
                "JTorrent parses size, seeders and date from the index document");
        check(urls.size() > 10 && urls.get(0).endsWith("/data/status.json"), "JTorrent follows status, current, manifest, bucket and shards");
        List<SearchCore.Result> debian = source.search("debian", 1);
        check(debian.size() == 6 && Collections.disjoint(keys(ubuntu), keys(debian)),
                "JTorrent keyword binding returns a disjoint debian set");
        check(source.search("zzzqqqnone", 1).isEmpty(), "JTorrent empty keyword returns no results");
        check(source.supportsPagination(), "JTorrent declares pagination");
        try {
            new JTorrentSource((url, headers) -> new byte[0]).search("ubuntu", 1);
            throw new AssertionError("empty status accepted");
        } catch (java.io.IOException expected) {
            check(true, "JTorrent rejects an empty status response");
        }
    }
}
