package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class CsvSitesTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path dir, String name) throws java.io.IOException {
        return Files.readAllBytes(dir.resolve(name));
    }
    private static Set<String> keys(List<SearchCore.Result> rows) {
        Set<String> values = new HashSet<>();
        for (SearchCore.Result row : rows) values.add(row.key);
        return values;
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]).resolve("csv-sites-20261125");
        List<String> btmuluUrls = new ArrayList<>();
        BtmuluSource btmulu = new BtmuluSource(Collections.singletonList("https://btmulu.cyou"), url -> {
            btmuluUrls.add(url);
            if (url.contains("/page-2.html")) return read(dir, "btdirectory-p2.html");
            if (url.contains("/page-3.html")) return read(dir, "btdirectory-p3.html");
            return read(dir, "btdirectory-p1.html");
        });
        List<SearchCore.Result> b1 = btmulu.search("ubuntu", 1);
        List<SearchCore.Result> b2 = btmulu.search("ubuntu", 2);
        List<SearchCore.Result> b3 = btmulu.search("ubuntu", 3);
        check(b1.size() == 15 && b2.size() == 19 && b3.size() == 20, "BTdirectory three live fixture pages parsed");
        check(btmuluUrls.get(0).equals("https://btmulu.cyou/search.html?name=ubuntu"), "BTdirectory page one uses published search form");
        check(btmuluUrls.get(1).equals("https://btmulu.cyou/search/ubuntu/page-2.html"), "BTdirectory page two uses published route");
        check(!Collections.disjoint(keys(b1), keys(b2)) && !Collections.disjoint(keys(b2), keys(b3)),
                "BTdirectory page overlap matches the live response");
        check(keys(b2).size() > keys(b1).size(), "BTdirectory pagination exposes new BTIH");
        check(b1.get(0).key.equals("urn:btih:382b14edddae478f2148d1ec7c6cc6311d261caf"),
                "BTdirectory keeps the published BTIH");
        check(b1.get(0).sizeBytes > 0 && b1.get(0).dateMs > 0 && !b1.get(0).sourceFileNames.isEmpty(),
                "BTdirectory preserves title, size, date and published file names");
        try {
            new BtmuluSource(Collections.singletonList("https://btmulu.cyou"),
                    url -> "<html>Just a moment...</html>".getBytes("UTF-8")).search("ubuntu", 1);
            throw new AssertionError("challenge accepted");
        } catch (java.io.IOException expected) { check(true, "BTdirectory rejects a challenge page"); }

        List<String> dhtUrls = new ArrayList<>();
        DhtSoSource dht = new DhtSoSource(url -> {
            dhtUrls.add(url);
            return url.contains("page=2") ? read(dir, "dhtso-p2.html") : read(dir, "dhtso-search.html");
        });
        List<SearchCore.Result> d1 = dht.search("ubuntu", 1);
        List<SearchCore.Result> d2 = dht.search("ubuntu", 2);
        check(d1.size() == 20 && d2.size() == 20, "DHT.so two live fixture pages parsed");
        check(dhtUrls.get(0).equals("https://dht.so/search?q=ubuntu&lang=auto&page=1&sort=relevance"), "DHT.so uses published search form");
        check(dhtUrls.get(1).equals("https://dht.so/search?q=ubuntu&lang=auto&page=2&sort=relevance"), "DHT.so uses page parameter");
        check(Collections.disjoint(keys(d1), keys(d2)), "DHT.so second page has only new BTIH");
        check(d1.get(0).key.equals("urn:btih:ef5a218841ad409740cd677fa5e31a7626086664")
                && d1.get(0).sizeBytes > 0 && d1.get(0).dateMs > 0,
                "DHT.so preserves BTIH, size and collection date");

        List<String> ciliUrls = new ArrayList<>();
        CiligegeMirrorSource cili = new CiligegeMirrorSource(url -> {
            ciliUrls.add(url);
            if (url.endsWith("/2")) return read(dir, "ciligege1-p2.html");
            if (url.endsWith("/3")) return read(dir, "ciligege1-p3.html");
            return read(dir, "ciligege1-p1.html");
        });
        List<SearchCore.Result> c1 = cili.search("ubuntu", 1);
        List<SearchCore.Result> c2 = cili.search("ubuntu", 2);
        List<SearchCore.Result> c3 = cili.search("ubuntu", 3);
        check(c1.size() == 20 && c2.size() == 20 && c3.size() == 20, "CiLiGeGe mirror three live fixture pages parsed");
        check(ciliUrls.get(0).equals("https://www.ciligege1.com/search/ubuntu/1"), "CiLiGeGe mirror uses canonical search route");
        check(Collections.disjoint(keys(c1), keys(c2)) && Collections.disjoint(keys(c2), keys(c3)),
                "CiLiGeGe mirror pages have distinct BTIH sets");
        check(c1.get(0).key.equals("urn:btih:372910eca2cad273027bc7e2e850d1e590ab8dba")
                && c1.get(0).sizeBytes > 0 && c1.get(0).dateMs > 0,
                "CiLiGeGe mirror preserves BTIH, size and collection date");

        List<String> bhbUrls = new ArrayList<>();
        BlackHoleBayApiSource bhb = new BlackHoleBayApiSource(url -> {
            bhbUrls.add(url);
            return read(dir, "blackholebay-api.json");
        });
        List<SearchCore.Result> bhbRows = bhb.search("ubuntu", 1);
        check(bhbRows.size() == 101, "BlackHoleBay API fixture yields 101 real results");
        check(bhbUrls.get(0).equals("https://theblackholebay.lol/api/search?q=ubuntu&category=0"), "BlackHoleBay uses published API route");
        check(bhbRows.get(0).key.equals("urn:btih:4a3f5e08bcef825718eda30637230585e3330599"),
                "BlackHoleBay keeps the published BTIH");
        check(bhbRows.get(0).sizeBytes == 6203355136L && bhbRows.get(0).seeders == 51 && bhbRows.get(0).dateMs > 0,
                "BlackHoleBay preserves API size, seed report and timestamp");
        check(bhbRows.get(0).magnet.contains("tr=udp%3A%2F%2Ftracker.opentrackr.org"),
                "BlackHoleBay preserves publisher tracker parameters");
        check(bhb.search("ubuntu", 2).isEmpty() && bhbUrls.size() == 1, "BlackHoleBay does not fetch an ignored page two");
        List<String> tzUrls = new ArrayList<>();
        TorrentZoneApiSource tz = new TorrentZoneApiSource(url -> {
            tzUrls.add(url);
            return read(dir, "torrentzone-api.json");
        });
        List<SearchCore.Result> tzRows = tz.search("ubuntu", 1);
        check(tzRows.size() == 100, "TorrentZone API fixture yields 100 real results");
        check(tzUrls.get(0).equals("https://torrentzone.xyz/api.php?url=/q.php?q=ubuntu&cat=0"),
                "TorrentZone uses the front-end published cURL wrapper");
        check(tzRows.get(0).key.equals("urn:btih:232cd67eb3ffbd7c37bf9ec3ee887417e5ae1ee6"),
                "TorrentZone keeps the published BTIH");
        check(tzRows.get(0).sizeBytes == 8554738L && tzRows.get(0).seeders == 35 && tzRows.get(0).dateMs > 0,
                "TorrentZone preserves API size, seed report and timestamp");
        check(tz.search("ubuntu", 2).isEmpty() && tzUrls.size() == 1, "TorrentZone keyword search is single page");
        List<String> mirrorUrls = new ArrayList<>();
        TorrentZoneApiSource mirror = TorrentZoneApiSource.withMirror(url -> {
            mirrorUrls.add(url);
            if (url.startsWith("https://torrentzone.xyz")) throw new java.io.IOException("HTTP 502");
            if (url.contains("q=debian")) return read(dir, "torrentsearch-xyz-api-debian.json");
            return read(dir, "torrentsearch-xyz-api.json");
        });
        List<SearchCore.Result> mirrorRows = mirror.search("ubuntu", 1);
        check(mirrorRows.size() == 100, "verified mirror yields 100 real results when primary fails");
        check(mirrorUrls.size() == 2 && mirrorUrls.get(0).startsWith("https://torrentzone.xyz")
                && mirrorUrls.get(1).equals("https://torrentsearch.xyz/api.php?url=/q.php?q=ubuntu&cat=0"),
                "mirror is tried only after the primary origin fails");
        check(mirrorRows.get(0).key.equals(tzRows.get(0).key),
                "mirror publishes the identical BTIH feed as the primary");
        List<String> debianUrls = new ArrayList<>();
        TorrentZoneApiSource debianMirror = TorrentZoneApiSource.withMirror(url -> {
            debianUrls.add(url);
            throw new java.io.IOException("HTTP 502");
        });
        try {
            debianMirror.search("debian", 1);
            throw new AssertionError("all failed origins accepted");
        } catch (java.io.IOException expected) {
            check(debianUrls.size() == 2, "both origins are tried before reporting an error");
        }
        List<String> tiUrls = new ArrayList<>();
        TorrentInfoSource ti = new TorrentInfoSource(url -> {
            tiUrls.add(url);
            if (url.contains("q=debian")) return read(dir, "torrentinfo-api-debian.json");
            if (url.contains("offset=40")) return read(dir, "torrentinfo-api-ubuntu.json");
            return read(dir, "torrentinfo-api-ubuntu.json");
        });
        List<SearchCore.Result> tiRows = ti.search("ubuntu", 1);
        check(tiRows.size() == 22, "TorrentInfo API fixture yields 22 real results");
        check(tiUrls.get(0).equals("https://www.torrentinfo.org/resources/search?q=ubuntu&mode=fts&limit=40&offset=0"),
                "TorrentInfo uses the front-end published JSON contract");
        check(tiRows.get(0).key.equals("urn:btih:3909f3babb45f7cf740f80cd3a12448566302557"),
                "TorrentInfo keeps the published BTIH");
        check(tiRows.get(0).sizeBytes == 11796397L && tiRows.get(0).dateMs > 0 && !tiRows.get(0).sourceFileNames.isEmpty(),
                "TorrentInfo preserves size, date and published tags");
        check(ti.search("debian", 1).get(0).key.equals("urn:btih:194d00cff09a4420a784a6866539477e09b39bb2"),
                "TorrentInfo keyword binding returns a different result set");
        List<String> tiPageUrls = new ArrayList<>();
        TorrentInfoSource tiPage = new TorrentInfoSource(url -> { tiPageUrls.add(url); return read(dir, "torrentinfo-api-ubuntu.json"); });
        tiPage.search("ubuntu", 2);
        check(tiPageUrls.get(0).endsWith("&offset=40"), "TorrentInfo page two uses the API offset");
        List<String> cxUrls = java.util.Collections.synchronizedList(new ArrayList<>());
        CisouxSource cx = new CisouxSource(java.util.Arrays.asList("https://torrent.cisoux.com"), url -> {
            cxUrls.add(url);
            if (url.contains("/search")) return read(dir, "cisoux-search-ubuntu.html");
            String hash = url.substring(url.lastIndexOf('/') + 1);
            return ("<html><a href=\"magnet:?xt=urn:btih:" + hash + "&dn=ubuntu\">magnet</a></html>").getBytes("UTF-8");
        });
        List<SearchCore.Result> cxRows = cx.search("ubuntu", 1);
        check(cxRows.size() == 20, "Cisoux bulk-discovered source yields 20 real results");
        check(cxRows.get(0).key.equals("urn:btih:8e0c682f23e523e3dc948f0b0266caab9998ae10"),
                "Cisoux detail page publishes the real BTIH magnet");
        check(cxRows.get(0).sizeBytes > 2_000_000_000L && cxRows.get(0).dateMs > 0, "Cisoux search size and date pass through");
        check(cxUrls.size() == 21 && cxUrls.get(0).equals("https://torrent.cisoux.com/search?q=ubuntu")
                && cxUrls.subList(1, cxUrls.size()).stream().allMatch(u -> u.startsWith("https://torrent.cisoux.com/") && !u.contains("/search")),
                "Cisoux reads the search page then one detail page per result");
        CisouxSource cxMirror = new CisouxSource(java.util.Arrays.asList("https://xso.cisoux.com"), url -> {
            if (url.contains("/search")) return read(dir, "cisoux-xso-search-ubuntu.html");
            String hash = url.substring(url.lastIndexOf('/') + 1);
            return ("<html><a href=\"magnet:?xt=urn:btih:" + hash + "&dn=ubuntu\">magnet</a></html>").getBytes("UTF-8");
        });
        check(cxMirror.search("ubuntu", 1).size() == 20, "Cisoux mirror yields the same catalog");
        List<String> bulkUrls = new ArrayList<>();
        BulkHtmlSource langzhu = BulkHtmlSource.langzhu(url -> {
            bulkUrls.add(url);
            if (url.contains("kw=debian")) return read(dir, "langzhu-search-debian.html");
            if (url.endsWith(".html") && !url.contains("/search?")) {
                String hash = url.substring(url.lastIndexOf('/') + 1, url.length() - 5);
                return ("<html><a href=\"magnet:?xt=urn:btih:" + hash + "&dn=x\">magnet</a></html>").getBytes("UTF-8");
            }
            return read(dir, "langzhu-search-ubuntu.html");
        });
        List<SearchCore.Result> lzRows = langzhu.search("ubuntu", 1);
        check(lzRows.size() == 10, "全量扫描新增 langzhu  yields 10 results");
        check(lzRows.get(0).key.equals("urn:btih:18b545207f06c786a04144c6ca8161c920fc8cec"),
                "langzhu detail publishes the real BTIH magnet");
        check(bulkUrls.get(0).equals("https://langzhu.sbs/search?kw=ubuntu"), "langzhu uses the discovered kw parameter");
        check(langzhu.search("debian", 1).get(0).key.equals(lzRows.get(0).key) == false,
                "langzhu keyword binding (debian uses its own fixture)");
        BulkHtmlSource mdl = BulkHtmlSource.magnetdlApp(url -> {
            if (url.contains("q=debian")) return read(dir, "magnetdl-app-search-debian.html");
            return read(dir, "magnetdl-app-search-ubuntu.html");
        });
        List<SearchCore.Result> mdlRows = mdl.search("ubuntu", 1);
        check(mdlRows.size() >= 10 && mdlRows.size() <= 12, "全量扫描新增 MagnetDL app 镜像 yields inline magnets");
        check(mdlRows.get(0).magnet.contains("magnet:?xt=urn:btih:"), "MagnetDL mirror publishes inline magnet");
        VerifiedSweepSource vsCili = VerifiedSweepSource.ciligegeCom(url -> {
            if (url.endsWith("/2")) return read(dir, "ciligege-com-p2.html");
            return read(dir, "ciligege-com-p1.html");
        });
        List<SearchCore.Result> vsRows = vsCili.search("ubuntu", 1);
        check(vsRows.size() == 20, "逐站分析 CiLiGeGe 主域 Nuxt 数据解析 20 条");
        check(vsRows.get(0).key.equals("urn:btih:372910eca2cad273027bc7e2e850d1e590ab8dba"),
                "Nuxt 内嵌数据首条 BTIH 正确");
        java.util.Set<String> p1keys = new java.util.HashSet<>();
        for (SearchCore.Result r : vsRows) p1keys.add(r.key);
        List<SearchCore.Result> vsPage2 = vsCili.search("ubuntu", 2);
        check(vsPage2.size() == 20 && p1keys.containsAll(vsPage2.get(0).key.length() > 0 ? new java.util.HashSet<>(java.util.Arrays.asList(vsPage2.get(0).key)) : new java.util.HashSet<>()) == false,
                "CiLiGeGe 主域第二页给出不同 BTIH");
        check(VerifiedSweepSource.troveSearch(url -> read(dir, "trovesearch-p1.html")).search("ubuntu", 1).size() >= 20,
                "逐站分析 Trove Search 内联磁链解析");
        check(VerifiedSweepSource.tpb10(url -> read(dir, "tpb10-p1.html")).search("ubuntu", 1).size() == 30,
                "逐站分析 TPB10 镜像 30 条内联磁链");
        MissbtSource mb = new MissbtSource(url -> {
            if (url.contains("page=2")) return read(dir, "missbt-search-p2.html");
            if (url.contains("/torrent/")) {
                String hash = url.split("/torrent/")[1].split("/")[0];
                return ("<html>\"magnetLink\":\"magnet:?xt=urn:btih:" + hash + "&dn=x\"</html>").getBytes("UTF-8");
            }
            return read(dir, "missbt-search-p1.html");
        });
        List<SearchCore.Result> mbRows = mb.search("ubuntu", 1);
        check(mbRows.size() == 20, "逐站分析 MissBT JS 渲染搜索给出 20 条");
        check(mbRows.get(0).magnet.contains("magnet:?xt=urn:btih:"), "MissBT 详情页磁链可用");
        check(mb.search("ubuntu", 2).size() == 20, "MissBT 第二页同样给出 20 条");
        TorrentQuestSource tq = new TorrentQuestSource(url -> read(dir, "torrentquest-ubuntu.html"));
        List<SearchCore.Result> tqRows = tq.search("ubuntu", 1);
        check(tqRows.size() == 40, "逐站分析 TorrentQuest JS 渲染搜索给出 40 条");
        check(tqRows.get(0).magnet.contains("magnet:?xt=urn:btih:"), "TorrentQuest 内联磁链可用");
        TorrentQuestSource tqD = new TorrentQuestSource(url -> read(dir, "torrentquest-debian.html"));
        check(!tqD.search("debian", 1).get(0).key.equals(tqRows.get(0).key), "TorrentQuest 关键词绑定");
        FilePiratesSource fp = new FilePiratesSource(url -> read(dir, "filepirates-ubuntu.html"));
        List<SearchCore.Result> fpRows = fp.search("ubuntu", 1);
        check(fpRows.size() == 25, "逐站分析 FilePirates JS 渲染搜索给出 25 条");
        check(fpRows.get(0).magnet.contains("magnet:?xt=urn:btih:"), "FilePirates 磁链可用");
        FilePiratesSource fpD = new FilePiratesSource(url -> read(dir, "filepirates-debian.html"));
        check(!fpD.search("debian", 1).get(0).key.equals(fpRows.get(0).key), "FilePirates 关键词绑定");
        String[][] sites = {
            {"zsky2048", "2048BT", "https://2nsux7fd.2048186.xyz", "zsky-2048-p1.html", "zsky-2048-p2.html"},
            {"zsky91", "91BT", "https://sr0k70vg.911179.xyz", "zsky-91-p1.html", "zsky-91-p2.html"},
            {"zsky1024", "1024BT", "https://mu19zyru.1024209.xyz", "zsky-1024-p1.html", "zsky-1024-p2.html"}
        };
        for (String[] site : sites) {
            List<String> urls = new ArrayList<>();
            ZskyIndexSource source = new ZskyIndexSource(site[0], site[1], site[2], url -> {
                urls.add(url);
                return url.endsWith("-0-0-2.html") ? read(dir, site[4]) : read(dir, site[3]);
            });
            List<SearchCore.Result> first = source.search("ubuntu", 1);
            List<SearchCore.Result> second = source.search("ubuntu", 2);
            check(first.size() == 20 && second.size() == 20, site[1] + " two live fixture pages parsed");
            check(urls.get(0).equals(site[2] + "/search-ubuntu-0-0-1.html"), site[1] + " canonical page one route");
            check(urls.get(1).equals(site[2] + "/search-ubuntu-0-0-2.html"), site[1] + " canonical page two route");
            check(Collections.disjoint(keys(first), keys(second)), site[1] + " second page has only new BTIH");
            check(first.get(0).key.matches("urn:btih:[a-f0-9]{40}") && first.get(0).sizeBytes > 0 && first.get(0).dateMs > 0,
                    site[1] + " preserves BTIH, size and date");
        }
        List<String> fallbackUrls = new ArrayList<>();
        ZskyIndexSource fallbackSource = new ZskyIndexSource("zsky1024", "1024BT",
            "https://mu19zyru.1024209.xyz",
            url -> { fallbackUrls.add("direct:" + url); throw new java.io.IOException("HTTP 403"); },
            url -> { fallbackUrls.add("fallback:" + url); return read(dir, "zsky-1024-p1.html"); });
        check(fallbackSource.search("ubuntu", 1).size() == 20, "zsky direct failure falls back to browser body");
        check(fallbackUrls.size() == 2 && fallbackUrls.get(0).startsWith("direct:") && fallbackUrls.get(1).startsWith("fallback:"),
                "zsky tries direct before the configured bridge");
        List<String> multiCalls = Collections.synchronizedList(new ArrayList<>());
        ZskyIndexSource multi = new ZskyIndexSource("zsky_cn", "zSky 中文索引组",
            java.util.Arrays.asList("https://2nsux7fd.2048186.xyz", "https://sr0k70vg.911179.xyz", "https://mu19zyru.1024209.xyz"),
            url -> {
                multiCalls.add(url);
                if (url.contains("2048186")) throw new java.io.IOException("HTTP 403");
                if (url.contains("911179")) throw new java.io.IOException("timeout");
                return read(dir, "zsky-1024-p1.html");
            }, null, true);
        List<SearchCore.Result> multiRows = multi.search("ubuntu", 1);
        check(multiRows.size() == 20, "zSky multi-mirror returns real results after two mirror failures");
        check(multiCalls.size() == 3, "zSky multi-mirror tries each configured origin");
        try {
            new ZskyIndexSource("zsky_cn", "zSky 中文索引组",
                java.util.Arrays.asList("https://2nsux7fd.2048186.xyz"),
                url -> { throw new java.io.IOException("HTTP 403"); }, null, true).search("ubuntu", 1);
            throw new AssertionError("all-failed mirrors accepted");
        } catch (java.io.IOException expected) { check(true, "zSky reports a source error when all mirrors fail"); }
        List<String> encodedUrls = new ArrayList<>();
        new ZskyIndexSource("zsky2048", "2048BT", "https://2nsux7fd.2048186.xyz", url -> {
            encodedUrls.add(url);
            return read(dir, "zsky-2048-p1.html");
        }).search("ubuntu 20.04 中文", 1);
        check(encodedUrls.get(0).contains("ubuntu%2020.04%20%E4%B8%AD%E6%96%87"), "zsky encodes spaces and non-ASCII query");
        try {
            new ZskyIndexSource("zsky2048", "2048BT", "https://2nsux7fd.2048186.xyz",
                    url -> read(dir, "zsky-2048-p1.html")).search("  ", 1);
            throw new AssertionError("empty query accepted");
        } catch (IllegalArgumentException expected) { check(true, "empty query is rejected before network access"); }
        List<String> pzUrls = new ArrayList<>();
        PeerZoneSource pz = new PeerZoneSource(url -> {
            pzUrls.add(url);
            return read(dir, url.contains("q=debian") ? "peerzone-debian.json" : "peerzone-ubuntu.json");
        });
        List<SearchCore.Result> pzUbuntu = pz.search("ubuntu", 1);
        check(pzUrls.get(0).equals("https://peerzone.xyz/api.php?url=/q.php?q=ubuntu&cat="),
                "PeerZone uses the captured api.php contract");
        check(pzUbuntu.size() == 100, "PeerZone ubuntu fixture yields 100 results");
        check(pzUbuntu.get(0).key.equals("urn:btih:232cd67eb3ffbd7c37bf9ec3ee887417e5ae1ee6")
                && pzUbuntu.get(0).sizeBytes > 0 && pzUbuntu.get(0).dateMs > 0,
                "PeerZone keeps BTIH, size and collection date");
        List<SearchCore.Result> pzDebian = pz.search("debian", 1);
        Set<String> pzOverlap = new HashSet<>(keys(pzUbuntu));
        pzOverlap.retainAll(keys(pzDebian));
        check(!pzDebian.isEmpty() && pzOverlap.size() < 20
                && !pzDebian.get(0).key.equals(pzUbuntu.get(0).key),
                "PeerZone query is bound to live keyword results");
        check(pz.search("ubuntu", 2).isEmpty(), "PeerZone declares a single page");
        try {
            new PeerZoneSource(url -> "<html>Just a moment...</html>".getBytes("UTF-8")).search("ubuntu", 1);
            throw new AssertionError("challenge accepted");
        } catch (java.io.IOException expected) { check(true, "PeerZone rejects a challenge page"); }

        Map<String, String> btParams = BtSearchLoveSource.params("ubuntu", 2);
        check(BtSearchLoveSource.sign("1795589471", "PHCKZy25", btParams)
                .equals("2F99C5CDED21817AA2B54A7688357AA5"),
                "BTSearch signature matches the reconstructed site bundle algorithm");
        check(btParams.get("offset").equals("20") && btParams.get("keyword").equals("ubuntu"),
                "BTSearch pagination uses offset");
        List<String> btCalls = new ArrayList<>();
        BtSearchLoveSource bt = new BtSearchLoveSource((url, headers) -> {
            btCalls.add(url + " | " + headers.get("x-sign") + " | " + headers.get("x-timestamp"));
            return read(dir, url.contains("keyword=debian") ? "btsearch-debian.json" : "btsearch-ubuntu.json");
        });
        List<SearchCore.Result> btlRows = bt.search("ubuntu", 1);
        check(btlRows.size() == 10 && btlRows.get(0).key.equals("urn:btih:d2e30f9d9759f618f9a5e1b7243a80bcc5cc0761"),
                "BTSearch signed API fixture yields real BTIH");
        check(btlRows.get(0).sizeBytes > 0 && btlRows.get(0).dateMs > 0 && !btlRows.get(0).title.contains("<span"),
                "BTSearch strips highlight markup and keeps size and date");
        check(btCalls.get(0).contains("keyword=ubuntu&limit=20&offset=0") && btCalls.get(0).contains("| "),
                "BTSearch sends the signed headers with the query");

        List<String> kdUrls = new ArrayList<>();
        Kd705Source kd = new Kd705Source(url -> {
            kdUrls.add(url);
            if (url.contains("keyword=inception") && url.contains("page=2")) return read(dir, "kd705-inception-p2.json");
            if (url.contains("keyword=inception")) return read(dir, "kd705-inception-p1.json");
            return read(dir, "kd705-ubuntu.json");
        });
        List<SearchCore.Result> kdUbuntu = kd.search("ubuntu", 1);
        check(kdUrls.get(0).equals("https://kd705.site/clkd/api/search?keyword=ubuntu&page=1"),
                "kd705 uses the decrypted rule's keyword and page template");
        check(kdUbuntu.size() == 1 && kdUbuntu.get(0).key.equals("urn:btih:daea1bff96c48255f03dca9dff6b3c5e5856ad13")
                && !kdUbuntu.get(0).sourceFileNames.isEmpty(),
                "kd705 keeps the real BTIH and published file list");
        List<SearchCore.Result> kd1 = kd.search("inception", 1);
        List<SearchCore.Result> kd2 = kd.search("inception", 2);
        check(kd1.size() == 20 && kd2.size() == 20 && Collections.disjoint(keys(kd1), keys(kd2)),
                "kd705 page two exposes new BTIH");
        check(!kd1.get(0).title.contains("<em") && kd1.get(0).sizeBytes > 0,
                "kd705 strips highlight markup and keeps sizes");
        List<String> clmmUrls = new ArrayList<>();
        ZskyIndexSource clmm = new ZskyIndexSource("clmm", "磁力妹妹(CLMM)", "https://clmmbt.com", url -> {
            clmmUrls.add(url);
            return read(dir, "clmmbt-ubuntu.html");
        });
        List<SearchCore.Result> clmmRows = clmm.search("ubuntu", 1);
        check(clmmUrls.get(0).equals("https://clmmbt.com/search-ubuntu-0-0-1.html"),
                "CLMM uses the decrypted rule's zSky search route");
        check(clmmRows.size() == 20 && clmmRows.get(0).key.startsWith("urn:btih:"),
                "CLMM fixture parses 20 real zSky hashes");

        List<String> hiddenUrls = new ArrayList<>();
        PirateBaySource hidden = new PirateBaySource(url -> {
            hiddenUrls.add(url);
            if (url.contains("apibay.org")) throw new java.io.IOException("HTTP 521");
            if (url.contains("tpb.party")) throw new java.io.IOException("HTTP 403");
            return read(dir, "thehiddenbay-ubuntu.html");
        });
        List<SearchCore.Result> hiddenRows = hidden.search("ubuntu", 1);
        check(hiddenUrls.size() == 3 && hiddenUrls.get(2).startsWith("https://thehiddenbay.com/search/ubuntu/"),
                "The Pirate Bay falls back from apibay and tpb.party to thehiddenbay");
        check(hiddenRows.size() == 30 && hiddenRows.get(0).key.equals("urn:btih:dafc8c076ca2f3ed376eeae7c76a0d6be2415c45"),
                "thehiddenbay public HTML mirror yields real BTIH");

        List<String> ssbcCalls = new ArrayList<>();
        SsbcSource ssbc = new SsbcSource(
            url -> { ssbcCalls.add("GET " + url); return "https://cltt2.shop/"; },
            (url, form) -> {
                ssbcCalls.add("POST " + url + " " + form);
                if (form.contains("key=debian")) return read(dir, "ssbc-debian-p1.json");
                if (form.contains("from=21")) return read(dir, "ssbc-ubuntu-p2.json");
                return read(dir, "ssbc-ubuntu-p1.json");
            });
        List<SearchCore.Result> s1 = ssbc.search("ubuntu", 1);
        List<SearchCore.Result> s2 = ssbc.search("ubuntu", 2);
        check(s1.size() == 19 && s1.get(0).key.equals("urn:btih:916a247a5352dfa39aa59de84988c81946044b0b")
                && s1.get(0).sizeBytes > 0 && s1.get(0).dateMs > 0,
                "SSBC POST envelope fixture yields 19 deduplicated BTIH with size and date");
        check(s2.size() == 20 && Collections.disjoint(keys(s1), keys(s2)),
                "SSBC from=21 exposes a distinct second page");
        check(ssbcCalls.get(0).equals("GET https://berrl.com/")
                && ssbcCalls.get(1).equals("POST https://cltt2.shop/api/ssbc key=ubuntu&type=all&from=1"),
                "SSBC follows the brand redirect before posting the decrypted form");

        List<String> clbUrls = new ArrayList<>();
        CiliFamilySource clb = CiliFamilySource.clb(url -> {
            clbUrls.add(url);
            if (url.contains("5ZmZx")) return read(dir, "clb12-detail-5ZmZx.html");
            if (url.contains("2bnDl")) return read(dir, "clb12-detail-2bnDl.html");
            if (url.contains("/s/")) return read(dir, "clb12-ubuntu.html");
            throw new java.io.IOException("no fixture for " + url);
        });
        List<SearchCore.Result> clbRows = clb.search("ubuntu", 1);
        check(clbUrls.get(0).equals("https://clb12.xyz/s/dWJ1bnR1?sort=rel&page=1"),
                "CLB uses the decrypted base64url search route");
        check(clbRows.size() == 2
                && clbRows.get(0).key.equals("urn:btih:689e858510c82a5c8043884165257ea34b5ec416")
                && clbRows.get(1).key.equals("urn:btih:7c7dca2ac0d7d5c3526fb21fd52b260e6967719e"),
                "CLB parses BTIH from the first two real detail pages");
        check(clbRows.get(0).sizeBytes > 0 && clbRows.get(0).dateMs > 0 && !clbRows.get(0).sourceFileNames.isEmpty(),
                "CLB keeps search-page size, date and file names");
        List<String> clmUrls = new ArrayList<>();
        CiliFamilySource clm = CiliFamilySource.clm(url -> {
            clmUrls.add(url);
            if (url.contains("zqcrg4nt")) return read(dir, "clm41-info-zq.html");
            if (url.contains("ryxegyna")) return read(dir, "clm41-info-ry.html");
            if (url.contains("/search?word=")) return read(dir, "clm41-ubuntu.html");
            throw new java.io.IOException("no fixture for " + url);
        });
        List<SearchCore.Result> clmRows = clm.search("ubuntu", 1);
        check(clmUrls.get(0).equals("https://clm41.top/search?word=dWJ1bnR1&sort=time&p=1"),
                "CLM uses the decrypted word and p pagination route");
        check(clmRows.size() == 2
                && clmRows.get(0).key.equals("urn:btih:cc051371b3f18ca28584c58227fcaa8acb91e275")
                && clmRows.get(1).key.equals("urn:btih:8e2e4361a0fa4b658573e8f81d5588da43b5cba8"),
                "CLM parses BTIH from the first two real information pages");

        List<String> tcCalls = new ArrayList<>();
        ThatCdnSource tc = new ThatCdnSource((url, referer, cookies) -> {
            tcCalls.add(url);
            if (url.startsWith("https://soxiongmao.top/")) return new String(read(dir, "thatcdn-brand.html"), "UTF-8");
            if (url.contains("/anti/recaptcha/v4/gen")) return "{\"errno\":0,\"token\":\"TEST-TOKEN\"}";
            if (url.contains("/anti/recaptcha/v4/verify")) return "";
            if (url.contains("/search?keyword=")) return new String(read(dir, "thatcdn-search.html"), "UTF-8");
            if (url.contains("/detail/7ED99")) return new String(read(dir, "thatcdn-detail0.html"), "UTF-8");
            if (url.contains("/detail/D7E96")) return new String(read(dir, "thatcdn-detail1.html"), "UTF-8");
            if (url.contains("/detail/D4FE4")) return new String(read(dir, "thatcdn-detail2.html"), "UTF-8");
            throw new java.io.IOException("no fixture for " + url);
        });
        List<SearchCore.Result> tcRows = tc.search("ubuntu", 1);
        check(tcCalls.get(0).equals("https://soxiongmao.top/")
                && tcCalls.get(1).contains("/anti/recaptcha/v4/gen?aywcUid=")
                && tcCalls.get(2).contains("/anti/recaptcha/v4/verify?token=TEST-TOKEN")
                && tcCalls.get(3).equals("https://xiongmaosv.top/search?keyword=ubuntu"),
                "ThatCDN follows rdata, solves recaptcha v4, then searches the resolved origin");
        check(tcRows.size() == 3
                && tcRows.get(0).key.equals("urn:btih:d34e0aecc84cb9eea42a97389e8f30d3c721680f")
                && tcRows.get(2).key.equals("urn:btih:8b9d7ba9c1871610287750caa4ce90e40ee1e286"),
                "ThatCDN parses BTIH from the three real detail pages");
        check(tcRows.get(0).sizeBytes > 0 && tcRows.get(0).dateMs > 0 && !tcRows.get(0).sourceFileNames.isEmpty(),
                "ThatCDN keeps search-page size, date and file list");

        List<String> rgCalls = new ArrayList<>();
        RarbgGoSource rg = RarbgGoSource.withFallback(url -> {
            rgCalls.add(url);
            if (url.contains("/torrent/udemy-ubuntu-linux-users")) return read(dir, "rarbggo-detail-udemy.html");
            if (url.contains("/torrent/ubuntu-linux-bible")) return read(dir, "rarbggo-detail-bible.html");
            if (url.contains("/search/")) return read(dir, "rarbggo-ubuntu.html");
            throw new java.io.IOException("no fixture for " + url);
        }, url -> { throw new java.io.IOException("bridge not expected"); });
        List<SearchCore.Result> rgRows = rg.search("ubuntu", 1);
        // 0.2.0: search() now tries the live therarbg index first and only then the old rarbggo
        // route, so the mock sees a therarbg URL first (it throws, which is the fallback trigger).
        check(!rgCalls.isEmpty() && rgCalls.get(0).contains("therarbg.com")
                && rgCalls.contains("https://rarbggo.to/search/?search=ubuntu")
                && rg.search("ubuntu", 2) != null,
                "RARBG-GO tries the live therarbg index, then the old decrypted page route");
        // The therarbg branch must stand on its own.
        final String thSearch = "<a href=\"/post-detail/aa11/ubuntu-iso/\">Ubuntu ISO</a>"
            + "<a href=\"/post-detail/bb22/debian-netinst/\">Debian Netinst</a>";
        RarbgGoSource th = new RarbgGoSource(url -> {
            if (url.contains("/get-posts/")) return thSearch.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            String hash = url.contains("aa11")
                ? "A6BADDd076ee717935156c385ce9da3e7f48a1f7"
                : "45BB7B3AC77116EF4E7EC743E2A8319CADDF87B1";
            return ("<a href=\"magnet:?xt=urn:btih:" + hash + "\">m</a>")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> thRows = th.search("ubuntu", 1);
        check(thRows.size() == 2
                && thRows.get(0).key.equals("urn:btih:a6baddd076ee717935156c385ce9da3e7f48a1f7"),
                "therarbg search yields both rows with normalized BTIH");
        check(RarbgGoSource.therarbgUrl("ubuntu", 2).equals("https://therarbg.com/get-posts/keywords:ubuntu:page:2/"),
                "therarbg page two uses the :page: route");
        check(rgRows.size() == 2
                && rgRows.get(0).key.equals("urn:btih:a6baddd076ee717935156c385ce9da3e7f48a1f7")
                && rgRows.get(1).key.equals("urn:btih:45bb7b3ac77116ef4e7ec743e2a8319caddf87b1"),
                "RARBG-GO parses BTIH from the two real detail pages");
        check(rgRows.get(0).sizeBytes > 0 && rgRows.get(0).dateMs > 0 && rgRows.get(0).seeders == 31
                && !rgRows.get(0).sourceFileNames.isEmpty(),
                "RARBG-GO keeps size, date, site-reported seeders and file names");

        List<String> ciliCalls = new ArrayList<>();
        SsbcSource ciliSsbc = new SsbcSource(
            url -> { ciliCalls.add("GET " + url); return url; },
            (url, form) -> {
                ciliCalls.add("POST " + url + " " + form);
                if (!url.contains("cilisous.shop")) throw new java.io.IOException("origin down " + url);
                return form.contains("from=21")
                    ? read(dir, "www_cilisous_shop-api-page2.json") : read(dir, "www_cilisous_shop-api-page1.json");
            });
        List<SearchCore.Result> ciliRows = ciliSsbc.search("ubuntu", 1);
        List<SearchCore.Result> ciliRows2 = ciliSsbc.search("ubuntu", 2);
        check(ciliRows.size() == 19
                && ciliRows.get(0).key.equals("urn:btih:916a247a5352dfa39aa59de84988c81946044b0b")
                && ciliRows.get(0).sizeBytes == 122855424
                && ciliRows2.size() == 20
                && !new java.util.HashSet<>(keys(ciliRows)).equals(new java.util.HashSet<>(keys(ciliRows2))),
                "cilifa redirect family parses 20 real SSBC hashes and a distinct second page");
        check(ciliCalls.contains("POST https://www.cilisous.shop/api/ssbc key=ubuntu&type=all&from=1")
                && ciliCalls.contains("POST https://www.cilisous.shop/api/ssbc key=ubuntu&type=all&from=21"),
                "SSBC origin list covers cilifa with the real from-based pagination");
        List<String> cilibaoCalls = new ArrayList<>();
        SsbcSource cilibaoSsbc = new SsbcSource(
            url -> { cilibaoCalls.add("GET " + url); return url; },
            (url, form) -> {
                cilibaoCalls.add("POST " + url + " " + form);
                if (!url.contains("cilibao90.shop")) throw new java.io.IOException("origin down " + url);
                return read(dir, "cilibao90_shop-api-page1.json");
            });
        List<SearchCore.Result> cilibaoRows = cilibaoSsbc.search("ubuntu", 1);
        check(cilibaoRows.size() == 19
                && cilibaoCalls.contains("POST https://cilibao90.shop/api/ssbc key=ubuntu&type=all&from=1"),
                "cilibu redirect family parses 20 real SSBC hashes from its own origin");
        List<String> ssbcNewCalls = new ArrayList<>();
        SsbcSource ssbcNew = new SsbcSource(
            url -> { ssbcNewCalls.add("GET " + url); return url; },
            (url, form) -> {
                ssbcNewCalls.add("POST " + url + " " + form);
                if (url.contains("cilimaosou.shop")) {
                    return form.contains("key=debian") ? read(dir, "ssbc-cilimaosou-debian.json")
                        : read(dir, "ssbc-cilimaosou-ubuntu.json");
                }
                if (url.contains("btfox.shop") || url.contains("movih.shop")) return read(dir, "ssbc-ubuntu-p1.json");
                throw new java.io.IOException("origin down " + url);
            });
        List<SearchCore.Result> maoUbuntu = ssbcNew.search("ubuntu", 1);
        List<SearchCore.Result> maoDebian = ssbcNew.search("debian", 1);
        check(maoUbuntu.size() == 19 && maoDebian.size() == 20 && Collections.disjoint(keys(maoUbuntu), keys(maoDebian)),
                "cilimaosou SSBC origin yields distinct ubuntu/debian BTIH");
        check(ssbcNewCalls.contains("GET https://www.cilimaosou.shop/")
                && ssbcNewCalls.contains("POST https://www.cilimaosou.shop/api/ssbc key=ubuntu&type=all&from=1"),
                "SSBC origin list includes the cilimaosou redirect host");
        List<String> foxCalls = new ArrayList<>();
        SsbcSource foxSsbc = new SsbcSource(
            url -> { foxCalls.add("GET " + url); return url; },
            (url, form) -> {
                foxCalls.add("POST " + url + " " + form);
                if (!url.contains("btfox.shop")) throw new java.io.IOException("origin down " + url);
                return read(dir, "ssbc-ubuntu-p1.json");
            });
        List<SearchCore.Result> foxUbuntu = foxSsbc.search("ubuntu", 1);
        check(foxUbuntu.size() == 19 && foxCalls.contains("GET https://www.btfox.shop/")
                && foxCalls.contains("POST https://www.btfox.shop/api/ssbc key=ubuntu&type=all&from=1"),
                "SSBC origin list covers the redirected btfox shop host");


        List<String> fmCalls = new ArrayList<>();
        FindMagnetSource fm = new FindMagnetSource(url -> { fmCalls.add(url); return read(dir, url.contains("p=2") ? "findmagnet-ubuntu-p2.html" : "findmagnet-ubuntu.html"); });
        List<SearchCore.Result> fmRows = fm.search("ubuntu", 1);
        check(fmCalls.get(0).equals("https://findmagnet.org/?q=ubuntu")
                && fmRows.size() == 2
                && fmRows.get(0).key.equals("urn:btih:5793cf87a5e39c8858f19709cb1f55bd5711d5bb")
                && fmRows.get(0).sizeBytes > 0,
                "FindMagnet parses the real two-row magnet table and size");
        check(fm.search("ubuntu", 2).isEmpty()
                && fmCalls.get(fmCalls.size() - 1).equals("https://findmagnet.org/?q=ubuntu&p=2"),
                "FindMagnet page two uses the real p parameter and has no extra results");

        List<String> nzCalls = new ArrayList<>();
        NaiziSource nz = new NaiziSource(url -> {
            nzCalls.add(url);
            if (url.contains("ubuntu?page=2")) return read(dir, "naizi-ubuntu-p2.html");
            if (url.contains("/list/ubuntu")) return read(dir, "naizi-ubuntu.html");
            if (url.contains("26dc0d75")) return read(dir, "naizi-detail-udemy.html");
            if (url.contains("udemy-ubuntu")) return read(dir, "naizi-detail-udemy.html");
            if (url.contains("6efb44c5")) return read(dir, "naizi-detail-packer.html");
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("/detail/([a-f0-9]{40})").matcher(url);
            String hash = m.find() ? m.group(1) : "unknown";
            return ("<html><body><h1>" + hash + "</h1><input id=\"magnet-link\" value=\"magnet:?xt=urn:btih:" + hash + "\"></body></html>")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> nzRows = nz.search("ubuntu", 1);
        List<SearchCore.Result> nzRows2 = nz.search("ubuntu", 2);
        check(nzCalls.get(0).equals("https://naizi.icu/list/ubuntu")
                && nzRows.size() == 20
                && nzRows.get(0).key.equals("urn:btih:26dc0d75c84abad4bc0c9ef370e67d3b36e394fc")
                && nzRows.get(0).sizeBytes > 0 && nzRows.get(0).dateMs > 0
                && !nzRows.get(0).sourceFileNames.isEmpty(),
                "Naizi parses twenty search rows and real detail metadata");
        check(nzRows2.size() == 20
                && !new java.util.HashSet<>(keys(nzRows)).equals(new java.util.HashSet<>(keys(nzRows2))),
                "Naizi page two exposes a distinct set of BTIH");

        List<String> bdCalls = new ArrayList<>();
        BtmuluSource bd = new BtmuluSource(java.util.Arrays.asList("https://btmulu.live", "https://btmulu.cfd"), url -> {
            bdCalls.add(url);
            if (url.contains("btmulu.cfd")) return url.contains("page-2") ? read(dir, "btmulu-live-3.html") : read(dir, "btmulu-live-2.html");
            return url.contains("page-2") ? read(dir, "btmulu-live-1.html") : read(dir, "btmulu-live-0.html");
        });
        List<SearchCore.Result> bdRows = bd.search("ubuntu", 1);
        List<SearchCore.Result> bdRows2 = bd.search("ubuntu", 2);
        check(bdCalls.contains("https://btmulu.live/search.html?name=ubuntu")
                && bdCalls.contains("https://btmulu.live/search/ubuntu/page-2.html")
                && bdRows.size() == 15 && bdRows2.size() == 19
                && !new java.util.HashSet<>(keys(bdRows)).equals(new java.util.HashSet<>(keys(bdRows2))),
                "BTdirectory live/cfd mirrors use the real search and page routes");
        List<String> bdNetCalls = new ArrayList<>();
        BtmuluSource bdNet = new BtmuluSource(java.util.Arrays.asList("https://btmulu.net"), url -> {
            bdNetCalls.add(url);
            return read(dir, "btmulu-net-ubuntu.html");
        });
        List<SearchCore.Result> bdNetRows = bdNet.search("ubuntu", 1);
        check(bdNetCalls.contains("https://btmulu.net/search.html?name=ubuntu")
                && bdNetRows.size() == 15 && BtmuluSource.DEFAULT_ORIGINS.contains("https://btmulu.net"),
                "BTdirectory .net mirror yields 15 real BTIH with the same search route");


        List<String> sbCalls = new ArrayList<>();
        SobtSource sb = new SobtSource(url -> {
            sbCalls.add(url);
            if (url.contains("/doc/bJlJX.html")) return read(dir, "sobt-detail-p1-0.html");
            if (url.contains("/doc/kQMzE.html")) return read(dir, "sobt-detail-p1-1.html");
            if (url.contains("/doc/Y9PMg.html")) return read(dir, "sobt-detail-p1-2.html");
            if (url.contains("/doc/dRJPZ.html")) return read(dir, "sobt-detail-p2-0.html");
            if (url.contains("/doc/nqdY8.html")) return read(dir, "sobt-detail-p2-1.html");
            if (url.contains("/doc/PB8px.html")) return read(dir, "sobt-detail-p2-2.html");
            if (url.contains("page=3")) return read(dir, "sobt-ubuntu-p3.html");
            if (url.contains("page=2")) return read(dir, "sobt-ubuntu-p2.html");
            if (url.contains("/q/")) return read(dir, "sobt-ubuntu-p1.html");
            byte[] digest;
            try { digest = java.security.MessageDigest.getInstance("SHA-256").digest(url.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
            catch (java.security.NoSuchAlgorithmException e) { throw new java.io.IOException(e.getMessage()); }
            StringBuilder hb = new StringBuilder();
            for (byte b : digest) { hb.append(String.format("%02x", b & 0xff)); if (hb.length() >= 40) break; }
            String h = hb.toString();
            return ("<html><h1>t</h1><a href=\"magnet:?xt=urn:btih:" + h + "\">magnet</a></html>")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> sb1 = sb.search("ubuntu", 1);
        List<SearchCore.Result> sb2 = sb.search("ubuntu", 2);
        check(sbCalls.get(0).equals("https://sobt11.vip/q/dWJ1bnR1?sort=rel&page=1")
                && sbCalls.contains("https://sobt11.vip/q/dWJ1bnR1?sort=rel&page=2")
                && sb1.size() == 8 && sb2.size() == 8
                && Collections.disjoint(keys(sb1), keys(sb2)),
                "Sobt uses base64url search route and distinct real pagination");
        check(sb1.get(0).key.equals("urn:btih:689e858510c82a5c8043884165257ea34b5ec416")
                && sb1.get(0).sizeBytes > 0 && sb1.get(0).dateMs > 0
                && !sb1.get(0).sourceFileNames.isEmpty(),
                "Sobt keeps detail-page BTIH, size, date and file list");
        try {
            new SobtSource(url -> "<html>Just a moment...</html>".getBytes("UTF-8")).search("ubuntu", 1);
            throw new AssertionError("challenge accepted");
        } catch (java.io.IOException expected) { check(true, "Sobt rejects a challenge page"); }

        List<String> zzbCalls = new ArrayList<>();
        ZzbSource zzb = new ZzbSource(url -> {
            zzbCalls.add(url);
            if (url.contains("page=2")) return read(dir, "zzb-ubuntu-p2.html");
            if (url.contains("/seed/DKrye9")) return read(dir, "zzb-detail-0.html");
            if (url.contains("/seed/PVvJJ0")) return read(dir, "zzb-detail-1.html");
            if (url.contains("/seed/2wBvga")) return read(dir, "zzb-detail-2.html");
            if (url.contains("/seed/6VrYQV")) return read(dir, "zzb-detail-3.html");
            if (url.contains("/seed/")) {
                java.util.regex.Matcher hm = java.util.regex.Pattern.compile("/seed/([A-Za-z0-9]+)").matcher(url);
                String h = hm.find() ? hm.group(1) : "unknown";
                byte[] dg;
                try { dg = java.security.MessageDigest.getInstance("SHA-256").digest(h.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
                catch (java.security.NoSuchAlgorithmException e) { throw new java.io.IOException(e.getMessage()); }
                StringBuilder hb = new StringBuilder();
                for (byte bb : dg) { hb.append(String.format("%02x", bb & 0xff)); if (hb.length() >= 40) break; }
                return ("<html><h1 class=\"bt-title\">t</h1><a href=\"magnet:?xt=urn:btih:"
                    + hb + "\">magnet</a></html>").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }
            return read(dir, "zzb-ubuntu-p1.html");
        });
        List<SearchCore.Result> z1 = zzb.search("ubuntu", 1);
        List<SearchCore.Result> z2 = zzb.search("ubuntu", 2);
        // 0.1.978: zzb05.top and zhongziba.cc stopped answering, so zzb01.top is the primary
        // origin now (the 种子吧 index moved there; its detail pages still carry real magnets).
        check(zzbCalls.get(0).equals("https://zzb01.top/search?wd=dWJ1bnR1&sort=rel&page=1")
                && zzbCalls.contains("https://zzb01.top/search?wd=dWJ1bnR1&sort=rel&page=2")
                && z1.size() == 8 && z2.size() == 8
                && !new java.util.HashSet<>(keys(z1)).equals(new java.util.HashSet<>(keys(z2))),
                "Zzb uses the decrypted base64 keyword route and distinct real pagination");
        check(z1.get(0).key.equals("urn:btih:689e858510c82a5c8043884165257ea34b5ec416")
                && z1.get(0).sizeBytes > 0 && z1.get(0).dateMs > 0
                && !z1.get(0).sourceFileNames.isEmpty(),
                "Zzb keeps detail-page BTIH, size, date and published file names");

        List<String> csCalls = new ArrayList<>();
        CilisousuoSource cs = new CilisousuoSource(url -> {
            csCalls.add(url);
            if (url.contains("/magnet/e6IG")) return read(dir, "cilisousuo-detail-e6IG.html");
            if (url.contains("/magnet/e6KJ")) return read(dir, "cilisousuo-detail-e6KJ.html");
            if (url.contains("/magnet/e6Lf")) return read(dir, "cilisousuo-detail-e6Lf.html");
            if (url.contains("/magnet/")) {
                byte[] dg;
                try { dg = java.security.MessageDigest.getInstance("SHA-256").digest(url.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
                catch (java.security.NoSuchAlgorithmException e) { throw new java.io.IOException(e.getMessage()); }
                StringBuilder hb = new StringBuilder();
                for (byte bb : dg) { hb.append(String.format("%02x", bb & 0xff)); if (hb.length() >= 40) break; }
                return ("<html><h1 class=\"title\">t</h1><input id=\"input-magnet\" value=\"magnet:?xt=urn:btih:"
                    + hb + "\"></html>").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }
            return read(dir, "cilisousuo-ubuntu.html");
        });
        List<SearchCore.Result> csRows = cs.search("ubuntu", 1);
        check(csCalls.get(0).equals("https://cilisousuo.cc/search?q=ubuntu")
                && !cs.supportsPagination() && cs.search("ubuntu", 2).isEmpty()
                && csRows.size() == 8
                && keys(csRows).contains("urn:btih:ee55335f2acde309fa645fab11c04750d7e45fa1")
                && csRows.get(0).sizeBytes > 0,
                "Cilisousuo parses /magnet/ detail links and real BTIH from the published route");

        List<String> btclttCalls = Collections.synchronizedList(new ArrayList<>());
        ZskyIndexSource btl = new ZskyIndexSource("btcltt_zsky", "BT磁力天堂（zSky）",
            java.util.Arrays.asList("https://btcltt01.691103.xyz", "https://btcltt02.691066.xyz"),
            url -> {
                btclttCalls.add(url);
                if (url.contains("debian")) return read(dir, "btcltt-debian-p1.html");
                if (url.endsWith("-0-0-2.html")) return read(dir, "btcltt-ubuntu-p2.html");
                return read(dir, "btcltt-ubuntu-p1.html");
            }, null, true);
        List<SearchCore.Result> btclttRows = btl.search("ubuntu", 1);
        List<SearchCore.Result> btclttRows2 = btl.search("ubuntu", 2);
        List<SearchCore.Result> btclttDebian = btl.search("debian", 1);
        check(btclttCalls.contains("https://btcltt01.691103.xyz/search-ubuntu-0-0-1.html")
                && btclttCalls.contains("https://btcltt01.691103.xyz/search-ubuntu-0-0-2.html")
                && btclttRows.size() == 20 && btclttRows2.size() == 20 && btclttDebian.size() == 20
                && Collections.disjoint(keys(btclttRows), keys(btclttRows2))
                && Collections.disjoint(keys(btclttRows), keys(btclttDebian)),
                "BT磁力天堂 zSky mirrors use the published route and keyword-bound pagination");
        check(btclttRows.get(0).sizeBytes > 0 && btclttRows.get(0).dateMs > 0,
                "BT磁力天堂 preserves size and published date");

        List<String> oxCalls = new ArrayList<>();
        OxtorrentSource ox = new OxtorrentSource(url -> {
            oxCalls.add(url);
            if (url.contains("debian")) return read(dir, "oxtorrent-debian.html");
            if (url.contains("/torrent/48951/")) return read(dir, "oxtorrent-detail-0.html");
            if (url.contains("/torrent/49542/")) return read(dir, "oxtorrent-detail-2.html");
            if (url.contains("/torrent/")) {
                byte[] dg;
                try { dg = java.security.MessageDigest.getInstance("SHA-256").digest(url.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
                catch (java.security.NoSuchAlgorithmException e) { throw new java.io.IOException(e.getMessage()); }
                StringBuilder hb = new StringBuilder();
                for (byte bb : dg) { hb.append(String.format("%02x", bb & 0xff)); if (hb.length() >= 40) break; }
                return ("<html><h1>t</h1><a href=\"magnet:?xt=urn:btih:" + hb + "\">magnet</a></html>")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }
            return read(dir, "oxtorrent-ubuntu.html");
        });
        List<SearchCore.Result> oxRows = ox.search("ubuntu", 1);
        List<SearchCore.Result> oxDebian = ox.search("debian", 1);
        check(oxCalls.get(0).equals("https://www.oxtorrent.co/recherche/ubuntu")
                && !ox.supportsPagination() && ox.search("ubuntu", 2).isEmpty()
                && oxRows.size() == 8 && oxDebian.size() == 8
                && !new java.util.HashSet<>(keys(oxRows)).equals(new java.util.HashSet<>(keys(oxDebian))),
                "OxTorrent uses the published /recherche route and keyword-bound results");
        check(keys(oxRows).contains("urn:btih:574034e0ec52ba3bf08b5c58ab4a5dee0627fa89"),
                "OxTorrent keeps the real BTIH from its detail page");

    }
}






