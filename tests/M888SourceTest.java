package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Real bridge projection fixture for 3d48.com /search/<hex>-1-.html. */
public final class M888SourceTest {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        System.out.println("PASS " + message);
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]).resolve("m888");
        JSONArray rows = new JSONArray(Files.readString(dir.resolve("bridge-ubuntu.json")));
        List<SolverBridge.MagnetHit> hits = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            hits.add(new SolverBridge.MagnetHit(row.getString("magnet"), row.getString("title")));
        }
        M888Source source = new M888Source("m888", "3d48.com", "838888", (q, p, l) -> hits);
        check("m888".equals(source.id()), "m888 source id");
        check("838888".equals(source.label()), "m888 source label");
        check(source.supportsPagination(), "m888 supports pagination");
        List<SearchCore.Result> results = source.search("ubuntu", 1);
        check(results.size() == 3, "m888 fixture yields three real BTIH");
        check(results.get(0).key.matches("urn:btih:[a-f0-9]{40}"), "m888 BTIH normalized");
        check(results.get(0).page.equals("https://3d48.com/"), "m888 result keeps source page");
        check(results.get(0).title.toLowerCase(java.util.Locale.ROOT).contains("ubuntu"), "m888 real title preserved");
        check(SearchCore.isSlowBridgeSource("m888") && SearchCore.isSlowBridgeSource("m888net"),
              "m888 cold solve budget widened for both hosts");
    }
}
