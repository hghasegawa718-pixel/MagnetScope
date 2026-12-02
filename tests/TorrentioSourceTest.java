package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class TorrentioSourceTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    private static byte[] read(Path folder, String name) {
        try { return Files.readAllBytes(folder.resolve(name)); } catch (IOException e) { throw new RuntimeException(e); }
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("torrentio");
        List<String> urls = new ArrayList<>();
        TorrentioSource source = new TorrentioSource(url -> {
            urls.add(url);
            if (url.contains("suggestion/m/matrix.json")) return read(fixtures, "suggest-matrix.json");
            if (url.contains("suggestion/b/breaking%20bad.json")) return read(fixtures, "suggest-breaking-bad.json");
            if (url.contains("suggestion/z/zzqqxxvv.json")) return read(fixtures, "suggest-control.json");
            if (url.contains("/movie/tt0133093.json")) return read(fixtures, "streams-matrix.json");
            if (url.contains("/movie/tt0234215.json")) return read(fixtures, "streams-reloaded.json");
            if (url.contains("/series/tt0903747.json")) return read(fixtures, "streams-breaking-bad.json");
            throw new IOException("unexpected " + url);
        });
        check(source.id().equals("torrentio") && source.label().contains("Torrentio"), "Torrentio identity");
        check(source.enabledByDefault(), "public stream source is enabled by default");

        List<SearchCore.Result> first = source.search("matrix", 1);
        check(urls.size() == 2 && urls.get(0).endsWith("/suggestion/m/matrix.json")
            && urls.get(1).equals("https://torrentio.strem.fun/stream/movie/tt0133093.json"),
            "IMDb suggestion resolves the exact movie id before the stream request");
        check(first.size() >= 100 && first.get(0).key.equals("urn:btih:61065ea115b7cc3e8db9fb5ab1f6f327f08bd1c9"),
            "real published infohash becomes the first result");
        check(first.get(0).magnet.contains("&dn=") && first.get(0).magnet.contains("&tr="),
            "magnet keeps the title and upstream tracker list");
        check(first.get(0).seeders == 385 && first.get(0).sizeBytes > 0,
            "site seeder count and size are parsed for sorting");
        check(first.get(0).note.contains("IMDb") && first.get(0).page.contains("torrentio.strem.fun"),
            "the source keeps its provenance");

        List<SearchCore.Result> second = source.search("matrix", 2);
        check(urls.get(3).contains("/movie/tt0234215.json"), "page two uses the next confirmed IMDb candidate");
        check(second.get(0).key.equals("urn:btih:79517665aef5d606f7d5f6e5af54f19efed02133"),
            "page two carries a distinct real candidate's hashes");
        java.util.Set<String> firstKeys = first.stream().map(r -> r.key).collect(java.util.stream.Collectors.toSet());
        java.util.Set<String> secondKeys = second.stream().map(r -> r.key).collect(java.util.stream.Collectors.toSet());
        secondKeys.retainAll(firstKeys);
        check(!first.get(0).key.equals(second.get(0).key) && secondKeys.size() < second.size() / 4,
            "two candidates add mostly distinct BTIH despite real collection overlaps");

        int before = urls.size();
        check(source.search("zzqqxxvv", 1).isEmpty() && urls.size() == before + 1,
            "unmatched keyword stops after the suggestion request");
        check(source.search("matrix", 99).isEmpty() && urls.size() == before + 1,
            "page beyond candidate list sends no request");
        List<SearchCore.Result> series = source.search("breaking bad", 1);
        check(series.size() >= 20 && urls.get(urls.size() - 1).contains("/series/tt0903747.json"),
            "qid tvSeries selects the series stream route");

        List<TorrentioSource.Candidate> candidates = TorrentioSource.parseCandidates(
            new String(read(fixtures, "suggest-matrix.json"), StandardCharsets.UTF_8), "matrix");
        check(candidates.size() >= 2 && candidates.get(0).imdb.equals("tt0133093")
            && candidates.get(0).kind.equals("movie"), "suggestion fields map title, id and type");
        check(TorrentioSource.parseCandidates(
            new String(read(fixtures, "suggest-control.json"), StandardCharsets.UTF_8), "zzqqxxvv").isEmpty(),
            "empty suggestion list yields no candidates");
        check(TorrentioSource.containsTerm("The Matrix Reloaded", "matrix")
            && !TorrentioSource.containsTerm("El Camino", "breaking bad"),
            "unrelated titles never become keyword hits");

        String malformed = "{\"streams\":[{\"infoHash\":\"not-a-hash\",\"title\":\"x\"},"
            + "{\"infoHash\":\"61065ea115b7cc3e8db9fb5ab1f6f327f08bd1c9\",\"title\":\"A\"},"
            + "{\"infoHash\":\"61065ea115b7cc3e8db9fb5ab1f6f327f08bd1c9\",\"title\":\"B\"}]}";
        List<SearchCore.Result> parsed = TorrentioSource.parseStreams(malformed, "https://torrentio.strem.fun/x");
        check(parsed.size() == 1 && parsed.get(0).title.equals("A"),
            "malformed hashes and repeated infohash are ignored or merged");
        try {
            TorrentioSource.parseStreams("{\"streams\":null}", "https://torrentio.strem.fun/x");
            throw new AssertionError("missing stream list accepted");
        } catch (IOException expected) { check(true, "missing stream list stays an error"); }
    }
}




