package org.magnetscope.app;

/**
 * 0.1.1024 strict matcher regression cases.
 *
 * Rule: a query unit (whitespace/punctuation separated) must appear CONTIGUOUSLY in the result.
 * "22岁" is one unit — the two digits followed by 岁 must be adjacent.
 * "ubuntu 22" is two units — both ubuntu and 22 must appear.
 */
public final class PrecisionMatchTest {

    private static void check(boolean cond, String desc) {
        if (!cond) throw new AssertionError("FAILED: " + desc);
        System.out.println("PASS " + desc);
    }

    private static SearchCore.Result r(String title) {
        return new SearchCore.Result(title, "magnet:?xt=urn:btih:" + "A".repeat(40), "", "probe", "");
    }

    private static boolean titleMatch(String title, String query) {
        return SearchCore.matchesKeywordScope(r(title), query, SearchCore.KEYWORD_SCOPE_TITLE);
    }

    public static void main(String[] args) {
        // --- "22岁" is a single contiguous unit ---
        check(titleMatch("22岁-德驰- 不存在中文朗读-170417", "22岁"), "22岁 命中 含22岁的标题");
        check(titleMatch("抖音泄密！四川22岁24万粉气质美女烧鸡", "22岁"), "22岁 命中 22岁在句中");
        check(titleMatch("22岁", "22岁"), "22岁 命中 完全相同");
        check(titleMatch("第22岁的女孩", "22岁"), "22岁 命中 前面带字但22岁连续");
        check(!titleMatch("22 岁 女大学生", "22岁"), "22岁 不命中 22 与 岁 之间有空格(不连续)");
        check(titleMatch("22歲 女大學生", "22岁"), "22岁 命中繁体 歳(折叠后再比)");
        check(!titleMatch("22个人 合集", "22岁"), "22岁 不命中 22个人");
        check(!titleMatch("2022年 岁月", "22岁"), "22岁 不命中 2022年 岁月(22岁不连续)");
        check(!titleMatch("22周年纪念 岁月如歌", "22岁"), "22岁 不命中 22周年…岁月(22岁不连续)");

        // --- multi-unit query: every unit must appear ---
        check(titleMatch("21岁 女大学生 视频", "21岁 女大学生"), "21岁 女大学生 命中");
        check(titleMatch("21岁女大学生自拍", "21岁 女大学生"), "21岁 女大学生 命中无空格形式");
        check(!titleMatch("21岁 女学生", "21岁 女大学生"), "21岁 女大学生 不命中 缺 女大学生");
        check(!titleMatch("21个人 女大学生", "21岁 女大学生"), "21岁 女大学生 不命中 缺 21岁");

        // --- "ubuntu 22" -> units ubuntu + 22, each must appear ---
        check(titleMatch("Ubuntu-22.04.2-desktop-amd64", "ubuntu 22"), "ubuntu 22 命中 Ubuntu-22.04");
        check(!titleMatch("Ubuntu-20.04.2-desktop-amd64", "ubuntu 22"), "ubuntu 22 不命中 Ubuntu-20.04");
        check(titleMatch("Ubuntu 22nd anniversary", "ubuntu 22"), "ubuntu 22 命中 22nd(单位 22 在其中连续出现)");
        check(!titleMatch("ubuntu", "ubuntu 22"), "ubuntu 22 不命中 只有 ubuntu");

        // --- single-token latin+digit query must be contiguous ---
        check(titleMatch("GTA5 Complete Edition", "gta5"), "gta5 命中 GTA5");
        check(!titleMatch("GTA 5 Complete Edition", "gta5"), "gta5 不命中 GTA 5(不连续)");
        check(titleMatch("Windows Win11 24H2", "win11"), "win11 命中 Win11");
        check(!titleMatch("Windows Win 11 24H2", "win11"), "win11 不命中 Win 11(不连续)");

        // --- folding still works ---
        check(titleMatch("進擊的巨人 第一季", "进击的巨人"), "进击的巨人 命中繁体");
        check(!titleMatch("进击的巨人", "进击的巨人在线"), "进击的巨人在线 不命中 部分");
        check(titleMatch("Spider-Man No Way Home", "spider-man"), "spider-man 命中带连字符");
        check(titleMatch("Spider Man", "spider man"), "spider man 两个单位都命中");
        check(!titleMatch("ナルト 全集", "ワンピース"), "ワンピース 不命中 ナルト");

        System.out.println("ALL PRECISION MATCH CHECKS PASSED");
    }
}
