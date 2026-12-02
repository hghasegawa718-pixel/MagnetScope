package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Real bridge projection fixture for bt.maxlv.net / search?q=ubuntu. */
public final class MaxlvSourceTest {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        System.out.println("PASS " + message);
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]).resolve("maxlv");
        String json = Files.readString(dir.resolve("bridge-ubuntu.json"));
        JSONArray rows = new JSONArray(json);
        List<SolverBridge.MagnetHit> hits = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            hits.add(new SolverBridge.MagnetHit(row.getString("magnet"), row.getString("title")));
        }
        MaxlvSource source = new MaxlvSource((q, limit) -> hits);
        check("maxlv".equals(source.id()), "maxlv source id");
        check("DHTSearch".equals(source.label()), "maxlv source label");
        check(!source.supportsPagination(), "maxlv declares one page");
        List<SearchCore.Result> results = source.search("ubuntu", 1);
        check(results.size() == 3, "maxlv fixture yields three real BTIH");
        check(results.get(0).key.matches("urn:btih:[a-f0-9]{40}"), "maxlv BTIH normalized");
        check(results.get(0).page.endsWith("/search?q=ubuntu"), "maxlv result keeps source page");
        check(results.get(0).title.contains("xubuntu"), "maxlv result preserves real title");
        check(SearchCore.isSlowBridgeSource("maxlv"), "maxlv cold solve budget widened");
    }
}
