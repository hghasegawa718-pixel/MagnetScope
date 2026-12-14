package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class ToorgleSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path dir, String name) throws java.io.IOException {
        return Files.readAllBytes(dir.resolve(name));
    }
    private static Set<String> keys(List<SearchCore.Result> rows) {
        Set<String> values = new HashSet<String>();
        for (SearchCore.Result row : rows) values.add(row.key);
        return values;
    }
    private static String detailFixture(String url) {
        if (url.equals("https://www1.thepiratebay3.to/torrent/7212232/Ubuntu_11_04_x32")) return "detail-ubuntu-p1-0.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/6350736/Ubuntu_11_04_(Final)")) return "detail-ubuntu-p1-1.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/33551681/Ubuntu_Xenial_for_Linux_on_Dex")) return "detail-ubuntu-p1-2.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/8662367/Packet_Tracer_6_0_1_Stable(Windows_Linux_Ubuntu)")) return "detail-ubuntu-p1-3.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/7628268/Ubuntu_12_04_LTS_i386_iso")) return "detail-ubuntu-p1-4.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/5831006/Ubuntu_server_x64_10_04_Iso")) return "detail-ubuntu-p1-5.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/5569456/O2_Joggler_Ubuntu_9_1_image")) return "detail-ubuntu-p1-6.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/16087991/Nessus_Professional_(Ubuntu_9_10)")) return "detail-ubuntu-p1-7.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/16087994/Nessus_Professional_(Ubuntu_11_10)")) return "detail-ubuntu-p1-8.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/7606578/Ubuntu_Server_UTN_SO_v3")) return "detail-ubuntu-p1-9.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/7424629/Ubuntu_12_04_Desktop_Edition(x86_32_Bit_Systems)_atik0786")) return "detail-ubuntu-p2-0.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/7085197/Ubuntu_Studio_11_10_Alternate_32_bit")) return "detail-ubuntu-p2-1.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/7079070/Ubuntu_12_04_Beta_1_Server_64_bit")) return "detail-ubuntu-p2-2.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/6694203/Ubuntu_64bit_(10_04_03)")) return "detail-ubuntu-p2-3.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/6575820/Ubuntu_11_04_Server_64_Bit")) return "detail-ubuntu-p2-4.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/5369184/Ubuntu_10_4_(Alpha_1_version)_5251747_TPB")) return "detail-ubuntu-p2-5.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/5241838/Ubuntu_8")) return "detail-ubuntu-p2-6.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/30646005/Linux_Ubuntu_18_04_02")) return "detail-ubuntu-p2-7.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/10674614/Ubuntu_Studio_14_04_1_32_bit")) return "detail-ubuntu-p2-8.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/9901054/Ubuntu_12_04_4_LTS_32_and_64_bit_Editions")) return "detail-ubuntu-p2-9.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/11608925/Debian_7_7_0_XFCE_amd64_(CD)")) return "detail-debian-p1-0.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/12018295/Debian_Testing_amd64_xfce")) return "detail-debian-p1-1.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/13576039/Debian_Jessie_Raspbian_2016_02_img192")) return "detail-debian-p1-2.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/10605619/debian_7_6_0_vers_o_mais_recente_iso")) return "detail-debian-p1-3.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/7727422/GCC_4_7_0_built_for_Debian_Squeeze_x86_64_(binary_tarball)")) return "detail-debian-p1-4.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/6576129/Debian_6_0_2_1_64_Bit")) return "detail-debian-p1-5.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/15235970/Retroshare06_July_2016_Debian_Builds")) return "detail-debian-p1-6.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/9839882/Linux_Mint_Debian_Edition_201403_(Mate)")) return "detail-debian-p1-7.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/8611071/Linux_Mint_Debian_201303_Cinnamon_32_bit")) return "detail-debian-p1-8.html";
        if (url.equals("https://www1.thepiratebay3.to/torrent/50818191/MakuluLinux_Shift_2021_Debian_ISO")) return "detail-debian-p1-9.html";
        return null;
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        final List<String> urls = Collections.synchronizedList(new ArrayList<String>());
        ToorgleSource source = new ToorgleSource((url, headers) -> {
            urls.add(url);
            // 0.1.991: detail rows now try the TPB JSON API first. This fixture test is about the
            // HTML contract, so refuse the API probe and let the source fall back to the detail
            // pages it is asserting on.
            if (url.contains("apibay.org")) throw new java.io.IOException("no API in this fixture test");
            if (url.contains("q=debian")) return read(dir, "search-debian-p1.html");
            if (url.contains("page=2")) return read(dir, "search-ubuntu-p2.html");
            if (url.contains("q=zzz")) return read(dir, "search-empty.html");
            if (url.contains("q=ubuntu")) return read(dir, "search-ubuntu-p1.html");
            String fixture = detailFixture(url);
            if (fixture == null) throw new java.io.IOException("unexpected URL " + url);
            return read(dir, fixture);
        });
        List<SearchCore.Result> ubuntu = source.search("ubuntu", 1);
        check(ubuntu.size() == 10, "Toorgle ubuntu page has ten real BTIH");
        check(ubuntu.get(0).key.equals("urn:btih:c87ba9523d37b0fbcceb30f0c4d11e917d9ed0dc"), "Toorgle keeps the published first ubuntu BTIH");
        check(ubuntu.get(0).magnet.contains("tracker.leechers-paradise.org"), "Toorgle preserves published trackers");
        check(ubuntu.get(0).title.contains("Ubuntu 11.04 x32"), "Toorgle uses the third-party detail title");
        check(ubuntu.get(0).sizeBytes > 0 && ubuntu.get(0).seeders == 0 && ubuntu.get(0).dateMs > 0,
                "Toorgle parses published size, seeders and upload date");
        List<String> detailFetches = new ArrayList<String>();
        for (String u : urls) if (!u.contains("apibay.org")) detailFetches.add(u);
        check(detailFetches.size() == 11 && detailFetches.get(0).contains("q=ubuntu"),
                "Toorgle reads search then ten detail pages");
        // The API branch must stand on its own: no HTML detail fetch when apibay answers.
        // Each id gets its own info_hash so the ten rows stay distinct after de-duplication.
        final java.util.concurrent.atomic.AtomicInteger apiSeq = new java.util.concurrent.atomic.AtomicInteger();
        ToorgleSource viaApi = new ToorgleSource((url, headers) -> {
            if (url.contains("apibay.org")) {
                int n = apiSeq.incrementAndGet();
                String hash = String.format("C87BA9523D37B0FBCCEB30F0C4D11E917D9ED%03d", n);
                String body = "{\"id\":7212232,\"name\":\"Ubuntu 11.04 x32\",\"info_hash\":\"" + hash
                    + "\",\"size\":718583808,\"added\":1335272821}";
                return body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }
            if (url.contains("q=ubuntu")) return read(dir, "search-ubuntu-p1.html");
            throw new java.io.IOException("HTML detail must not be needed: " + url);
        });
        List<SearchCore.Result> apiRows = viaApi.search("ubuntu", 1);
        check(apiRows.size() == 10, "apibay JSON answers every detail row without an HTML fetch");
        check(apiRows.get(0).key.startsWith("urn:btih:c87ba9523d37b0fbcceb30f0c4d11e917d9ed"),
                "apibay row normalizes the info_hash");
        check(apiRows.get(0).sizeBytes == 718583808L, "apibay row keeps the published size");
        check(ToorgleSource.tpbIdOf("https://www1.thepiratebay3.to/torrent/7212232/Ubuntu").equals("7212232"),
                "TPB id is extracted from the detail URL");
        check(ToorgleSource.parseApibay("{\"id\":0,\"info_hash\":\"0000000000000000000000000000000000000000\"}",
                "u", "L") == null, "apibay's all-zero no-result reply is rejected");
        List<SearchCore.Result> debian = source.search("debian", 1);
        check(debian.size() == 10 && Collections.disjoint(keys(ubuntu), keys(debian)),
                "Toorgle keyword binding returns a disjoint debian set");
        List<SearchCore.Result> page2 = source.search("ubuntu", 2);
        check(page2.size() == 10 && Collections.disjoint(keys(ubuntu), keys(page2)),
                "Toorgle page two returns new BTIH");
        check(source.search("zzzqqqnone", 1).isEmpty(), "Toorgle empty search returns no results");
        check(source.supportsPagination(), "Toorgle declares pagination");
        ToorgleSource torrenty = new ToorgleSource((url, headers) -> new byte[0], "https://torrenty.io");
        check(torrenty.id().equals("torrenty") && torrenty.label().equals("Torrenty"),
                "torrenty.io is registered as a separate Toorgle-family mirror");
        try {
            new ToorgleSource((url, headers) -> new byte[0]).search("ubuntu", 1);
            throw new AssertionError("empty search page accepted");
        } catch (java.io.IOException expected) {
            check(true, "Toorgle rejects an empty search response");
        }
    }
}
