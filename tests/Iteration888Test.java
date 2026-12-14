package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Regression tests for 0.1.888 silent-zero parser fixes and QuietLimitSource unmasking. */
public final class Iteration888Test {
    private static void check(boolean cond, String desc) {
        if (!cond) throw new AssertionError("FAILED: " + desc);
        System.out.println("PASS " + desc);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]);

        // 1. Trove Search alphabetical JSON payload ("resource_url" precedes "title")
        String troveAlphabetical = "<html><script>self.__next_f.push([1,\"["
            + "{\\\"create_time\\\":1635913069,\\\"files\\\":[{\\\"path\\\":\\\"ubuntu.iso\\\",\\\"size_bytes\\\":12345}],"
            + "\\\"resource_kind\\\":\\\"magnet\\\",\\\"resource_url\\\":\\\"magnet:?xt=urn:btih:382b14edddae478f2148d1ec7c6cc6311d261caf\\\","
            + "\\\"seed\\\":4,\\\"title\\\":\\\"Ubuntu 24.04 Desktop\\\",\\\"total_size_bytes\\\":2213168444},"
            + "{\\\"create_time\\\":1700000000,\\\"files\\\":[],"
            + "\\\"resource_kind\\\":\\\"magnet\\\",\\\"resource_url\\\":\\\"magnet:?xt=urn:btih:2c6b6858d61da9543d4231a71db4b1c9264b0685\\\","
            + "\\\"seed\\\":19,\\\"title\\\":\\\"Ubuntu Server LTS\\\",\\\"total_size_bytes\\\":1500000000}"
            + "]\"])</script></html>";
        VerifiedSweepSource trove = VerifiedSweepSource.troveSearch(url -> troveAlphabetical.getBytes(StandardCharsets.UTF_8));
        List<SearchCore.Result> troveRows = trove.search("ubuntu", 1);
        check(troveRows.size() == 2
            && "Ubuntu 24.04 Desktop".equals(troveRows.get(0).title)
            && "urn:btih:382b14edddae478f2148d1ec7c6cc6311d261caf".equals(troveRows.get(0).key)
            && troveRows.get(0).sizeBytes == 2213168444L
            && troveRows.get(0).seeders == 4
            && troveRows.get(0).dateMs == 1635913069L * 1000L
            && "Ubuntu Server LTS".equals(troveRows.get(1).title),
            "Trove Search parses alphabetical Next.js RSC records where title follows resource_url");

        // 2. CiliFamilySource clm41 decodeURIComponent(window.atob("...")) detail extraction
        String innerHtml = "<a href=\"magnet:?xt=urn:btih:4A2F583CB1244E6ABEC2A2AB5625A95ABB5CC927\">magnet</a>";
        String urlEncoded = SearchCore.enc(innerHtml);
        String b64Atob = B64.standardEncode(urlEncoded.getBytes(StandardCharsets.UTF_8));
        String clmSearchHtml = "<ul id=\"Search_list_wrapper\"><li>"
            + "<a href=\"/information/jixvqpfrerhgvpwcukvvmjnjlk5vzsjh\">Ubuntu 24.04 ISO</a>"
            + "<div class=\"Search_list_info\">4.77 GB 2026-11-29</div></li></ul>";
        String clmDetailHtml = "<html><body><div id=\"search-box\"><script>"
            + "document.getElementById(\"search-box\").innerHTML=decodeURIComponent(window.atob(\""
            + b64Atob + "\"));</script></div></body></html>";
        CiliFamilySource clm = CiliFamilySource.clm(url ->
            (url.contains("/information/") ? clmDetailHtml : clmSearchHtml).getBytes(StandardCharsets.UTF_8));
        List<SearchCore.Result> clmRows = clm.search("ubuntu", 1);
        check(clmRows.size() == 1
            && "urn:btih:4a2f583cb1244e6abec2a2ab5625a95abb5cc927".equals(clmRows.get(0).key)
            && "Ubuntu 24.04 ISO".equals(clmRows.get(0).title),
            "CiliFamilySource.clm decodes window.atob + decodeURIComponent detail magnet payload");

        // 3. ToorgleSource dead www1.thepiratebay3.to detail proxy falls back to live thepiratebay10.info
        List<String> toorgleTried = Collections.synchronizedList(new ArrayList<String>());
        ToorgleSource toorgle = new ToorgleSource((url, headers) -> {
            toorgleTried.add(url);
            if (url.contains("/search/?q=")) {
                return "<div data-target=\"https://www1.thepiratebay3.to/torrent/7212232/Ubuntu_11_04_x32\"></div>"
                    .getBytes(StandardCharsets.UTF_8);
            }
            if (url.startsWith("https://www1.thepiratebay3.to/")) {
                throw new IOException("connect timed out");
            }
            if (url.equals("https://thepiratebay10.info/torrent/7212232/Ubuntu_11_04_x32")) {
                return ("<html><title>Ubuntu 11.04 x32 - The Pirate Bay</title>"
                    + "<a href=\"magnet:?xt=urn:btih:C87BA9523D37B0FBCCEB30F0C4D11E917D9ED0DC&amp;dn=Ubuntu\">Get</a>"
                    + "<dt>Size:</dt><dd>685.39 MiB</dd><dt>Seeders:</dt><dd>12</dd></html>")
                    .getBytes(StandardCharsets.UTF_8);
            }
            throw new IOException("unexpected " + url);
        }, "https://torrenty.io", "Toorgle");
        List<SearchCore.Result> toorgleRows = toorgle.search("ubuntu", 1);
        check("toorgle".equals(toorgle.id()) && "Toorgle".equals(toorgle.label())
            && toorgleRows.size() == 1
            && "urn:btih:c87ba9523d37b0fbcceb30f0c4d11e917d9ed0dc".equals(toorgleRows.get(0).key)
            && toorgleTried.contains("https://thepiratebay10.info/torrent/7212232/Ubuntu_11_04_x32"),
            "Toorgle on torrenty.io falls back from dead www1.thepiratebay3.to detail URL to thepiratebay10.info");

        // 4. PornXLabSource separates UTF-8 HTML fetcher from raw binary .torrent fetcher
        Path pxFixtures = fixtures.resolve("pornxlab");
        byte[] realTorrentBytes = Files.readAllBytes(pxFixtures.resolve("pornxlab-3127527.torrent"));
        byte[] utf8Corrupted = new String(realTorrentBytes, StandardCharsets.UTF_8).getBytes(StandardCharsets.UTF_8);
        PornXLabSource px = new PornXLabSource(
            url -> url.contains("/s.php?")
                ? ("<h1 class='keywords-header'>matrix</h1><div class='image-wrapper'>"
                    + "<img src='/mini/312/3127527_1.jpg'/>"
                    + "<a class='overlay' href='https://www.pornxlab.com/matrix-test.html'>Matrix Demo 1080p</a></div>")
                    .getBytes(StandardCharsets.UTF_8)
                : utf8Corrupted,
            url -> realTorrentBytes,
            "https://www.pornxlab.com", "pornxlab", "PornXLab", 20);
        List<SearchCore.Result> pxRows = px.search("matrix", 1);
        check(pxRows.size() == 1 && "urn:btih:f439b132689fcf77f11b553088d1a03f3d42519f".equals(pxRows.get(0).key),
            "PornXLab binaryFetcher preserves raw bencode SHA-1 bytes even when HTML fetcher is UTF-8 decoded");

        // 5. UindexSource does NOT swallow homepage table.hp-table as sawCleanEmptyPage, and reports transport failure if all top.php facets fail
        String uindexHome = "<html><head><title>UIndex - Home</title></head><body>"
            + "<table class=\"hp-table\"><tbody><tr>"
            + "<td><a class=\"hp-dl\" href=\"magnet:?xt=urn:btih:2c6b6858d61da9543d4231a71db4b1c9264b0685\">m</a>"
            + "<a href=\"/details.php?id=1\">Ubuntu 24.04 Live</a></td></tr></tbody></table></body></html>";
        UindexSource uiFallback = new UindexSource(url -> uindexHome.getBytes(StandardCharsets.UTF_8), false);
        // Simulate withClearedSearch receiving homepage on search.php and delegating to fallbackSource
        List<SearchCore.Result> uiHomeFiltered = uiFallback.search("ubuntu", 1);
        check(uiHomeFiltered.size() == 1 && "urn:btih:2c6b6858d61da9543d4231a71db4b1c9264b0685".equals(uiHomeFiltered.get(0).key),
            "UindexSource homepage hp-table fallback filters real inline magnets instead of returning 0");

        UindexSource uiAllDead = new UindexSource(url -> { throw new IOException("upstream 502"); }, false);
        try {
            uiAllDead.search("ubuntu", 1);
            throw new AssertionError("all-dead uIndex facets should throw transport error");
        } catch (IOException expected) {
            check(!String.valueOf(expected.getMessage()).contains("没有匹配"),
                "UindexSource rethrows transport failure instead of claiming no-match when 0 facets load");
        }

        // 6. ByrutorSource resolves candidate details concurrently
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        CountDownLatch gate = new CountDownLatch(2);
        String byrutorJson = "{\"total\":3,\"items\":["
            + "{\"id\":101,\"title\":\"Cyberpunk A\",\"url\":\"https://byrutgame.org/101-a.html\"},"
            + "{\"id\":102,\"title\":\"Cyberpunk B\",\"url\":\"https://byrutgame.org/102-b.html\"},"
            + "{\"id\":103,\"title\":\"Cyberpunk C\",\"url\":\"https://byrutgame.org/103-c.html\"}]}";
        ByrutorSource byr = new ByrutorSource((url, headers) -> {
            if (url.contains("action=suggest")) {
                check("XMLHttpRequest".equals(headers.get("X-Requested-With")), "Byrutor preserves XHR header");
                return byrutorJson.getBytes(StandardCharsets.UTF_8);
            }
            int cur = inFlight.incrementAndGet();
            peak.accumulateAndGet(cur, Math::max);
            gate.countDown();
            try { gate.await(500, TimeUnit.MILLISECONDS); }
            catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            finally { inFlight.decrementAndGet(); }
            String id = url.replaceAll("https://byrutgame\\.org/(\\d+)-.*", "$1");
            return ("<html><a class='itemdown_magnet' href='https://byrutgame.org/index.php?do=download&id="
                + id + "&magnet=1'></a></html>").getBytes(StandardCharsets.UTF_8);
        }, (url, headers) -> {
            String suffix = url.contains("101") ? "1" : (url.contains("102") ? "2" : "3");
            return "magnet:?xt=urn:btih:75ae90e8a04bbf34914ef0496e27bd39363b408" + suffix + "&dn=Cyberpunk";
        });
        List<SearchCore.Result> byrRows = byr.search("cyberpunk", 1);
        check(byrRows.size() == 3 && peak.get() >= 2,
            "ByrutorSource resolves detail pages and magnet redirects concurrently (peak=" + peak.get() + ")");

        // 7. (0.1.1020) The old VERIFIED_QUIET_LABELS set is gone; applyVerifiedQuietSources now
        // wraps every source unconditionally, so there is no label list to unmask from. The
        // behaviour under test (QuietLimitSource degrades failures into an empty page) is covered
        // by Iteration898Test section 2.

        // 8. UindexSource.parseTopList parses current 2026-12 top.php DOM (td.c-rank, a.uk-mag, a.uk-link, span.uk-s with commas)
        String ukTopHtml = "<table><tbody>"
            + "<tr class=\"top\"><td class=\"c-rank\">1</td><td class=\"c-cat\"><a class=\"uk-cat c1\">Movies</a></td>"
            + "<td class=\"c-name\"><div class=\"uk-name\">"
            + "<a class=\"uk-mag\" href=\"magnet:?xt=urn:btih:C40B644A78C3EF17ACF30D384E9BADD2C4130F8A&amp;dn=Wildwood\"></a>"
            + "<a class=\"uk-link\" href=\"/details.php?id=252795487\">Wildwood (2026) [1080p]</a></div></td>"
            + "<td class=\"c-size\">2.41 GB</td>"
            + "<td class=\"c-age\"><time datetime=\"2026-12-07T16:28Z\">1 d</time></td>"
            + "<td class=\"c-seed\"><span class=\"uk-s\">8,827</span></td></tr>"
            + "<tr class=\"top\"><td class=\"c-rank\">2</td><td class=\"c-cat\"><a class=\"uk-cat c6\">XXX</a></td>"
            + "<td class=\"c-name\"><a class=\"uk-mag\" href=\"magnet:?xt=urn:btih:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\"></a>"
            + "<a class=\"uk-link\" href=\"/details.php?id=2\">Adult</a></td></tr>"
            + "</tbody></table>";
        List<SearchCore.Result> ukRows = UindexSource.parseTopList(ukTopHtml, "https://uindex.org/top.php?t=7d&c=0");
        check(ukRows.size() == 1
            && "urn:btih:c40b644a78c3ef17acf30d384e9badd2c4130f8a".equals(ukRows.get(0).key)
            && ukRows.get(0).seeders == 8827
            && ukRows.get(0).sizeBytes > 2_000_000_000L
            && ukRows.get(0).dateMs > 0,
            "UindexSource.parseTopList parses current uk-* top.php DOM, comma seeders, ISO datetime, and excludes XXX");

        // 9. TorrentioSource Comet series :1:1.json fallback & description field parsing
        List<String> cometUrls = new ArrayList<String>();
        TorrentioSource cometWeebs = new TorrentioSource(
            new String[]{"https://cometfortheweebs.midnightignite.me"}, "Comet for Weebs", "comet_weebs",
            url -> {
                cometUrls.add(url);
                if (url.contains("suggestion/o/one%20piece.json")) {
                    return "{\"d\":[{\"id\":\"tt0388629\",\"l\":\"One Piece\",\"qid\":\"tvSeries\"}]}"
                        .getBytes(StandardCharsets.UTF_8);
                }
                if (url.endsWith("/stream/series/tt0388629.json")) {
                    throw new IOException("HTTP 404");
                }
                if (url.endsWith("/stream/series/tt0388629:1:1.json")) {
                    return ("{\"streams\":[{\"name\":\"[TORRENT] Comet 2160p\","
                        + "\"description\":\"📄 One Piece S01E01 2160p.mkv\\n👤 42 💾 1.50 GB\","
                        + "\"infoHash\":\"f4bd19e2bfcae3f554f5138ccddaedd997c8be3a\"}]}")
                        .getBytes(StandardCharsets.UTF_8);
                }
                throw new IOException("unexpected " + url);
            });
        List<SearchCore.Result> cwRows = cometWeebs.search("one piece", 1);
        check(cwRows.size() == 1
            && "One Piece S01E01 2160p.mkv".equals(cwRows.get(0).title)
            && cwRows.get(0).seeders == 42
            && cwRows.get(0).sizeBytes > 1_000_000_000L
            && cometUrls.contains("https://cometfortheweebs.midnightignite.me/stream/series/tt0388629:1:1.json"),
            "TorrentioSource falls back to :1:1.json for series on Comet and extracts release title/seeds/size from description");
    }
}
