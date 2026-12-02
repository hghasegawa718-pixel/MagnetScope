package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Real bridge projection fixture for zhongziso.com /list/ubuntu/1. */
public final class ZhongzisoSourceTest {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        System.out.println("PASS " + message);
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]).resolve("zhongziso");
        JSONArray rows = new JSONArray(Files.readString(dir.resolve("bridge-ubuntu.json")));
        List<SolverBridge.MagnetHit> hits = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            hits.add(new SolverBridge.MagnetHit(row.getString("magnet"), row.getString("title")));
        }
        ZhongzisoSource source = new ZhongzisoSource((q, p, l) -> hits);
        check("zhongziso".equals(source.id()), "zhongziso source id");
        check("种子搜".equals(source.label()), "zhongziso source label");
        check(source.supportsPagination(), "zhongziso supports pagination");
        List<SearchCore.Result> first = source.search("ubuntu", 1);
        List<SearchCore.Result> second = source.search("ubuntu", 2);
        check(first.size() == 3 && second.size() == 3, "zhongziso fixture yields three real BTIH per page");
        check(first.get(0).key.matches("urn:btih:[a-f0-9]{40}"), "zhongziso BTIH normalized");
        check(first.get(0).page.endsWith("/list/ubuntu/1"), "zhongziso page-1 URL preserved");
        check(second.get(0).page.endsWith("/list/ubuntu/2"), "zhongziso page-2 URL preserved");
        check(first.get(0).title.contains("ubuntu"), "zhongziso real title preserved");
        check(SearchCore.isSlowBridgeSource("zhongziso") && SearchCore.isSlowBridgeSource("zhongzidi"),
              "zhongziso cold solve budget widened for both hosts");
        ZhongzisoSource mirror = new ZhongzisoSource("zhongzidi", "m.zhongzidi.com", "种子帝", (q, pg, l) -> hits);
        check("zhongzidi".equals(mirror.id()), "zhongzidi mirror source id");
        check(mirror.search("ubuntu", 1).get(0).page.startsWith("https://m.zhongzidi.com/list/"),
              "zhongzidi mirror keeps its own host");
    }
}
