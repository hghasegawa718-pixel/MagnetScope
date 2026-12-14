package org.magnetscope.app;

import java.net.SocketTimeoutException;
import java.security.cert.CertPathValidatorException;
import javax.net.ssl.SSLHandshakeException;

public final class SearchPagesTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        System.out.println("PASS " + message);
    }

    public static void main(String[] args) {
        SearchPages pages = new SearchPages();
        pages.record("ready", 1, SearchPages.Outcome.NEXT_PAGE);
        pages.record("waiting", 1, SearchPages.Outcome.WAITING);
        pages.record("failed", 2, SearchPages.Outcome.FAILED);
        pages.record("finished", 2, SearchPages.Outcome.END);
        check(pages.requestPage("ready", false) == 2 && pages.requestPage("failed", false) == null
                && pages.requestPage("waiting", false) == null, "next page queries only completed sources");
        check(pages.requestPage("waiting", true) == 1 && pages.requestPage("failed", true) == 2
                && pages.requestPage("ready", true) == null, "retry keeps each unfinished source on its own page");
        check(pages.requestPage("finished", false) == null && pages.requestPage("finished", true) == null,
                "terminal source is omitted from subsequent requests");
        check(pages.hasNext(), "a live next-page cursor keeps continuous pagination available");
        pages.record("ready", 2, SearchPages.Outcome.END);
        check(!pages.hasNext(), "continuous pagination stops only after every cursor is exhausted");
        pages.record("waiting", 1, SearchPages.Outcome.WAITING);
        check(!pages.hasNext(), "waiting and failed sources do not expose a next-page cursor");
        pages.start("waiting");
        check(pages.count(SearchPages.Outcome.WAITING) == 0 && pages.count(SearchPages.Outcome.FAILED) == 1,
                "dispatch clears only the in-progress source's status count");
        pages.record("waiting", 1, SearchPages.Outcome.NEXT_PAGE);
        check(pages.requestPage("waiting", false) == 2 && pages.requestPage("waiting", true) == null,
                "successful retry makes the next page available");
        pages.reset();
        pages.record("deep", 1, SearchPages.Outcome.NEXT_PAGE);
        pages.record("deep", 2, SearchPages.Outcome.NEXT_PAGE);
        pages.record("deep", 3, SearchPages.Outcome.NEXT_PAGE);
        pages.record("deep", 4, SearchPages.Outcome.END);
        check(!pages.hasNext() && pages.requestPage("deep", false) == null,
                "deep pagination follows every page until the source reports its last page");
        pages.reset();
        check(pages.requestPage("ready", false) == null && pages.requestPage("failed", true) == null
                && pages.count(SearchPages.Outcome.FAILED) == 0, "new query discards prior cursors and statuses");

        SSLHandshakeException handshake = new SSLHandshakeException("failed");
        handshake.initCause(new CertPathValidatorException("missing anchor"));
        check(SearchCore.describeFailure(handshake).contains("证书验证"), "certificate failure stays distinct from timeout");
        check(SearchCore.describeFailure(new SocketTimeoutException()).contains("超时"), "timeout has its own status");
        SearchCore.HttpStatusFailure forbidden = new SearchCore.HttpStatusFailure(403);
        check(forbidden.accessRestricted() && SearchCore.describeFailure(forbidden).contains("403"),
                "access refusal preserves its HTTP status");
        SearchCore.HttpStatusFailure limited = new SearchCore.HttpStatusFailure(429);
        check(limited.accessRestricted() && SearchCore.describeFailure(limited).contains("频率"),
                "rate limit has its own status");
        check(SearchCore.watchdogBudgetMs("", true, 120000)==12000,
                "a solver-capable source without a bridge keeps the 12-second display budget");
        check(SearchCore.watchdogBudgetMs("http://127.0.0.1:8191", false, 120000)==12000,
                "a direct source cannot exceed the 12-second display budget");
        check(SearchCore.watchdogBudgetMs("http://127.0.0.1:8191", true, 180000)==40000,
                "an active bridge source gets the bounded 40-second cold-solve budget");
        check(SearchCore.watchdogBudgetMs("   ", true, 120000)==12000,
                "a blank bridge address uses the 12-second direct budget");
        check(SearchCore.SOURCE_DISPLAY_BUDGET_MS==12000,
                "the per-source direct display budget is 12 seconds");
        check(SearchCore.watchdogBudgetMs("http://127.0.0.1:8194", true, 60000, "magnetdog_clg38")==65000,
                "slow bridge sources receive the widened 65-second cold-solve budget when bridge is configured");
        check(SearchCore.watchdogBudgetMs("http://127.0.0.1:8194", true, 60000, "1337x")==65000,
                "ordinary bridge sources keep the bounded 40-second cold-solve budget");
    }
}
