package org.magnetscope.app;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Comprehensive regression & feature unit tests for MagnetScope 0.1.735. */
public final class Iteration735Test {
    private static int checks = 0;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    private static final class DummySource implements SearchCore.Source {
        private final String id, label;
        private final boolean runnable;
        DummySource(String id, String label, boolean runnable) {
            this.id = id; this.label = label; this.runnable = runnable;
        }
        @Override public String id() { return id; }
        @Override public String label() { return label; }
        @Override public boolean isRunnable() { return runnable; }
        @Override public List<SearchCore.Result> search(String query, int page) { return Collections.emptyList(); }
    }

    public static void main(String[] args) throws Exception {
        // 1. Inline @source and site:source QuerySpec syntax
        MagnetToolkit.QuerySpec q1 = MagnetToolkit.QuerySpec.parse("@nyaa frieren -720p min:500MB");
        check("nyaa".equals(q1.targetSource), "@nyaa parses targetSource='nyaa'");
        check("frieren".equals(q1.upstreamQuery), "@nyaa strips directive from upstreamQuery");
        check(q1.excludeTerms.size() == 1 && "720p".equals(q1.excludeTerms.get(0)), "@nyaa coexists with -exclude");
        check(q1.minSizeBytes == SearchCore.parseSize("500MB") && q1.minSizeBytes == 500_000_000L, "@nyaa coexists with min:500MB");
        check(q1.hasOperators(), "@nyaa sets hasOperators()=true");

        MagnetToolkit.QuerySpec q2 = MagnetToolkit.QuerySpec.parse("site:btdig ubuntu 24.04");
        check("btdig".equals(q2.targetSource), "site:btdig parses targetSource='btdig'");
        check("ubuntu 24.04".equals(q2.upstreamQuery), "site:btdig leaves remaining terms intact");

        MagnetToolkit.QuerySpec q3 = MagnetToolkit.QuerySpec.parse("ubuntu 24.04 @1337x");
        check("1337x".equals(q3.targetSource) && "ubuntu 24.04".equals(q3.upstreamQuery), "trailing @source works");

        MagnetToolkit.QuerySpec qEmail = MagnetToolkit.QuerySpec.parse("contact@example.com guide");
        check("".equals(qEmail.targetSource) && "contact@example.com guide".equals(qEmail.upstreamQuery),
            "email address with @ is not hijacked as @source");

        MagnetToolkit.QuerySpec qLone = MagnetToolkit.QuerySpec.parse("@nyaa");
        check("".equals(qLone.targetSource) && "@nyaa".equals(qLone.upstreamQuery),
            "lone @source without query terms safely falls back to literal query");

        MagnetToolkit.QuerySpec qLegacy = new MagnetToolkit.QuerySpec("raw", "raw", Collections.<String>emptyList(), -1L, -1L);
        check("".equals(qLegacy.targetSource), "5-arg legacy QuerySpec constructor defaults targetSource to empty");

        // 2. MagnetToolkit.resolveTargetSource resolution priority & runnable guard
        List<SearchCore.Source> pool = Arrays.<SearchCore.Source>asList(
            new DummySource("dead_src", "DeadSource", false),
            new DummySource("btdig", "BTDig", true),
            new DummySource("nyaa", "Nyaa.si", true),
            new DummySource("csv_limetorrents", "LimeTorrents", true)
        );
        check(MagnetToolkit.resolveTargetSource(pool, "dead_src") == null, "non-runnable source is never resolved");
        check("btdig".equals(MagnetToolkit.resolveTargetSource(pool, "BTDIG").id()), "exact id resolves case-insensitively");
        check("nyaa".equals(MagnetToolkit.resolveTargetSource(pool, "Nyaa.si").id()), "exact label resolves");
        check("nyaa".equals(MagnetToolkit.resolveTargetSource(pool, "ny").id()), "id prefix resolves");
        check("csv_limetorrents".equals(MagnetToolkit.resolveTargetSource(pool, "lime").id()), "label substring resolves");
        check(MagnetToolkit.resolveTargetSource(pool, "nonexistent_xyz") == null, "unknown source returns null");
        check(MagnetToolkit.resolveTargetSource(pool, "  ") == null, "blank source returns null");

        // 3. SearchCore.Result.merge() & mergeCompatible() preserve favTag
        String mag = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567";
        SearchCore.Result a = new SearchCore.Result("Ubuntu 24.04", mag, "", "btdig", "");
        SearchCore.Result b = new SearchCore.Result("Ubuntu 24.04 LTS", mag, "", "nyaa", "");
        b.favTag = "软件";
        a.merge(b);
        check("软件".equals(a.favTag), "merge() adopts non-empty favTag when target favTag is empty");

        SearchCore.Result c = new SearchCore.Result("Ubuntu 24.04 LTS", mag, "", "rutor", "");
        c.favTag = "待下";
        a.merge(c);
        check("软件".equals(a.favTag), "merge() preserves existing non-empty favTag without clobbering");

        String v2Full = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789";
        SearchCore.Result d1 = new SearchCore.Result("Hybrid v2", "magnet:?xt=urn:btmh:1220" + v2Full, "", "s1", "");
        SearchCore.Result d2 = new SearchCore.Result("Hybrid v1 trunc", "magnet:?xt=urn:btih:" + v2Full.substring(0, 40), "", "s2", "");
        d2.favTag = "影音";
        d1.mergeCompatible(d2);
        check("影音".equals(d1.favTag), "mergeCompatible() preserves favTag across v2/truncated-v2 identity");

        // 4. SearchSessionCache.Snapshot savedTagFilter persistence & backward compatibility
        Map<String, SearchCore.Result> nonEmpty = new LinkedHashMap<String, SearchCore.Result>();
        nonEmpty.put(a.key, a);
        long now = System.currentTimeMillis();
        SearchSessionCache.Snapshot legacySnap = new SearchSessionCache.Snapshot(
            "k0", "ubuntu", "ubuntu", "all", "", false, "",
            now, 1, "", 0, 0, false, 0, 0,
            nonEmpty, Collections.<String, String>emptyMap(),
            Collections.<String, Set<String>>emptyMap(),
            Collections.<String, Integer>emptyMap(),
            null, null
        );
        check("".equals(legacySnap.savedTagFilter), "21-arg Snapshot constructor defaults savedTagFilter to empty");

        SearchSessionCache cache = new SearchSessionCache(2, 60_000L);
        SearchSessionCache.Snapshot taggedSnap = new SearchSessionCache.Snapshot(
            "k1", "ubuntu", "ubuntu", "all", "", true, "", "影视",
            now, 1, "", 0, 0, false, 0, 0,
            nonEmpty, Collections.<String, String>emptyMap(),
            Collections.<String, Set<String>>emptyMap(),
            Collections.<String, Integer>emptyMap(),
            null, null
        );
        cache.put(taggedSnap);
        SearchSessionCache.Snapshot got = cache.get("k1", now + 100L);
        check(got != null && "影视".equals(got.savedTagFilter), "22-arg Snapshot preserves savedTagFilter across cache");

        // 5. JTorrentSource overflow shard doc_id resilience (no NumberFormatException)
        JTorrentSource jt = new JTorrentSource(new JTorrentSource.Fetcher() {
            @Override public byte[] get(String url, Map<String, String> headers) throws IOException {
                if (url.endsWith("data/status.json")) {
                    return "{\"search_manifest\":\"data/v4/current.json\"}".getBytes(StandardCharsets.UTF_8);
                }
                if (url.endsWith("data/v4/current.json")) {
                    return "{\"manifest_path\":\"data/v4/rel-overflow.json\"}".getBytes(StandardCharsets.UTF_8);
                }
                if (url.endsWith("data/v4/rel-overflow.json")) {
                    String manifest = "{\"buckets\":[{\"bytes\":10,\"id\":\"ub\",\"part\":0,\"path\":\"b/ub.json\"}],"
                        + "\"shards\":["
                        + "{\"bytes\":10,\"count\":1,\"end_doc_id\":99999999999999999999999999,\"id\":\"bad\",\"path\":\"s/bad.json\",\"start_doc_id\":1},"
                        + "{\"bytes\":10,\"count\":1,\"end_doc_id\":100,\"id\":\"ok\",\"path\":\"s/ok.json\",\"start_doc_id\":1}"
                        + "]}";
                    return manifest.getBytes(StandardCharsets.UTF_8);
                }
                if (url.endsWith("b/ub.json")) {
                    return "{\"token\":\"ubuntu\",\"postings\":[[10,0,0,1,99],[11,0,0,1,88]]}".getBytes(StandardCharsets.UTF_8);
                }
                if (url.endsWith("s/ok.json")) {
                    return ("["
                        + "{\"doc_id\":10,\"title\":\"Ubuntu 24.04 ISO\",\"magnet\":\"magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567\",\"size\":\"1.0 GB\",\"seeders\":12,\"date_added\":\"2026-01-01\"},"
                        + "{\"doc_id\":11,\"title\":\"Ubuntu 24.04 Server\",\"magnet\":\"magnet:?xt=urn:btih:fedcba9876543210fedcba9876543210fedcba98\",\"size\":\"2.0 GB\",\"seeders\":8,\"date_added\":\"2026-01-02\"}"
                        + "]").getBytes(StandardCharsets.UTF_8);
                }
                throw new IOException("unexpected url: " + url);
            }
        });
        List<SearchCore.Result> jtOut = jt.search("ubuntu", 1);
        check(jtOut.size() == 2 && jtOut.get(0).title.contains("Ubuntu"),
            "JTorrentSource skips overflow shard doc_id safely and hydrates multi-doc shared shard without OOB");

        // 6. Favorites JSON array round-trip preserving favTag
        JSONArray exported = new JSONArray();
        exported.put(SearchCore.savedJson(a));
        JSONArray parsedBack = new JSONArray(exported.toString());
        SearchCore.Result restored = SearchCore.fromSavedJson(parsedBack.getJSONObject(0));
        check("软件".equals(restored.favTag) && a.key.equals(restored.key),
            "Favorites JSON array export/import round-trip preserves favTag and identity");

        System.out.println("ALL " + checks + " CHECKS PASSED");
    }
}
