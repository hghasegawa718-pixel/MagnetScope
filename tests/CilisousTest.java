package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class CilisousTest {
    private static int checks;
    private static void ok(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
        System.out.println("PASS " + message);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("cilisous");
        String page1 = Files.readString(fixtures.resolve("page1.json"));
        String page2 = Files.readString(fixtures.resolve("page2.json"));
        String empty = Files.readString(fixtures.resolve("empty.json"));

        List<SearchCore.Result> first = CilisousSource.parse(page1, "https://www.cilisous.shop");
        List<SearchCore.Result> second = CilisousSource.parse(page2, "https://www.cilisous.shop");
        ok(first.size() >= 19, "public page one yields at least 19 distinct info hashes");
        ok(first.get(0).key.equals("urn:btih:916a247a5352dfa39aa59de84988c81946044b0b"),
                "published infohash and title stay paired");
        ok(first.get(0).title.equals("ubuntu-mini-iso-26.04-snapshot3-mini-iso-amd64.iso"),
                "plain title keeps the real file name");
        ok(first.get(0).magnet.equals("magnet:?xt=urn:btih:916a247a5352dfa39aa59de84988c81946044b0b&dn=ubuntu-mini-iso-26.04-snapshot3-mini-iso-amd64.iso"),
                "magnet is built from the published hash and real title");
        ok(first.get(0).sizeBytes == 122855424L && first.get(0).dateMs == SearchCore.parseDateIso("2026-11-16"),
                "structured bytes and created date feed sorting");
        ok(first.stream().allMatch(r -> r.note.contains("未测做种状态")),
                "index rows never claim a local availability test");
        ok(second.size() == second.stream().map(r -> r.key).distinct().count(),
                "duplicate rows on one public page are merged");
        Set<String> firstKeys = new HashSet<>();
        for (SearchCore.Result row : first) firstKeys.add(row.key);
        ok(second.stream().anyMatch(row -> !firstKeys.contains(row.key)),
                "page two contains additional public hashes");
        ok(CilisousSource.parse(empty, "https://www.cilisous.shop").isEmpty(),
                "zero-result JSON is an empty page");

        try {
            CilisousSource.parse("{\"code\":500,\"data\":{}}", "https://www.cilisous.shop");
            throw new AssertionError("error code accepted");
        } catch (IOException e) {
            ok(true, "non-200 API code is a source failure");
        }
        try {
            CilisousSource.parse("<html>challenge</html>", "https://www.cilisous.shop");
            throw new AssertionError("challenge accepted");
        } catch (IOException e) {
            ok(true, "HTML challenge is not an empty result");
        }

        List<String> calls = new ArrayList<>();
        CilisousSource fake = new CilisousSource((url, body) -> {
            calls.add(url + " | " + body);
            return page1.getBytes(StandardCharsets.UTF_8);
        });
        fake.search("ubuntu", 1);
        fake.search("ubuntu", 2);
        ok(calls.get(0).equals("https://www.cilisous.shop/api/ssbc | key=ubuntu&type=all&from=1"),
                "request URL and form body match the observed public contract");
        ok(calls.get(1).endsWith("from=2"), "page two keeps the one-based from parameter");
        try { fake.search("x", 0); throw new AssertionError("page zero accepted"); }
        catch (IllegalArgumentException e) { ok(calls.size() == 2, "invalid page is rejected before network"); }

        System.out.println("ALL " + checks + " CILISOUS CHECKS PASSED");
    }
}
