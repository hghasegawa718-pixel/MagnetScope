package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

public final class TspApiTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]).resolve("tsp-api");
        List<String> gets = new ArrayList<String>();
        List<String> posts = new ArrayList<String>();
        TspApiSource source = new TspApiSource(new TspApiSource.Fetcher() {
            public byte[] get(String url) throws IOException {
                gets.add(url);
                return Files.readAllBytes(fixtures.resolve(url.contains("offset=20") ? "page2.json" : "page1.json"));
            }
            public byte[] post(String url, String body) throws IOException {
                posts.add(url);
                return Files.readAllBytes(fixtures.resolve("key.json"));
            }
        });
        List<SearchCore.Result> first = source.search("ubuntu", 1);
        List<SearchCore.Result> second = source.search("ubuntu", 2);
        check(first.size() == 20 && second.size() == 20, "two real TSP pages parsed");
        check(Collections.disjoint(first.stream().map(r -> r.key).collect(Collectors.toList()),
            second.stream().map(r -> r.key).collect(Collectors.toList())), "offset pages contain disjoint BTIH");
        check(TspApiSource.unwrapBody("<html><body><pre>{\"torrents\":[]}</pre></body></html>").equals("{\"torrents\":[]}"),
                "browser bridge <pre> wrapper is removed before TSP JSON parsing");
        TspApiSource keyViaGet = new TspApiSource(new TspApiSource.Fetcher() {
            public byte[] get(String url) throws IOException {
                return Files.readAllBytes(fixtures.resolve(url.contains("/key") ? "key.json" : "page1.json"));
            }
            public byte[] post(String url, String body) throws IOException { throw new IOException("bridge key must use GET"); }
        }, true);
        check(!keyViaGet.search("ubuntu", 1).isEmpty(), "bridge-style key path still parses published search rows");
        check(posts.size() == 1 && posts.get(0).equals("https://api.tspsearch.dev/api/v1/key"),
            "self-serve public key is requested once per source session");
        check(gets.get(0).equals("https://api.tspsearch.dev/api/v1/search?q=ubuntu&limit=20&offset=0&apikey=fixture-public-key")
            && gets.get(1).equals("https://api.tspsearch.dev/api/v1/search?q=ubuntu&limit=20&offset=20&apikey=fixture-public-key"),
            "page maps to documented limit and offset with issued key");
        SearchCore.Result row = first.get(0);
        check(row.key.matches("urn:btih:[a-f0-9]{40}") && row.magnet.startsWith("magnet:?xt=urn:btih:"),
            "published infohash and magnet normalize to one BTIH");
        check(row.sizeBytes == 6517612871L && row.seeders == 141 && row.dateMs > 0,
            "size, reported seeders and first_seen are retained");
        check(row.sources.contains("TSP:knaben") && row.note.contains("15 个来源返回") && row.note.contains("2 个来源失败"),
            "engine attribution and failure counts are preserved honestly");

        final int[] getCount = {0};
        final int[] postCount = {0};
        TspApiSource retry = new TspApiSource(new TspApiSource.Fetcher() {
            public byte[] get(String url) throws IOException {
                getCount[0]++;
                if (getCount[0] == 1) throw new SearchCore.HttpStatusFailure(401);
                return Files.readAllBytes(fixtures.resolve("page1.json"));
            }
            public byte[] post(String url, String body) throws IOException {
                postCount[0]++;
                return Files.readAllBytes(fixtures.resolve("key.json"));
            }
        });
        check(retry.search("ubuntu", 1).size() == 20 && getCount[0] == 2 && postCount[0] == 2,
            "HTTP 401 refreshes the public key once and retries the same page");

        for (String malformed : new String[] {"<html>challenge</html>", "{\"torrents\":[{\"infohash\":\"bad\"}]}"}) {
            final String body = malformed;
            try {
                new TspApiSource(new TspApiSource.Fetcher() {
                    public byte[] get(String url) throws IOException { return body.getBytes(StandardCharsets.UTF_8); }
                    public byte[] post(String url, String form) throws IOException { return Files.readAllBytes(fixtures.resolve("key.json")); }
                }).search("ubuntu", 1);
                throw new AssertionError("malformed response accepted");
            } catch (IOException expected) {
                check(true, "malformed response remains a source error");
            }
        }
    }
}
