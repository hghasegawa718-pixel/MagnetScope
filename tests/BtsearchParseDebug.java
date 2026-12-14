package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Same logic as the adapter, but it prints why a record is rejected instead of swallowing it. */
public final class BtsearchParseDebug {
    public static void main(String[] args) throws Exception {
        String body = new String(Files.readAllBytes(Path.of(args[0])), StandardCharsets.UTF_8);
        System.out.println("bytes: " + body.length());
        int seen = 0, dataLines = 0, parsed = 0, failed = 0;
        for (String raw : body.split("\n")) {
            seen++;
            String s = raw.trim();
            if (!s.startsWith("data:")) continue;
            dataLines++;
            String json = s.substring(5).trim();
            if (!json.startsWith("{")) continue;
            try {
                org.json.JSONObject row = new org.json.JSONObject(json);
                String magnet = row.optString("download_url", "");
                String name = row.optString("name", "");
                SearchCore.Result r = new SearchCore.Result(name, magnet,
                    "https://btsearch.top/api/search/piratebay/dune", "btsearch.top", "probe");
                parsed++;
                if (parsed == 1) {
                    System.out.println("first ok: key=" + r.key + " size=" + r.sizeBytes
                        + " seeds=" + r.seeders + " title=" + r.title);
                }
            } catch (Throwable t) {
                failed++;
                if (failed <= 2) {
                    System.out.println("FAIL[" + failed + "] " + t.getClass().getName() + ": "
                        + String.valueOf(t.getMessage()).substring(0, Math.min(140,
                            String.valueOf(t.getMessage()).length())));
                    System.out.println("   json head: " + json.substring(0, Math.min(110, json.length())));
                }
            }
        }
        System.out.println("lines=" + seen + " dataLines=" + dataLines + " parsed=" + parsed + " failed=" + failed);
    }
}
