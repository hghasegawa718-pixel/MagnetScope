package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;

public final class MagicMeowSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    private static String read(Path dir, String name) throws IOException {
        return new String(Files.readAllBytes(dir.resolve(name)), StandardCharsets.UTF_8);
    }

    private static Set<String> keys(List<SearchCore.Result> rows) {
        Set<String> out = new LinkedHashSet<String>();
        for (SearchCore.Result row : rows) out.add(row.key);
        return out;
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]).resolve("magicmeow");
        final String[] seenUrl = {null};
        final String[] seenBody = {null};
        @SuppressWarnings("unchecked")
        final Map<String, String>[] seenHeaders = new Map[1];
        MagicMeowSource.Poster capture = (url, body, headers) -> {
            seenUrl[0] = url;
            seenBody[0] = body;
            seenHeaders[0] = headers;
            if (body.contains("\"page\":2")) return read(dir, "ubuntu-2.json").getBytes(StandardCharsets.UTF_8);
            if (body.contains("\"queryArg\":\"debian\"")) return read(dir, "debian-1.json").getBytes(StandardCharsets.UTF_8);
            if (body.contains("\"queryArg\":\"zzzqqqnone\"")) return read(dir, "zzzqqqnone-1.json").getBytes(StandardCharsets.UTF_8);
            return read(dir, "ubuntu-1.json").getBytes(StandardCharsets.UTF_8);
        };
        MagicMeowSource source = new MagicMeowSource(capture);

        List<SearchCore.Result> ubuntu = source.search("ubuntu", 1);
        check("https://magic.fizzmusic.net/api/search".equals(seenUrl[0]), "public POST endpoint is used");
        JSONObject request = new JSONObject(seenBody[0]);
        check("ubuntu".equals(request.getString("queryArg")), "keyword is sent as queryArg");
        check(request.getJSONArray("sort").length() == 0, "default sort is an empty array");
        check(request.getJSONArray("lengthRange").getLong(0) == 104857600L
              && request.getJSONArray("lengthRange").getLong(1) == 4398046511104L,
              "published 100M-4T default size range is sent");
        check(request.getInt("page") == 1 && request.getInt("pageSize") == 10 && request.getInt("mode") == 1,
              "page, pageSize and mode match the front-end defaults");
        check("https://magic.fizzmusic.net".equals(seenHeaders[0].get("Origin"))
              && "https://magic.fizzmusic.net/".equals(seenHeaders[0].get("Referer")),
              "browser origin and referer are retained");
        check(ubuntu.size() == 10 && keys(ubuntu).size() == 10, "first page has ten unique BTIH results");
        check("magnet:?xt=urn:btih:8e0c682f23e523e3dc948f0b0266caab9998ae10".equals(ubuntu.get(0).magnet),
              "real first ubuntu BTIH survives normalization");
        check("ubuntu".equals(ubuntu.get(0).title) && ubuntu.get(0).sizeBytes == 2561463507L
              && ubuntu.get(0).dateMs == 1757543183000L && ubuntu.get(0).seeders == -1,
              "title, size, update time and unknown seeders are retained");
        check(ubuntu.get(0).note.contains("未测做种状态"), "source note does not claim measured seeders");

        List<SearchCore.Result> ubuntu2 = source.search("ubuntu", 2);
        check(new JSONObject(seenBody[0]).getInt("page") == 2, "pagination changes the POST page field");
        check(ubuntu2.size() == 10 && keys(ubuntu2).size() == 10, "second page has ten unique BTIH results");
        Set<String> overlap = keys(ubuntu);
        overlap.retainAll(keys(ubuntu2));
        check(overlap.isEmpty(), "different pages return different BTIH sets");

        List<SearchCore.Result> debian = source.search("debian", 1);
        check(debian.size() == 10 && keys(debian).size() == 10, "debian has ten unique BTIH results");
        Set<String> crossKeyword = keys(ubuntu);
        crossKeyword.retainAll(keys(debian));
        check(crossKeyword.isEmpty(), "changing keyword changes BTIH results");
        check("magnet:?xt=urn:btih:02ae1fb4d1f130072a22452c89491f128b793257".equals(debian.get(0).magnet),
              "real first debian BTIH is parsed");

        List<SearchCore.Result> empty = source.search("zzzqqqnone", 1);
        check(empty.isEmpty(), "zero-result keyword stays empty instead of inventing rows");

        try {
            source.search("", 1);
            throw new AssertionError("empty query accepted");
        } catch (IllegalArgumentException expected) {
            check(true, "blank query is rejected before the network call");
        }

        final String[] malformed = {"{\"code\":500}", "{\"code\":200,\"data\":{\"hits\":[{\"magnetId\":\"oops\"}]}}"};
        for (String body : malformed) {
            try {
                new MagicMeowSource((url, ignored, headers) -> body.getBytes(StandardCharsets.UTF_8)).search("ubuntu", 1);
                throw new AssertionError("malformed response accepted");
            } catch (IOException expected) {
                check(true, "malformed or hash-less response is a source error");
            }
        }
    }
}
