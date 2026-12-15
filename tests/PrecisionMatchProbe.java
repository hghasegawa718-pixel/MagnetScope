package org.magnetscope.app;

/** Verifies the precise-match rule for the reported "21岁" vs "21个人" case. */
public final class PrecisionMatchProbe {
    static void check(boolean ok, String what) {
        System.out.println((ok ? "PASS " : "FAIL ") + what);
        if (!ok) System.exit(1);
    }

    static SearchCore.Result r(String title) {
        return new SearchCore.Result(title, "magnet:?xt=urn:btih:" + "A".repeat(40), "", "probe", "");
    }

    public static void main(String[] args) {
        int TITLE = SearchCore.KEYWORD_SCOPE_TITLE;
        int BOTH = SearchCore.KEYWORD_SCOPE_BOTH;

        check(SearchCore.matchesKeywordScope(r("21岁 女大学生"), "21岁", TITLE),
              "「21岁 女大学生」命中「21岁」");
        check(!SearchCore.matchesKeywordScope(r("21个人 合集"), "21岁", TITLE),
              "「21个人 合集」不命中「21岁」（关键用例）");
        check(!SearchCore.matchesKeywordScope(r("21岁"), "21岁 女大学生", TITLE),
              "只含「21岁」不够，必须两个词都在");
        check(SearchCore.matchesKeywordScope(r("21岁女大学生自拍"), "21岁 女大学生", TITLE),
              "「21岁女大学生自拍」命中「21岁 女大学生」");
        check(SearchCore.matchesKeywordScope(r("21个人 21岁"), "21岁", TITLE),
              "含「21岁」的名字仍然命中");
        System.out.println("ALL PRECISION CHECKS PASSED");
    }
}
