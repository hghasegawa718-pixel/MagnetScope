package org.magnetscope.app;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Regression tests for 0.1.895 SLIRP burst connect resilience and bridged CSV 0-result contract. */
public final class Iteration895Test {
    private static void check(boolean cond, String desc) {
        if (!cond) throw new AssertionError("FAILED: " + desc);
        System.out.println("PASS " + desc);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]);
        SolverBridge.resetBridgeCircuit();

        // 1. Transient bridge socket refusal before bind does NOT trip 60s BRIDGE_OFFLINE_UNTIL circuit
        int freePort;
        try (ServerSocket probe = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            freePort = probe.getLocalPort();
        }
        String bridgeUrl = "http://127.0.0.1:" + freePort;
        Thread delayedServer = new Thread(() -> {
            try {
                Thread.sleep(90L);
                try (ServerSocket srv = new ServerSocket(freePort, 16, InetAddress.getByName("127.0.0.1"));
                     Socket client = srv.accept()) {
                    client.setSoTimeout(3000);
                    InputStream in = client.getInputStream();
                    byte[] buf = new byte[4096];
                    in.read(buf);
                    byte[] json = ("{\"status\":\"ok\",\"solution\":{\"status\":200,"
                        + "\"response\":\"<html><head><title>ubuntu_搜索结果 - 磁力狗</title></head>"
                        + "<body><div class='Search_tip'>找到<b>ubuntu</b>相关结果<span>0</span>个</div>"
                        + "<a href='/'>1</a><a href='/'>2</a><a href='/'>3</a><a href='/'>4</a><a href='/'>5</a><a href='/'>6</a>"
                        + "</body></html>\"}}").getBytes(StandardCharsets.UTF_8);
                    byte[] hdr = ("HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n"
                        + "Content-Length: " + json.length + "\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII);
                    OutputStream out = client.getOutputStream();
                    out.write(hdr);
                    out.write(json);
                    out.flush();
                }
            } catch (Exception ignored) {
            }
        });
        delayedServer.setDaemon(true);
        delayedServer.start();

        byte[] solved = SolverBridge.getNoDns(bridgeUrl, "https://cdn.ciligou.in:39520/search?word=ubuntu", 5000);
        String body = new String(solved, StandardCharsets.UTF_8);
        check(body.contains("找到<b>ubuntu</b>相关结果<span>0</span>个") && !SolverBridge.isBridgeOffline(bridgeUrl),
            "Transient initial connect refusal retries cleanly without tripping bridge offline cooldown");

        // 2. S1350 (cdn.ciligou.in) valid 0-result HTML parses to clean empty list
        Path csvJson = fixtures.getParent().getParent().resolve("assets").resolve("csv-sites.json");
        if (Files.exists(csvJson)) {
            List<CsvSiteRegistry.Entry> entries = CsvSiteRegistry.load(
                new String(Files.readAllBytes(csvJson), StandardCharsets.UTF_8));
            CsvSiteRegistry.Entry s1350 = null;
            for (CsvSiteRegistry.Entry e : entries) {
                if ("S1350".equalsIgnoreCase(e.id)) { s1350 = e; break; }
            }
            if (s1350 != null) {
                CsvSiteRegistry.RegisteredSource src = new CsvSiteRegistry.RegisteredSource(s1350, url -> solved);
                List<SearchCore.Result> rows = src.search("ubuntu", 1);
                check(rows.isEmpty(), "S1350 cdn.ciligou.in 0-result search page settles cleanly with 0 results");
            }
        }

        // 3. Whitelisted cleartext host ebb.la passes SolverBridge.verifyBridgeTarget while unlisted HTTP & loopback fail
        SolverBridge.verifyBridgeTarget("http://ebb.la/?s=ubuntu&paged=1", false);
        boolean unlistedHttpRejected = false;
        try { SolverBridge.verifyBridgeTarget("http://example.org/?s=ubuntu", false); }
        catch (IOException expected) { unlistedHttpRejected = expected.getMessage().contains("仅支持 HTTPS"); }
        boolean loopbackRejected = false;
        try { SolverBridge.verifyBridgeTarget("https://127.0.0.1:8443/secret", false); }
        catch (IOException expected) { loopbackRejected = expected.getMessage().contains("受限本机或内网"); }
        check(unlistedHttpRejected && loopbackRejected,
            "SolverBridge.verifyBridgeTarget allows whitelisted cleartext ebb.la while rejecting unlisted HTTP and loopback");

        SolverBridge.resetBridgeCircuit();
    }
}
