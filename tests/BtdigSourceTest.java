package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class BtdigSourceTest {
    static void check(boolean b, String d) { if (!b) throw new AssertionError(d); System.out.println("PASS " + d); }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]).resolve("btdig-source");
        String ubuntu = new String(Files.readAllBytes(dir.resolve("ubuntu-1.html")), StandardCharsets.UTF_8);
        String debian = new String(Files.readAllBytes(dir.resolve("debian-1.html")), StandardCharsets.UTF_8);
        List<SearchCore.Result> a = BtdigSource.parse(ubuntu, "https://btdig.com/search?q=ubuntu&p=0&order=0");
        List<SearchCore.Result> b = BtdigSource.parse(debian, "https://btdig.com/search?q=debian&p=0&order=0");
        check(a.size() == 10, "live Ubuntu BTDig fixture has ten results");
        check(b.size() == 10, "live Debian BTDig fixture has ten results");
        check(a.get(0).magnet.toLowerCase().contains("f4f4b2530901b9ec81ae9cbea124a21a82826bfa"),
                "first Ubuntu hash matches the captured response");
        check(b.get(0).magnet.toLowerCase().contains("bfa5857d016ad2bce1a1868bb6499267115860c6"),
                "keyword change produces a different BTIH");
        check(a.get(0).sizeBytes > 100L * 1024 * 1024, "site-reported size converted to bytes");
        check(a.get(0).note.contains("396"), "published file count is preserved");
        check(a.get(0).page.startsWith("https://btdig.com/") && a.get(0).page.contains("f4f4b253"),
                "result links to the real detail page");
        check(a.get(0).magnet.contains("tr="), "publisher tracker list kept in magnet");
        for (SearchCore.Result r : a) if (!r.key.startsWith("urn:btih:")) throw new AssertionError("bad key " + r.key);
        check(true, "all result keys are BTIH identities");

        check(BtdigSource.parse("<html><body>검색 결과가 없습니다</body></html>", "https://btdig.com/").isEmpty(),
                "empty page yields no rows");
        check(BtdigSource.parseSize("1.10 GB") == 1181116006L, "GB size parser");
        check(BtdigSource.parseSize("78") == 78L, "bare byte count parser");
        check(BtdigSource.parseSize("unknown") == -1, "unknown size is marked unavailable");

        List<String> urls = new ArrayList<>();
        BtdigSource src = new BtdigSource(url -> {
            urls.add(url);
            if (url.contains("&p=0&")) return ubuntu.getBytes(StandardCharsets.UTF_8);
            return "<html><body>검색 결과가 없습니다</body></html>".getBytes(StandardCharsets.UTF_8);
        });
        check("btdig".equals(src.id()) && src.enabledByDefault() && src.supportsPagination(),
                "source registration contract");
        check(src.search("ubuntu", 1).size() == 10 && urls.get(0).equals(
                "https://btdig.com/search?q=ubuntu&p=0&order=0"), "page one uses zero-based p");
        check(src.search("ubuntu", 2).isEmpty() && urls.get(1).endsWith("&p=1&order=0"),
                "page two uses p=1 without fabricated rows");
        src.search("a & b 中文", 1);
        String injectionUrl = urls.get(2);
        System.out.println("INJECTION_URL=" + injectionUrl);
        check(injectionUrl.endsWith("&p=0&order=0") && !injectionUrl.contains("q=a & b") &&
                injectionUrl.contains("%E4%B8%AD%E6%96%87"),
                "keyword is encoded and cannot inject parameters");
        try {
            new BtdigSource(url -> "unexpected".getBytes(StandardCharsets.UTF_8)).search("x", 1);
            throw new AssertionError("malformed page accepted");
        } catch (IOException expected) { check(true, "unrecognizable response is a source error"); }
        check(BtdigSource.parse("<form action=\"/search\"><input name=\"q\"></form>", "https://btdig.com/").isEmpty(),
                "a valid BTDig search shell with no rows is an empty result");
    }
}
