package org.magnetscope.app;

import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Saved favorites must keep the dedup key and the publisher torrent link priority. */
public final class FavoritesDedupTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    public static void main(String[] args) throws Exception {
        String hash = "F55C8D6B9A9E86B3F1EC742C9E0380DD17C6DF34";
        SearchCore.Result direct = new SearchCore.Result("Ubuntu", "magnet:?xt=urn:btih:" + hash, "https://site", "Site", "note");
        direct.torrentUrl = "https://publisher.example/ubuntu.torrent";
        SearchCore.Result magnetOnly = new SearchCore.Result("Ubuntu mirror", "magnet:?xt=urn:btih:" + hash.toLowerCase(), "https://mirror", "Mirror", "note");
        JSONObject savedDirect = SearchCore.savedJson(direct);
        JSONObject savedMagnet = SearchCore.savedJson(magnetOnly);
        check(savedDirect.getString("torrentUrl").equals(direct.torrentUrl),
            "favorite keeps the publisher torrent URL");
        check(!savedMagnet.has("torrentUrl"), "magnet-only favorite does not invent a direct link");
        SearchCore.Result restoredDirect = SearchCore.fromSavedJson(savedDirect);
        SearchCore.Result restoredMagnet = SearchCore.fromSavedJson(savedMagnet);
        check(SearchCore.hasDirectTorrent(restoredDirect) && !SearchCore.hasDirectTorrent(restoredMagnet),
            "restored favorites preserve direct-link status");
        check(restoredDirect.key.equals(restoredMagnet.key), "restored favorites share the dedup identity");
        Comparator<SearchCore.Result> preference = new SearchRanking("")::compareResults;
        List<SearchCore.Result> registry = new ArrayList<>();
        registry.add(restoredMagnet);
        SearchCore.Result previous = registry.get(0);
        SearchCore.MergeOutcome outcome = SearchCore.mergePreferred(previous, restoredDirect, preference);
        registry.set(0, outcome.keep);
        check(registry.size() == 1 && SearchCore.hasDirectTorrent(registry.get(0)),
            "a restored direct-link favorite replaces the magnet-only duplicate");
        SearchCore.Result anotherMagnet = SearchCore.fromSavedJson(savedMagnet);
        SearchCore.MergeOutcome stable = SearchCore.mergePreferred(registry.get(0), anotherMagnet, preference);
        check(stable.keep == registry.get(0) && !stable.visibleChanged,
            "later magnet-only favorites cannot displace the direct-link row");
        List<SearchCore.Result> sorted = new SearchRanking("").sort(Arrays.asList(restoredMagnet, registry.get(0)),
            SearchRanking.Order.SIZE);
        check(SearchCore.hasDirectTorrent(sorted.get(0)),
            "direct-link favorite is shown first in every sort mode");
    }
}
