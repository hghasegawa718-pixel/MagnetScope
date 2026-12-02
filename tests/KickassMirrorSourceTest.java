package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public final class KickassMirrorSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("kickass-mirror");
        final String detail = new String(Files.readAllBytes(fixtures.resolve("detail.html")), StandardCharsets.UTF_8);
        final List<String> gets = new ArrayList<String>();
        KickassMirrorSource source = new KickassMirrorSource(url -> {
            gets.add(url);
            if (url.contains("/search/")) {
                return Files.readAllBytes(fixtures.resolve(url.contains("/2/") ? "search2.html" : "search.html"));
            }
            String index = String.format("%040x", url.hashCode() & 0xffffffffL);
            return detail.replace("A6BADDD076EE717935156C385CE9DA3E7F48A1F7", index.toUpperCase())
                .getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> first = source.search("ubuntu", 1);
        check(first.size() >= 8, "real Kickass mirror search rows parsed through detail pages");
        check(gets.get(0).equals("https://kickasstorrents.to/search/ubuntu/1/"),
            "search uses the documented mirror route for page one");
        check(gets.get(1).startsWith("https://kickasstorrents.to/") && gets.get(1).endsWith(".html"),
            "one public detail request follows each search row");
        SearchCore.Result row = first.get(0);
        check(row.key.matches("urn:btih:[a-f0-9]{40}") && row.magnet.startsWith("magnet:?xt=urn:btih:"),
            "detail magnet normalizes to one BTIH");
        check(row.sizeBytes > 0 && row.seeders >= 0 && row.dateMs < 0,
            "reported size and seeders are kept; vague age is not parsed as a date");
        check(row.note.contains("未测做种状态"), "source note does not claim measured seeders");

        List<String> secondGets = new ArrayList<String>();
        KickassMirrorSource paged = new KickassMirrorSource(url -> {
            secondGets.add(url);
            if (url.contains("/search/")) return Files.readAllBytes(fixtures.resolve("search2.html"));
            String index = String.format("%040x", (url.hashCode() & 0xffffffffL) + 100000L);
            return detail.replace("A6BADDD076EE717935156C385CE9DA3E7F48A1F7", index.toUpperCase())
                .getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> second = paged.search("ubuntu", 2);
        check(!second.isEmpty() && secondGets.get(0).equals("https://kickasstorrents.to/search/ubuntu/2/"),
            "page two uses the documented numeric page route");
        check(Collections.disjoint(first.stream().map(r -> r.key).collect(Collectors.toList()),
            second.stream().map(r -> r.key).collect(Collectors.toList())), "page two hashes are distinct");

        List<String> readerUrls = new ArrayList<String>();
        List<Map<String, String>> readerHeaders = new ArrayList<Map<String, String>>();
        final int[] directCalls = {0};
        KickassMirrorSource viaReader = new KickassMirrorSource(
            url -> { directCalls[0]++; throw new IOException("origin unreachable"); },
            (url, headers) -> {
                readerUrls.add(url);
                readerHeaders.add(new LinkedHashMap<String, String>(headers));
                if (url.contains("/search/")) return Files.readAllBytes(fixtures.resolve("search-jina.html"));
                if (url.contains("t6748964")) return Files.readAllBytes(fixtures.resolve("detail-jina-0.html"));
                if (url.contains("t6744851")) return Files.readAllBytes(fixtures.resolve("detail-jina-1.html"));
                String other = new String(Files.readAllBytes(fixtures.resolve("detail-jina-0.html")), StandardCharsets.UTF_8);
                String index = String.format("%040x", readerUrls.size()).toUpperCase();
                return other.replace("9B476734EFB5944CF04E71C7FF5A3A0D9D45E0AC", index).getBytes(StandardCharsets.UTF_8);
            });
        List<SearchCore.Result> readerRows = viaReader.search("Breaking Bad", 1);
        check(readerRows.size() >= 2, "captured Jina search and detail pages yield real BTIH rows");
        check(directCalls[0] == 0, "reader is attempted before the stalled origin DNS");
        check(readerUrls.get(0).startsWith("https://r.jinaai.cn/https://kickasstorrents.to/search/"),
            "preferred Jina mirror serves the blocked search page");
        check(readerHeaders.stream().allMatch(h -> "html".equals(h.get("X-Return-Format"))
            && "30".equals(h.get("X-Timeout"))), "reader requests ask for raw html");
        check(readerRows.stream().anyMatch(r -> r.key.equals(
            "urn:btih:9b476734efb5944cf04e71c7ff5a3a0d9d45e0ac")),
            "captured detail magnet normalizes to the real info hash");

        final String[] malformed = {"<html>challenge</html>", "<html><a class=\"cellMainLink\" href=\"/x.html\">x</a></html>"};
        for (String body : malformed) {
            try {
                new KickassMirrorSource(url -> body.getBytes(StandardCharsets.UTF_8)).search("ubuntu", 1);
                throw new AssertionError("malformed response accepted");
            } catch (IOException expected) {
                check(true, "malformed response remains a source error");
            }
        }
    }
}

