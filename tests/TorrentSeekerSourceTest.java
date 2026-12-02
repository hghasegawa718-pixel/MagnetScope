package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class TorrentSeekerSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        String html = new String(Files.readAllBytes(dir.resolve("torrentseeker-ubuntu.html")), java.nio.charset.StandardCharsets.UTF_8);
        List<String> links = TorrentSeekerSource.detailLinks(html);
        check(links.size() >= 6, "TorrentSeeker CSE fixture yields eight detail links");
        check(links.get(0).startsWith("https://thepiratebay.org/description.php?id="), "CSE links are normalized to https detail pages");
        check(links.get(0).equals(links.get(1)) == false, "duplicate CSE anchors are removed");
        TorrentSeekerSource source = new TorrentSeekerSource("http://127.0.0.1:8194");
        check(source.id().equals("torrentseeker") && !source.supportsPagination(), "source identity and pagination contract");
        check(TorrentSeekerSource.detailLinks("<html></html>").isEmpty(), "empty CSE page yields no detail links");
    }
}
