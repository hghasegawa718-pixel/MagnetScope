package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class EztvxSourceTest {
    private static void check(boolean b, String d) { if (!b) throw new AssertionError(d); System.out.println("PASS " + d); }
    private static final String HASH = "e818ebfd3a45e6dfebcd649302da9169244717c7";
    private static final String SUGGEST = "{\"d\":[{\"id\":\"tt9999999\",\"l\":\"Unrelated\"},"
        + "{\"id\":\"tt4154796\",\"l\":\"Avengers: Endgame\"},"
        + "{\"id\":\"tt21357150\",\"l\":\"Avengers: Doomsday\"}]}";
    private static final String TORRENT = "{\"torrents\":[{\"hash\":\"" + HASH + "\","
        + "\"magnet_url\":\"magnet:?xt=urn:btih:" + HASH + "&dn=Endgame\","
        + "\"title\":\"Avengers Endgame 1080p\",\"filename\":\"endgame.mkv\","
        + "\"size_bytes\":\"1000000\",\"seeds\":7,\"date_released_unix\":1700000000}]}";
    private static final String FILTERED = "{\"imdb_id\":\"4154796\",\"torrents_count\":1,\"page\":1," + TORRENT.substring(1);
    private static final String EMPTY = "{\"torrents\":[]}";
    private static final String ZERO = "{\"imdb_id\":\"9999999\",\"torrents_count\":0,\"limit\":20,\"page\":1}";

    public static void main(String[] args) throws Exception {
        List<String> shownUrls = new ArrayList<>();
        List<SolverBridge.MagnetHit> shownHits = new ArrayList<>();
        shownHits.add(new SolverBridge.MagnetHit("magnet:?xt=urn:btih:" + HASH + "&dn=ubuntu",
            "Celtics City S01E08 Chapter VIII Ubuntu 720p AMZN WEB-DL [eztvx.to] (1.77 GB) Magnet Link"));
        int[] detailCalls = {0};
        EztvxSource.BatchFetcher noBatch = urls -> { detailCalls[0]++; return java.util.Collections.emptyList(); };
        EztvxSource.MagnetBatch showLinks = urls -> { shownUrls.addAll(urls); return shownHits; };
        List<SearchCore.Result> shown = EztvxSource.combinedBatchSearch(noBatch, showLinks, "ubuntu");
        check(detailCalls[0] == 0, "Show links hit avoids detail page expansion");
        check(shown.size() == 1 && shown.get(0).key.equals("urn:btih:" + HASH),
            "EZTV Show links hit yields the real BTIH without detail expansion");
        check(shownUrls.size() == 1 && shownUrls.get(0).startsWith("https://eztvx.to/search/ubuntu"),
            "Show links uses the keyword search URL, not a latest API route");
        check(EztvxSource.combinedBatchSearch(noBatch, showLinks, "avengers").isEmpty(),
            "unrelated keyword does not accept a Show links hit");
        String searchHtml = new String(java.nio.file.Files.readAllBytes(Path.of(args[0], "eztv-search-page.html")), StandardCharsets.UTF_8);
        java.util.Map<String, SearchCore.Result> searchRows = EztvxSource.searchPage(searchHtml, "https://eztv.yt/search/ubuntu");
        check(searchRows.size() == 1 && searchRows.containsKey("urn:btih:" + HASH), "solved EZTV search page yields the live BTIH");
        check(searchRows.values().iterator().next().page.contains("/ep/2644448/"), "search-page result links to the site detail page");
        EztvxSource withPage = new EztvxSource(url -> EMPTY.getBytes(StandardCharsets.UTF_8), url -> searchHtml.getBytes(StandardCharsets.UTF_8));
        List<String> pageRequests = java.util.Collections.synchronizedList(new ArrayList<>());
        EztvxSource tracked = new EztvxSource(url -> {
            pageRequests.add(url); return EMPTY.getBytes(StandardCharsets.UTF_8);
        }, url -> { pageRequests.add(url); return searchHtml.getBytes(StandardCharsets.UTF_8); });
        check(tracked.search("ubuntu", 1).size() == 1, "API no-hit falls back to the solved keyword page");
        System.out.println("REQUESTS " + pageRequests);
        check(pageRequests.stream().anyMatch(u -> u.startsWith("https://eztvx.to/search/ubuntu"))
                && pageRequests.stream().filter(u -> u.contains("/search/")).count() == 1,
                "fallback uses one fast mirror search request after API misses");
        List<String> requests = java.util.Collections.synchronizedList(new ArrayList<>());
        EztvxSource source = new EztvxSource(url -> {
            requests.add(url);
            if (url.contains("suggestion")) return SUGGEST.getBytes(StandardCharsets.UTF_8);
            if (url.contains("imdb_id=4154796")) return TORRENT.getBytes(StandardCharsets.UTF_8);
            return EMPTY.getBytes(StandardCharsets.UTF_8);
        });
        check(source.id().equals("eztvx") && source.enabledByDefault(), "EZTVx enabled by default");
        List<SearchCore.Result> rows = source.search("avengers", 1);
        check(rows.size() == 1, "IMDb match resolves to one EZTV torrent");
        check(requests.size() == 3 && requests.get(0).startsWith("https://v2.sg.media-imdb.com/suggestion/a/"),
            "one IMDb suggestion then two bounded API requests");
        check(requests.stream().anyMatch(u -> u.contains("imdb_id=4154796") && u.contains("page=1")),
            "API query uses the matched IMDb id and requested page");
        SearchCore.Result r = rows.get(0);
        check(r.title.equals("Avengers Endgame 1080p"), "title from EZTV API");
        check(r.key.equals("urn:btih:" + HASH), "site BTIH normalized");
        check(r.sizeBytes == 1000000 && r.seeders == 7 && r.dateMs == 1700000000000L,
            "size, seeds and release time parsed from API");
        check(r.page.equals("https://eztv.yt/api/get-torrents?imdb_id=4154796"), "API provenance retained");

        List<String> directRequests = java.util.Collections.synchronizedList(new ArrayList<>());
        EztvxSource directFiltered = new EztvxSource(url -> {
            directRequests.add(url);
            return url.contains("suggestion")
                ? SUGGEST.getBytes(StandardCharsets.UTF_8)
                : FILTERED.getBytes(StandardCharsets.UTF_8);
        });
        check(directFiltered.search("tt4154796", 1).size() == 1,
            "direct IMDb id is accepted when the API echoes that filter");
        directRequests.clear();
        List<SearchCore.Result> second = directFiltered.search("tt4154796", 2);
        check(second.size() == 1, "direct IMDb id with echoed filter keeps one row");
        check(directRequests.size() == 1 && directRequests.get(0).contains("page=2"),
            "second page forwarded to API");
        String globalFeed = new String(Files.readAllBytes(Path.of(args[0], "eztvx", "global-feed-unfiltered.json")), StandardCharsets.UTF_8);
        List<String> globalRequests = java.util.Collections.synchronizedList(new ArrayList<>());
        EztvxSource ignoredFilter = new EztvxSource(url -> {
            globalRequests.add(url);
            if (url.contains("suggestion")) return SUGGEST.getBytes(StandardCharsets.UTF_8);
            return globalFeed.getBytes(StandardCharsets.UTF_8);
        }, url -> EMPTY.getBytes(StandardCharsets.UTF_8));
        check(ignoredFilter.search("avengers", 1).isEmpty(),
            "real global feed ignoring imdb_id is not accepted as a keyword hit");
        check(globalRequests.stream().filter(u -> u.contains("imdb_id=")).count() == 2,
            "all resolved IMDb candidates are checked before rejecting the unfiltered feed");

        EztvxSource none = new EztvxSource(url -> {
            requests.add(url);
            return url.contains("suggestion") ? SUGGEST.getBytes(StandardCharsets.UTF_8)
                : ZERO.getBytes(StandardCharsets.UTF_8);
        });
        check(none.search("nothing", 1).isEmpty(), "zero-result API without torrents key is an empty page");

        EztvxSource badSuggest = new EztvxSource(
            url -> url.contains("suggestion")
                ? "<html>service unavailable</html>".getBytes(StandardCharsets.UTF_8)
                : EMPTY.getBytes(StandardCharsets.UTF_8),
            url -> searchHtml.getBytes(StandardCharsets.UTF_8));
        check(badSuggest.search("ubuntu", 1).size() == 1,
            "broken IMDb suggestion still falls back to the solved keyword page");
        List<String> ordered = java.util.Collections.synchronizedList(new ArrayList<>());
        String tvSuggest = "{\"d\":[{\"id\":\"tt4154796\",\"l\":\"Avengers Endgame\",\"q\":\"feature\"},"
            + "{\"id\":\"tt2455546\",\"l\":\"Avengers Assemble\",\"q\":\"TV series\"}]}";
        EztvxSource tolerant = new EztvxSource(url -> {
            ordered.add(url);
            if (url.contains("suggestion")) return tvSuggest.getBytes(StandardCharsets.UTF_8);
            if (url.contains("imdb_id=2455546")) return TORRENT.getBytes(StandardCharsets.UTF_8);
            throw new IOException("HTTP 451");
        });
        check(tolerant.search("avengers", 1).size() == 1, "one failed IMDb id does not discard other results");
        check(ordered.stream().anyMatch(u -> u.contains("imdb_id=2455546")), "television candidate is queried alongside feature films");
        String latest1 = new String(Files.readAllBytes(Path.of(args[0],"eztvx","latest-p1.json")), StandardCharsets.UTF_8);
        String latest2 = new String(Files.readAllBytes(Path.of(args[0],"eztvx","latest-p2.json")), StandardCharsets.UTF_8);
        List<String> latestRequests = java.util.Collections.synchronizedList(new ArrayList<>());
        EztvxSource browse = new EztvxSource(url -> {
            latestRequests.add(url);
            return url.contains("page=2") ? latest2.getBytes(StandardCharsets.UTF_8)
                : latest1.getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> newest = browse.search("eztv:latest", 1);
        check(newest.size() == 20, "empty-keyword browse returns 20 real latest releases");
        check(latestRequests.get(0).equals("https://eztv.yt/api/get-torrents?limit=20&page=1"),
            "browse uses the keyless public API endpoint");
        check(newest.stream().allMatch(row -> row.key.matches("(?i)urn:btih:[a-f0-9]{40}")), "browse rows carry real BTIH");
        List<SearchCore.Result> newest2 = browse.search("eztv:latest", 2);
        java.util.Set<String> latestKeys = new java.util.HashSet<>();
        for (SearchCore.Result row : newest) latestKeys.add(row.key);
        int latestOverlap = 0;
        for (SearchCore.Result row : newest2) if (latestKeys.contains(row.key)) latestOverlap++;
        check(newest2.size() == 20 && latestOverlap == 0, "browse page two has distinct BTIH rows");
        check(browse.search("", 1).size() == 20, "literal empty query also reaches the browse path");
        check(browse.search("eztv latest", 1).size() == 20,
            "ADB-safe alias reaches the same keyless browse path");
        String realSuggest = new String(Files.readAllBytes(Path.of(args[0],"eztvx","suggest-stranger-things.json")), StandardCharsets.UTF_8);
        String realPage1 = new String(Files.readAllBytes(Path.of(args[0],"eztvx","torrents-4574334-p1.json")), StandardCharsets.UTF_8);
        String realPage2 = new String(Files.readAllBytes(Path.of(args[0],"eztvx","torrents-4574334-p2.json")), StandardCharsets.UTF_8);
        List<String> realRequests = java.util.Collections.synchronizedList(new ArrayList<>());
        EztvxSource real = new EztvxSource(url -> {
            realRequests.add(url);
            if (url.contains("suggestion")) return realSuggest.getBytes(StandardCharsets.UTF_8);
            if (url.contains("imdb_id=4574334&limit=20&page=2")) return realPage2.getBytes(StandardCharsets.UTF_8);
            return realPage1.getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> realRows = real.search("stranger things", 1);
        check(realRows.size()==20 && realRows.get(0).title.contains("Stranger Things"),
            "real EZTV responses resolve the keyword to relevant torrents");
        List<SearchCore.Result> realSecond = real.search("stranger things", 2);
        java.util.Set<String> firstReal = new java.util.HashSet<>();
        for (SearchCore.Result row : realRows) firstReal.add(row.key);
        int realOverlap = 0;
        for (SearchCore.Result row : realSecond) if (firstReal.contains(row.key)) realOverlap++;
        check(realSecond.size()==20 && realOverlap==0, "real EZTV page two carries distinct BTIH rows");
        String wrappedSuggest = "<html><head><meta charset=\"utf-8\"></head><body><pre>"
            + realSuggest.replace("&", "&amp;") + "</pre></body></html>";
        String wrappedPage1 = "<html><body><pre>" + realPage1.replace("&", "&amp;") + "</pre></body></html>";
        EztvxSource wrapped = new EztvxSource(url -> {
            if (url.contains("suggestion")) return wrappedSuggest.getBytes(StandardCharsets.UTF_8);
            return wrappedPage1.getBytes(StandardCharsets.UTF_8);
        });
        check(wrapped.search("stranger things", 1).size()==20,
            "bridge-wrapped JSON in a pre viewer yields the same EZTV rows");        String latestBody = new String(Files.readAllBytes(Path.of(args[0],"eztvx","latest-p1.json")), StandardCharsets.UTF_8);
        EztvxSource unfiltered = new EztvxSource(url -> url.contains("suggestion")
            ? SUGGEST.getBytes(StandardCharsets.UTF_8)
            : latestBody.getBytes(StandardCharsets.UTF_8));
        check(unfiltered.search("avengers", 1).isEmpty(),
            "API response without an IMDb echo is rejected when titles do not match the keyword");
        EztvxSource stale = new EztvxSource(url -> url.contains("suggestion")
            ? SUGGEST.getBytes(StandardCharsets.UTF_8)
            : ("{\"imdb_id\":\"1\",\"torrents\":[{\"hash\":\"" + HASH + "\",\"magnet_url\":\"magnet:?xt=urn:btih:" + HASH + "\",\"title\":\"Wrong\"}]}").getBytes(StandardCharsets.UTF_8));
        try { stale.search("avengers", 1); throw new AssertionError("mismatched filter accepted"); }
        catch (IOException expected) { check(true, "API response with a different IMDb filter is rejected"); }        // The current solved keyword page lists /ep/ links but exposes no magnet; the
        // detail page carries the site's own BTIH. Both files are live bridge captures.
        String detailOnlySearch = new String(Files.readAllBytes(Path.of(args[0], "eztvx", "search-ubuntu-bridge.html")), StandardCharsets.UTF_8);
        String detailOnlyPage = new String(Files.readAllBytes(Path.of(args[0], "eztvx", "detail-2644448-bridge.html")), StandardCharsets.UTF_8);
        java.util.List<String> detailRequests = java.util.Collections.synchronizedList(new ArrayList<>());
        EztvxSource detailOnly = new EztvxSource(
            url -> EMPTY.getBytes(StandardCharsets.UTF_8),
            url -> { detailRequests.add(url);
                return url.contains("/ep/") ? detailOnlyPage.getBytes(StandardCharsets.UTF_8)
                                             : detailOnlySearch.getBytes(StandardCharsets.UTF_8); });
        java.util.List<SearchCore.Result> detailRows = detailOnly.search("ubuntu", 1);
        check(detailRows.size() == 1 && detailRows.get(0).magnet.contains(HASH),
            "solved keyword page without magnets follows an episode detail page for its BTIH");
        check(detailRows.get(0).title.contains("Ubuntu") && detailRequests.size() == 2,
            "detail fallback issues one search and one bounded episode request");
        try {
            new EztvxSource(url -> "<html><title>Just a moment...</title></html>".getBytes(StandardCharsets.UTF_8))
                .search("avengers", 1);
            throw new AssertionError("challenge accepted");
        } catch (IOException expected) { check(true, "malformed challenge response remains an error"); }
        // A bounded detail set must be fetched concurrently: with four 300 ms
        // solves a sequential implementation needs about 1.2 s.
        StringBuilder slowSearch = new StringBuilder("<html><body>");
        for (int i = 1; i <= 4; i++) slowSearch.append("<a href='/ep/").append(i).append("'>Ep ").append(i).append("</a>");
        slowSearch.append("</body></html>");
        long slowStart = System.currentTimeMillis();
        java.util.Map<String, SearchCore.Result> slowRows = EztvxSource.searchDetails(url -> {
            String hash = String.format("%040d", Integer.parseInt(url.substring(url.lastIndexOf('/') + 1)));
            return ("<html><head><title>Ubuntu Slow " + hash.substring(0, 6)
                + " - EZTV Download Torrent - EZTV</title></head><body><a href='magnet:?xt=urn:btih:"
                + hash + "'>magnet</a></body></html>").getBytes(StandardCharsets.UTF_8);
        }, slowSearch.toString(), "https://eztv.yt/search/?q1=ubuntu");
        long slowElapsed = System.currentTimeMillis() - slowStart;
        check(slowRows.size() == 4, "all four concurrent episode details yield a real BTIH");
        check(slowElapsed < 1200, "bounded episode details are fetched in parallel (" + slowElapsed + " ms)");
        StringBuilder manySuggest = new StringBuilder("{\"d\":[");
        for (int i = 1; i <= 4; i++) {
            if (i > 1) manySuggest.append(',');
            manySuggest.append("{\"id\":\"tt000000").append(i).append("\",\"l\":\"Ubuntu Test ").append(i).append("\"}");
        }
        manySuggest.append("]}");
        long apiStart = System.currentTimeMillis();
        List<SearchCore.Result> apiRows = new EztvxSource(url -> {
            if (url.contains("suggestion")) return manySuggest.toString().getBytes(StandardCharsets.UTF_8);
            try { Thread.sleep(300); } catch (InterruptedException e) { throw new RuntimeException(e); }
            String id = url.substring(url.indexOf("imdb_id=") + 8, url.indexOf("&limit="));
            String hash = id.replace("tt", "");
            while (hash.length() < 40) hash = "0" + hash;
            return ("{\"imdb_id\":\"" + id + "\",\"torrents\":[{\"hash\":\"" + hash
                + "\",\"magnet_url\":\"magnet:?xt=urn:btih:" + hash
                + "\",\"title\":\"Ubuntu API " + id + "\"}]}").getBytes(StandardCharsets.UTF_8);
        }).search("ubuntu", 1);
        long apiElapsed = System.currentTimeMillis() - apiStart;
        check(apiRows.size() == 4, "all four API candidates yield real BTIH");
        check(apiElapsed < 1200, "IMDb candidate API requests run in parallel (" + apiElapsed + " ms)");
        String mirrorHtml = new String(Files.readAllBytes(Path.of(args[0], "eztvx", "mirror-breaking-bad-p1.html")), StandardCharsets.UTF_8);
        List<String> mirrorRequests = java.util.Collections.synchronizedList(new ArrayList<>());
        EztvxSource mirrored = new EztvxSource(
            url -> EMPTY.getBytes(StandardCharsets.UTF_8),
            url -> EMPTY.getBytes(StandardCharsets.UTF_8),
            url -> {
                mirrorRequests.add(url);
                if (!url.startsWith("https://eztvx.to/search/")) throw new IOException("HTTP 403");
                return mirrorHtml.getBytes(StandardCharsets.UTF_8);
            });
        check(EztvxSource.searchSlug("Breaking Bad S01").equals("Breaking-Bad"),
            "season tag is removed before the site slug is built");
        check(EztvxSource.searchSlug("The&Last of Us").equals("TheLast-of-Us"),
            "ampersand and whitespace follow the public client rule");
        List<SearchCore.Result> mirrorRows = mirrored.search("breaking bad", 1);
        check(mirrorRequests.equals(java.util.Collections.singletonList("https://eztvx.to/search/breaking-bad")),
            "mirror route uses the current solved mirror and encoded keyword");
        check(mirrorRows.size() >= 50, "solved mirror page yields real keyword rows (" + mirrorRows.size() + ")");
        check(mirrorRows.stream().allMatch(row -> row.key.matches("(?i)urn:btih:[a-f0-9]{40}")),
            "mirror rows carry real BTIH");
        check(mirrorRows.stream().allMatch(row -> row.note.contains("镜像")),
            "mirror provenance is retained");
        // A wide keyword can yield /ep/ links with no inline magnet row. The
        // mirror must resolve a bounded detail set and keep only keyword hits.
        String epHtml = new String(Files.readAllBytes(Path.of(args[0], "eztvx", "ep-avengers-session.html")), StandardCharsets.UTF_8);
        List<String> wideDetailRequests = java.util.Collections.synchronizedList(new ArrayList<>());
        EztvxSource wideMirror = new EztvxSource(
            url -> EMPTY.getBytes(StandardCharsets.UTF_8),
            url -> EMPTY.getBytes(StandardCharsets.UTF_8),
            url -> {
                wideDetailRequests.add(url);
                if (url.contains("/search/")) return epHtml.getBytes(StandardCharsets.UTF_8);
                throw new IOException("unexpected mirror detail fetch");
            },
            urls -> {
                List<byte[]> bodies = new ArrayList<>();
                for (String url : urls) {
                    wideDetailRequests.add(url);
                    String hash = url.contains("2298212") ? "445626ac49f35298b353d5bc5bd5aa8bedcd96d7"
                        : "13257292435c00b10d6bd699882d29827596030d";
                    bodies.add(("<html><head><title>Avengers Assemble " + hash.substring(0, 6)
                        + " EZTV Download Torrent - EZTV</title></head><body><a href='magnet:?xt=urn:btih:"
                        + hash + "'>magnet</a></body></html>").getBytes(StandardCharsets.UTF_8));
                }
                return bodies;
            });
        List<SearchCore.Result> wide = wideMirror.search("avengers", 1);
        check(wide.size() == 2, "wide keyword mirror resolves episode links to real BTIH (" + wide.size() + ")");
        check(wideDetailRequests.stream().anyMatch(url -> url.contains("/ep/2298212")),
            "wide keyword resolves the publisher's episode page");
        check(wide.stream().allMatch(row -> row.note.contains("镜像详情")),
            "wide keyword rows retain mirror detail provenance");
        // A single batch can solve the mirror search page and its detail pages,
        // avoiding a second bridge round trip on the device.
        List<String> combinedUrls = java.util.Collections.synchronizedList(new ArrayList<>());
        EztvxSource combined = new EztvxSource(
            url -> EMPTY.getBytes(StandardCharsets.UTF_8),
            url -> EMPTY.getBytes(StandardCharsets.UTF_8),
            url -> { throw new IOException("mirror fetch should not be used"); },
            urls -> {
                List<byte[]> bodies = new ArrayList<>();
                for (String url : urls) {
                    combinedUrls.add(url);
                    if (url.contains("/search/")) bodies.add(epHtml.getBytes(StandardCharsets.UTF_8));
                    else {
                        String hash = url.contains("2298212") ? "445626ac49f35298b353d5bc5bd5aa8bedcd96d7"
                            : "13257292435c00b10d6bd699882d29827596030d";
                        bodies.add(("<html><head><title>Avengers " + hash.substring(0, 6)
                            + " EZTV Download Torrent - EZTV</title></head><body><a href='magnet:?xt=urn:btih:"
                            + hash + "'>magnet</a></body></html>").getBytes(StandardCharsets.UTF_8));
                    }
                }
                return bodies;
            });
        List<SearchCore.Result> combinedRows = combined.search("avengers", 1);
        check(combinedRows.size() == 5, "combined batch search yields real BTIH (" + combinedRows.size() + ")");
        check(combinedUrls.size() == 6 && combinedUrls.get(0).contains("/search/"),
            "combined search uses two bridge calls: search then five bounded details");
        // Compact bridge magnet extraction: the device never receives the
        // multi-megabyte detail bodies, only the extracted BTIH and title.
        String compactJson = new String(Files.readAllBytes(Path.of(args[0], "eztvx", "magnets-avengers.json")), StandardCharsets.UTF_8);
        org.json.JSONObject compactRoot = new org.json.JSONObject(compactJson);
        List<SolverBridge.MagnetHit> compactHits = new ArrayList<>();
        org.json.JSONArray compactBridgeRows = new org.json.JSONArray(compactRoot.getJSONObject("solution").getString("response"));
        for (int i = 0; i < compactBridgeRows.length(); i++) {
            org.json.JSONArray found = compactBridgeRows.getJSONObject(i).getJSONArray("hits");
            for (int j = 0; j < found.length(); j++) {
                org.json.JSONObject hit = found.getJSONObject(j);
                compactHits.add(new SolverBridge.MagnetHit(hit.getString("magnet"), hit.getString("title")));
            }
        }
        List<String> compactTargets = new ArrayList<>();
        EztvxSource compact = new EztvxSource(
            url -> EMPTY.getBytes(StandardCharsets.UTF_8),
            url -> EMPTY.getBytes(StandardCharsets.UTF_8),
            url -> { throw new IOException("mirror fetch should not be used"); },
            urls -> {
                java.util.List<byte[]> pages = new ArrayList<>();
                for (String url : urls) pages.add(epHtml.getBytes(StandardCharsets.UTF_8));
                return pages;
            },
            urls -> {
                compactTargets.addAll(urls);
                for (String target : urls) if (target.contains("/ep/")) return compactHits;
                return java.util.Collections.emptyList();
            });
        List<SearchCore.Result> compactRows = compact.search("avengers", 1);
        check(compactRows.size() == 2, "compact bridge magnets yield keyword-matched BTIH (" + compactRows.size() + ")");
        long compactDetailTargets = compactTargets.stream().filter(u -> u.contains("/ep/")).count();
        check(compactDetailTargets == 5 && compactRows.stream().allMatch(row -> row.note.contains("镜像详情")),
            "compact extraction keeps bounded targets and detail provenance");
        check(compactRows.stream().anyMatch(row -> row.key.equals("urn:btih:fd33b0dd7db9022a810decb6fff17df016595dcb")),
            "compact extraction keeps the publisher BTIH");
        // Real solved mirror detail page from the same session route.
        byte[] liveDetail = Files.readAllBytes(Path.of(args[0], "eztvx", "detail-wf-avengers.html"));
        SearchCore.Result parsedDetail = EztvxSource.parseDetailPage(
            "https://eztv.wf/ep/1758003/avengers-assemble-s01e02-720p-web-h264-bravery/", liveDetail);
        check(parsedDetail != null && parsedDetail.key.equals("urn:btih:fd33b0dd7db9022a810decb6fff17df016595dcb"),
            "live mirror detail page yields the publisher BTIH (" + (parsedDetail == null ? "null" : parsedDetail.key) + ")");
        check(parsedDetail.title.startsWith("Avengers Assemble"),
            "live mirror detail title is the result title");
        EztvxSource mirrorUnrelated = new EztvxSource(
            url -> EMPTY.getBytes(StandardCharsets.UTF_8),
            url -> EMPTY.getBytes(StandardCharsets.UTF_8),
            url -> mirrorHtml.getBytes(StandardCharsets.UTF_8));
        check(mirrorUnrelated.search("zzqqxxnotexist918273", 1).isEmpty(),
            "mirror rows are rejected when no title matches the keyword");
        List<String> fallbackRequests = java.util.Collections.synchronizedList(new ArrayList<>());
        EztvxSource mirrorFallback = new EztvxSource(
            url -> EMPTY.getBytes(StandardCharsets.UTF_8),
            url -> { fallbackRequests.add(url); return searchHtml.getBytes(StandardCharsets.UTF_8); },
            url -> { throw new IOException("HTTP 403"); });
        check(mirrorFallback.search("ubuntu", 1).size() == 1, "mirror failures fall back to the existing search page");
        check(fallbackRequests.stream().anyMatch(url -> url.contains("/search/ubuntu")),
            "existing fallback route is retained after mirror failure");
        byte[] directBody = Files.readAllBytes(Path.of(args[0], "eztvx", "eztvx-to-breaking-bad.html"));
        java.util.Map<String, SearchCore.Result> directRows = EztvxSource.searchPage(
            new String(directBody, StandardCharsets.UTF_8), "https://eztvx.to/search/breaking-bad");
        check(directRows.size() == 55, "current eztvx.to solved page yields 55 real BTIH rows (" + directRows.size() + ")");
        check(directRows.values().stream().allMatch(row -> row.key.matches("(?i)urn:btih:[a-f0-9]{40}")),
            "eztvx.to rows carry publisher infohashes");
        check(directRows.values().stream().anyMatch(row -> row.title.contains("Breaking Bad")),
            "eztvx.to rows keep the keyword in the title");
        List<String> bridgeTargets = new ArrayList<>();
        EztvxSource.combinedBatchSearch(
            urls -> java.util.Collections.emptyList(),
            urls -> { bridgeTargets.addAll(urls); return java.util.Collections.emptyList(); },
            "breaking bad");
        check(bridgeTargets.equals(java.util.Arrays.asList(
            "https://eztvx.to/search/breaking-bad", "https://eztv.wf/search/breaking-bad",
            "https://eztv.tf/search/breaking-bad", "https://eztv1.xyz/search/breaking-bad",
            "https://eztv.yt/search/breaking-bad")),
            "eztvx.to leads the mirror list for the solved bridge route");
        List<String> apiAfterIndex = java.util.Collections.synchronizedList(new ArrayList<>());
        EztvxSource singlePageIndex = new EztvxSource(url -> {
            apiAfterIndex.add(url);
            return EMPTY.getBytes(StandardCharsets.UTF_8);
        }, url -> searchHtml.getBytes(StandardCharsets.UTF_8));
        check(singlePageIndex.search("ubuntu", 2).isEmpty(),
            "solved EZTVx keyword index has no page two");
        check(apiAfterIndex.isEmpty(),
            "page two does not fall through to the unfiltered IMDb/API path");
        List<String> challengeRequests = java.util.Collections.synchronizedList(new ArrayList<>());
        EztvxSource challengedIndex = new EztvxSource(url -> {
            apiAfterIndex.add(url);
            return EMPTY.getBytes(StandardCharsets.UTF_8);
        }, url -> {
            challengeRequests.add(url);
            return "<html>Just a moment...</html>".getBytes(StandardCharsets.UTF_8);
        });
        try {
            challengedIndex.search("ubuntu", 2);
            throw new AssertionError("an unsolved EZTVx index must fail page two closed");
        } catch (java.io.IOException expected) {
            check(true, "unsolved EZTVx index fails page two closed");
        }
        check(challengeRequests.size() == 1 && challengeRequests.get(0).contains("/search/ubuntu")
                && apiAfterIndex.isEmpty(), "challenge path checks the site index only");
        List<String> firstRoundRequests = java.util.Collections.synchronizedList(new ArrayList<>());
        EztvxSource sameSession = new EztvxSource(url -> {
            apiAfterIndex.add(url);
            return EMPTY.getBytes(StandardCharsets.UTF_8);
        }, url -> {
            firstRoundRequests.add(url);
            return searchHtml.getBytes(StandardCharsets.UTF_8);
        });
        check(sameSession.search("ubuntu", 1).size() == 1, "first round is served by the site index");
        int before = firstRoundRequests.size();
        check(sameSession.search("ubuntu", 2).isEmpty(), "second round of the same session is empty");
        check(firstRoundRequests.size() == before && apiAfterIndex.isEmpty(),
            "second round needs no extra bridge or API request");
        EztvxSource bridgeHiccup = new EztvxSource(url -> {
            apiAfterIndex.add(url);
            return EMPTY.getBytes(StandardCharsets.UTF_8);
        }, url -> { throw new IOException("unexpected end of stream"); });
        check(bridgeHiccup.search("ubuntu", 2).isEmpty(),
            "bridge transport failure on page two is an honest empty page");
        check(apiAfterIndex.isEmpty(), "transport failure does not fall through to API");
    }
}





