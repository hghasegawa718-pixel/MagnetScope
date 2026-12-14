package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class SolverBridgeTest {
    private static void check(boolean b, String d) { if(!b)throw new AssertionError(d);System.out.println("PASS "+d); }

    public static void main(String[] args) throws Exception {
        String solved = "<html><head><title>UIndex</title></head><body><table class=\"sr-table\"><tbody>"
            + "<tr><td><a class=\"sr-magnet\" href=\"magnet:?xt=urn:btih:2C6B6858D61DA9543D4231A71DB4B1C9264B0685\"></a>"
            + "<a class=\"sr-torrent-link\">Ubuntu</a></td></tr></tbody></table></body></html>";
        String reply = "{\"status\":\"ok\",\"solution\":{\"status\":200,\"response\":" + org.json.JSONObject.quote(solved) + "}}";
        List<String> endpoints = new ArrayList<>();
        List<String> payloads = new ArrayList<>();
        SolverBridge.Poster poster = (url, body) -> {
            endpoints.add(url); payloads.add(new String(body, StandardCharsets.UTF_8));
            return reply.getBytes(StandardCharsets.UTF_8);
        };
        SolverBridge bridge = new SolverBridge("http://127.0.0.1:8191/", url -> "<html><title>Just a moment...</title></html>".getBytes(StandardCharsets.UTF_8), poster);
        String result = new String(bridge.get("https://uindex.org/search.php?search=ubuntu&c=0"), StandardCharsets.UTF_8);
        check(result.contains("sr-table"), "bridge returns solved response");
        // request.get replies from the local bridge omit the top-level status marker;
        // the real outcome lives in solution.status. Real LimeTorrents/traffic uses this shape.
        String noTopStatus = "{\"solution\":{\"status\":200,\"response\":" + org.json.JSONObject.quote(solved) + "}}";
        SolverBridge noTop = new SolverBridge("http://127.0.0.1:8191",
            url -> "<html><title>Just a moment...</title></html>".getBytes(StandardCharsets.UTF_8),
            (u, b) -> noTopStatus.getBytes(StandardCharsets.UTF_8));
        check(new String(noTop.get("https://www.limetorrents.fun/search/all/ubuntu/date/1/"), StandardCharsets.UTF_8).contains("sr-magnet"),
            "bridge accepts solution without a top-level status marker");
        String explicitError = "{\"status\":\"error\",\"description\":\"solve failed\"}";
        // No direct fetcher: a bridge-only source must not silently accept an error
        // and fall back to an empty page.
        SolverBridge explicitErr = new SolverBridge("http://127.0.0.1:8191",
            null, (u, b) -> explicitError.getBytes(StandardCharsets.UTF_8));
        try { explicitErr.get("https://www.limetorrents.fun/"); throw new AssertionError("explicit bridge error accepted"); }
        catch (IOException expected) { check(expected.getMessage().contains("solve failed"), "explicit bridge error still rejected"); }
        String rejected403 = "{\"status\":\"ok\",\"solution\":{\"status\":403,\"response\":" + org.json.JSONObject.quote(solved) + "}}";
        SolverBridge status403 = new SolverBridge("http://127.0.0.1:8191", url -> "<html><title>Just a moment...</title></html>".getBytes(StandardCharsets.UTF_8), (u,b) -> rejected403.getBytes(StandardCharsets.UTF_8));
        check(new String(status403.get("https://ijavtorrent.com/?searchTerm=jav"), StandardCharsets.UTF_8).contains("sr-magnet"),
            "bridge accepts a real result body even when the final status is 403");
        String mypornSearch = "<html><head><title>Jav - [1] Torrents On MyPorn.Club - Page 1</title></head><body>"
            + "<div class=\"torrents_list\"><div class=\"torrent_element\"><a href=\"/t/abc\">Real row</a></div></div></body></html>";
        org.json.JSONArray batchRows = new org.json.JSONArray();
        org.json.JSONObject batchRow = new org.json.JSONObject();
        batchRow.put("status", 403); batchRow.put("response", mypornSearch); batchRows.put(batchRow);
        org.json.JSONObject batchSolution = new org.json.JSONObject();
        batchSolution.put("status", 200); batchSolution.put("response", batchRows.toString());
        org.json.JSONObject batchRoot = new org.json.JSONObject();
        batchRoot.put("status", "ok"); batchRoot.put("solution", batchSolution);
        String batchReply = batchRoot.toString();
        SolverBridge batchBridge = new SolverBridge("http://127.0.0.1:8191", url -> new byte[0], (u,b) -> batchReply.getBytes(StandardCharsets.UTF_8));
        check(new String(batchBridge.getBatch(java.util.List.of("https://www.myporn.club/s/jav")).get(0), StandardCharsets.UTF_8).contains("torrent_element"),
            "bridge batch accepts a real MyPornClub result body even when the final status is 403");
        org.json.JSONArray coalescedRows = new org.json.JSONArray();
        org.json.JSONObject firstRow = new org.json.JSONObject();
        firstRow.put("status", 200); firstRow.put("response", solved); coalescedRows.put(firstRow);
        org.json.JSONObject challengeRow = new org.json.JSONObject();
        challengeRow.put("status", 403); challengeRow.put("response", "<html><title>Just a moment...</title></html>"); coalescedRows.put(challengeRow);
        org.json.JSONObject real403Row = new org.json.JSONObject();
        real403Row.put("status", 403); real403Row.put("response", mypornSearch); coalescedRows.put(real403Row);
        org.json.JSONObject coalescedSolution = new org.json.JSONObject();
        coalescedSolution.put("status", 200); coalescedSolution.put("response", coalescedRows.toString());
        org.json.JSONObject coalescedRoot = new org.json.JSONObject();
        coalescedRoot.put("status", "ok"); coalescedRoot.put("solution", coalescedSolution);
        java.util.List<String> coalescedPayloads = new ArrayList<>();
        SolverBridge.Poster coalescedPoster = (u, b) -> {
            coalescedPayloads.add(new String(b, StandardCharsets.UTF_8));
            return coalescedRoot.toString().getBytes(StandardCharsets.UTF_8);
        };
        List<byte[]> coalesced = SolverBridge.batchPost("http://127.0.0.1:8191",
            List.of("https://a.test/1", "https://b.test/2", "https://c.test/3"), coalescedPoster, 6500L);
        check(coalesced.size() == 3 && new String(coalesced.get(0), StandardCharsets.UTF_8).contains("sr-table")
            && coalesced.get(1).length == 0
            && new String(coalesced.get(2), StandardCharsets.UTF_8).contains("torrent_element"),
            "shared batch keeps positional pages and rejects only the challenge page");
        check(coalescedPayloads.size() == 1 && coalescedPayloads.get(0).contains("request.get.batch")
            && coalescedPayloads.get(0).contains("https://b.test/2"),
            "concurrent sources share one bridge batch call");
        org.json.JSONArray partialRows = new org.json.JSONArray();
        org.json.JSONObject okRow = new org.json.JSONObject();
        okRow.put("status", 200); okRow.put("response", solved); partialRows.put(okRow);
        org.json.JSONObject lateRow = new org.json.JSONObject();
        lateRow.put("status", 403); lateRow.put("response", "<html><title>Just a moment...</title></html>"); partialRows.put(lateRow);
        org.json.JSONObject partialSolution = new org.json.JSONObject();
        partialSolution.put("status", 200); partialSolution.put("response", partialRows.toString());
        org.json.JSONObject partialRoot = new org.json.JSONObject();
        partialRoot.put("status", "ok"); partialRoot.put("solution", partialSolution);
        SolverBridge partialBridge = new SolverBridge("http://127.0.0.1:8191", url -> new byte[0], (u,b) -> partialRoot.toString().getBytes(StandardCharsets.UTF_8));
        List<byte[]> partialPages = partialBridge.getBatch(java.util.List.of("https://a.test", "https://b.test"));
        check(partialPages.size() == 2 && new String(partialPages.get(0), StandardCharsets.UTF_8).contains("sr-table")
            && partialPages.get(1).length == 0, "bridge batch keeps solved pages when a late page misses the deadline");
        String myporn403 = "{\"status\":\"ok\",\"solution\":{\"status\":403,\"response\":" + org.json.JSONObject.quote(mypornSearch) + "}}";
        SolverBridge mypornBridge = new SolverBridge("http://127.0.0.1:8191", url -> "<html><title>Just a moment...</title></html>".getBytes(StandardCharsets.UTF_8), (u,b) -> myporn403.getBytes(StandardCharsets.UTF_8));
        check(new String(mypornBridge.get("https://www.myporn.club/s/jav"), StandardCharsets.UTF_8).contains("torrent_element"),
            "bridge accepts a real MyPornClub result body even when the final status is 403");
        String challenge403 = "{\"status\":\"ok\",\"solution\":{\"status\":403,\"response\":\"<html><title>Just a moment...</title></html>\"}}";
        SolverBridge.Poster rejectPoster = (u,b) -> challenge403.getBytes(StandardCharsets.UTF_8);
        int[] refusedDirect = {0};
        SolverBridge refused = new SolverBridge("http://127.0.0.1:8191", url -> { refusedDirect[0]++; return "direct".getBytes(StandardCharsets.UTF_8); }, rejectPoster);
        try { refused.get("https://uindex.org/"); throw new AssertionError("403 challenge accepted"); }
        catch (IOException expected) { check(refusedDirect[0] == 0, "bridge 403 challenge never falls back to direct"); }
        check(endpoints.equals(List.of("http://127.0.0.1:8191/v1")), "bridge uses one ephemeral solve call");
        check(payloads.get(0).contains("request.get") && payloads.get(0).contains("uindex.org"), "bridge sends target URL");
        check(!payloads.get(0).contains("sessions.create") && !payloads.get(0).contains("\"session\""), "bridge does not create a named session");
        check(new UindexSource(url -> result.getBytes(StandardCharsets.UTF_8)).search("ubuntu",1).size()==1, "uIndex parses solved bridge body");
        int[] fallbackCalls = {0};
        SolverBridge fallback = new SolverBridge("http://127.0.0.1:8191", url -> { fallbackCalls[0]++; return solved.getBytes(StandardCharsets.UTF_8); }, (u,b) -> { throw new IOException("bridge offline"); });
        check(new String(fallback.get("https://uindex.org/search.php"), StandardCharsets.UTF_8).equals(solved), "bridge failure falls back to direct response");
        check(fallbackCalls[0] == 1, "direct fallback was called once");
        int[] transientCalls = {0}, transientDirect = {0};
        SolverBridge transientBridge = new SolverBridge("http://127.0.0.1:8191", url -> {
            transientDirect[0]++; return "<html><title>Just a moment...</title></html>".getBytes(StandardCharsets.UTF_8);
        }, (u, b) -> {
            transientCalls[0]++;
            if (transientCalls[0] == 1) throw new IOException("HTTP 500");
            return reply.getBytes(StandardCharsets.UTF_8);
        });
        check(new String(transientBridge.get("https://uindex.org/search.php?search=ubuntu&c=0"), StandardCharsets.UTF_8).contains("sr-table"),
            "one transient bridge HTTP error is retried and solved");
        check(transientCalls[0] == 2 && transientDirect[0] == 0, "transient retry uses the bridge twice and never the challenged direct path");
        String btHtml = new String(Files.readAllBytes(Path.of(args[0],"btgoogle-page1.html")), StandardCharsets.UTF_8);
        List<SearchCore.Result> btRows = BtGoogleSource.parse(btHtml, "https://btgoogle.com/partials/search/results?q=ubuntu&sort=relevance&page=1");
        check(btRows.size()==15,"solved BTGoogle page parses 15 real rows");
        check(btRows.get(0).magnet.contains("xt=urn:btih:"),"BTGoogle row carries a real magnet");
        String solvedTorrent9 = new String(Files.readAllBytes(Path.of(args[0],"torrent9-bridge-solved.html")), StandardCharsets.UTF_8);
        check(!SolverBridge.isChallenge(solvedTorrent9),"solved Torrent9 body with CF telemetry is accepted");
        String solvedSexyPics = new String(Files.readAllBytes(Path.of(args[0],"sexy-pics","solved-telemetry-empty.html")), StandardCharsets.UTF_8);
        check(!SolverBridge.isChallenge(solvedSexyPics),"solved Sexy-Pics body with CF telemetry is accepted");
        String solvedKickass = "<html><head><title>Kickass Torrents</title></head><body>"
            + "<script src=\"/cdn-cgi/challenge-platform/x.js\"></script>"
            + "<a class=\"cellMainLink\" href=\"/torrent/1\">Ubuntu</a>"
            + "<a class=\"cellMainLink\" href=\"/torrent/2\">Ubuntu server</a></body></html>";
        check(!SolverBridge.isChallenge(solvedKickass),"solved Kickass rows with CF telemetry are accepted");
        String solvedRotation = "<html><head><title>磁力搜</title></head><body>"
            + "<script>const CONFIG = { domains: [\"3030117.xyz\"], intervalMinutes: 30, codeLength: 8 };</script></body></html>";
        check(!SolverBridge.isChallenge(solvedRotation),"rotation release page with CONFIG is not a challenge");
        String solvedFanhaolou = "<html><head><title>ubuntu - 番号楼</title></head><body>"
            + "<script src=\"/cdn-cgi/challenge-platform/x.js\"></script>"
            + "<div class=\"list-area\"><dl class=\"item\"><dt><a href=\"/hash/"
            + "5004992de9fbcc47977bff88b016efc3211b10c8.html\">Ubuntu</a></dt></dl></div></body></html>";
        check(!SolverBridge.isChallenge(solvedFanhaolou),"real Fanhaolou rows with CF telemetry are accepted");
        String rotation403 = "{\"status\":\"ok\",\"solution\":{\"status\":403,\"response\":" + org.json.JSONObject.quote(solvedRotation) + "}}";
        SolverBridge rotationBridge = new SolverBridge("http://127.0.0.1:8191", url -> "<html><title>Just a moment...</title></html>".getBytes(StandardCharsets.UTF_8), (u,b) -> rotation403.getBytes(StandardCharsets.UTF_8));
        check(new String(rotationBridge.get("https://xn--tfr402b76o.com/"), StandardCharsets.UTF_8).contains("intervalMinutes"),
            "bridge accepts the real rotation release body even with status 403");
        String kickass403 = "{\"status\":\"ok\",\"solution\":{\"status\":403,\"response\":" + org.json.JSONObject.quote(solvedKickass) + "}}";
        SolverBridge kickassBridge = new SolverBridge("http://127.0.0.1:8191", url -> "<html><title>Just a moment...</title></html>".getBytes(StandardCharsets.UTF_8), (u,b) -> kickass403.getBytes(StandardCharsets.UTF_8));
        check(new String(kickassBridge.get("https://kickasstorrents.to/search/ubuntu/1/"), StandardCharsets.UTF_8).contains("cellMainLink"),
            "bridge accepts a real Kickass result body even when the final status is 403");
        String interstitial = "<html><head><title>Just a moment...</title></head><body><script src=\"/cdn-cgi/challenge-platform/scripts/jsd/main.js\"></script></body></html>";
        org.json.JSONArray binaryRows = new org.json.JSONArray();
        binaryRows.put("ZDE6YQ=="); binaryRows.put(""); binaryRows.put("ZA==");
        org.json.JSONObject binarySolution = new org.json.JSONObject();
        binarySolution.put("status", 200); binarySolution.put("response", binaryRows.toString());
        org.json.JSONObject binaryRoot = new org.json.JSONObject();
        binaryRoot.put("status", "ok"); binaryRoot.put("solution", binarySolution);
        List<byte[]> binary = SolverBridge.parseBytesBatch(binaryRoot.toString());
        check(binary.size() == 3 && new String(binary.get(0), StandardCharsets.ISO_8859_1).equals("d1:a")
            && binary.get(1).length == 0 && new String(binary.get(2), StandardCharsets.ISO_8859_1).equals("d"),
            "binary bridge batch decodes base64 and preserves empty rows");
        org.json.JSONObject postSolution = new org.json.JSONObject();
        postSolution.put("status", 200); postSolution.put("response", "{\"code\":200}");
        org.json.JSONObject postRoot = new org.json.JSONObject();
        postRoot.put("status", "ok"); postRoot.put("solution", postSolution);
        check(new String(SolverBridge.parsePostResponse(postRoot.toString()), StandardCharsets.UTF_8).contains("\"code\""),
            "bridge POST response returns the upstream body");
        check(SolverBridge.isChallenge(interstitial),"Cloudflare interstitial is still rejected");
        String sparse = "<html><head><title>Torrent9</title></head><body><script src=\"/cdn-cgi/challenge-platform/x.js\"></script><a href=\"/1\">1</a></body></html>";
        check(SolverBridge.isChallenge(sparse),"sparse challenge-platform page is rejected");
        try { new SolverBridge("https://example.org:8191", url -> "<html><title>Just a moment...</title></html>".getBytes(StandardCharsets.UTF_8), poster).get("https://uindex.org/"); throw new AssertionError("remote bridge accepted"); }
        catch(IOException expected) { check(true, "remote bridge is rejected"); }
        try { new SolverBridge("http://127.0.0.1:8191", url -> "<html><title>Just a moment...</title></html>".getBytes(StandardCharsets.UTF_8), (u,b) -> "{\"status\":\"error\",\"description\":\"timeout\"}".getBytes(StandardCharsets.UTF_8)).get("https://uindex.org/"); throw new AssertionError("bridge error accepted"); }
        catch(IOException expected) { check(expected.getMessage().contains("timeout"), "bridge error is reported"); }
    }
}



