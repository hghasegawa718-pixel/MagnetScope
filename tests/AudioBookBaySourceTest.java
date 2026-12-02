package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class AudioBookBaySourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path folder, String name) {
        try { return Files.readAllBytes(folder.resolve(name)); } catch (IOException e) { throw new RuntimeException(e); }
    }
    private static byte[] syntheticDetail(String url) {
        String hash = Integer.toHexString(url.hashCode());
        while (hash.length() < 8) hash = "0" + hash;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 5; i++) b.append(hash);
        return ("<html><table><tr><td>Info Hash:</td><td>" + b + "</td></tr>"
            + "<tr><td>File Size:</td><td>1.5 GBs</td></tr>"
            + "<tr><td>Creation Date:</td><td>Mon, 01 Jan 2024 00:00:00 +0000</td></tr>"
            + "<tr><td>Torrent Download</td><td><a href='/downld0?downfs=synthetic'>Torrent</a></td></tr></table></html>")
            .getBytes(StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("audiobookbay");
        List<String> urls = Collections.synchronizedList(new ArrayList<>());
        AudioBookBaySource source = new AudioBookBaySource(url -> {
            urls.add(url);
            if (url.contains("/page/3/")) return read(fixtures, "page3.html");
            if (url.contains("/page/2/")) return read(fixtures, "page2.html");
            if (url.contains("/?s=audiobook")) return read(fixtures, "page1.html");
            if (url.contains("library-audiobook-collection-mixed")) return read(fixtures, "detail-page1.html");
            if (url.startsWith("https://audiobookbay.lu/abss/")) return syntheticDetail(url);
            throw new IOException("unexpected " + url);
        });
        check(source.id().equals("audiobookbay") && source.label().equals("AudioBook Bay")
            && source.enabledByDefault() && source.supportsPagination(),
            "AudioBook Bay identity, default enable and pagination contract");
        check(AudioBookBaySource.searchUrl("audiobook", 2).contains("/page/2/?s=audiobook"),
            "later pages use the published WordPress path");

        List<SearchCore.Result> first = source.search("audiobook", 1);
        List<SearchCore.Result> second = source.search("audiobook", 2);
        List<SearchCore.Result> third = source.search("audiobook", 3);
        check(first.size() == 9 && second.size() == 9 && third.size() == 9,
            "three archived pages each yield 9 real posts");
        Set<String> keys = new HashSet<>();
        for (SearchCore.Result row : first) keys.add(row.key);
        boolean disjoint = true;
        for (SearchCore.Result row : second) disjoint &= !keys.contains(row.key);
        for (SearchCore.Result row : third) disjoint &= !keys.contains(row.key);
        check(disjoint, "page 1/2/3 BTIH sets are disjoint");
        check(first.get(0).key.equals("urn:btih:d6e195e7cd5d39adf5a12bfb1aa1d999dff13d76"),
            "page 1 head keeps the published Info Hash");
        check(!first.get(0).title.isEmpty() && first.get(0).dateMs > 0 && first.get(0).sizeBytes > 0,
            "published title, date and size survive");
        check(first.get(0).torrentUrl != null && first.get(0).torrentUrl.contains("/downld0"),
            "publisher torrent download entry is preserved");
        check(urls.stream().anyMatch(u -> u.contains("/page/2/?s=audiobook")),
            "page request reaches the published page path");

        AudioBookBaySource readerOnly = new AudioBookBaySource(url -> {
            if (url.startsWith("https://r.jinaai.cn/https://audiobookbay.lu/?s=audiobook"))
                return read(fixtures, "reader-search.html");
            if (url.startsWith("https://r.jinaai.cn/") && url.contains("library-audiobook-collection-mixed"))
                return read(fixtures, "reader-detail.html");
            throw new IOException("direct path blocked in reader-only test");
        });
        List<SearchCore.Result> viaReader = readerOnly.search("audiobook", 1);
        check(viaReader.size() == 1
            && viaReader.get(0).key.equals("urn:btih:d6e195e7cd5d39adf5a12bfb1aa1d999dff13d76")
            && viaReader.get(0).note.contains("Reader"),
            "reader fallback keeps published selectors and reports its use");

        AudioBookBaySource.PageInfo last = AudioBookBaySource.parse(
            "<html><div class='post'><div class='postTitle'><h2><a href='https://audiobookbay.lu/abss/last/'>last</a></h2></div></div></html>",
            "https://audiobookbay.lu/");
        check(last.rows.size() == 1 && last.maxPage == 1, "a page without pagenavi ends pagination");
    }
}
