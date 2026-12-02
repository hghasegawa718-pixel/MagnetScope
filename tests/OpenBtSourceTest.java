package org.magnetscope.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class OpenBtSourceTest {
    static void check(boolean b, String d) { if (!b) throw new AssertionError(d); System.out.println("PASS " + d); }
    public static void main(String[] args) throws Exception {
        OpenBtSource s = new OpenBtSource((q, limit) -> Arrays.asList(
                new SolverBridge.MagnetHit("magnet:?xt=urn:btih:BD1FBB75C6C67D36A1275340C8B236740CAF756C", " ubuntu-vg-ubuntu-lv "),
                new SolverBridge.MagnetHit("bad", "ignored")));
        check("openbt".equals(s.id()), "OpenBT source id");
        check(!s.supportsPagination(), "OpenBT has no app-side pagination");
        List<SearchCore.Result> rows = s.search("ubuntu", 1);
        check(rows.size() == 1, "only real BTIH hits are kept");
        check("ubuntu-vg-ubuntu-lv".equals(rows.get(0).title), "publisher title is trimmed");
        check(rows.get(0).magnet.toLowerCase().contains("bd1fbb75c6c67d36a1275340c8b236740caf756c"), "real BTIH preserved");
        check(s.search("ubuntu", 2).isEmpty(), "page two is not fabricated");
        boolean refused = false;
        try { new OpenBtSource().search("ubuntu", 1); } catch (java.io.IOException e) { refused = true; }
        check(refused, "without an ALTCHA bridge the source reports a clear failure");
        OpenBtSource btao = new OpenBtSource("openbtao", "https://openbtao.cc", "OpenBT（openbtao）", "en",
                (q, limit) -> java.util.Collections.singletonList(
                        new SolverBridge.MagnetHit("magnet:?xt=urn:btih:225A7E8ED8BB5FFDF62A3E1734001DEE115706EA", "linux-linux")));
        check("openbtao".equals(btao.id()), "openbtao source id");
        List<SearchCore.Result> btaoRows = btao.search("linux", 1);
        check(btaoRows.size() == 1 && btaoRows.get(0).page.startsWith("https://openbtao.cc/en/search?q="),
                "openbtao uses the verified English search route");
    }
}
