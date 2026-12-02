package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class MagnetDownloadSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path folder, String name) {
        try { return Files.readAllBytes(folder.resolve(name)); } catch (IOException e) { throw new RuntimeException(e); }
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("magnetdownload");
        List<String> urls = Collections.synchronizedList(new ArrayList<>());
        List<String> headers = Collections.synchronizedList(new ArrayList<>());
        MagnetDownloadSource source = new MagnetDownloadSource(
            url -> { throw new IOException("origin 403"); },
            (url, map) -> {
                urls.add(url); headers.add(map.toString());
                if (url.contains("/api/json_info?")) {
                    if (url.contains("25607977")) return read(fixtures, "api-p2.json");
                    return read(fixtures, "api-p1.json");
                }
                if (url.contains("/search/ubuntu/2/")) return read(fixtures, "search-p2.html");
                if (url.contains("/search/ubuntu/1/")) return read(fixtures, "search-p1.html");
                if (url.contains("/search/zzzzqqqqnotfound9251/")) return "<html><body></body></html>".getBytes(StandardCharsets.UTF_8);
                throw new IOException("unexpected " + url);
            });
        check(source.id().equals("magnetdownload") && source.label().equals("MagnetDownload"), "identity");
        check(source.timeoutMs() == 90000, "source budget survives default aggregation contention");

        List<SearchCore.Result> first = source.search("ubuntu", 1);
        List<SearchCore.Result> second = source.search("ubuntu", 2);
        check(first.size() == 10 && second.size() == 10, "two real reader search pages yield ten BTIH each");
        check(urls.get(0).equals("https://r.jinaai.cn/https://www.magnetdownload.com/search/ubuntu/1/")
            && urls.get(1).contains("/api/json_info?hashes=26679883-26615569-26262353-26203255-26087201-25956714-25789347-25744152-25732980-25670208"),
            "reader URL and hyphen-separated batch id contract");
        check(headers.get(0).contains("X-Respond-With=html") && headers.get(1).contains("X-Respond-With=text"),
            "list requests HTML while the API requests text");
        Set<String> keys = new LinkedHashSet<>();
        for (SearchCore.Result row : first) keys.add(row.key);
        for (SearchCore.Result row : second) keys.add(row.key);
        check(keys.size() == 19, "overlapping row ids across pages collapse to 19 unique BTIH");
        SearchCore.Result head = first.get(0);
        check(head.key.equals("urn:btih:7b3ef32cd684fa3a85f114aa83e6cf50f2b5be90"),
            "API info_hash becomes the published identity");
        check(head.title.equals("Ubuntu 26.04.1 LTS") && head.magnet.contains("&dn="),
            "API name survives into the magnet");
        check(head.sizeBytes == 9_410_271_434L && head.dateMs > 0
            && head.page.equals("https://www.magnetdownload.com/info/25670208"),
            "size, index time and detail page are preserved");
        check(head.note.contains("未测做种状态"), "note does not claim a live seed test");

        int[] bridgeCalls = {0};
        int[] directCalls = {0};
        MagnetDownloadSource bridged = MagnetDownloadSource.withBridge(
            url -> { directCalls[0]++; throw new IOException("origin 403"); },
            (url, map) -> { throw new IOException("reader refused"); },
            url -> {
                bridgeCalls[0]++;
                if (url.contains("/search/ubuntu/1/")) return read(fixtures, "bridge-search.body");
                if (url.contains("/api/json_info?")) return read(fixtures, "bridge-api.body");
                throw new IOException("unexpected bridge URL " + url);
            });
        List<SearchCore.Result> bridgeRows = bridged.search("ubuntu", 1);
        check(bridgeCalls[0] == 2 && directCalls[0] == 0, "configured bridge is preferred over the failing direct path");
        check(bridgeRows.size() == 10, "bridge body publishes ten real BTIH");
        check(bridgeRows.get(0).key.equals("urn:btih:b7268d02d4c7f26438f39fc112fd2e20c7e9a5c0"),
            "bridge path keeps the publisher info_hash as identity");
        check(source.search("zzzzqqqqnotfound9251", 1).isEmpty(), "empty search page stays empty");

        org.json.JSONObject payload = new org.json.JSONObject(new String(read(fixtures, "api-p1.json"), StandardCharsets.UTF_8));
        payload.getJSONArray("result").put(payload.getJSONArray("result").getJSONObject(0));
        String duplicated = payload.toString();
        check(MagnetDownloadSource.parseApi(duplicated).size() == 10, "identical hashes within one response are deduplicated");
        try {
            MagnetDownloadSource.parseApi("{\"ret\":1,\"error\":\"bad hashes\"}");
            throw new AssertionError("API error accepted");
        } catch (IOException expected) { check(true, "API error is an error"); }
        try {
            MagnetDownloadSource.parseApi("<html>Just a moment...</html>");
            throw new AssertionError("challenge accepted");
        } catch (IOException expected) { check(true, "challenge body is rejected"); }

        MagnetDownloadSource challenged = new MagnetDownloadSource(
            url -> "<html><head><title>403 Forbidden</title></head></html>".getBytes(StandardCharsets.UTF_8),
            (url, map) -> "<html>Just a moment...</html>".getBytes(StandardCharsets.UTF_8));
        try {
            challenged.search("ubuntu", 1);
            throw new AssertionError("challenge accepted");
        } catch (IOException expected) { check(true, "no reader content leaves a reported failure"); }
    }
}

