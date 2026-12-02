package org.magnetscope.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class SearchRankingTest {
    public static void main(String[] args) {
        SearchCore.Result exact = row(1, "Ｂｉｇ Buck Bunny");
        SearchCore.Result prefix = row(2, "big_buck-bunny.1080p");
        SearchCore.Result phrase = row(3, "Blender Big Buck Bunny");
        SearchCore.Result partial = row(4, "Bunny Buck collection");
        SearchCore.Result unrelated = row(5, "Bucks and Bunnies");
        List<SearchCore.Result> input = new ArrayList<>(Arrays.asList(partial, exact, unrelated, phrase, prefix));
        SearchRanking ranking = new SearchRanking("Big Buck Bunny");
        List<SearchCore.Result> expected = Arrays.asList(exact, prefix, phrase, partial, unrelated);
        check(ranking.sort(input, SearchRanking.Order.RELEVANCE).equals(expected), "boundaries, full-width letters and phrase matching");
        Collections.reverse(input);
        check(ranking.sort(input, SearchRanking.Order.RELEVANCE).equals(expected), "ranking independent of arrival order");
        check(new SearchRanking("大雄兔").compareTitles("动画大雄兔典藏版","儿童动画") < 0, "unsegmented Chinese matching");
        SearchCore.Result earlierAlphabetically = row(6, "Ubuntu 10.04");
        SearchCore.Result moreSeeders = row(7, "Ubuntu 26.04");
        earlierAlphabetically.seeders = 0;
        moreSeeders.seeders = 100;
        check(new SearchRanking("Ubuntu").sort(Arrays.asList(earlierAlphabetically, moreSeeders),
            SearchRanking.Order.RELEVANCE).get(0)==moreSeeders, "equally relevant titles favor known available seeders");

        exact.sizeBytes = 0; prefix.sizeBytes = 1; partial.sizeBytes = 2;
        exact.seeders = 0; unrelated.seeders = 8;
        exact.dateMs = SearchCore.parseDateIso("2024-02-29");
        prefix.dateMs = SearchCore.parseDateIso("2026-11-15");
        check(ranking.sort(input, SearchRanking.Order.SIZE).equals(Arrays.asList(partial, prefix, exact, phrase, unrelated)), "size descending with unknown values last");
        check(ranking.sort(input, SearchRanking.Order.SEEDERS).equals(Arrays.asList(unrelated, exact, prefix, phrase, partial)), "reported zero seeds precedes unknown");
        check(ranking.sort(input, SearchRanking.Order.DATE).equals(Arrays.asList(prefix, exact, phrase, partial, unrelated)), "newest dates first, stable ties");
        check(SearchCore.parseSize("1.95 GB")==1950000000L, "decimal size units");
        check(SearchCore.parseSize("624.0 MiB")==654311424L, "IEC size units");
        check(SearchCore.parseSize("4/18/2019")==-1 && SearchCore.parseSize("28 seeders")==-1
            && SearchCore.parseSize("-12 MB")==-1 && SearchCore.parseSize("12 MB / 18 MB")==-1, "reject non-size, signed and ambiguous data");
        check(SearchCore.parseDateSlash("2/31/2025")==-1 && SearchCore.parseDateIso("2024-02-29 extra")==-1
            && SearchCore.parseDateRFC822("Tue, 03 Nov 2009 07:03:00 -0000")>0, "validate complete calendar dates");
        System.out.println("ALL SEARCH RANKING CHECKS PASSED");
    }

    private static SearchCore.Result row(int id, String title) {
        return new SearchCore.Result(title, String.format("%040x", id), "", "fixture", "");
    }
    private static void check(boolean passed, String name) {
        if (!passed) throw new AssertionError(name);
        System.out.println("PASS " + name);
    }
}
