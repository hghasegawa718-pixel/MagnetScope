package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public final class RutorReaderTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path folder, String name) throws IOException { return Files.readAllBytes(folder.resolve(name)); }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("rutor-reader");
        List<String> readerUrls = Collections.synchronizedList(new ArrayList<>());
        List<String> headerViews = Collections.synchronizedList(new ArrayList<>());
        RutorSource source = new RutorSource(
            url -> { throw new IOException("device DNS blocked"); },
            (url, headers) -> {
                readerUrls.add(url); headerViews.add(String.valueOf(headers));
                if (url.equals("https://r.jinaai.cn/https://rutor.info/search/0/0/000/0/ubuntu")) return read(fixtures, "page1.html");
                if (url.equals("https://r.jinaai.cn/https://rutor.info/search/1/0/000/0/ubuntu")) return read(fixtures, "page2.html");
                throw new IOException("unexpected " + url);
            });
        List<SearchCore.Result> first = source.search("ubuntu", 1);
        List<SearchCore.Result> second = source.search("ubuntu", 2);
        check(first.size() == 100 && second.size() == 100, "both real reader pages parse to one hundred rows");
        check(readerUrls.get(0).equals("https://r.jinaai.cn/https://rutor.info/search/0/0/000/0/ubuntu")
            && readerUrls.get(1).equals("https://r.jinaai.cn/https://rutor.info/search/1/0/000/0/ubuntu"),
            "the public zero-based RUTOR route is preserved through the reader");
        check(headerViews.get(0).contains("X-Respond-With=html") && headerViews.get(0).contains("X-Timeout=30"),
            "reader asks for HTML with a bounded timeout");
        check(first.get(0).key.equals("urn:btih:43dac96caa5b7110fa359fdda61428e99607eefb"),
            "real published BTIH becomes the result identity");
        check(first.get(0).sizeBytes > 0 && first.get(0).dateMs > 0
            && first.get(0).page.startsWith("https://rutor.info/torrent/"),
            "size, date and detail page survive the reader body");
        java.util.Set<String> keys = new java.util.LinkedHashSet<>();
        for (SearchCore.Result row : first) keys.add(row.key);
        for (SearchCore.Result row : second) keys.add(row.key);
        check(keys.size() == 200, "the two archived pages carry two hundred distinct BTIH");
        check(first.get(0).note.contains("非本机实测"), "note does not claim a live seed test");

        RutorSource legacy = new RutorSource(
            url -> { throw new IOException("origin blocked"); },
            (url, headers) -> {
                if (!url.startsWith("https://r.jina.ai/")) throw new IOException("legacy reader not reached");
                return read(fixtures, "page1.html");
            });
        check(legacy.search("ubuntu", 1).size() == 100, "legacy reader host remains a fallback");

        List<String> directUrls = Collections.synchronizedList(new ArrayList<>());
        RutorSource mirror = new RutorSource(url -> {
            directUrls.add(url);
            if (url.startsWith("https://rutor.info/")) throw new IOException("origin DNS blocked");
            if (url.equals("https://rutor.is/search/0/0/000/0/ubuntu")) return read(fixtures, "is-direct.txt");
            throw new IOException("unexpected " + url);
        });
        List<SearchCore.Result> mirrored = mirror.search("ubuntu", 1);
        check(mirrored.size() == 100, "rutor.is official mirror yields one hundred real rows");
        check(directUrls.size() == 1 && directUrls.get(0).equals("https://rutor.is/search/0/0/000/0/ubuntu"),
            "reachable rutor.is is preferred and no reader request is spent when it succeeds");
        check(mirrored.get(0).key.equals("urn:btih:43dac96caa5b7110fa359fdda61428e99607eefb"),
            "the mirror's first result matches the origin's published BTIH");
        check(mirrored.get(0).page.startsWith("https://rutor.is/torrent/"),
            "result detail links stay on the host that was actually reached");

        List<String> liveUrls = Collections.synchronizedList(new ArrayList<>());
        RutorSource liveMirror = new RutorSource(url -> {
            liveUrls.add(url);
            if (url.equals("https://rutor.is/search/0/0/000/0/ubuntu")) return read(fixtures, "is-live-p1.html");
            if (url.equals("https://rutor.is/search/1/0/000/0/ubuntu")) return read(fixtures, "is-live-p2.html");
            throw new IOException("unexpected " + url);
        });
        List<SearchCore.Result> live1 = liveMirror.search("ubuntu", 1);
        List<SearchCore.Result> live2 = liveMirror.search("ubuntu", 2);
        java.util.Set<String> liveKeys = new java.util.HashSet<>();
        for (SearchCore.Result row : live1) liveKeys.add(row.key);
        int liveOverlap = 0;
        for (SearchCore.Result row : live2) if (liveKeys.contains(row.key)) liveOverlap++;
        check(live1.size() == 100 && live2.size() == 100 && liveOverlap == 0,
            "two live rutor.is pages give two hundred distinct BTIH");
        check(liveUrls.size() == 2 && liveUrls.get(0).contains("rutor.is") && liveUrls.get(1).contains("rutor.is"),
            "both pagination rounds use the reachable mirror");

        final int[] calls = {0};
        RutorSource cancelled = new RutorSource(url -> {
            calls[0]++;
            throw new java.io.InterruptedIOException("cancelled");
        });
        try { cancelled.search("ubuntu", 1); throw new AssertionError("cancellation lost"); }
        catch (java.io.InterruptedIOException expected) { check(calls[0] == 1, "cancellation is not retried through mirror or reader"); }
    }
}
