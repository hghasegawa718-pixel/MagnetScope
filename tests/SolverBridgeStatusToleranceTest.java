package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 0.1.975: locks in the two changes that made 1337x / extratorrent / torrentquest / magnetdlpro
 * work again.
 *
 * <p>Background: several Cloudflare-fronted sites answer 403 while still shipping the complete
 * result page. x1337x.ws/search/ubuntu/1/ is 403 with 25,461 B and 20 /torrent/ links;
 * extratorrent.st/search/?search=ubuntu is 403 with 129,160 B and 50 urn:btih refs.
 *
 * <p>Two things had to change:
 * <ol>
 *   <li>{@code parsePostResponse} insisted on {@code solution.status == 200} and threw
 *       "求解桥 POST 未返回成功状态" for those pages, so the caller fell back to a direct fetch
 *       that cannot pass TLS.</li>
 *   <li>{@code hasRealPageMarkers} did not know 1337x's {@code table-list} / {@code coll-1 name}
 *       markup nor the Chinese {@code /hash/} pattern, so even the tolerant branches at L442/L956
 *       would have discarded those bodies.</li>
 * </ol>
 *
 * <p>These assertions fail on 0.1.972 and earlier and pass on 0.1.973+.
 */
public final class SolverBridgeStatusToleranceTest {

    private static void check(boolean b, String d) {
        if (!b) throw new AssertionError(d);
        System.out.println("PASS " + d);
    }

    private static String reply(int status, String body) {
        return "{\"solution\":{\"status\":" + status + ",\"response\":"
            + org.json.JSONObject.quote(body) + "}}";
    }

    private static String getQuietly(String replyJson) {
        try {
            return new String(SolverBridge.parsePostResponse(replyJson), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean rejects(String replyJson) {
        try {
            SolverBridge.parsePostResponse(replyJson);
            return false;
        } catch (IOException expected) {
            return true;
        }
    }

    /** A realistic 1337x search page: <table class="table-list"> with coll-1 name cells. */
    private static final String X1337X_LIST =
        "<html><head><title>Download ubuntu Torrents</title></head><body>"
        + "<div class=\"table-list-wrap\"><table class=\"table-list\">"
        + "<thead><tr><th>name</th></tr></thead><tbody>"
        + "<tr><td class=\"coll-1 name\"><a href=\"/torrent/2099267/Ubuntu-MATE/\">Ubuntu MATE</a></td></tr>"
        + "<tr><td class=\"coll-1 name\"><a href=\"/torrent/6536505/Ubuntu-Linux-Bible/\">Ubuntu Bible</a></td></tr>"
        + "</tbody></table></div></body></html>";

    /** A realistic 1337x detail page carrying a real magnet anchor. */
    private static final String X1337X_DETAIL =
        "<html><body><ul><li><a class=\"abc123\" href=\"magnet:?xt=urn:btih:"
        + "D0F23C109D8662A3FE9338F75839AF8D57E5D4A9&amp;dn=Ubuntu+MATE+16.04.2&amp;tr=udp%3A%2F%2Ftracker\">"
        + "</a></li></ul></body></html>";

    /** A Chinese magnet site list page using /hash/ links. */
    private static final String YUHUAGE_LIST =
        "<html><body><div class=\"result\">"
        + "<a href=\"/hash/e4be9e4db876e3e3179778b03e906297be5c8dbe\">ubuntu</a>"
        + "</div></body></html>";

    /** The Cloudflare interstitial that must still be rejected even when it carries a 200. */
    private static final String CHALLENGE =
        "<html><head><title>Just a moment...</title></head><body>"
        + "<div id=\"challenge-platform\">Enable JavaScript and cookies to continue</div></body></html>";

    public static void main(String[] args) {
        // (1) 403 with a real 1337x listing must be accepted, not thrown away.
        String list = getQuietly(reply(403, X1337X_LIST));
        check(list != null && list.contains("table-list"), "403 with a 1337x table-list page is accepted");
        check(list != null && list.contains("/torrent/2099267/"), "accepted body keeps the /torrent/ links");

        // (2) 403 detail page with a magnet anchor must be accepted.
        String detail = getQuietly(reply(403, X1337X_DETAIL));
        check(detail != null && detail.contains("urn:btih:D0F23C109D8662A3FE9338F75839AF8D57E5D4A9"),
            "403 with a magnet anchor is accepted");

        // (3) 403 with the /hash/ pattern must be accepted (yuhuage family).
        String hash = getQuietly(reply(403, YUHUAGE_LIST));
        check(hash != null && hash.contains("/hash/"), "403 with /hash/ links is accepted");

        // (4) A challenge shell must still be rejected at any status.
        check(rejects(reply(403, CHALLENGE)), "403 challenge shell is rejected");
        check(rejects(reply(200, CHALLENGE)), "200 challenge shell is rejected");

        // (5) Empty bodies stay rejected.
        check(rejects(reply(403, "")), "403 with an empty body is rejected");
        check(rejects(reply(200, "")), "200 with an empty body is rejected");

        // (6) A non-200 body with no recognisable markers stays rejected.
        check(rejects(reply(502, "<html><body>Bad Gateway</body></html>")), "502 without markers is rejected");
        check(rejects(reply(500, "<html><body>Internal Server Error</body></html>")), "500 without markers is rejected");

        // (7) The plain 200 path still works.
        String plain = getQuietly(reply(200, X1337X_LIST));
        check(plain != null && plain.contains("table-list"), "200 with a real page is accepted");

        // (8) An explicit top-level error is never accepted, whatever the solution says.
        check(rejects("{\"status\":\"error\",\"description\":\"solve failed\"}"),
            "top-level error is rejected");

        // (9) A missing solution object is rejected.
        check(rejects("{\"status\":\"ok\"}"), "missing solution is rejected");

        System.out.println("SolverBridgeStatusToleranceTest OK");
    }
}
