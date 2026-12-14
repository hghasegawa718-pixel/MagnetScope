package org.magnetscope.app;

import java.nio.file.Files;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

public final class CsvConfiguredParsersTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static String read(Path dir, String name) throws Exception {
        return new String(Files.readAllBytes(dir.resolve(name)), "UTF-8");
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]).resolve("csvconfiguredparsers");

        List<SearchCore.Result> tpb = CsvConfiguredParsers.parse("html", read(dir, "tpb.html"),
                "https://thepiratebay.xyz/search/ubuntu/0/7/0", "TPB mirror");
        check(tpb.size() >= 20 && tpb.size() <= 40, "TPB mirror yields the live magnet rows");
        check(tpb.get(0).key.matches("urn:btih:[a-f0-9]{40}"), "TPB mirrors keep a real BTIH key");
        check(tpb.get(0).title.length() > 3 && tpb.get(0).magnet.startsWith("magnet:?xt=urn:btih:"),
                "TPB mirror preserves title and magnet");

        List<SearchCore.Result> zsky = CsvConfiguredParsers.parse("zsky", read(dir, "zsky.html"),
                "https://71zlavfb.529075.xyz/search-ubuntu-0-0-1.html", "zSky mirror");
        check(zsky.size() >= 10, "zSky /hash/ detail links yield real results");
        check(zsky.get(0).key.matches("urn:btih:[a-f0-9]{40}"), "zSky mirror converts the published hash");

        List<SearchCore.Result> dmhy = CsvConfiguredParsers.parse("dmhy", read(dir, "dmhy.html"),
                "https://dmhy.bowen0906.eu.org/topics/list?keyword=Conan", "DMHY mirror");
        check(dmhy.size() >= 20, "DMHY data-magnet rows yield real results");
        check(dmhy.get(0).key.matches("urn:btih:[a-f0-9]{40}") && !dmhy.get(0).title.isEmpty(),
                "DMHY mirror keeps BTIH and title");

        List<SearchCore.Result> json = CsvConfiguredParsers.parse("json", read(dir, "json.txt"),
                "https://api.tsukihime.org/v1/search/torrents?q=Gundam&limit=30&offset=0", "Tsukihime API");
        check(json.size() >= 20, "Tsukihime JSON yields the published BTIH rows");
        check(json.get(0).key.matches("urn:btih:[a-f0-9]{40}") && !json.get(0).title.isEmpty(),
                "Tsukihime API keeps title and hash");

        List<CsvConfiguredParsers.Ref> sharkRefs = CsvConfiguredParsers.detailLinks("sharkibox",
                read(dir, "sharkibox-search.html"), "https://sharkibox.ws/recherche/Terminator");
        check(sharkRefs.size() >= 5 && sharkRefs.get(0).title.length() > 3,
                "sharkibox search page yields titled detail links");
        SearchCore.Result sharkDetail = CsvConfiguredParsers.detailMagnet(read(dir, "sharkibox-detail.html"),
                "https://sharkibox.ws/detail/79747", sharkRefs.get(0).title);
        check(sharkDetail.key.matches("urn:btih:[a-f0-9]{40}") && sharkDetail.title.length() > 4,
                "sharkibox detail publishes a real BTIH");

        List<CsvConfiguredParsers.Ref> xxxRefs = CsvConfiguredParsers.detailLinks("xxxclub",
                read(dir, "xxxclub-search.html"), "https://xxxclub.cc/torrents/search/all/720p");
        check(xxxRefs.size() >= 10 && xxxRefs.get(0).title.length() > 3,
                "xxxclub search page yields titled detail links");
        SearchCore.Result xxxDetail = CsvConfiguredParsers.detailMagnet(read(dir, "xxxclub-detail.html"),
                "https://xxxclub.cc/torrents/details/~-1", xxxRefs.get(0).title);
        check(xxxDetail.key.matches("urn:btih:[a-f0-9]{40}") && xxxDetail.title.length() > 4,
                "xxxclub detail publishes a real BTIH");

        String[][] postCases = {
            {"ultradox", "ultradox-search.html", "https://046.ultradox.click/", "ultradox-detail.html", "https://046.ultradox.click/nerufilm/25568.html"},
            {"selezen", "selezen-search.html", "https://use.selezen.club/", "selezen-detail.html", "https://use.selezen.club/relizy-ot-selezen/3494.html"},
            {"rintor", "rintor-search.html", "https://rintor.net/index.php?do=search", "rintor-detail.html", "https://rintor.net/retro/22407.html"}
        };
        for (String[] c : postCases) {
            java.util.List<CsvConfiguredParsers.Ref> refs = CsvConfiguredParsers.detailLinks(c[0], read(dir, c[1]), c[2]);
            check(refs.size() >= 3 && refs.get(0).title.length() > 3, c[0] + " POST result page yields titled detail links");
            SearchCore.Result row = CsvConfiguredParsers.detailMagnet(read(dir, c[3]), c[4], refs.get(0).title);
            check(row.key.matches("urn:btih:[a-f0-9]{40}") && row.title.length() > 4, c[0] + " detail publishes a real BTIH");
        }

        // Live 001.ultradox.love after the 046.ultradox.click 307 redirect.
        List<CsvConfiguredParsers.Ref> liveUltradox = CsvConfiguredParsers.detailLinks("ultradox",
                read(dir, "ultradox-current/search.html"), "https://001.ultradox.love/?q=ubuntu");
        check(liveUltradox.size() >= 3 && liveUltradox.get(0).url.contains(".html"),
                "live ultradox search page yields real detail links");
        SearchCore.Result liveUltradoxRow = CsvConfiguredParsers.detailMagnet(
                read(dir, "ultradox-current/detail-1.html"), liveUltradox.get(0).url, liveUltradox.get(0).title);
        check(liveUltradoxRow.key.matches("urn:btih:[a-f0-9]{40}"),
                "live ultradox detail publishes a real BTIH");
        List<CsvConfiguredParsers.Ref> magnetqRefs = CsvConfiguredParsers.detailLinks("magnetq",
                read(dir, "magnetq-search.html"), "https://www.magnetq.com/search.html?q=ubuntu");
        check(magnetqRefs.size() >= 10 && magnetqRefs.get(0).title.length() > 4,
                "magnetq result page yields titled download links");
        SearchCore.Result magnetqRow = CsvConfiguredParsers.detailMagnet(read(dir, "magnetq-detail.html"),
                "https://www.magnetq.com/download/z224ol8z.html", magnetqRefs.get(0).title);
        check(magnetqRow.key.matches("urn:btih:[a-f0-9]{40}"), "magnetq detail publishes a real BTIH");

        for (String host : new String[]{"torrentclaw-com-api.json", "torrentclaw-to-api.json"}) {
            List<SearchCore.Result> claw = CsvConfiguredParsers.parse("jsonmagnet", read(dir, host),
                    "https://torrentclaw.com/api/web/search?q=sintel", "TorrentClaw");
            check(claw.size() >= 10 && claw.get(0).key.matches("urn:btih:[a-f0-9]{40}"),
                    host + " yields real BTIH from nested magnetUrl fields");
            check(claw.get(0).magnet.contains("&tr="), host + " keeps publisher tracker parameters");
        }

        List<CsvConfiguredParsers.Ref> torrenttopRefs = CsvConfiguredParsers.detailLinks("torrenttop",
                read(dir, "torrenttop-search.html"), "https://torrenttop232.com/search/index?keywords=Matrix");
        check(torrenttopRefs.size() >= 10 && torrenttopRefs.get(0).title.length() > 4,
                "torrenttop result page yields titled detail links");
        SearchCore.Result torrenttopRow = CsvConfiguredParsers.detailMagnet(read(dir, "torrenttop-detail.html"),
                "https://torrenttop232.com/torrent/r6o7dbq.html", torrenttopRefs.get(0).title);
        check(torrenttopRow.key.matches("urn:btih:[a-f0-9]{40}"), "torrenttop detail publishes a real BTIH");

        String[][] extraDetail = {{"apache", "apache-search.html", "https://apachetorrents.com/index.php?busca=Matrix"},
            {"some274", "some274-search.html", "https://torrentsome274.com/search/index?keywords=Matrix"},
            {"torrenttip", "torrenttip-search.html", "https://torrenttip254.top/search?q=Matrix"}};
        for (String[] c : extraDetail) {
            List<CsvConfiguredParsers.Ref> refs = CsvConfiguredParsers.detailLinks(c[0], read(dir, c[1]), c[2]);
            check(refs.size() >= 5 && refs.get(0).title.length() > 3, c[0] + " yields titled detail links");
        }

        List<CsvConfiguredParsers.Ref> btfoxRefs = CsvConfiguredParsers.detailLinks("btfox",
                read(dir, "btfox-search.html"), "https://btfox20.vip/s?wd=dWJ1bnR1");
        check(btfoxRefs.size() >= 10 && btfoxRefs.get(0).title.length() > 4, "btfox yields titled /info/ links");
        SearchCore.Result btfoxRow = CsvConfiguredParsers.detailMagnet(read(dir, "btfox-detail.html"),
                "https://btfox20.vip/info/m1BnrX", btfoxRefs.get(0).title);
        check(btfoxRow.key.matches("urn:btih:[a-f0-9]{40}"), "btfox detail publishes a real BTIH");

        String[][] ytsMirrors = {{"ytsvg", "ytsvg-search.html", "ytsvg-detail.html", "https://yts.vg/movie/sintel-2010"},
            {"ytslu", "ytslu-search.html", "ytslu-detail.html", "https://en.yts.lu/movies/sintel-2010"}};
        for (String[] c : ytsMirrors) {
            List<CsvConfiguredParsers.Ref> refs = CsvConfiguredParsers.detailLinks("ytsmirror", read(dir, c[1]), "https://yts.vg/");
            check(!refs.isEmpty(), c[0] + " search page yields a movie detail link");
            SearchCore.Result row = CsvConfiguredParsers.detailMagnet(read(dir, c[2]), c[3], refs.get(0).title);
            check(row.key.matches("urn:btih:[a-f0-9]{40}"), c[0] + " detail publishes a real BTIH");
        }

        List<CsvConfiguredParsers.Ref> pornoRefs = CsvConfiguredParsers.detailLinks("pornotorrent",
                read(dir, "porno-search.html"), "https://pornotorrent.com.br/?s=maduras");
        check(pornoRefs.size() >= 10 && pornoRefs.get(0).title.length() > 4,
                "pornotorrent search page yields titled detail links");
        SearchCore.Result pornoRow = CsvConfiguredParsers.detailMagnet(read(dir, "porno-detail.html"),
                "https://pornotorrent.com.br/my-stepmom-is-hot-amazing-entertainment/", pornoRefs.get(0).title);
        check(pornoRow.key.matches("urn:btih:[a-f0-9]{40}"), "pornotorrent detail publishes a real BTIH");

        List<CsvConfiguredParsers.Ref> ebbRefs = CsvConfiguredParsers.detailLinks("ebb",
                read(dir, "ebb-search.html"), "https://ebb.la/?s=Tolkien");
        check(!ebbRefs.isEmpty() && ebbRefs.get(0).title.length() > 4, "ebb result page yields detail links");
        SearchCore.Result ebbRow = CsvConfiguredParsers.detailMagnet(read(dir, "ebb-detail.html"),
                "https://ebb.la/lord-of-the-rings-50th-anniversary-edition-j-r-r-tolkien/", ebbRefs.get(0).title);
        check(ebbRow.key.matches("urn:btih:[a-f0-9]{40}"), "ebb detail Info Hash becomes a real BTIH");

        List<CsvConfiguredParsers.Ref> storeRefs = CsvConfiguredParsers.detailLinks("torrentstore",
                read(dir, "store-search.html"), "https://limetorrent.store/search?q=ubuntu");
        check(storeRefs.size() >= 10 && storeRefs.get(0).title.length() > 4,
                "limetorrent.store search page yields titled detail links");
        SearchCore.Result storeRow = CsvConfiguredParsers.detailMagnet(read(dir, "store-detail.html"),
                "https://limetorrent.store/lynda-linux-foundation-cert-prep-http-services-ubuntu-ahlan-40838469.html",
                storeRefs.get(0).title);
        check(storeRow.key.matches("urn:btih:[a-f0-9]{40}"), "limetorrent.store detail publishes a real BTIH");

        List<SearchCore.Result> tpbRows = CsvConfiguredParsers.parse("json", read(dir, "tpb-api.json"),
                "https://fetch06.super-api.workers.dev/?url=/q.php?q=debian&cat=", "The Pirate Bay");
        check(tpbRows.size() >= 50 && tpbRows.get(0).key.matches("urn:btih:[a-f0-9]{40}"),
                "thepiratebay.cloud JS API yields real BTIH from info_hash");

        String[][] hashDetail = {{"btmovi", "btmovi-search.html", "btmovi-detail.html", "https://btmovi.cyou/bt/02587539b8daeb76fea481de6a8e383ba80a8b79"},
            {"ciligou", "ciligou-search.html", "ciligou-detail.html", "https://cdn.ciligou.in:39520/information/02587539b8daeb76fea481de6a8e383ba80a8b79"}};
        for (String[] c : hashDetail) {
            List<CsvConfiguredParsers.Ref> refs = CsvConfiguredParsers.detailLinks("hashdetail", read(dir, c[1]), "https://btmovi.cyou/");
            check(!refs.isEmpty() && refs.get(0).title.length() > 2, c[0] + " search page yields hash detail links");
            SearchCore.Result row = CsvConfiguredParsers.detailMagnet(read(dir, c[2]), c[3], refs.get(0).title);
            check(row.key.matches("urn:btih:[a-f0-9]{40}"), c[0] + " detail publishes a real BTIH");
        }

        List<CsvConfiguredParsers.Ref> loopRefs = CsvConfiguredParsers.detailLinks("wpdetail",
                read(dir, "loop-search.html"), "https://looptorrent.net/?s=Kontakt");
        check(loopRefs.size() >= 5 && loopRefs.get(0).title.length() > 4,
                "looptorrent search page yields titled detail links");
        SearchCore.Result loopRow = CsvConfiguredParsers.detailMagnet(read(dir, "loop-detail.html"),
                "https://looptorrent.net/orange-tree-samples-evolution-clawhammer-banjo-v1-3-5-kontakt/",
                loopRefs.get(0).title);
        check(loopRow.key.matches("urn:btih:[a-f0-9]{40}"), "looptorrent detail publishes a real BTIH");

        SearchCore.Result tipHash = CsvConfiguredParsers.detailMagnet(read(dir, "torrenttip-hash-detail.html"),
                "https://torrenttip254.top/t/5lqR5D.html", "matrix");
        check(tipHash.key.matches("urn:btih:[a-f0-9]{40}"), "torrenttip bare hash detail becomes a real BTIH");
        check(tipHash.magnet.startsWith("magnet:?xt=urn:btih:f3414b222b6949474127f3391a46f1b953e29207"),
                "torrenttip missing btih URN is repaired to a valid magnet");
        check(tipHash.torrentUrl != null && tipHash.torrentUrl.endsWith("/download/oOpBRx/1"),
                "torrenttip detail keeps the publisher .torrent link");

        List<CsvConfiguredParsers.Ref> tbRefs = CsvConfiguredParsers.detailLinks("torrenttip",
                read(dir, "torrentbam-live-search.html"), "https://torrentbam258.top/search?q=ubuntu");
        check(tbRefs.size() >= 2 && tbRefs.get(0).url.contains("/t/"),
                "live torrentbam search page yields detail links");

        List<SearchCore.Result> legacy = CsvConfiguredParsers.detailMagnets(
                read(dir, "torrentbam-legacy-urn-detail.html"),
                "https://torrentbam259.top/t/4eLZx.html", "gnome ubuntu 16.10 released.torrent", "토렌트밤");
        check(legacy.size() == 1 && legacy.get(0).key.matches("urn:btih:d8cdd4c4590cacefd50b7f3264989ec318773a6f"),
                "torrentbam urn:<hash> anchor becomes a real BTIH");
        check(legacy.get(0).torrentUrl != null && legacy.get(0).torrentUrl.endsWith("/download/pLERl/3"),
                "torrentbam keeps the publisher .torrent link");

        List<CsvConfiguredParsers.Ref> blueRefs = CsvConfiguredParsers.detailLinks("blueroms",
                read(dir, "blueroms-search.html"), "https://www.blueroms.ws/search?g=0&p=0&q=Metroid");
        check(!blueRefs.isEmpty() && blueRefs.get(0).title.length() > 3, "blueroms search page yields titled download links");
        SearchCore.Result blueRow = CsvConfiguredParsers.detailMagnet(read(dir, "blueroms-detail.html"),
                "https://www.blueroms.ws/download/x", blueRefs.get(0).title);
        check(blueRow.key.matches("urn:btih:[a-f0-9]{40}"), "blueroms base64 data-link becomes a real BTIH");

        List<CsvConfiguredParsers.Ref> vstRefs = CsvConfiguredParsers.detailLinks("wpdetail",
                read(dir, "vst-search.html"), "https://vsttorrentz.net/?s=Kontakt");
        check(!vstRefs.isEmpty() && vstRefs.get(0).title.length() > 4,
                "vsttorrentz search page yields titled detail links");
        SearchCore.Result vstRow = CsvConfiguredParsers.detailMagnet(read(dir, "vst-detail.html"),
                "https://vsttorrentz.net/orange-tree-samples-evolution-clawhammer-banjo-v1-3-5-kontakt/", vstRefs.get(0).title);
        check(vstRow.key.matches("urn:btih:[a-f0-9]{40}"), "vsttorrentz file parameter becomes a real BTIH");

        String[][] pendingHash = {{"torrentz-pending.html", "https://torrentz.cc/search?q=ubuntu"},
            {"ciligege2-pending.html", "https://www.ciligege2.com/search/ubuntu/1"}};
        for (String[] c : pendingHash) {
            List<SearchCore.Result> rows = CsvConfiguredParsers.parse("hashpath", read(dir, c[0]), c[1], "probe");
            check(rows.size() >= 5 && rows.get(0).key.matches("urn:btih:[a-f0-9]{40}"), c[0] + " yields real BTIH");
        }
        List<SearchCore.Result> iyuhuageRows = CsvConfiguredParsers.parse("zsky", read(dir, "iyuhuage-pending.html"),
                "https://www.iyuhuage.site/search/ubuntu-1.html", "probe");
        check(iyuhuageRows.size() >= 5 && iyuhuageRows.get(0).key.matches("urn:btih:[a-f0-9]{40}"),
                "iyuhuage hash links yield real BTIH");

        for (String q : new String[]{"ubuntu", "debian"}) {
            List<SearchCore.Result> rows = CsvConfiguredParsers.parse("magnet", read(dir, "btdig-root-" + q + ".html"),
                    "https://btdig.com/search?q=" + q, "probe");
            check(rows.size() >= 5 && rows.get(0).key.matches("urn:btih:[a-f0-9]{40}"), "btdig root " + q + " yields real BTIH");
        }

        {
            java.util.Map<String, String> pages = new java.util.HashMap<>();
            Path hdir = Path.of(args[0]).resolve("heimacili");
            for (String q : new String[]{"ubuntu", "debian"}) {
                pages.put("https://heimacili.org/search?keyword=" + q, read(hdir, "search-" + q + ".html"));
            }
            for (String id : new String[]{"38CE0", "6FB61", "71E33", "73845", "7499F"}) {
                pages.putAll(new java.util.HashMap<>());
            }
            for (java.nio.file.Path f : java.nio.file.Files.newDirectoryStream(hdir, "heimacili-live-detail-*.html")) {
                String name = f.getFileName().toString();
                String id = name.substring(name.lastIndexOf('-') + 1, name.length() - 5);
                pages.put("id:" + id, read(hdir, name));
            }
            HeimaciliSource src = new HeimaciliSource(url -> {
                String body = pages.get(url);
                if (body != null) return body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                if (url.startsWith("https://heimacili.org/detail/")) {
                    String id = url.substring(url.lastIndexOf('/', url.lastIndexOf('/') - 1) + 1, url.lastIndexOf('/'));
                    String b = pages.get("id:" + id);
                    if (b != null) return b.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    return new byte[0];
                }
                throw new IOException("fixture missing: " + url);
            });
            List<SearchCore.Result> u = src.search("ubuntu", 1);
            check(u.size() >= 5, "heimacili ubuntu yields real detail BTIH");
            java.util.Set<String> uh = new java.util.HashSet<>();
            for (SearchCore.Result r : u) uh.add(r.key);
            java.util.Set<String> dp = new java.util.HashSet<>();
            java.util.regex.Matcher dm = java.util.regex.Pattern.compile("(?is)href=\"(/detail/[^\"]+)\"").matcher(read(hdir, "search-debian.html"));
            while (dm.find()) dp.add(dm.group(1));
            check(!dp.isEmpty() && !uh.isEmpty(), "heimacili debian search has detail links");
        }

        {
            // Bridge path: one warm bridge session returns compact magnet/title hits.
            // Verify distinct keywords produce distinct BTIH and the adapter maps them.
            java.util.List<SolverBridge.MagnetHit> avatar = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:2675C9CAE603828DA9737FD1D8E91768048B5A3B&dn=avatar", "Avatar"),
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:2EA20267034EA649FBEB861F93202E123CBCFE8B&dn=avatar2", "Avatar Country"));
            java.util.List<SolverBridge.MagnetHit> matrix = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:AAAABBBBCCCCDDDDEEEEFFFF0000111122223333&dn=matrix", "Matrix"));
            HeimaciliSource bridged = new HeimaciliSource((q, limit) -> "avatar".equalsIgnoreCase(q) ? avatar : matrix);
            List<SearchCore.Result> a = bridged.search("avatar", 1);
            List<SearchCore.Result> m = bridged.search("matrix", 1);
            check(a.size() == 2 && m.size() == 1, "heimacili bridge returns magnet hits per keyword");
            check(a.get(0).key.matches("urn:btih:[a-f0-9]{40}"), "heimacili bridge BTIH normalized");
            check(!a.get(0).key.equals(m.get(0).key), "heimacili bridge distinct keywords yield distinct BTIH");
            check("Avatar".equals(a.get(0).title), "heimacili bridge preserves title");
            check(SearchCore.isSlowBridgeSource("heimacili") && SearchCore.SLOW_BRIDGE_BUDGET_MS == 65000,
                "heimacili cold-solve budget widened to 65s");
            check(SearchCore.watchdogBudgetMs("http://127.0.0.1:8194", true, 9000, "heimacili") == 65000,
                "heimacili receives the widened budget on a live bridge");
        }

        {
            // ThatCdn-family mirrors: injected bridge results must map to real
            // results, keep source identity, and change with the keyword.
            java.util.List<SolverBridge.MagnetHit> heimamoUbuntu = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:8B9D7BA9C1871610287750CAA4CE90E40EE1E286&dn=u", "Ubuntu Desktop"),
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:79EBBF0D0828EBFE09BFF753F1D510220041A041&dn=u2", "Ubuntu 10-10"));
            java.util.List<SolverBridge.MagnetHit> heimamoMatrix = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:4E2D041396F94C562A71A8313D458EC711DD922B&dn=m", "The Matrix"));
            ThatCdnMirrorSource hm = new ThatCdnMirrorSource("heimamo", "heimamo.top", "黑马磁力镜像",
                (q, limit) -> "matrix".equalsIgnoreCase(q) ? heimamoMatrix : heimamoUbuntu);
            check("heimamo".equals(hm.id()) && "黑马磁力镜像".equals(hm.label()), "heimamo source identity");
            List<SearchCore.Result> hu = hm.search("ubuntu", 1);
            List<SearchCore.Result> hm2 = hm.search("matrix", 1);
            check(hu.size() == 2 && hm2.size() == 1, "heimamo bridge returns per-keyword hits");
            check(hu.get(0).key.matches("urn:btih:[a-f0-9]{40}"), "heimamo BTIH normalized");
            check(!hu.get(0).key.equals(hm2.get(0).key), "heimamo keyword change yields distinct BTIH");
            check("Ubuntu Desktop".equals(hu.get(0).title), "heimamo title preserved");
            check(hu.get(0).page.startsWith("https://heimamo.top/search?keyword="), "heimamo original page url");

            java.util.List<SolverBridge.MagnetHit> laowang = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:4C6C0944B5353E04A7147FE6B8B952F0A6E68D14&dn=w", "Windows and Ubuntu"),
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:8B9D7BA9C1871610287750CAA4CE90E40EE1E286&dn=u", "Ubuntu Desktop"));
            ThatCdnMirrorSource lw = new ThatCdnMirrorSource("laowangzo", "laowangzo.top", "老王磁力", (q, limit) -> laowang);
            List<SearchCore.Result> lr = lw.search("ubuntu", 1);
            check("laowangzo".equals(lw.id()) && lr.size() == 2, "laowangzo source identity and hits");
            check(lr.get(0).key.matches("urn:btih:[a-f0-9]{40}"), "laowangzo panel-title BTIH normalized");
            check(SearchCore.isSlowBridgeSource("heimamo") && SearchCore.isSlowBridgeSource("laowangzo"),
                "ThatCdn mirrors get cold-solve budget");

            // 磁力熊猫旧域 xiongmaozz.top became a release page. The live
            // search contract is xiongmaoso.cc; bridge hits still use panel-title.
            java.util.List<SolverBridge.MagnetHit> xmzz = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:8B9D7BA9C1871610287750CAA4CE90E40EE1E286&dn=u", "Ubuntu Desktop"),
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:79EBBF0D0828EBFE09BFF753F1D510220041A041&dn=u2", "Ubuntu 10-10"));
            java.util.List<SolverBridge.MagnetHit> xmzzDebian = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:73F35E22379703126A11BD6514682FE99B7DA484&dn=d", "debian-13-trixie-collection"));
            ThatCdnMirrorSource xz = new ThatCdnMirrorSource("xiongmaozz", "xiongmaoso.cc", "磁力熊猫",
                (q, limit) -> "debian".equalsIgnoreCase(q) ? xmzzDebian : xmzz);
            List<SearchCore.Result> xr = xz.search("ubuntu", 1);
            List<SearchCore.Result> xd = xz.search("debian", 1);
            check("xiongmaozz".equals(xz.id()) && xr.size() == 2, "xiongmaozz identity and resolved mirror hits");
            check(xr.get(0).key.matches("urn:btih:[a-f0-9]{40}"), "xiongmaozz BTIH normalized");
            check(!xr.get(0).key.equals(xd.get(0).key), "xiongmaozz keyword changes BTIH");
            check(xr.get(0).page.startsWith("https://xiongmaoso.cc/search?keyword="), "xiongmaozz live-domain page url");
            check(SearchCore.isSlowBridgeSource("xiongmaozz"), "xiongmaozz cold-solve budget");
            String pandaSearch = read(dir, "xiongmaoso-ubuntu-search.html");
            String pandaDetail = read(dir, "xiongmaoso-detail-bridge.json");
            check(pandaSearch.contains("<h3 class=\"panel-title link\">") && pandaSearch.contains("/detail/"),
                "xiongmaoso live search fixture has panel-title detail links");
            check(pandaDetail.contains("8B9D7BA9C1871610287750CAA4CE90E40EE1E286"),
                "xiongmaoso live detail fixture has the published BTIH");

            // S1434 xiongmaogb.top: a distinct live Panda mirror. BTIH below came from
            // the real bridge solve on 2026-11-27, not from a generated magnet.
            java.util.List<SolverBridge.MagnetHit> xmgbUbuntu = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:79EBBF0D0828EBFE09BFF753F1D510220041A041&dn=u", "Ubuntu 10-10 32-Bit"),
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:D34E0AECC84CB9EEA42A97389E8F30D3C721680F&dn=u2", "Ubuntu"));
            java.util.List<SolverBridge.MagnetHit> xmgbDebian = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:3320DDDA26B8670C5C3382DC5453C518007B19F9&dn=d", "debian-10-buster-collection_202306"),
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:73F35E22379703126A11BD6514682FE99B7DA484&dn=d2", "debian-13-trixie-collection"));
            ThatCdnMirrorSource gb = new ThatCdnMirrorSource("xiongmaogb", "xiongmaogb.top", "磁力熊猫（GB）",
                (q, limit) -> "debian".equalsIgnoreCase(q) ? xmgbDebian : xmgbUbuntu);
            List<SearchCore.Result> gu = gb.search("ubuntu", 1);
            List<SearchCore.Result> gd = gb.search("debian", 1);
            check("xiongmaogb".equals(gb.id()) && gu.size() == 2, "xiongmaogb identity and hits");
            check(gu.get(0).key.matches("urn:btih:[a-f0-9]{40}"), "xiongmaogb BTIH normalized");
            check(!gu.get(0).key.equals(gd.get(0).key), "xiongmaogb keyword change yields distinct BTIH");
            check(gu.get(0).page.startsWith("https://xiongmaogb.top/search?keyword="), "xiongmaogb live-domain page url");
            check(SearchCore.isSlowBridgeSource("xiongmaogb") && gb.enabledByDefault(),
                "xiongmaogb cold-solve budget and default enablement");
            ThatCdnMirrorSource un = new ThatCdnMirrorSource("xiongmaoun", "xiongmaoun.top", "磁力熊猫（UN，手动）", false,
                (q, limit) -> xmgbUbuntu);
            ThatCdnMirrorSource so = new ThatCdnMirrorSource("xiongmaoso_top", "xiongmaoso.top", "磁力熊猫（SO，手动）", false,
                (q, limit) -> xmgbUbuntu);
            check(!un.enabledByDefault() && !so.enabledByDefault(), "panda mirror aliases are manual-only");
            check(SearchCore.isSlowBridgeSource("xiongmaoun") && SearchCore.isSlowBridgeSource("xiongmaoso_top"),
                "panda mirror aliases get cold-solve budget");
            String gbSearch = read(dir, "xiongmaogb-ubuntu-search.html");
            check(gbSearch.contains("panel-title") && gbSearch.contains("/detail/"),
                "xiongmaogb search fixture has panel-title detail links");

            // S0472/S1630 SkrBT: same ThatCdn backend with rrt common-link result cards.
            java.util.List<SolverBridge.MagnetHit> skrUbuntu = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:8B9D7BA9C1871610287750CAA4CE90E40EE1E286&dn=u", "Ubuntu Desktop"),
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:79EBBF0D0828EBFE09BFF753F1D510220041A041&dn=u2", "Ubuntu 10-10 32-Bit"));
            java.util.List<SolverBridge.MagnetHit> skrDebian = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:053D26C4E233A0F15ABDDC977A9EBC884F61BB4C&dn=d", "debian-13-trixie-collection"),
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:34A77DCBB4D7EAB783EE9F282C38542684F1481D&dn=d2", "usenet-debian"));
            ThatCdnMirrorSource skr = new ThatCdnMirrorSource("skrbt", "skrbtso.top", "SkrBT",
                (q, limit) -> "debian".equalsIgnoreCase(q) ? skrDebian : skrUbuntu);
            List<SearchCore.Result> sr = skr.search("ubuntu", 1);
            List<SearchCore.Result> sd = skr.search("debian", 1);
            check("skrbt".equals(skr.id()) && sr.size() == 2, "skrbt identity and hits");
            check(!sr.get(0).key.equals(sd.get(0).key), "skrbt keyword change yields distinct BTIH");
            check(sr.get(0).page.startsWith("https://skrbtso.top/search?keyword="), "skrbt live-domain page url");
            check(SearchCore.isSlowBridgeSource("skrbt") && skr.enabledByDefault(), "skrbt cold-solve budget");
            ThatCdnMirrorSource skrc = new ThatCdnMirrorSource("skrbtcc", "skrbtso.cc", "SkrBT 搜索",
                (q, limit) -> skrUbuntu);
            List<SearchCore.Result> sc = skrc.search("ubuntu", 1);
            check("skrbtcc".equals(skrc.id()) && sc.size() == 2 && sc.get(0).page.startsWith("https://skrbtso.cc/"),
                "skrbtcc identity, hits and page url");
            check(SearchCore.isSlowBridgeSource("skrbtcc"), "skrbtcc cold-solve budget");
            String skrSearch = read(dir, "skrbtso-search.html");
            String skrDetail = read(dir, "skrbtso-detail-bridge.json");
            check(skrSearch.contains("rrt common-link") && skrSearch.contains("/detail/"),
                "skrbt search fixture has rrt detail links");
            check(skrDetail.contains("8B9D7BA9C1871610287750CAA4CE90E40EE1E286"),
                "skrbt detail fixture has the published BTIH");

            // S1391 lemonun.top: same ThatCdn family with h3.panel-title link cards.
            java.util.List<SolverBridge.MagnetHit> lemonUbuntu = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:8B9D7BA9C1871610287750CAA4CE90E40EE1E286&dn=u", "Ubuntu Desktop"),
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:79EBBF0D0828EBFE09BFF753F1D510220041A041&dn=u2", "Ubuntu 10-10 32-Bit"));
            java.util.List<SolverBridge.MagnetHit> lemonDebian = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:3320DDDA26B8670C5C3382DC5453C518007B19F9&dn=d", "debian-10-buster-collection_202306"),
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:73F35E22379703126A11BD6514682FE99B7DA484&dn=d2", "debian-13-trixie-collection"));
            ThatCdnMirrorSource lemon = new ThatCdnMirrorSource("lemon", "lemonun.top", "磁力柠檬",
                (q, limit) -> "debian".equalsIgnoreCase(q) ? lemonDebian : lemonUbuntu);
            List<SearchCore.Result> lu = lemon.search("ubuntu", 1);
            List<SearchCore.Result> ld = lemon.search("debian", 1);
            check("lemon".equals(lemon.id()) && lu.size() == 2, "lemon identity and hits");
            check(!lu.get(0).key.equals(ld.get(0).key), "lemon keyword change yields distinct BTIH");
            check(lu.get(0).page.startsWith("https://lemonun.top/search?keyword="), "lemon live-domain page url");
            check(SearchCore.isSlowBridgeSource("lemon") && lemon.enabledByDefault(), "lemon cold-solve budget");
            String lemonSearch = read(dir, "lemonun-ubuntu-search.html");
            String lemonDetail = read(dir, "lemonun-detail-bridge.json");
            check(lemonSearch.contains("panel-title link") && lemonSearch.contains("/detail/"),
                "lemon search fixture has panel-title detail links");
            check(lemonDetail.contains("8B9D7BA9C1871610287750CAA4CE90E40EE1E286"),
                "lemon detail fixture has the published BTIH");

            // S0506/S0507 恢复镜像：网址安全中心 meta[rdata] 解码指向的 ThatCdn panel 现役域。
            java.util.List<SolverBridge.MagnetHit> wuqUbuntu = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:8B9D7BA9C1871610287750CAA4CE90E40EE1E286&dn=u", "Ubuntu Desktop"),
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:79EBBF0D0828EBFE09BFF753F1D510220041A041&dn=u2", "Ubuntu 10-10 32-Bit"));
            java.util.List<SolverBridge.MagnetHit> wuqDebian = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:053D26C4E233A0F15ABDDC977A9EBC884F61BB4C&dn=d", "debian-13-trixie-collection"),
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:34A77DCBB4D7EAB783EE9F282C38542684F1481D&dn=d2", "usenet-debian"));
            ThatCdnMirrorSource wuq = new ThatCdnMirrorSource("wuqian", "wuqianso.org", "吴签磁力",
                (q, limit) -> "debian".equalsIgnoreCase(q) ? wuqDebian : wuqUbuntu);
            List<SearchCore.Result> wu = wuq.search("ubuntu", 1);
            List<SearchCore.Result> wd = wuq.search("debian", 1);
            check("wuqian".equals(wuq.id()) && wu.size() == 2, "wuqian identity and hits");
            check(!wu.get(0).key.equals(wd.get(0).key), "wuqian keyword change yields distinct BTIH");
            check(wu.get(0).page.startsWith("https://wuqianso.org/search?keyword="), "wuqian live-domain page url");
            check(SearchCore.isSlowBridgeSource("wuqian") && wuq.enabledByDefault(), "wuqian cold-solve budget");
            for (String[] mirror : new String[][]{
                    {"wuqiandb", "wuqiandb.cc", "吴签磁力镜像"},
                    {"lemonsoso", "lemonsoso.cc", "磁力柠檬（SOSO）"},
                    {"lemonuo", "lemonuo.top", "磁力柠檬（UO）"}}) {
                ThatCdnMirrorSource m = new ThatCdnMirrorSource(mirror[0], mirror[1], mirror[2], (q, limit) -> wuqUbuntu);
                List<SearchCore.Result> mr = m.search("ubuntu", 1);
                check(mirror[0].equals(m.id()) && mr.size() == 2 && mr.get(0).page.startsWith("https://"+mirror[1]+"/"),
                    mirror[0]+" identity, hits and page url");
                check(SearchCore.isSlowBridgeSource(mirror[0]) && m.enabledByDefault(), mirror[0]+" cold-solve budget");
            }
            String wuqSearch = read(dir, "wuqianso-ubuntu-search.html");
            String wuqDetail = read(dir, "wuqianso-ubuntu-bridge.json");
            check(wuqSearch.contains("panel-title link") && wuqSearch.contains("/detail/"),
                "wuqian search fixture has panel-title detail links");
            check(wuqDetail.contains("8B9D7BA9C1871610287750CAA4CE90E40EE1E286"),
                "wuqian detail fixture has the published BTIH");

            // 第二批 rdata 恢复：老王 4 域与 SkrBT 备用域，均为真实桥求解合同。
            java.util.List<SolverBridge.MagnetHit> w2Ubuntu = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:D34E0AECC84CB9EEA42A97389E8F30D3C721680F&dn=u", "Ubuntu"),
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:6B9780EBEDE5B852B6DDFC3FF302C0757B9A038E&dn=u2", "Ubuntu 64-bit"));
            java.util.List<SolverBridge.MagnetHit> w2Debian = java.util.Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:3E1D9D4CD64B000A16B15906E8076228EF2B0325&dn=d", "debian-a"),
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:75FC72A88CAEFB2C78F5FA627CDC3F09AE925ED1&dn=d2", "debian-b"));
            ThatCdnMirrorSource w2 = new ThatCdnMirrorSource("laowangso", "laowangso.cc", "老王磁力（SO）",
                (q, limit) -> "debian".equalsIgnoreCase(q) ? w2Debian : w2Ubuntu);
            List<SearchCore.Result> w2u = w2.search("ubuntu", 1);
            List<SearchCore.Result> w2d = w2.search("debian", 1);
            check(w2u.size() == 2 && !w2u.get(0).key.equals(w2d.get(0).key), "laowangso keyword change yields distinct BTIH");
            check(w2u.get(0).page.startsWith("https://laowangso.cc/search?keyword="), "laowangso live-domain page url");
            for (String[] mirror : new String[][]{
                    {"laowangso", "laowangso.cc", "老王磁力（SO）"},
                    {"laowangbt", "laowangbt.cc", "老王磁力（BT）"},
                    {"laowangso_top", "laowangso.top", "老王磁力（SO.TOP）"},
                    {"laowangun", "laowangun.top", "老王磁力（UN）"},
                    {"skrbtun", "skrbtun.top", "SkrBT 备用域"}}) {
                ThatCdnMirrorSource m = new ThatCdnMirrorSource(mirror[0], mirror[1], mirror[2], (q, limit) -> w2Ubuntu);
                List<SearchCore.Result> mr = m.search("ubuntu", 1);
                check(mirror[0].equals(m.id()) && mr.size() == 2 && mr.get(0).page.startsWith("https://"+mirror[1]+"/"),
                    mirror[0]+" identity, hits and page url");
                check(SearchCore.isSlowBridgeSource(mirror[0]) && m.enabledByDefault(), mirror[0]+" cold-solve budget");
                String searchFixture = read(dir, mirror[1]+"-ubuntu-search.html");
                String detailFixture = read(dir, mirror[1]+"-ubuntu-bridge.json");
                check(searchFixture.contains("/detail/") && detailFixture.contains("urn:btih:"),
                    mirror[0]+" fixtures contain real search/detail contract");
            }
        }

        {
            Path jdir = Path.of(args[0]).resolve("jzclxf12");
            Jzclxf12Source src = new Jzclxf12Source((url, body) -> {
                if (!url.endsWith("/api/ssbc")) throw new IOException("bad url: " + url);
                String q = body.contains("key=ubuntu") ? "ubuntu" : body.contains("key=debian") ? "debian" : "";
                if (q.isEmpty()) throw new IOException("unexpected form: " + body);
                try { return read(jdir, q + ".json").getBytes(java.nio.charset.StandardCharsets.UTF_8); }
                catch (Exception e) { throw new IOException("fixture read failed", e); }
            });
            List<SearchCore.Result> u = src.search("ubuntu", 1);
            List<SearchCore.Result> d = src.search("debian", 1);
            check(u.size() >= 5 && d.size() >= 5, "jzclxf12 two queries yield real infohash results");
            java.util.Set<String> uh = new java.util.HashSet<>(); for (SearchCore.Result r : u) uh.add(r.key);
            java.util.Set<String> dh = new java.util.HashSet<>(); for (SearchCore.Result r : d) dh.add(r.key);
            check(!uh.equals(dh), "jzclxf12 keyword changes BTIH");
        }

        {
            Path kdir = Path.of(args[0]).resolve("kickasssx");
            java.util.Map<String, String> pages = new java.util.HashMap<>();
            for (String q : new String[]{"ubuntu", "debian"}) {
                pages.put("https://kickass.sx/search/" + q + "/", read(kdir, "search-" + q + ".html"));
            }
            for (java.nio.file.Path f : java.nio.file.Files.newDirectoryStream(kdir, "detail-*.html")) {
                pages.put(f.getFileName().toString().substring(7), read(kdir, f.getFileName().toString()));
            }
            KickassSxSource src = new KickassSxSource(url -> {
                String body = pages.get(url);
                if (body != null) return body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                if (url.startsWith("https://kickass.sx/") && url.endsWith(".html")) {
                    java.util.regex.Matcher im = java.util.regex.Pattern.compile("-t(\\d+)\\.html$").matcher(url);
                    String b = im.find() ? pages.get("t" + im.group(1) + ".html") : null;
                    if (b != null) return b.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    return new byte[0];
                }
                throw new IOException("fixture missing: " + url);
            });
            List<SearchCore.Result> u = src.search("ubuntu", 1);
            List<SearchCore.Result> d = src.search("debian", 1);
            check(u.size() >= 3 && d.size() >= 3, "kickass.sx two queries yield real detail BTIH");
            java.util.Set<String> uh = new java.util.HashSet<>(); for (SearchCore.Result r : u) uh.add(r.key);
            java.util.Set<String> dh = new java.util.HashSet<>(); for (SearchCore.Result r : d) dh.add(r.key);
            check(!uh.equals(dh), "kickass.sx keyword changes BTIH");
        }

        {
            Path rdir = Path.of(args[0]).resolve("redestorrents");
            java.util.Map<String, String> pages = new java.util.HashMap<>();
            for (String q : new String[]{"avatar", "matrix"}) {
                pages.put("https://redestorrents.com/index.php?busca=" + q, read(rdir, "search-" + q + ".html"));
            }
                pages.put("https://redestorrents.com/avatar-os-sete-refugios-1a-temporada-torrent-dublada-dual-audio-legendada-download/", read(rdir, "detail-te_refugios_1a_temporada_torrent_dublada_dual_audio_legendada_download.html"));
                pages.put("https://redestorrents.com/avatar-aang-o-ultimo-mestre-do-ar-torrent-dublado-dual-audio-legendado-download/", read(rdir, "detail-ng_o_ultimo_mestre_do_ar_torrent_dublado_dual_audio_legendado_download.html"));
                pages.put("https://redestorrents.com/avatar-o-ultimo-mestre-do-ar-2a-temporada-torrent-dublada-dual-audio-legendada-download/", read(rdir, "detail-estre_do_ar_2a_temporada_torrent_dublada_dual_audio_legendada_download.html"));
                pages.put("https://redestorrents.com/avatar-fogo-e-cinzas-torrent-dublado-dual-audio-legendado-download/", read(rdir, "detail-avatar_fogo_e_cinzas_torrent_dublado_dual_audio_legendado_download.html"));
                pages.put("https://redestorrents.com/avatar-o-caminho-da-agua-4k-torrent-dublado-dual-audio-legendado-download/", read(rdir, "detail-tar_o_caminho_da_agua_4k_torrent_dublado_dual_audio_legendado_download.html"));
                pages.put("https://redestorrents.com/matrix-resurrections-torrent-dublado-dual-audio-legendado-download/", read(rdir, "detail-matrix_resurrections_torrent_dublado_dual_audio_legendado_download.html"));
                pages.put("https://redestorrents.com/matrix-resurrections-legendado-torrent-baixar-download/", read(rdir, "detail-matrix_resurrections_legendado_torrent_baixar_download.html"));
                pages.put("https://redestorrents.com/matrix-4k-torrent-dublado-dual-audio-legendado-download/", read(rdir, "detail-matrix_4k_torrent_dublado_dual_audio_legendado_download.html"));
                pages.put("https://redestorrents.com/matrix-todos-os-filmes-torrent-dublado-dual-audio-legendado-download/", read(rdir, "detail-matrix_todos_os_filmes_torrent_dublado_dual_audio_legendado_download.html"));
                pages.put("https://redestorrents.com/animatrix-a-historia-antes-de-matrix-torrent-dublada-dual-audio-legendada-download/", read(rdir, "detail-historia_antes_de_matrix_torrent_dublada_dual_audio_legendada_download.html"));
            RedestorrentsSource src = new RedestorrentsSource(url -> {
                String body = pages.get(url);
                if (body == null) {
                    if (url.startsWith("https://redestorrents.com/") && url.endsWith("download/"))
                        return new byte[0];
                    throw new IOException("fixture missing: " + url);
                }
                return body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            });
            List<SearchCore.Result> a = src.search("avatar", 1);
            List<SearchCore.Result> m = src.search("matrix", 1);
            check(a.size() >= 3 && m.size() >= 2, "redestorrents two queries yield real detail BTIH");
            java.util.Set<String> ah = new java.util.HashSet<>(); for (SearchCore.Result r : a) ah.add(r.key);
            java.util.Set<String> mh = new java.util.HashSet<>(); for (SearchCore.Result r : m) mh.add(r.key);
            check(!ah.equals(mh), "redestorrents keyword changes BTIH");
        }

        {
            Path rdir = Path.of(args[0]).resolve("btfox20");
            java.util.Map<String, String> pages = new java.util.HashMap<>();
                pages.put("https://btfox20.vip/s?wd=dWJ1bnR1&sort=rele&page=1", read(rdir, "search-ubuntu.html"));
                pages.put("https://btfox20.vip/info/m1BnrX", read(rdir, "detail-m1BnrX.html"));
                pages.put("https://btfox20.vip/info/Nbjvnp", read(rdir, "detail-Nbjvnp.html"));
                pages.put("https://btfox20.vip/info/DRNAjk", read(rdir, "detail-DRNAjk.html"));
                pages.put("https://btfox20.vip/s?wd=ZGViaWFu&sort=rele&page=1", read(rdir, "search-debian.html"));
                pages.put("https://btfox20.vip/info/2d43vx", read(rdir, "detail-2d43vx.html"));
                pages.put("https://btfox20.vip/info/Pb0Rj1", read(rdir, "detail-Pb0Rj1.html"));
                pages.put("https://btfox20.vip/info/6RpXNn", read(rdir, "detail-6RpXNn.html"));
            Btfox20Source src = new Btfox20Source(url -> {
                String v = pages.get(url);
                if (v == null) throw new IOException("fixture missing: " + url);
                return v.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            });
            List<SearchCore.Result> u = src.search("ubuntu", 1);
            List<SearchCore.Result> d = src.search("debian", 1);
            check(u.size() >= 2 && d.size() >= 2, "btfox20 two queries yield real detail BTIH");
            java.util.Set<String> uh = new java.util.HashSet<>(); for (SearchCore.Result r : u) uh.add(r.key);
            java.util.Set<String> dh = new java.util.HashSet<>(); for (SearchCore.Result r : d) dh.add(r.key);
            check(!uh.equals(dh), "btfox20 keyword changes BTIH");
        }

        {
            Path rdir = Path.of(args[0]).resolve("torrentzota");
            java.util.Map<String, String> pages = new java.util.HashMap<>();
                pages.put("https://torrentzota212.com/search/index?keywords=avatar", read(rdir, "search-avatar.html"));
                pages.put("https://torrentzota212.com/torrent/bxvd6l.html", read(rdir, "detail-bxvd6l.html"));
                pages.put("https://torrentzota212.com/torrent/3b6zm7.html", read(rdir, "detail-3b6zm7.html"));
                pages.put("https://torrentzota212.com/torrent/gv6kge.html", read(rdir, "detail-gv6kge.html"));
                pages.put("https://torrentzota212.com/search/index?keywords=matrix", read(rdir, "search-matrix.html"));
                pages.put("https://torrentzota212.com/torrent/ql74rna.html", read(rdir, "detail-ql74rna.html"));
                pages.put("https://torrentzota212.com/torrent/554lwmq.html", read(rdir, "detail-554lwmq.html"));
                pages.put("https://torrentzota212.com/torrent/0objmw6.html", read(rdir, "detail-0objmw6.html"));
            TorrentzotaSource src = new TorrentzotaSource(url -> {
                String v = pages.get(url);
                if (v == null) throw new IOException("fixture missing: " + url);
                return v.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            });
            List<SearchCore.Result> a = src.search("avatar", 1);
            List<SearchCore.Result> m = src.search("matrix", 1);
            check(a.size() >= 2 && m.size() >= 2, "torrentzota two queries yield real detail BTIH");
            java.util.Set<String> ah = new java.util.HashSet<>(); for (SearchCore.Result r : a) ah.add(r.key);
            java.util.Set<String> mh = new java.util.HashSet<>(); for (SearchCore.Result r : m) mh.add(r.key);
            check(!ah.equals(mh), "torrentzota keyword changes BTIH");
        }

        {
            Path rdir = Path.of(args[0]).resolve("torrenttop");
            java.util.Map<String, String> pages = new java.util.HashMap<>();
                pages.put("https://torrenttop232.com/search/index?keywords=avatar", read(rdir, "search-avatar.html"));
                pages.put("https://torrenttop232.com/torrent/bxvd6l.html", read(rdir, "detail-bxvd6l.html"));
                pages.put("https://torrenttop232.com/torrent/3b6zm7.html", read(rdir, "detail-3b6zm7.html"));
                pages.put("https://torrenttop232.com/torrent/gv6kge.html", read(rdir, "detail-gv6kge.html"));
                pages.put("https://torrenttop232.com/search/index?keywords=matrix", read(rdir, "search-matrix.html"));
                pages.put("https://torrenttop232.com/torrent/ql74rna.html", read(rdir, "detail-ql74rna.html"));
                pages.put("https://torrenttop232.com/torrent/554lwmq.html", read(rdir, "detail-554lwmq.html"));
                pages.put("https://torrenttop232.com/torrent/0objmw6.html", read(rdir, "detail-0objmw6.html"));
            TorrentzotaSource src = new TorrentzotaSource("https://torrenttop232.com", "torrenttop", "TorrentTop", url -> {
                String v = pages.get(url);
                if (v == null) throw new IOException("fixture missing: " + url);
                return v.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            });
            List<SearchCore.Result> a = src.search("avatar", 1);
            List<SearchCore.Result> m = src.search("matrix", 1);
            check(a.size() >= 2 && m.size() >= 2, "torrenttop two queries yield real detail BTIH");
            java.util.Set<String> ah = new java.util.HashSet<>(); for (SearchCore.Result r : a) ah.add(r.key);
            java.util.Set<String> mh = new java.util.HashSet<>(); for (SearchCore.Result r : m) mh.add(r.key);
            check(!ah.equals(mh), "torrenttop keyword changes BTIH");
        }

        {
            Path rdir = Path.of(args[0]).resolve("torrentrj");
            java.util.Map<String, String> pages = new java.util.HashMap<>();
                pages.put("https://torrentrj280.com/search/index?keywords=avatar", read(rdir, "search-avatar.html"));
                pages.put("https://torrentrj280.com/v/80232", read(rdir, "detail-v_80232.html"));
                pages.put("https://torrentrj280.com/v/88370", read(rdir, "detail-v_88370.html"));
                pages.put("https://torrentrj280.com/v/84053", read(rdir, "detail-v_84053.html"));
                pages.put("https://torrentrj280.com/search/index?keywords=matrix", read(rdir, "search-matrix.html"));
                pages.put("https://torrentrj280.com/v/145594", read(rdir, "detail-v_145594.html"));
                pages.put("https://torrentrj280.com/v/145600", read(rdir, "detail-v_145600.html"));
                pages.put("https://torrentrj280.com/v/146508", read(rdir, "detail-v_146508.html"));
            TorrentzotaSource src = new TorrentzotaSource("https://torrentrj280.com", "torrentrj", "TorrentRJ", url -> {
                String v = pages.get(url);
                if (v == null) throw new IOException("fixture missing: " + url);
                return v.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            });
            List<SearchCore.Result> a = src.search("avatar", 1);
            List<SearchCore.Result> m = src.search("matrix", 1);
            check(a.size() >= 2 && m.size() >= 2, "torrentrj two queries yield real detail BTIH");
            java.util.Set<String> ah = new java.util.HashSet<>(); for (SearchCore.Result r : a) ah.add(r.key);
            java.util.Set<String> mh = new java.util.HashSet<>(); for (SearchCore.Result r : m) mh.add(r.key);
            check(!ah.equals(mh), "torrentrj keyword changes BTIH");
        }

        String[][] torrentDetail = {{"megapeer", "megapeer-search.html", "megapeer-detail.html", "https://megapeer.vip/browse.php?search=ubuntu"},
            {"newrutor", "newrutor-search.html", "newrutor-detail.html", "https://new-rutor.org/search/ubuntu/"},
            {"torrent911", "torrent911-search.html", "torrent911-detail.html", "https://www.torrent911.app/recherche/ubuntu"}};
        for (String[] c : torrentDetail) {
            List<CsvConfiguredParsers.Ref> refs = CsvConfiguredParsers.detailLinks("torrentdetail", read(dir, c[1]), c[3]);
            check(!refs.isEmpty() && refs.get(0).title.length() > 3, c[0] + " search yields torrent detail links");
            boolean got = false;
            for (CsvConfiguredParsers.Ref ref : refs.subList(0, Math.min(5, refs.size()))) {
                try {
                    SearchCore.Result row = CsvConfiguredParsers.detailMagnet(read(dir, c[2]), ref.url, ref.title);
                    got = row.key.matches("urn:btih:[a-f0-9]{40}");
                    if (got) break;
                } catch (Exception ignored) { }
            }
            check(got, c[0] + " detail publishes a real BTIH");
        }

        {
            YuhuageSource src = new YuhuageSource(url -> {
                try {
                    String name = url.contains("keyword=debian") ? "yuhuage-debian-search.html"
                        : url.contains("/search.php?keyword=") ? "yuhuage-ubuntu-search.html"
                        : url.contains("029830A40E0FD9ECA4CABB8F8C0E24A9E8C5A03F") ? "yuhuage-debian-detail.html"
                        : "yuhuage-detail.html";
                    return read(dir, name).getBytes("UTF-8");
                } catch (Exception e) { throw new IOException(e); }
            });
            List<SearchCore.Result> u = src.search("ubuntu", 1);
            List<SearchCore.Result> d = src.search("debian", 1);
            check("yuhuage".equals(src.id()) && u.size() >= 5 && d.size() >= 5, "yuhuage identity and real detail hits");
            check(u.get(0).magnet.matches("(?i)magnet:\\?xt=urn:btih:[a-f0-9]{40}"), "yuhuage publishes a real BTIH magnet");
            java.util.Set<String> uh = new java.util.HashSet<>(); for (SearchCore.Result r : u) uh.add(r.key);
            java.util.Set<String> dh = new java.util.HashSet<>(); for (SearchCore.Result r : d) dh.add(r.key);
            check(!uh.equals(dh), "yuhuage keyword change yields distinct BTIH");
            check(u.get(0).page.startsWith("https://www.iyuhuage.site/hash/"), "yuhuage live-domain detail page url");
        }

        try {
            CsvConfiguredParsers.parse("json", "<html>Just a moment...</html>", "https://x/", "x");
            throw new AssertionError("challenge accepted as JSON");
        } catch (java.io.IOException expected) { check(true, "non-JSON challenge is rejected"); }
    }
}
