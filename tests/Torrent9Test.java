package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.Map;

public final class Torrent9Test {
    static Path fixtures;
    private static void check(boolean b,String d){if(!b)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static byte[] read(String name)throws Exception{return Files.readAllBytes(fixtures.resolve(name));}
    public static void main(String[]args)throws Exception{
        fixtures=Path.of(args[0]);
        byte[] search=read("search.html"), first=read("detail-1.html"), second=read("detail-2.html"), empty=read("empty.html");
        List<String> urls=Collections.synchronizedList(new ArrayList<>());
        Torrent9Source source=new Torrent9Source(url->{
            urls.add(url);
            if(url.equals("https://www7.torrent9.to/search_torrent/ubuntu.html"))return search;
            if(url.contains("/torrent/49542/"))return first;
            if(url.contains("/torrent/49504/"))return second;
            if(url.equals("https://www7.torrent9.to/search_torrent/zzqqxx-nonexistent.html"))return empty;
            if(url.equals("https://www.torrent9.club/search_torrent/zzqqxx-nonexistent.html"))return empty;
            if(url.equals("https://torrent9.to/search_torrent/zzqqxx-nonexistent.html"))return empty;
            throw new java.io.IOException("unexpected detail "+url);
        });
        List<SearchCore.Result> rows=source.search("ubuntu",1);
        check(rows.size()==2,"real search page plus two real detail pages yield two public results");
        check(rows.get(0).key.equals("urn:btih:febd9a2cb755ec82e6e7a015a8dc497fde9dd507"),"detail magnet supplies the published BTIH");
        check(rows.get(0).magnet.contains("tr="),"published tracker list survives HTML entity decoding");
        check(rows.get(0).sizeBytes>0&&rows.get(1).sizeBytes>0&&rows.get(0).seeders>=0,"search row size and site-reported seeders feed sorting");
        check(rows.get(0).dateMs>0,"published date feeds time sorting");

        check(urls.contains("https://www7.torrent9.to/search_torrent/ubuntu.html"),"current www7 mirror is queried");
        List<SearchCore.Result> none=source.search("zzqqxx nonexistent",1);
        check(none.isEmpty(),"empty public search page is a valid empty result");
        check(source.supportsPagination(),"documented keyword pagination is supported");
        Torrent9Source challenge=new Torrent9Source(url->"<html><head><title>Just a moment...</title></head></html>".getBytes(StandardCharsets.UTF_8));
        try{challenge.search("ubuntu",1);throw new AssertionError("challenge accepted");}catch(java.io.IOException expected){check(true,"challenge remains a source failure");}


        // A095: the current www.torrent9.club mirror serves real keyword rows and
        // detail magnets through the bridge; related popular movies are excluded.
        List<String> clubUrls = Collections.synchronizedList(new ArrayList<>());
        Torrent9Source club = new Torrent9Source(url -> {
            clubUrls.add(url);
            if (url.equals("https://www.torrent9.club/search_torrent/ubuntu.html")) return Files.readAllBytes(fixtures.resolve("search-club.html"));
            if (url.contains("/torrent/48951/")) return Files.readAllBytes(fixtures.resolve("detail-club-48951.html"));
            if (url.contains("/torrent/49504/")) return Files.readAllBytes(fixtures.resolve("detail-club-49504.html"));
            if (url.contains("/torrent/49542/")) return Files.readAllBytes(fixtures.resolve("detail-club-49542.html"));
            throw new java.io.IOException("unexpected mirror URL " + url);
        });
        List<SearchCore.Result> clubRows = club.search("ubuntu", 1);
        check(clubRows.size() == 3, "current Torrent9 mirror yields three keyword rows");
        check(clubRows.stream().allMatch(r -> r.title.toLowerCase(Locale.ROOT).contains("ubuntu")),
                "unrelated popular movies are filtered out of the keyword page");
        check(clubRows.stream().anyMatch(r -> r.key.equals("urn:btih:574034e0ec52ba3bf08b5c58ab4a5dee0627fa89"))
                && clubRows.stream().anyMatch(r -> r.key.equals("urn:btih:a986af00ad729f22076b3359f639f2ec6b3b8df3"))
                && clubRows.stream().anyMatch(r -> r.key.equals("urn:btih:febd9a2cb755ec82e6e7a015a8dc497fde9dd507")),
                "all three bridge-solved detail BTIHs are real and deduplicated");
        check(clubUrls.contains("https://www.torrent9.club/search_torrent/ubuntu.html"),
                "older club mirror remains usable when the current one is unavailable");

        // A139: the Jackett current mirror serves keyword rows and real detail BTIHs
        // without a bridge; the control word is rejected by the app's relevance guard.
        List<String> currentUrls = Collections.synchronizedList(new ArrayList<>());
        Torrent9Source current = new Torrent9Source(url -> {
            currentUrls.add(url);
            if (url.equals("https://www7.torrent9.to/search_torrent/ubuntu.html")) return Files.readAllBytes(fixtures.resolve("search-current-www7.html"));
            if (url.contains("/search_torrent/zzqqxx-nonexistent.html")) return Files.readAllBytes(fixtures.resolve("empty-current-www7.html"));
            if (url.contains("/torrent/49542/")) return Files.readAllBytes(fixtures.resolve("current-detail-torrent_49542_ubuntu_ultimate_edition_1_4_dvd.html"));
            if (url.contains("/torrent/49504/")) return Files.readAllBytes(fixtures.resolve("current-detail-torrent_49504_super_ubuntu_2008_09.html"));
            if (url.contains("/torrent/48951/")) return Files.readAllBytes(fixtures.resolve("current-detail-torrent_48951_ubuntu_10_04_desktop_32_bits.html"));
            throw new java.io.IOException("unexpected current mirror URL " + url);
        });
        List<SearchCore.Result> currentRows = current.search("ubuntu", 1);
        check(currentRows.size() == 3, "current www7 search page plus three real detail pages yield three rows");
        check(currentRows.stream().allMatch(r -> r.title.toLowerCase(Locale.ROOT).contains("ubuntu")),
                "unrelated rows from the current mirror are filtered by keyword");
        check(currentRows.stream().anyMatch(r -> r.key.equals("urn:btih:febd9a2cb755ec82e6e7a015a8dc497fde9dd507"))
                && currentRows.stream().anyMatch(r -> r.key.equals("urn:btih:a986af00ad729f22076b3359f639f2ec6b3b8df3"))
                && currentRows.stream().anyMatch(r -> r.key.equals("urn:btih:574034e0ec52ba3bf08b5c58ab4a5dee0627fa89")),
                "three real BTIHs from current detail pages are deduplicated");
        check(new java.util.HashSet<>(currentUrls).contains("https://www7.torrent9.to/search_torrent/ubuntu.html"),
                "current mirror request uses the observed keyword route");
        check(current.search("zzqqxx nonexistent", 1).isEmpty(),
                "control-word rows on the current mirror are rejected");

        // A053: the public reader returns the same search rows and detail magnets.
        List<String> readerUrls = Collections.synchronizedList(new ArrayList<>());
        List<Map<String, String>> readerHeaders = Collections.synchronizedList(new ArrayList<>());
        Torrent9Source readerSource = new Torrent9Source(
            url -> { throw new java.io.IOException("origin unreachable on this device"); },
            (url, headers) -> {
                readerUrls.add(url);
                readerHeaders.add(headers);
                if (url.contains("/torrent/49542/")) return Files.readAllBytes(fixtures.resolve("detail-jina-1.html"));
                if (url.contains("/torrent/49504/")) return Files.readAllBytes(fixtures.resolve("detail-jina-2.html"));
                return Files.readAllBytes(fixtures.resolve("search-jina.html"));
            });
        List<SearchCore.Result> readerRows = readerSource.search("ubuntu", 1);
        check(readerRows.size() >= 2 && readerRows.get(0).key.equals(
                "urn:btih:febd9a2cb755ec82e6e7a015a8dc497fde9dd507"),
                "reader search and detail pages yield the same real BTIH");
        check(readerUrls.stream().anyMatch(u -> u.startsWith("https://r.jinaai.cn/") && u.contains("/search_torrent/ubuntu.html"))
                && readerUrls.stream().anyMatch(u -> u.contains("/torrent/49542/")),
                "reader fallback uses observed search and detail routes");
        check(!readerHeaders.isEmpty() && "true".equals(readerHeaders.get(0).get("X-No-Cache")),
                "fresh-cache reader headers are retained");
        check(readerSource.search("zzqqxx-nonexistent", 2).isEmpty(), "reader fallback keeps explicit empty pages empty");

        // One bridge batch resolves all detail pages without serial reader fallbacks.
        List<String> singleDetailUrls = Collections.synchronizedList(new ArrayList<>());
        List<String> batchedUrls = new ArrayList<>();
        Torrent9Source batched = new Torrent9Source((Torrent9Source.Fetcher) url -> {
            singleDetailUrls.add(url);
            if (url.equals("https://www7.torrent9.to/search_torrent/ubuntu.html")) return search;
            if (url.equals("https://www.torrent9.club/search_torrent/ubuntu.html") || url.equals("https://torrent9.to/search_torrent/ubuntu.html")) return empty;
            throw new java.io.IOException("detail must come from batch: " + url);
        }, (Torrent9Source.DetailBatch) batchTargets -> {
            batchedUrls.addAll(batchTargets);
            List<byte[]> bodies = new ArrayList<>();
            for (String url : batchTargets) {
                if (url.contains("/torrent/49542/")) bodies.add(Files.readAllBytes(fixtures.resolve("detail-1.html")));
                else if (url.contains("/torrent/49504/")) bodies.add(Files.readAllBytes(fixtures.resolve("detail-2.html")));
                else if (url.contains("/torrent/48951/")) bodies.add(Files.readAllBytes(fixtures.resolve("current-detail-torrent_48951_ubuntu_10_04_desktop_32_bits.html")));
                else throw new java.io.IOException("unexpected batch url " + url);
            }
            return bodies;
        });
        List<SearchCore.Result> batchRows = batched.search("ubuntu", 1);
        check(batchRows.size() >= 2 && batchedUrls.size() == 3, "one bridge batch resolves all Torrent9 detail pages");
        check(singleDetailUrls.stream().noneMatch(u -> u.contains("/torrent/")), "batch mode does not fetch detail pages one by one");
        check(batchRows.get(0).key.startsWith("urn:btih:"), "batch details keep real BTIH identities");

        List<String> searchBatchUrls = new ArrayList<>();
        Torrent9Source both = new Torrent9Source((Torrent9Source.SearchBatch) batchSearchUrls -> {
            searchBatchUrls.addAll(batchSearchUrls);
            List<byte[]> bodies = new ArrayList<>();
            bodies.add(Files.readAllBytes(fixtures.resolve("search.html")));
            bodies.add(new byte[0]);
            bodies.add(new byte[0]);
            return bodies;
        }, (Torrent9Source.DetailBatch) batchDetailUrls -> {
            List<byte[]> bodies = new ArrayList<>();
            for (String url : batchDetailUrls) {
                if (url.contains("/torrent/49542/")) bodies.add(Files.readAllBytes(fixtures.resolve("detail-1.html")));
                else if (url.contains("/torrent/49504/")) bodies.add(Files.readAllBytes(fixtures.resolve("detail-2.html")));
                else bodies.add(new byte[0]);
            }
            return bodies;
        });
        List<SearchCore.Result> bothRows = both.search("ubuntu", 1);
        check(bothRows.size() == 2, "one search batch plus one detail batch yields real results");
        check(searchBatchUrls.size() == 3 && searchBatchUrls.get(0).equals("https://www7.torrent9.to/search_torrent/ubuntu.html"),
            "search batch requests the current mirror and its fallbacks together");
        check(bothRows.get(0).key.startsWith("urn:btih:"), "combined batch keeps real BTIH identities");

        // Contract re-discovered from the maintained Jackett definition: the current
        // mirror paginates at /search_torrent/{q}/page-{n} and detail magnets can use
        // either 40-hex or 32-character Base32 BTIH.
        List<String> spiderUrls = Collections.synchronizedList(new ArrayList<>());
        Torrent9Source spider = new Torrent9Source(url -> {
            spiderUrls.add(url);
            if (url.equals("https://www7.torrent9.to/search_torrent/spider.html"))
                return Files.readAllBytes(fixtures.resolve("search-spider-www7-p1.html"));
            if (url.equals("https://www7.torrent9.to/search_torrent/spider/page-2"))
                return Files.readAllBytes(fixtures.resolve("search-spider-www7-p2.html"));
            if (url.contains("/torrent/")) {
                String id = url.substring(url.indexOf("/torrent/") + 9).split("/", 2)[0];
                Path file = fixtures.resolve("detail-spider-" + id + ".html");
                if (Files.exists(file)) return Files.readAllBytes(file);
            }
            return new byte[0];
        });
        List<SearchCore.Result> spiderFirst = spider.search("spider", 1);
        List<SearchCore.Result> spiderSecond = spider.search("spider", 2);
        check(spiderFirst.size() == 8, "spider first page yields eight real detail BTIHs");
        check(spiderSecond.size() == 6, "spider second page deduplicates two Base32 detail hashes");
        Set<String> firstKeys = new HashSet<>();
        for (SearchCore.Result row : spiderFirst) firstKeys.add(row.key);
        check(spiderSecond.stream().noneMatch(row -> firstKeys.contains(row.key)),
                "documented second page changes the BTIH set");
        check(spiderUrls.contains("https://www7.torrent9.to/search_torrent/spider/page-2"),
                "second page uses the observed pagination route");
        check(spiderSecond.stream().anyMatch(row ->
                row.key.equals("urn:btih:9b0eca5e1176c17b9c40f60a012afd657787b7df")),
                "Base32 detail magnet is normalized to the same BTIH identity");
    }
}


