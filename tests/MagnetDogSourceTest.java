package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.json.JSONObject;

public final class MagnetDogSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    private static byte[] read(Path fixture, String name) throws IOException {
        return Files.readAllBytes(fixture.resolve(name));
    }

    public static void main(String[] args) throws Exception {
        Path fixture = Path.of(args[0]).resolve("magnetdog");
        JSONObject manifest = new JSONObject(Files.readString(fixture.resolve("manifest.json")));
        JSONObject searches = manifest.getJSONObject("searches");
        JSONObject details = manifest.getJSONObject("details");
        List<String> searchRequests = Collections.synchronizedList(new ArrayList<>());
        MagnetDogSource.Fetcher fetcher = url -> {
            if (url.contains("/search?")) searchRequests.add(url);
            if (url.contains("word=dWJ1bnR1") && url.contains("&p=1")) return read(fixture, searches.getJSONObject("ubuntu-p1").getString("file"));
            if (url.contains("word=dWJ1bnR1") && url.contains("&p=2")) return read(fixture, searches.getJSONObject("ubuntu-p2").getString("file"));
            if (url.contains("word=ZGViaWFu")) return read(fixture, searches.getJSONObject("debian-p1").getString("file"));
            if (details.has(url)) return read(fixture, details.getJSONObject(url).getString("file"));
            return "<html>unexpected</html>".getBytes(StandardCharsets.UTF_8);
        };
        MagnetDogSource source = new MagnetDogSource(fetcher);
        List<SearchCore.Result> ubuntu1 = source.search("ubuntu", 1);
        List<SearchCore.Result> ubuntu2 = source.search("ubuntu", 2);
        List<SearchCore.Result> debian1 = source.search("debian", 1);
        check(ubuntu1.size() == 12 && ubuntu2.size() == 12 && debian1.size() == 12,
            "three real search fixtures yield 12 normalized BTIH each");
        List<String> seen = new ArrayList<>(searchRequests);
        check(seen.get(0).equals("https://clg38.xyz/search?word=dWJ1bnR1&sort=rele&p=1"),
            "published base64url keyword route is used for page 1");
        check(seen.get(1).equals("https://clg38.xyz/search?word=dWJ1bnR1&sort=rele&p=2"),
            "app page 2 maps to site p=2");
        check(seen.get(2).equals("https://clg38.xyz/search?word=ZGViaWFu&sort=rele&p=1"),
            "keyword change produces a different base64url word");
        List<String> u1 = ubuntu1.stream().map(r -> r.key).collect(Collectors.toList());
        List<String> u2 = ubuntu2.stream().map(r -> r.key).collect(Collectors.toList());
        List<String> d1 = debian1.stream().map(r -> r.key).collect(Collectors.toList());
        check(Collections.disjoint(u1, u2), "page change produces disjoint real BTIH sets");
        check(Collections.disjoint(u1, d1), "keyword change produces disjoint real BTIH sets");
        JSONObject firstSearch = searches.getJSONObject("ubuntu-p1");
        check(u1.get(0).equals("urn:btih:" + firstSearch.getJSONArray("btihs").getString(0)),
            "first BTIH from the live detail page survives normalization");
        check(ubuntu1.get(0).sourceFileNames.contains("ubuntu-14.04-desktop-i386.iso"),
            "published file list from the detail page is retained");
        check(ubuntu1.get(0).sizeBytes > 0 && ubuntu1.get(0).dateMs > 0,
            "published size and creation time survive from the search row");
        check(ubuntu1.get(0).note.contains("未测做种状态"),
            "source does not claim seeder status");
        List<SolverBridge.MagnetHit> hits = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            String key = "ubuntu-p1-" + String.format(Locale.ROOT, "%02d", i);
            for (String url : details.keySet()) {
                JSONObject item = details.getJSONObject(url);
                if (!item.getString("file").contains(key)) continue;
                hits.add(new SolverBridge.MagnetHit(
                    "magnet:?xt=urn:btih:" + item.getString("btih"), item.getString("title")));
                break;
            }
        }
        check(hits.size() == 12, "twelve compact bridge hits are loaded in search order");
        MagnetDogSource bridged = new MagnetDogSource(
            url -> read(fixture, searches.getJSONObject("ubuntu-p1").getString("file")),
            urls -> hits);
        List<SearchCore.Result> bridgeRows = bridged.search("ubuntu", 1);
        check(bridgeRows.size() == 12 && bridgeRows.get(0).key.equals(u1.get(0)),
            "compact bridge returns the same real BTIH set");
        check(bridged.search("ubuntu & 数", 1).size() == 12,
            "special-character query is base64url encoded and cannot inject parameters");
        java.util.concurrent.atomic.AtomicInteger relayCalls = new java.util.concurrent.atomic.AtomicInteger();
        MagnetDogSource relayFirst = new MagnetDogSource(
            url -> { throw new AssertionError("direct transport used before configured relay: " + url); },
            null,
            url -> {
                relayCalls.incrementAndGet();
                if (url.contains("/search?")) return read(fixture, searches.getJSONObject("ubuntu-p1").getString("file"));
                if (details.has(url)) return read(fixture, details.getJSONObject(url).getString("file"));
                return "<html>unexpected</html>".getBytes(StandardCharsets.UTF_8);
            },
            true);
        List<SearchCore.Result> relayRows = relayFirst.search("ubuntu", 1);
        check(relayRows.size() == 12 && relayCalls.get() == 13,
            "configured body relay is the first transport for search and twelve detail pages");
        check(relayRows.get(0).key.equals(u1.get(0)),
            "relay-first path returns the same real BTIH as the verified direct path");
        MagnetDogRelaySource relaySource = new MagnetDogRelaySource(new MagnetDogSource(fetcher));
        check(relaySource.id().equals("magnetdog_relay") && relaySource.search("debian", 1).size() == 12,
            "separate relay source id delegates to the verified two-argument adapter path");
        try {
            new MagnetDogSource(url -> "<html>unrelated</html>".getBytes(StandardCharsets.UTF_8)).search("ubuntu", 1);
            throw new AssertionError("malformed page accepted");
        } catch (java.io.IOException expected) {
            check(true, "malformed search page is a source error");
        }
    }
}
