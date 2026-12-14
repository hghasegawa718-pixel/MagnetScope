package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Deterministic regression for the live clg34.cc magnet-dog contract. */
public final class MagnetDogClg34Test {
    private static void check(boolean b, String d) { if (!b) throw new AssertionError(d); System.out.println("PASS " + d); }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0], "magnetdog-clg34");
        String search = Files.readString(dir.resolve("search.html"), StandardCharsets.UTF_8);
        String detail1 = Files.readString(dir.resolve("detail-1.html"), StandardCharsets.UTF_8);
        String detail2 = Files.readString(dir.resolve("detail-2.html"), StandardCharsets.UTF_8);
        check(search.contains("Search_list_wrapper") && search.contains("/information/"),
            "live search fixture keeps the Search_list_wrapper contract");
        MagnetDogSource source = new MagnetDogSource("https://clg34.cc", "magnetdog_clg34", "磁力狗(clg34)", url -> {
            if (url.contains("/search?")) return search.getBytes(StandardCharsets.UTF_8);
            if (url.contains("piihhpbz42ylahrxgarhxd76u2xkyxkz")) return detail1.getBytes(StandardCharsets.UTF_8);
            if (url.contains("pr64ukwa27k4gutpwip5kkzgbzuwo4m6")) return detail2.getBytes(StandardCharsets.UTF_8);
            return new byte[0];
        });
        check(source.id().equals("magnetdog_clg34") && source.label().contains("clg34"),
            "live mirror keeps a distinct id and label");
        List<SearchCore.Result> rows = source.search("ubuntu", 1);
        check(rows.size() >= 2, "live clg34 search returns real rows");
        check(rows.stream().anyMatch(r -> r.magnet.contains("7a1073bc39e6b0b01e3730227b8ffea6aeac5d59")),
            "first real BTIH from the live detail page is present");
        check(rows.stream().anyMatch(r -> r.magnet.contains("7c7dca2ac0d7d5c3526fb21fd52b260e6967719e")),
            "second real BTIH from the live detail page is present");
        check(rows.stream().allMatch(r -> r.magnet.contains("xt=urn:btih:")),
            "every result carries a valid magnet URN");
    }
}
