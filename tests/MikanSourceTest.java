package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

public final class MikanSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path f, String name) throws java.io.IOException { return Files.readAllBytes(f.resolve(name)); }

    public static void main(String[] args) throws Exception {
        Path f = Path.of(args[0]).resolve("mikan");
        List<String> urls = new ArrayList<>();
        MikanSource source = new MikanSource(url -> {
            urls.add(url);
            if (url.contains("%E5%88%9D%E9%9F%B3%E6%9C%AA%E6%9D%A5")) return read(f, "miku.html");
            if (url.contains("%E5%90%8D%E4%BE%A6%E6%8E%A2%E6%9F%AF%E5%8D%97")) return read(f, "detective-conan.html");
            if (url.contains("zzzznotarealterm")) return read(f, "empty.html");
            return read(f, "english.html");
        });
        List<SearchCore.Result> miku = source.search("初音未来", 1);
        check(miku.size() == 15, "real Chinese search page yields 15 published magnets");
        check(miku.get(0).key.startsWith("urn:btih:"), "published data-magnet hash becomes the dedup key");
        check(miku.get(0).magnet.contains("tr="), "published tracker list is preserved");
        check(miku.get(0).page.startsWith("https://mikanani.me/Home/Episode/"), "result links to the original detail page");
        check(urls.get(0).equals("https://mikanani.me/Home/Search?searchstr=%E5%88%9D%E9%9F%B3%E6%9C%AA%E6%9D%A5"),
            "one public keyword request per search");
        check(!source.supportsPagination() && !source.enabledByDefault(),
            "single-page Chinese anime source is opt-in");
        List<SearchCore.Result> conan = source.search("名侦探柯南", 1);
        check(conan.size() == 40, "result count is bounded to keep aggregation responsive");
        check(source.search("zzzznotarealterm", 1).isEmpty(), "nonsense control returns no invented rows");
        check(source.search("ubuntu", 1).isEmpty(), "unrelated English word returns no popular-list rows");

        // Reader fallback after a direct failure.
        List<String> readerUrls = new ArrayList<>();
        MikanSource reader = new MikanSource(
            url -> { throw new java.io.IOException("origin unreachable"); },
            (url, headers) -> { readerUrls.add(url); return read(f, "miku.html"); });
        check(reader.search("初音未来", 1).size() == 15, "reader fallback supplies the same real rows");
        check(readerUrls.get(0).equals("https://r.jinaai.cn/https://mikanani.me/Home/Search?searchstr=%E5%88%9D%E9%9F%B3%E6%9C%AA%E6%9D%A5"),
            "reader fallback uses the documented search route");
    }
}
