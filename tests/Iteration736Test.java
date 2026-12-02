package org.magnetscope.app;

import java.io.IOException;
import java.util.*;

/** Comprehensive regression & feature unit tests for MagnetScope 0.1.736. */
public final class Iteration736Test {
    private static int checks = 0;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    private static final class StubSource implements SearchCore.Source {
        private final String id, label;
        private final boolean runnable;
        StubSource(String id, String label, boolean runnable) {
            this.id = id; this.label = label; this.runnable = runnable;
        }
        @Override public String id() { return id; }
        @Override public String label() { return label; }
        @Override public boolean isRunnable() { return runnable; }
        @Override public List<SearchCore.Result> search(String query, int page) { return Collections.emptyList(); }
    }

    public static void main(String[] args) throws Exception {
        // 1. Version UA consistency
        check(SearchCore.USER_AGENT.startsWith("MagnetScope/0.1."), "SearchCore.USER_AGENT has valid MagnetScope UA");

        // 2. Live @source autocomplete suggestions
        List<SearchCore.Source> pool = Arrays.<SearchCore.Source>asList(
            new StubSource("dead_archive", "Dead Archive", false),
            new StubSource("archive", "Internet Archive", true),
            new StubSource("anirena", "AniRena", true),
            new StubSource("nyaa", "Nyaa.si", true),
            new StubSource("cili_cn", "中文磁力站", true),
            new StubSource("btdig", "BTDig", true)
        );
        List<SearchCore.Source> allSug = MagnetToolkit.suggestTargetSources(pool, "", 3);
        check(allSug.size() == 3 && !"dead_archive".equals(allSug.get(0).id()),
            "suggestTargetSources empty prefix returns runnable cap without dead sources");

        List<SearchCore.Source> exactSug = MagnetToolkit.suggestTargetSources(pool, "archive", 5);
        check(exactSug.size() == 1 && "archive".equals(exactSug.get(0).id()),
            "suggestTargetSources exact id matches only runnable archive");

        List<SearchCore.Source> prefSug = MagnetToolkit.suggestTargetSources(pool, "a", 5);
        check(prefSug.size() >= 2 && "archive".equals(prefSug.get(0).id()),
            "suggestTargetSources prefix ranks prefix matches cleanly");

        List<SearchCore.Source> zhSug = MagnetToolkit.suggestTargetSources(pool, "中文", 5);
        check(zhSug.size() == 1 && "cili_cn".equals(zhSug.get(0).id()),
            "suggestTargetSources matches Chinese display labels");

        // 3. Clean title extraction for one-tap re-search
        String c1 = MagnetToolkit.cleanSearchTitle("[SubGroup] Frieren Beyond Journey's End - S01E01 1080p WEB-DL x265 [CHT].mkv");
        check("Frieren Beyond Journey's End".equals(c1), "cleanSearchTitle strips fansub brackets, episode, resolution, codec, ext: got '" + c1 + "'");

        String c2 = MagnetToolkit.cleanSearchTitle("Oppenheimer.2023.2160p.BluRay.REMUX.HEVC.Atmos-FGT");
        check("Oppenheimer 2023".equals(c2), "cleanSearchTitle extracts clean movie + year: got '" + c2 + "'");

        String c3 = MagnetToolkit.cleanSearchTitle("【高分推荐】三体.第01集.4K.HDR.mp4");
        check("三体".equals(c3), "cleanSearchTitle handles Chinese brackets and episode tags: got '" + c3 + "'");

        String c4 = MagnetToolkit.cleanSearchTitle("Ubuntu_24.04_LTS_Desktop_amd64.iso");
        check(c4.startsWith("Ubuntu 24") && !c4.endsWith(".iso"), "cleanSearchTitle keeps software/ISO name cleanly: got '" + c4 + "'");

        String cShort = MagnetToolkit.cleanSearchTitle("[Tag] 1080p");
        check("[Tag] 1080p".equals(cShort), "cleanSearchTitle falls back safely when stripped result is too short");

        // 4. File-list type breakdown summary
        List<String> files = Arrays.asList(
            "ep01.mkv", "ep02.mkv", "ep03.mp4",
            "readme.pdf", "notes.txt", "bonus.zip"
        );
        String summary = MagnetToolkit.summarizeFileTypes(files);
        check(summary.startsWith("视频 3") && summary.contains("文档 2") && summary.contains("压缩包 1"),
            "summarizeFileTypes orders counts descending: got '" + summary + "'");
        check("".equals(MagnetToolkit.summarizeFileTypes(Collections.<String>emptyList())),
            "summarizeFileTypes returns empty for empty collection");

        // 5. ClgouApiSource.forceHttps redirect SSRF/userInfo guards
        String okHttps = ClgouApiSource.forceHttps("https://clgou.com/search/?q=a", "http://landing.example.top/search/?q=a");
        check("https://landing.example.top/search/?q=a".equals(okHttps), "ClgouApiSource.forceHttps upgrades valid public host to HTTPS");

        boolean rejectedLoopback = false;
        try { ClgouApiSource.forceHttps("https://clgou.com/search/?q=a", "http://127.0.0.1:8080/x"); }
        catch (IOException expected) { rejectedLoopback = true; }
        check(rejectedLoopback, "ClgouApiSource.forceHttps rejects loopback redirect");

        boolean rejectedUserInfo = false;
        try { ClgouApiSource.forceHttps("https://clgou.com/search/?q=a", "https://user:pass@landing.example.top/x"); }
        catch (IOException expected) { rejectedUserInfo = true; }
        check(rejectedUserInfo, "ClgouApiSource.forceHttps rejects embedded userInfo");

        // 6. Single-source vs aggregate LRU cache key isolation
        String kAll = SearchSessionCache.makeKey("ubuntu", "all", "");
        String kOne = SearchSessionCache.makeKey("ubuntu", "all", "archive");
        String kAt = SearchSessionCache.makeKey("@archive ubuntu", "all", "archive");
        check(!kAll.equals(kOne) && !kAll.equals(kAt), "single-source LRU cache keys stay isolated from aggregate cache");

        System.out.println("ALL " + checks + " CHECKS PASSED");
    }
}
