package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class FreejavtorrentTest {
    private static final Pattern ID = Pattern.compile("(\\d+)\\.torrent$");

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    private static byte[] torrent(Path fixtures, String url) throws IOException {
        Matcher matcher = ID.matcher(url);
        if (!matcher.find()) throw new IOException("unexpected URL " + url);
        Path file = fixtures.resolve("freejavtorrent-" + matcher.group(1) + ".torrent");
        if (!Files.isRegularFile(file)) throw new IOException("unexpected URL " + url);
        return Files.readAllBytes(file);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("freejavtorrent");
        List<String> requests = Collections.synchronizedList(new ArrayList<>());
        FreejavtorrentSource source = new FreejavtorrentSource(url -> {
            requests.add(url);
            if (url.contains("search=zzqqxxvv")) return Files.readAllBytes(fixtures.resolve("empty.html"));
            if (url.contains("page=2")) return Files.readAllBytes(fixtures.resolve("page2.html"));
            if (url.contains("/s.php?search=")) return Files.readAllBytes(fixtures.resolve("search-three.html"));
            return torrent(fixtures, url);
        });

        List<SearchCore.Result> rows = source.search("jav", 1);
        check(rows.size() == 3, "three publisher torrents publish valid BTIH");
        check(requests.get(0).equals("https://www.freejavtorrent.com/s.php?search=jav"),
            "keyword reaches the public search route");
        check(rows.stream().map(r -> r.key).distinct().count() == 3, "results are unique by BTIH");
        SearchCore.Result head = rows.get(0);
        check(head.key.equals("urn:btih:c27ff5932bde4052a268045764368dd4d5284981"),
            "first BTIH is read from the real torrent bytes");
        check(head.torrentUrl.equals("https://j.freejavtorrent.com/bt/[freejavtorrent.com].3323413.torrent"),
            "publisher .torrent direct link is retained for preferred display");
        check(head.magnet.startsWith("magnet:?xt=urn:btih:c27ff5932bde4052a268045764368dd4d5284981&dn="),
            "magnet uses the verified BTIH");
        check(head.title.contains("Yuri Adachi") && head.page.contains("rctd-768-yuri-adachi-yoshimi-71538.html"),
            "title and detail URL come from the search page");
        check(head.note.contains(".torrent 直链"), "direct link is disclosed in the result note");
        check(head.sizeBytes > 0 && !head.fileTypes.isEmpty(), "torrent metadata feeds size and file-type filtering");
        check(requests.size() == 4, "one search request plus one direct request per candidate");

        String full = new String(Files.readAllBytes(fixtures.resolve("search.html")), "UTF-8");
        List<FreejavtorrentSource.Candidate> all = FreejavtorrentSource.parseSearch(full, "https://www.freejavtorrent.com/s.php?search=jav", "jav");
        check(all.size() >= 50, "the live first page exposes dozens of distinct assets");
        String page2 = new String(Files.readAllBytes(fixtures.resolve("page2.html")), "UTF-8");
        List<FreejavtorrentSource.Candidate> second = FreejavtorrentSource.parseSearch(page2, "https://www.freejavtorrent.com/s.php?search=jav&page=2", "jav");
        check(second.size() >= 50, "the live second page exposes a different asset set");
        check(Collections.disjoint(all.stream().map(c -> c.id).collect(java.util.stream.Collectors.toSet()),
            second.stream().map(c -> c.id).collect(java.util.stream.Collectors.toSet())),
            "page 1 and page 2 use different asset ids");

        requests.clear();
        check(source.search("zzqqxxvv", 1).isEmpty(), "control word returns no candidates");
        check(requests.equals(Collections.singletonList("https://www.freejavtorrent.com/s.php?search=zzqqxxvv")),
            "empty search does not fetch any torrent");
        List<SearchCore.Result> secondRows = source.search("jav", 2);
        check(secondRows.size() == 1 && secondRows.get(0).key.equals("urn:btih:1729ebc8472435da539fdcde7f41b5fb81234b21"),
            "the real second page yields a distinct verified torrent when its file is available");
        check(secondRows.get(0).note.contains("项种子元数据读取失败"),
            "unavailable second-page torrents are reported instead of being invented");
        check(requests.contains("https://www.freejavtorrent.com/s.php?search=jav&page=2"),
            "page parameter reaches the public search route");

        requests.clear();
        source.search("航海王 & 数", 1);
        check(requests.get(0).equals("https://www.freejavtorrent.com/s.php?search=%E8%88%AA%E6%B5%B7%E7%8E%8B%20%26%20%E6%95%B0"),
            "query is encoded so separators cannot inject parameters");
        check(requests.size() == 1, "unmatched query fetches no torrent");

        byte[] nul = new byte[] {'d', 'e', 0, 0};
        byte[] trimmed = FreejavtorrentSource.trimTrailingNul(nul);
        check(trimmed.length == 2, "trailing publisher NUL bytes are trimmed before bencode parsing");
        check(FreejavtorrentSource.parseTorrent("<html>Just a moment...</html>".getBytes("UTF-8"), "x") == null,
            "challenge HTML is not mistaken for a torrent");
    }
}
