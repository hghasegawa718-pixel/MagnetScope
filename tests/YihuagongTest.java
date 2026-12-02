package org.magnetscope.app;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

public final class YihuagongTest {
    private static int checks;
    private static void ok(boolean value, String name) {
        if (!value) throw new AssertionError(name);
        checks++;
        System.out.println("PASS " + name);
    }
    interface Throwing { void run() throws Exception; }
    private static void rejected(Throwing op, String name) throws Exception {
        try { op.run(); throw new AssertionError(name); }
        catch (IOException | IllegalArgumentException expected) { checks++; System.out.println("PASS " + name); }
    }
    private static String read(Path dir, String name) throws Exception {
        return new String(Files.readAllBytes(dir.resolve(name)), StandardCharsets.UTF_8);
    }
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        String release = read(dir, "release.html");
        String positive = read(dir, "positive.html");
        String empty = read(dir, "empty.html");
        String url = "https://sdd0sc40.1111077.xyz/search-big%20buck%20bunny-0-0-1.html";

        RotationSource.Config config = RotationSource.parseConfig(release);
        ok(config.origin(1793724245000L).equals("https://sdd0sc40.1111077.xyz"),
            "actual publisher data reproduces recorded Yihuagong origin");
        ok(!config.origin(1793724245000L).equals(config.origin(1793724245000L + 1800000L)),
            "next observed half-hour uses a new origin without a hardcoded expired host");
        ok(YihuagongSource.queryUrl("https://example.test", "Big Buck Bunny", 1)
            .equals("https://example.test/search-Big%20Buck%20Bunny-0-0-1.html"),
            "public search redirect contract encodes spaces in a path");
        ok(YihuagongSource.queryUrl("https://example.test", "中文", 2)
            .equals("https://example.test/search-%E4%B8%AD%E6%96%87-0-0-2.html?pager_direction=next&time_range=all"),
            "published next-page route preserves UTF8 and paging parameters");

        List<SearchCore.Result> rows = YihuagongSource.parse(positive, url);
        ok(rows.size() == 20, "actual historical page yields twenty rows, not advertised total125");
        ok(rows.get(0).key.equals("urn:btih:05e3dd29803db76662488481d7141823be235aa7")
            && rows.get(0).title.equals("big_buck_bunny_1080p_stereo.avi"),
            "result hash/title pairing survives highlight markup and category removal");
        ok(rows.get(0).page.equals("https://sdd0sc40.1111077.xyz/hash/05e3dd29803db76662488481d7141823be235aa7.html")
            && rows.get(0).sources.contains("移花宫"), "source identity and absolute detail URL preserved");
        Element magnet = Jsoup.parse(read(dir, "detail.html")).selectFirst("a[href^=magnet:]");
        ok(magnet != null && SearchCore.identity(SearchCore.normalizeMagnet(magnet.attr("href"))).equals(rows.get(0).key),
            "actual detail magnet independently confirms list-path BTIH");
        ok(rows.get(0).note.contains("714.7 MB") && rows.get(0).note.contains("未测元数据或做种状态"),
            "reported metadata remains distinct from a content or seeding test");
        ok(rows.get(0).sizeBytes==714700000L && rows.get(0).dateMs==SearchCore.parseDateIso("2021-11-17"),
            "sorting reads labeled upload date rather than latest download and uses decimal MB");
        ok(YihuagongSource.parse(empty, url).isEmpty(), "actual explicit zero-count and empty-card contract accepted");
        ok(YihuagongSource.parse("\uFEFF" + positive, url).size() == 20, "optional UTF8 BOM does not alter contract");

        Document hostileBase = Jsoup.parse(positive);
        hostileBase.head().prependElement("base").attr("href", "https://unrelated.invalid/redirect/");
        ok(YihuagongSource.parse(hostileBase.outerHtml(), url).get(0).page.equals(rows.get(0).page),
            "HTML base cannot move a detail URL away from the actual request origin");
        rejected(() -> YihuagongSource.parse(positive, "https://user@unrelated.invalid/search"),
            "request URL with user-info is not accepted as an origin");
        rejected(() -> YihuagongSource.parse(positive, "http://example.test/search"),
            "non-HTTPS request URL is not accepted as an origin");

        Document duplicate = Jsoup.parse(empty);
        duplicate.body().appendChild(duplicate.selectFirst("main#main-content").clone());
        final String duplicateMain = duplicate.outerHtml();
        rejected(() -> YihuagongSource.parse(duplicateMain, url), "duplicate main containers rejected even if both say zero");
        duplicate = Jsoup.parse(empty);
        duplicate.selectFirst(".zsky-summary-meta").appendElement("b").text("125");
        final String duplicateCount = duplicate.outerHtml();
        rejected(() -> YihuagongSource.parse(duplicateCount, url), "conflicting duplicate counts cannot be swallowed by selectFirst");
        duplicate = Jsoup.parse(empty);
        duplicate.selectFirst(".zsky-summary-line").appendChild(duplicate.selectFirst(".zsky-summary-meta").clone());
        final String duplicateSummary = duplicate.outerHtml();
        rejected(() -> YihuagongSource.parse(duplicateSummary, url), "duplicate summary containers rejected");
        duplicate = Jsoup.parse(empty);
        duplicate.selectFirst("div.search_list").after(Jsoup.parse(positive).selectFirst("div.search_list").clone());
        final String conflictingLists = duplicate.outerHtml();
        rejected(() -> YihuagongSource.parse(conflictingLists, url), "empty first list cannot hide a second nonempty list");
        duplicate = Jsoup.parse(empty);
        duplicate.selectFirst("div.search_list").appendChild(duplicate.selectFirst(".zsky-empty-card").clone().text("verification required"));
        final String conflictingEmpty = duplicate.outerHtml();
        rejected(() -> YihuagongSource.parse(conflictingEmpty, url), "duplicate empty markers cannot hide conflicting text");

        Document broken = Jsoup.parse(positive);
        broken.selectFirst(".zsky-summary-meta b").text("0");
        final String falseZero = broken.outerHtml();
        rejected(() -> YihuagongSource.parse(falseZero, url), "zero count with real rows cannot become an empty result");
        broken = Jsoup.parse(empty);
        broken.selectFirst(".zsky-summary-meta b").text("1");
        final String falsePositive = broken.outerHtml();
        rejected(() -> YihuagongSource.parse(falsePositive, url), "positive count without rows rejected");
        broken = Jsoup.parse(empty);
        broken.select(".zsky-empty-card").remove();
        final String noEmptyMessage = broken.outerHtml();
        rejected(() -> YihuagongSource.parse(noEmptyMessage, url), "missing explicit empty marker is an error");
        broken = Jsoup.parse(positive);
        broken.select(".zsky-summary-meta b").remove();
        final String missingCount = broken.outerHtml();
        rejected(() -> YihuagongSource.parse(missingCount, url), "missing count is not silently zero");
        broken = Jsoup.parse(positive);
        broken.selectFirst("a.zsky-result-name").attr("href", "/unverified/05e3dd29803db76662488481d7141823be235aa7.html");
        final String badHashRoute = broken.outerHtml();
        rejected(() -> YihuagongSource.parse(badHashRoute, url), "malformed result row cannot silently disappear");
        rejected(() -> YihuagongSource.parse("<html><title>Just a moment...</title><body>Checking your browser</body></html>", url),
            "synthetic challenge response rejected rather than empty");
        broken = Jsoup.parse(positive);
        broken.selectFirst("div.search_list").appendChild(broken.selectFirst("article.zsky-result-row").clone());
        ok(YihuagongSource.parse(broken.outerHtml(), url).size() == 20, "duplicate BTIH row merges without inflating count");

        String liveRelease = read(dir, "release-live.html");
        String liveOrigin = RotationSource.parseConfig(liveRelease).origin(1794451257807L);
        String liveUrl = YihuagongSource.queryUrl(liveOrigin, "big buck bunny", 1);
        List<SearchCore.Result> live1 = YihuagongSource.parse(read(dir, "positive-live.html"), liveUrl);
        List<SearchCore.Result> live2 = YihuagongSource.parse(read(dir, "page2-live.html"), YihuagongSource.queryUrl(liveOrigin, "big buck bunny", 2));
        ok(live1.size() == 20 && live2.size() == 20, "2026-11-12 actual page1 and page2 both parsed");
        Set<String> first = new HashSet<>();
        for (SearchCore.Result row : live1) first.add(row.key);
        Set<String> second = new HashSet<>();
        for (SearchCore.Result row : live2) second.add(row.key);
        second.removeAll(first);
        ok(!second.isEmpty(), "actual page2 contains additional identities rather than repeating page1");
        ok(YihuagongSource.parse(read(dir, "empty-live.html"), YihuagongSource.queryUrl(liveOrigin, "zzqvnonexistentmagnetzzqv", 1)).isEmpty(), "2026-11-12 direct anonymous GET confirms real empty contract");
        ok(RotationSource.parseConfig(liveRelease).origin(1794451257807L).equals("https://zens6q0x.1111077.xyz"),
            "fresh publisher config reproduces independently fetched live origin");

        final List<String> calls = new ArrayList<>();
        final List<Long> times = new ArrayList<>();
        YihuagongSource limited = new YihuagongSource(u -> {
            calls.add(u); times.add(System.nanoTime());
            if (calls.size() == 1) return release.getBytes(StandardCharsets.UTF_8);
            throw new IOException("HTTP 429");
        }, () -> 1793724245000L);
        try { limited.search("big buck bunny", 1); throw new AssertionError("429 accepted"); }
        catch (IOException e) {
            ok(e.getMessage().equals("HTTP 429") && calls.size() == 2, "429 propagates without another generated mirror or retry");
        }
        ok(times.get(1) - times.get(0) >= 1990000000L, "publisher/search requests have two-second minimum spacing");
        ok(calls.get(1).equals(url), "search uses this publisher's first generated origin and observed GET route");
        Thread.currentThread().interrupt();
        try { limited.search("x", 2); throw new AssertionError("cancellation ignored"); }
        catch (InterruptedIOException expected) { ok(calls.size() == 2, "cancellation sends no new request"); }
        finally { Thread.interrupted(); }
        final int[] none = {0};
        YihuagongSource invalid = new YihuagongSource(u -> { none[0]++; return new byte[0]; }, () -> 0L);
        rejected(() -> invalid.search("x", 0), "invalid page rejected before fetching");
        rejected(() -> invalid.search(" ", 1), "empty query rejected before fetching");
        ok(none[0] == 0, "invalid input makes zero network calls");
        System.out.println("ALL " + checks + " YIHUAGONG CHECKS PASSED");
    }
}

