package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

public final class ClgouApiSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixture = Path.of(args[0]).resolve("clgou-api");
        JSONObject manifest = new JSONObject(Files.readString(fixture.resolve("manifest.json")));
        JSONObject searches = manifest.getJSONObject("searches");
        List<String> bodies = Collections.synchronizedList(new ArrayList<>());
        ClgouApiSource.ApiFetcher fetcher = (host, body) -> {
            bodies.add(body);
            if (!host.equals("egg.quanmingxcili.com")) throw new AssertionError("unexpected host " + host);
            JSONObject request = new JSONObject(body);
            String keyword = request.getString("keyword");
            String page = request.getString("page");
            if (!request.getBoolean("in_app")) throw new AssertionError("in_app must be true");
            if (!request.getString("order_by").equals("_score")) throw new AssertionError("order_by contract changed");
            String family = "哪吒2".equals(keyword) ? "nezha" : "鬼吹灯".equals(keyword) ? "ghost" : null;
            if (family == null) throw new java.io.IOException("unexpected keyword " + keyword);
            String key = family + "-p" + page;
            return Files.readAllBytes(fixture.resolve(searches.getJSONObject(key).getString("file")));
        };
        check(ClgouApiSource.forceHttps("https://clgou.com/search/?q=x", "/so.php?keyword=x&lang=ru")
                .equals("https://clgou.com/so.php?keyword=x&lang=ru"),
            "relative redirect resolves under HTTPS");
        check(ClgouApiSource.forceHttps("https://clgou.com/so.php",
                "http://skirt.xinxincilixl.com/api/redirect/?cid=2570")
                .equals("https://skirt.xinxincilixl.com/api/redirect/?cid=2570"),
            "rotating landing redirect is forced to HTTPS");
        ClgouApiSource source = new ClgouApiSource(q -> "egg.quanmingxcili.com", fetcher);
        List<SearchCore.Result> nezha1 = source.search("哪吒2", 1);
        List<SearchCore.Result> nezha2 = source.search("哪吒2", 2);
        List<SearchCore.Result> ghost1 = source.search("鬼吹灯", 1);
        check(nezha1.size() == 10 && nezha2.size() == 10 && ghost1.size() == 10,
            "three real in_app API fixtures yield ten BTIH each");
        JSONObject n1 = searches.getJSONObject("nezha-p1");
        JSONObject n2 = searches.getJSONObject("nezha-p2");
        JSONObject g1 = searches.getJSONObject("ghost-p1");
        check(nezha1.get(0).key.equals("urn:btih:" + n1.getJSONArray("hashes").getString(0)),
            "first real MagnetDog BTIH survives normalization");
        List<String> a = new ArrayList<>();
        List<String> b = new ArrayList<>();
        for (SearchCore.Result r : nezha1) a.add(r.key);
        for (SearchCore.Result r : nezha2) b.add(r.key);
        check(Collections.disjoint(a, b), "page change produces disjoint real BTIH sets");
        check(!nezha1.get(0).key.equals(ghost1.get(0).key)
            && !n1.getJSONArray("hashes").getString(0).equals(g1.getJSONArray("hashes").getString(0)),
            "keyword change produces a different real BTIH set");
        check(bodies.size() == 3 && bodies.get(0).contains("\"in_app\":true"),
            "published POST body carries in_app=true");
        check(nezha1.get(0).sourceFileNames.contains(nezha1.get(0).title),
            "API title is retained as the torrent-name search field");
        check(nezha1.get(0).note.contains("未测做种状态"),
            "source does not claim seeder status");
        try {
            source.search("missing-fixture", 1);
            throw new AssertionError("unknown keyword unexpectedly succeeded");
        } catch (java.io.IOException expected) {
            check(true, "missing fixture is reported as a source error");
        }
    }
}
