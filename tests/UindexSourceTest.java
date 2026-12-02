package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class UindexSourceTest {
    private static void check(boolean b, String d) { if(!b)throw new AssertionError(d);System.out.println("PASS "+d); }
    private static final String PAGE = "<html><head><title>UIndex</title></head><body><table class=\"sr-table\"><tbody>"
      + "<tr><td class=\"sr-col-cat\"><a class=\"sr-cat-badge\">Apps</a></td><td class=\"sr-col-name\">"
      + "<a class=\"sr-magnet\" href=\"magnet:?xt=urn:btih:2C6B6858D61DA9543D4231A71DB4B1C9264B0685&amp;dn=Ubuntu\">m</a>"
      + "<a class=\"sr-torrent-link\" href=\"/details.php?id=327025\">Ubuntu 22.04 LTS</a></td>"
      + "<td class=\"sr-col-size\">3.40 GB</td><td class=\"sr-col-uploaded\">1.7 years ago</td>"
      + "<td class=\"sr-col-seeders\"><span class=\"sr-seed\">70</span></td></tr>"
      + "<tr><td class=\"sr-col-cat\"><a class=\"sr-cat-badge\">XXX</a></td><td class=\"sr-col-name\">"
      + "<a class=\"sr-magnet\" href=\"magnet:?xt=urn:btih:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&amp;dn=adult\">m</a>"
      + "<a class=\"sr-torrent-link\">adult</a></td></tr></tbody></table></body></html>";
    public static void main(String[] args) throws Exception {
        List<String> requests = new ArrayList<>();
        UindexSource source = new UindexSource(url -> { requests.add(url); return PAGE.getBytes(StandardCharsets.UTF_8); });
        check(source.enabledByDefault(), "uIndex is enabled by default");
        List<SearchCore.Result> rows = source.search("ubuntu", 1);
        check(rows.size()==1, "adult category row is excluded");
        check(requests.get(0).equals("https://uindex.org/search.php?search=ubuntu&c=0"), "search uses site form parameter");
        SearchCore.Result r = rows.get(0);
        check(r.title.equals("Ubuntu 22.04 LTS"), "title from result row");
        check(r.key.equals("urn:btih:2c6b6858d61da9543d4231a71db4b1c9264b0685"), "magnet hash normalized");
        check(r.sizeBytes>0 && r.seeders==70, "size and seeders parsed");
        check(r.page.equals("https://uindex.org/details.php?id=327025"), "detail URL made absolute");
        check(source.search("a & b",1).get(0).sizeBytes>0 && requests.get(1).contains("search=a%20%26%20b"), "query encoded");
        try { new UindexSource(url -> "<html><head><title>Just a moment...</title></head></html>".getBytes(StandardCharsets.UTF_8)).search("x",1);
            throw new AssertionError("challenge accepted"); }
        catch(IOException expected){ check(true,"security challenge remains an error"); }
        String solved = new String(Files.readAllBytes(Path.of(args[0],"uindex","page1.html")), StandardCharsets.UTF_8);
        UindexSource solvedSource = new UindexSource(url -> solved.getBytes(StandardCharsets.UTF_8));
        List<SearchCore.Result> solvedRows = solvedSource.search("ubuntu",1);
        check(solvedRows.size()==100,"solved uIndex page yields 100 real rows");
        check(solvedRows.get(0).magnet.contains("xt=urn:btih:"),"solved row carries a real magnet link");
        check(solvedRows.get(0).title.length()>0,"solved row has a title");        String solvedPage2 = new String(Files.readAllBytes(Path.of(args[0],"uindex","page2.html")), StandardCharsets.UTF_8);
        List<String> page2Requests = new ArrayList<>();
        UindexSource solvedPage2Source = new UindexSource(url -> {
            page2Requests.add(url);
            return (url.contains("page=2") || url.contains("&p=2") ? solvedPage2 : solved).getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> page2Rows = solvedPage2Source.search("ubuntu", 2);
        check(page2Requests.get(0).equals("https://uindex.org/search.php?search=ubuntu&c=0&p=2"),
            "page two uses the site's own p= pagination link");
        check(page2Rows.size()==100, "solved uIndex page two yields 100 real rows");
        java.util.Set<String> firstKeys = new java.util.HashSet<>();
        for (SearchCore.Result row : solvedRows) firstKeys.add(row.key);
        int overlap = 0;
        for (SearchCore.Result row : page2Rows) if (firstKeys.contains(row.key)) overlap++;
        check(overlap==0, "page two hashes are distinct from page one");
        List<String> legacyRequests = new ArrayList<>();
        UindexSource legacyPage2 = new UindexSource(url -> {
            legacyRequests.add(url);
            if (url.contains("&p=2")) return "<html><head><title>Just a moment...</title></head></html>".getBytes(StandardCharsets.UTF_8);
            return solvedPage2.getBytes(StandardCharsets.UTF_8);
        });
        check(legacyPage2.search("ubuntu",2).size()==100 && legacyRequests.size()==2
            && legacyRequests.get(1).endsWith("&page=2"), "a challenged p= request falls back to the legacy page= parameter");
        String home = new String(Files.readAllBytes(Path.of(args[0],"uindex","home.html")), StandardCharsets.UTF_8);
        List<String> fallbackRequests = new ArrayList<>();
        UindexSource fallback = new UindexSource(url -> {
            fallbackRequests.add(url);
            if (url.contains("top.php")) return home.getBytes(StandardCharsets.UTF_8);
            throw new IOException("HTTP 403");
        });
        List<SearchCore.Result> local = fallback.search("Odyssey", 1);
        check(fallbackRequests.size()==4 && fallbackRequests.get(3).equals("https://uindex.org/top.php?t=7d&c=0"),
            "refused search tries both text proxy mirrors before the public top list");
        check(fallbackRequests.get(1).startsWith("https://r.jinaai.cn/")
            && fallbackRequests.get(2).startsWith("https://r.jina.ai/"),
            "new Jina mirror is tried before the legacy host");
        check(local.size()>0 && local.get(0).note.contains("本地关键词过滤"),"local fallback returns real magnets with an honest note");
        String jina = new String(Files.readAllBytes(Path.of(args[0],"uindex","jina-ubuntu.txt")), StandardCharsets.UTF_8);
        List<String> proxyRequests = new ArrayList<>();
        UindexSource proxy = new UindexSource(url -> {
            proxyRequests.add(url);
            if (url.startsWith("https://r.jinaai.cn/") || url.startsWith("https://r.jina.ai/")) return jina.getBytes(StandardCharsets.UTF_8);
            throw new IOException("HTTP 403");
        });
        List<SearchCore.Result> proxiedRows = proxy.search("ubuntu", 1);
        check(proxyRequests.size()==2 && proxyRequests.get(1).equals(
            "https://r.jinaai.cn/https://uindex.org/search.php?search=ubuntu&c=0"),
            "text proxy uses the exact refused site URL through the new mirror");
        check(proxiedRows.size()>=50 && proxiedRows.get(0).magnet.contains("xt=urn:btih:"),
            "text proxy returns real magnets without the browser bridge");
        check(proxiedRows.get(0).note.contains("正文代理"),"text proxy result states where the hashes came from");
        String jinaTop2 = new String(Files.readAllBytes(Path.of(args[0],"uindex","jina-top2.txt")), StandardCharsets.UTF_8);
        List<String> topRequests = new ArrayList<>();
        UindexSource top2 = new UindexSource(url -> {
            topRequests.add(url);
            if ((url.startsWith("https://r.jinaai.cn/") || url.startsWith("https://r.jina.ai/")) && url.contains("top.php")) return jinaTop2.getBytes(StandardCharsets.UTF_8);
            throw new IOException("HTTP 403");
        });
        List<SearchCore.Result> topRows = top2.search("Dexter", 2);
        check(topRequests.stream().anyMatch(u -> u.equals("https://r.jinaai.cn/https://uindex.org/top.php?t=30d&c=0")),
            "refused page-two search falls back to the public top page through text proxy");
        check(!topRows.isEmpty() && topRows.get(0).note.contains("正文代理"),
            "page-two fallback returns real magnets with an honest note");
        UindexSource emptyTop = new UindexSource(url -> {
            if ((url.startsWith("https://r.jinaai.cn/") || url.startsWith("https://r.jina.ai/")) && url.contains("top.php")) return jinaTop2.getBytes(StandardCharsets.UTF_8);
            return "<html><head><title>UIndex</title></head><body></body></html>".getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> fromEmptyHtml = emptyTop.search("Dexter", 2);
        check(!fromEmptyHtml.isEmpty(), "empty direct top HTML still tries the text proxy");
        String currentTop = new String(Files.readAllBytes(Path.of(args[0],"uindex","top-current.html")), StandardCharsets.UTF_8);
        List<SearchCore.Result> currentRows = UindexSource.parseTopList(currentTop, "https://uindex.org/top.php?t=7d&c=0");
        check(currentRows.size()>=90, "current top.php DOM yields real rows after adult-category filtering");
        check(currentRows.get(0).key.equals("urn:btih:3cf8eda6201a0cec07b650b627097c9883abf55f"),
            "current top row hash comes from the live inline magnet");
        check(currentRows.get(0).sizeBytes>0 && currentRows.get(0).seeders>0 && currentRows.get(0).dateMs>0,
            "current top row carries size, seeders and relative upload time");
        check(currentRows.get(0).note.contains("本地关键词过滤"), "current top row states its local-filter origin");
        List<String> currentRequests = new ArrayList<>();
        UindexSource currentFallback = new UindexSource(url -> {
            currentRequests.add(url);
            if (url.contains("top.php")) return currentTop.getBytes(StandardCharsets.UTF_8);
            throw new IOException("HTTP 403");
        });
        List<SearchCore.Result> mobland = currentFallback.search("MobLand", 1);
        check(!mobland.isEmpty() && mobland.get(0).title.toLowerCase().contains("mobland"),
            "refused search falls back to real current top rows by local keyword");
        check(currentRequests.get(3).equals("https://uindex.org/top.php?t=7d&c=0"),
            "first top-list facet is the current seven-day window after both proxy mirrors");
        List<String> facetRequests = new ArrayList<>();
        UindexSource facets = new UindexSource(url -> {
            facetRequests.add(url);
            return currentTop.getBytes(StandardCharsets.UTF_8);
        });
        facets.search("MobLand", 2);
        check(facetRequests.get(2).equals("https://uindex.org/top.php?t=30d&c=0"),
            "page two switches to the distinct 30-day facet instead of the ignored p= parameter");
        List<String> newFacetRequests = new ArrayList<>();
        UindexSource newFacets = new UindexSource(url -> {
            newFacetRequests.add(url);
            if (url.contains("top.php")) return currentTop.getBytes(StandardCharsets.UTF_8);
            throw new IOException("HTTP 403");
        });
        newFacets.search("MobLand", 9);
        check(newFacetRequests.get(newFacetRequests.size()-1).equals("https://uindex.org/top.php?t=all&c=5"),
            "a later window reaches a live facet beyond the old eight-facet set");
        List<String> windowRequests = new ArrayList<>();
        UindexSource window = new UindexSource(url -> {
            windowRequests.add(url);
            if (url.contains("top.php")) return currentTop.getBytes(StandardCharsets.UTF_8);
            throw new IOException("HTTP 403");
        });
        try { window.search("zzzznotarealterm", 1); throw new AssertionError("no-match accepted"); }
        catch (IOException expected) { check(true, "no-match query is reported as such"); }
        long topCalls = windowRequests.stream().filter(url -> url.contains("top.php")).count();
        check(topCalls == 24, "no-match query stops after one 24-facet window");
        List<String> lateRequests = new ArrayList<>();
        UindexSource late = new UindexSource(url -> {
            lateRequests.add(url);
            if (url.contains("top.php")) return currentTop.getBytes(StandardCharsets.UTF_8);
            throw new IOException("HTTP 403");
        });
        late.search("MobLand", 51);
        check(lateRequests.get(lateRequests.size()-1).equals("https://uindex.org/top.php?t=1y&c=7"),
            "page fifty-one reaches the last live facet verified by the matrix");
        UindexSource exhausted = new UindexSource(url -> currentTop.getBytes(StandardCharsets.UTF_8));
        check(exhausted.search("MobLand", 52).isEmpty(), "top-list facets stop after the published set");
    }
}

