package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class TorrentelaSourceTest {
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
        if (url.equals("https://torrentela.com/ja/torrent/35195113/ubuntu-26-04-desktop-amd64.html")) return "detail-ubuntu-p1-0.html";
        if (url.equals("https://torrentela.com/ja/torrent/36807920/webtooltip-udemy-ubuntu-linux-users%2C-groups-and-permissions-complete-guide.html")) return "detail-ubuntu-p1-1.html";
        if (url.equals("https://torrentela.com/ja/torrent/7271727/ubuntu-18-04-3-server-amd64.html")) return "detail-ubuntu-p1-2.html";
        if (url.equals("https://torrentela.com/ja/torrent/4435341/ubuntu-16-04-6-server-amd64.html")) return "detail-ubuntu-p1-3.html";
        if (url.equals("https://torrentela.com/ja/torrent/31979535/ubuntu-20-04-6-desktop-amd64.html")) return "detail-ubuntu-p1-4.html";
        if (url.equals("https://torrentela.com/ja/torrent/7276434/ubuntu-18-04-3-live-server-amd64.html")) return "detail-ubuntu-p1-5.html";
        if (url.equals("https://torrentela.com/ja/torrent/7309050/ubuntu-18-04-3-desktop-amd64.html")) return "detail-ubuntu-p1-6.html";
        if (url.equals("https://torrentela.com/ja/torrent/4123659/ubuntu-18-04-2-server-amd64.html")) return "detail-ubuntu-p1-7.html";
        if (url.equals("https://torrentela.com/ja/torrent/32936204/ubuntu_pack-20-04-dde-amd64.html")) return "detail-ubuntu-p2-0.html";
        if (url.equals("https://torrentela.com/ja/torrent/32752125/udemy-securing-your-ubuntu-environment-best-practices.html")) return "detail-ubuntu-p2-1.html";
        if (url.equals("https://torrentela.com/ja/torrent/31382774/ubuntu_pack-20-04-lxqt-amd64.html")) return "detail-ubuntu-p2-2.html";
        if (url.equals("https://torrentela.com/ja/torrent/31375871/ubuntu_pack-22-04-cinnamon-amd64.html")) return "detail-ubuntu-p2-3.html";
        if (url.equals("https://torrentela.com/ja/torrent/31375832/ubuntu_pack-22-04-amd64.html")) return "detail-ubuntu-p2-4.html";
        if (url.equals("https://torrentela.com/ja/torrent/31236945/partridge-m-ubuntu-18-04-lts-after-install-self-help-guide-2022.html")) return "detail-ubuntu-p2-5.html";
        if (url.equals("https://torrentela.com/ja/torrent/30925186/jonathan-butler-ubuntu-2023-24bit-44-1khz-flac-pmedia.html")) return "detail-ubuntu-p2-6.html";
        if (url.equals("https://torrentela.com/ja/torrent/30915471/udemy-learn-ubuntu-for-absolute-beginners-2023-deep-into-linux.html")) return "detail-ubuntu-p2-7.html";
        if (url.equals("https://torrentela.com/ja/torrent/32630661/debian-12-4-0-amd64-dvd-1.html")) return "detail-debian-p1-0.html";
        if (url.equals("https://torrentela.com/ja/torrent/32495744/the-debian-administrator%27s-handbook-bullseye-11-by-rapha%C3%ABl-hertzog-epub.html")) return "detail-debian-p1-1.html";
        if (url.equals("https://torrentela.com/ja/torrent/26886511/debian-sakura-trick-bd-1080p-hi10-flac.html")) return "detail-debian-p1-2.html";
        if (url.equals("https://torrentela.com/ja/torrent/34086188/cloudmatrix-debian-security-essentials-2024.html")) return "detail-debian-p1-3.html";
        if (url.equals("https://torrentela.com/ja/torrent/33086330/coursewikia-debian-12-5-bookworm-the-comprehensive-guide.html")) return "detail-debian-p1-4.html";
        if (url.equals("https://torrentela.com/ja/torrent/31234660/partridge-m-lmde-5-linux-mint-debian-edition-5-elsie-after-install-2022.html")) return "detail-debian-p1-5.html";
        if (url.equals("https://torrentela.com/ja/torrent/33486134/partridge-m-the-ultimate-guide-to-debian-12-1-dyslexia-friendly-edition-2024.html")) return "detail-debian-p1-6.html";
        if (url.equals("https://torrentela.com/ja/torrent/33382662/arnaudov-d-debian-linux-12-4-kde-for-beginners-learn-linux-the-easy-way-2024.html")) return "detail-debian-p1-7.html";
        return null;
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        final List<String> urls = java.util.Collections.synchronizedList(new ArrayList<String>());
        TorrentelaSource source = new TorrentelaSource((url, headers) -> {
            urls.add(url);
            if (url.contains("q=debian")) return read(dir, "search-debian-p1.html");
            if (url.contains("page=2")) return read(dir, "search-ubuntu-p2.html");
            if (url.contains("q=ubuntu")) return read(dir, "search-ubuntu-p1.html");
            String fixture = detailFixture(url);
            if (fixture == null) throw new java.io.IOException("unexpected URL " + url);
            return read(dir, fixture);
        });

        List<SearchCore.Result> ubuntu = source.search("ubuntu", 1);
        check(ubuntu.size() == 8, "Torrentela ubuntu page has eight real detail BTIH");
        check(ubuntu.get(0).key.equals("urn:btih:dafc8c076ca2f3ed376eeae7c76a0d6be2415c45"),
                "Torrentela keeps the published first ubuntu BTIH");
        check(ubuntu.get(0).magnet.startsWith("magnet:?xt=urn:btih:dafc8c076ca2f3ed376eeae7c76a0d6be2415c45&dn=")
                && ubuntu.get(0).magnet.contains("tr=udp%3A%2F%2Ftracker.opentrackr.org"),
                "Torrentela keeps the published BTIH and tracker params in the magnet");
        check(ubuntu.get(0).title.contains("Ubuntu-26 04-desktop-amd64"), "Torrentela uses the detail page title");
        check(ubuntu.get(0).sizeBytes > 0 && ubuntu.get(0).seeders == 152 && ubuntu.get(0).dateMs > 0,
                "Torrentela parses published size, seeders and date");
        check(ubuntu.get(0).torrentUrl != null && ubuntu.get(0).torrentUrl.endsWith("/35195113.torrent"),
                "Torrentela preserves the publisher .torrent direct URL");
        check(ubuntu.get(0).sourceFileNames.size() > 0 && ubuntu.get(0).fileTypes.size() > 0,
                "Torrentela exposes published file names for file-type filtering");
        check(urls.size() >= 8 && urls.get(0).contains("q=ubuntu") && !urls.get(0).contains("page="),
                "Torrentela reads the search page then detail pages: " + urls);

        List<SearchCore.Result> debian = source.search("debian", 1);
        check(debian.size() == 8 && debian.get(0).key.equals("urn:btih:eadaf0efea39406914414d359e0ea16416409bd7"),
                "Torrentela keyword binding returns a different debian BTIH");
        check(java.util.Collections.disjoint(keys(ubuntu), keys(debian)),
                "Torrentela ubuntu and debian result sets do not overlap");

        int before = urls.size();
        List<SearchCore.Result> page2 = source.search("ubuntu", 2);
        check(page2.size() == 8, "Torrentela page two has eight real BTIH");
        check(java.util.Collections.disjoint(keys(ubuntu), keys(page2)), "Torrentela page two exposes new BTIH");
        check(urls.subList(before, urls.size()).stream().anyMatch(u -> u.contains("page=2")),
                "Torrentela page two uses the page offset");
        check(source.supportsPagination(), "Torrentela declares pagination");

        try {
            new TorrentelaSource((url, headers) -> new byte[0]).search("ubuntu", 1);
            throw new AssertionError("empty search page accepted");
        } catch (java.io.IOException expected) {
            check(true, "Torrentela rejects an empty search response");
        }
    }
}
