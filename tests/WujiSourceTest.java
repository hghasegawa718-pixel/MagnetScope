package org.magnetscope.app;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

public final class WujiSourceTest {
    static void check(boolean b, String d) { if (!b) throw new AssertionError(d); System.out.println("PASS " + d); }

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0], "wuji-source");
        String nezha = new String(Files.readAllBytes(new File(dir, "nezha-bridge.json").toPath()), StandardCharsets.UTF_8);
        String santi = new String(Files.readAllBytes(new File(dir, "santi-bridge.json").toPath()), StandardCharsets.UTF_8);
        List<SearchCore.Result> a = WujiSource.parseResponse(nezha, "哪吒2", "无极磁链", "xinxincilikk.com");
        List<SearchCore.Result> b = WujiSource.parseResponse(santi, "三体", "无极磁链", "xinxincilikk.com");
        check(a.size() == 10, "nezha fixture has ten real hits");
        check(b.size() == 10, "santi fixture has ten real hits");
        check(a.get(0).magnet.toLowerCase().contains("a178adf9a9cb671fd50ae62c97f3e34cc8508d52"), "BTIH from in_app response");
        check(b.get(0).magnet.toLowerCase().contains("7b3ff3936c6fabcca08177d2f7cc7d70f8d95a4a"), "keyword change produces different BTIH");
        check(a.get(0).page.contains("/sh/result?keyword="), "result links back to the real search route");
        check(a.get(0).note.contains("in_app"), "note records how the hash was obtained");
        check(a.get(0).note.contains("3.03 GB"), "site-reported size is preserved");

        WujiSource direct = new WujiSource((q, limit) -> Arrays.asList(
                new WujiSource.Hit("magnet:?xt=urn:btih:A178ADF9A9CB671FD50AE62C97F3E34CC8508D52&dn=a", "A", "", ""),
                new WujiSource.Hit("magnet:?xt=urn:btih:a178adf9a9cb671fd50ae62c97f3e34cc8508d52&dn=b", "B", "", ""),
                new WujiSource.Hit("magnet:?xt=urn:btih:not-a-hash", "C", "", "")));
        check("wuji".equals(direct.id()), "wuji source id");
        check(direct.enabledByDefault(), "bridge-backed source participates by default");
        check(!direct.supportsPagination(), "no fabricated second page");
        List<SearchCore.Result> rows = direct.search("哪吒2", 1);
        check(rows.size() == 1, "BTIH dedupe is case-insensitive");
        check(direct.search("哪吒2", 2).isEmpty(), "page two stays empty");
        boolean refused = false;
        try { new WujiSource(null).search("哪吒2", 1); } catch (java.io.IOException e) { refused = true; }
        check(refused, "without a bridge the source reports a clear failure");
    }
}
