package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class LimeTorrentsTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        System.out.println("PASS " + message);
    }
    private static void check(String message, boolean condition) { check(condition, message); }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("limetorrents");
        byte[] page1 = Files.readAllBytes(fixtures.resolve("page1.html"));
        byte[] page2 = Files.readAllBytes(fixtures.resolve("page2.html"));
        List<String> requests = new ArrayList<>();
        LimeTorrentsSource source = new LimeTorrentsSource(url -> {
            requests.add(url);
            return url.endsWith("/date/2/") ? page2 : page1;
        });

        List<SearchCore.Result> first = source.search("ubuntu", 1);
        List<SearchCore.Result> second = source.search("ubuntu", 2);
        Set<String> firstHashes = new HashSet<>();
        for (SearchCore.Result row : first) firstHashes.add(row.key);
        check(first.size() == 40 && second.size() == 40
                        && second.stream().noneMatch(row -> firstHashes.contains(row.key)),
                "two live LimeTorrents pages yield 40 distinct hashes each without overlap");
        check(requests.size() == 2
                        && requests.get(0).equals(
                        "https://www.limetorrents.fun/search/all/ubuntu/date/1/")
                        && requests.get(1).equals(
                        "https://www.limetorrents.fun/search/all/ubuntu/date/2/"),
                "one documented search request is made per page");

        SearchCore.Result observed = first.get(0);
        check(observed.title.equals(
                        "[ WebToolTip com ] Udemy - Ubuntu Linux Users, Groups and Permissions - Complete..")
                        && observed.key.equals("urn:btih:a6baddd076ee717935156c385ce9da3e7f48a1f7"),
                "title and published torrent filename hash remain paired");
        check(observed.magnet.equals("magnet:?xt=urn:btih:a6baddd076ee717935156c385ce9da3e7f48a1f7"
                        + "&dn=%5B%20WebToolTip%20com%20%5D%20Udemy%20-%20Ubuntu%20Linux%20Users%2C%20"
                        + "Groups%20and%20Permissions%20-%20Complete.."),
                "magnet uses the published hash and real row title");
        check(observed.sizeBytes == 1060000000L && observed.seeders == 53,
                "live size and seed count feed the sortable fields");
        check(observed.page.contains("-torrent-20148344.html"),
                "details URL comes from the matching result row");

        LimeTorrentsSource empty = new LimeTorrentsSource(
                url -> Files.readAllBytes(fixtures.resolve("empty.html")));
        check(empty.search("magnetscope-no-results-zzqv", 1).isEmpty(),
                "live explicit no-results page remains a successful empty search");

        reject("<html><body><h1>Checking your browser</h1></body></html>");
        reject("<html><body><table class=\"table2\"><tr><td class=\"tdleft\">"
                + "<a href=\"/broken-torrent-1.html\">broken</a></div></td></tr></table></body></html>");

        LimeTorrentsSource encoded = new LimeTorrentsSource(url -> {
            requests.add(url);
            return Files.readAllBytes(fixtures.resolve("empty.html"));
        });
        encoded.search("ubuntu & date=2", 1);
        check(requests.get(requests.size() - 1).startsWith(
                        "https://www.limetorrents.fun/search/all/ubuntu%20%26%20date%3D2/date/1/"),
                "query cannot inject a second path segment");

        verifyMirror(args[0], "limetorrents.info", "S1058", "limetorrents_info", "LimeTorrents.info");
        verifyMirror(args[0], "limetorrents.cc", "S1118", "limetorrents_cc", "LimeTorrents.cc");
    }

    private static void verifyMirror(String fixtureRoot, String domain, String csvId,
                                     String id, String label) throws Exception {
        Path mirrors = Path.of(fixtureRoot).resolve("limetorrents-mirrors");
        List<String> mirrorRequests = new ArrayList<>();
        LimeTorrentsSource mirror = new LimeTorrentsSource(url -> {
            mirrorRequests.add(url);
            String file = url.contains("/debian/") ? domain.replace('.', '_') + "_debian_p1.html"
                    : url.contains("/date/2/") ? domain.replace('.', '_') + "_ubuntu_p2.html"
                    : domain.replace('.', '_') + "_ubuntu_p1.html";
            return Files.readAllBytes(mirrors.resolve(file));
        }, "https://" + domain, id, label);
        List<SearchCore.Result> first = mirror.search("ubuntu", 1);
        List<SearchCore.Result> second = mirror.search("ubuntu", 2);
        List<SearchCore.Result> debian = mirror.search("debian", 1);
        Set<String> firstHashes = new HashSet<>();
        for (SearchCore.Result row : first) firstHashes.add(row.key);
        Set<String> debianHashes = new HashSet<>();
        for (SearchCore.Result row : debian) debianHashes.add(row.key);
        check(csvId + " first page has 40 real hashes", first.size() == 40);
        check(csvId + " second page has 40 non-overlapping hashes",
                second.size() == 40 && second.stream().noneMatch(row -> firstHashes.contains(row.key)));
        check(csvId + " keyword change produces different hashes",
                debian.size() == 40 && debianHashes.stream().noneMatch(firstHashes::contains));
        check(csvId + " uses the documented mirror URL",
                mirrorRequests.get(0).equals("https://" + domain + "/search/all/ubuntu/date/1/")
                        && mirrorRequests.get(1).equals("https://" + domain + "/search/all/ubuntu/date/2/"));
        check(csvId + " carries its own source label",
                first.stream().allMatch(row -> row.sources.contains(label)));
    }

    private static void reject(String body) throws Exception {
        LimeTorrentsSource source = new LimeTorrentsSource(
                url -> body.getBytes(StandardCharsets.UTF_8));
        try {
            source.search("ubuntu", 1);
            throw new AssertionError("invalid response accepted");
        } catch (IOException expected) {
            check(true, "challenge or malformed result remains a source error");
        }
    }
}
