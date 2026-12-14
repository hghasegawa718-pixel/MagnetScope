package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class OneThreeThreeSevenXSourceTest {
    private static void check(boolean b,String d){if(!b)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static final String SEARCH="<html><head><title>Download ubuntu Torrents | 1337x</title></head><body><table><tbody>"
      +"<tr><td class=\"coll-1 name\"><a href=\"/sub/20/0/\" class=\"icon\">linux</a><a href=\"/torrent/2099267/Ubuntu-MATE/\">Ubuntu MATE 16.04.2</a></td>"
      +"<td class=\"coll-2 seeds\">260</td><td class=\"coll-3 leeches\">2</td><td class=\"coll-date\">Mar. 7th '17</td>"
      +"<td class=\"coll-4 size\">1.1 GB<span class=\"seeds\">260</span></td></tr>"
      +"<tr><td class=\"coll-1 name\"><a href=\"/sub/9/0/\" class=\"icon\">xxx</a><a href=\"/torrent/1/adult/\">adult</a></td></tr>"
      +"</tbody></table></body></html>";
    private static final String DETAIL="<html><head><title>Ubuntu MATE</title></head><body>"
      +"<a href=\"magnet:?xt=urn:btih:D0F23C109D8662A3FE9338F75839AF8D57E5D4A9&amp;dn=Ubuntu+MATE\">magnet</a></body></html>";
    public static void main(String[]args)throws Exception{
        List<String> requests=java.util.Collections.synchronizedList(new ArrayList<>());
        OneThreeThreeSevenXSource source=new OneThreeThreeSevenXSource(url->{requests.add(url);
            if(url.contains("/torrent/"))return DETAIL.getBytes(StandardCharsets.UTF_8);
            return SEARCH.getBytes(StandardCharsets.UTF_8);});
        check(source.id().equals("1337x")&&source.enabledByDefault(),"1337x enabled by default");
        List<SearchCore.Result> rows=source.search("ubuntu",1);
        check(rows.size()==1,"adult category row is excluded");
        check(requests.size()==2 && requests.get(0).equals("https://1337x.st/search/ubuntu/1/"),"one search plus one detail request");
        SearchCore.Result r=rows.get(0);
        check(r.title.equals("Ubuntu MATE 16.04.2"),"title from search row");
        check(r.key.equals("urn:btih:d0f23c109d8662a3fe9338f75839af8d57e5d4a9"),"detail magnet hash normalized");
        check(r.sizeBytes>0&&r.seeders==260,"size and seeders parsed from row");
        check(r.page.equals("https://1337x.st/torrent/2099267/-/"),"canonical detail URL avoids slug redirect");
        List<String> capped=java.util.Collections.synchronizedList(new ArrayList<>());
        OneThreeThreeSevenXSource bounded=new OneThreeThreeSevenXSource(url->{capped.add(url);
            if(url.contains("2099268"))return DETAIL.replace("D0F23C109D8662A3FE9338F75839AF8D57E5D4A9","1A2B3C4D5E6F708192A3B4C5D6E7F8091A2B3C4D").getBytes(StandardCharsets.UTF_8);
            if(url.contains("/torrent/"))return DETAIL.getBytes(StandardCharsets.UTF_8);
            return SEARCH.replace("</tbody>","<tr><td class=\"coll-1 name\"><a href=\"/torrent/2099268/Ubuntu-Server/\">Ubuntu Server</a></td></tr></tbody>").getBytes(StandardCharsets.UTF_8);},2,90_000L);
        check(bounded.search("ubuntu",1).size()==2 && capped.size()==3,"bounded detail requests cap bridge calls");
        List<String> searchOnly=new ArrayList<>(), detailOnly=java.util.Collections.synchronizedList(new ArrayList<>());
        OneThreeThreeSevenXSource split=new OneThreeThreeSevenXSource(url->{searchOnly.add(url);return SEARCH.getBytes(StandardCharsets.UTF_8);},
            url->{detailOnly.add(url);return DETAIL.getBytes(StandardCharsets.UTF_8);});
        check(split.search("ubuntu",1).size()==1 && searchOnly.size()==1 && detailOnly.size()==1,
            "detail requests use the separate fetcher, leaving the bridge for the search page");
        if(args.length>0 && Files.isRegularFile(Path.of(args[0],"1337x","search-ubuntu-1.html"))){
            Path dir=Path.of(args[0],"1337x");
            String liveSearch=new String(Files.readAllBytes(dir.resolve("search-ubuntu-1.html")),StandardCharsets.UTF_8);
            check(liveSearch.contains("/torrent/5649144/") && liveSearch.contains("/torrent/1699436/"),"live search fixture carries both detail IDs");
            String liveRowsHtml="<html><body><table><tr><td class=\"coll-1 name\"><a href=\"/torrent/5649144/Ubuntu-Server-22-04-Fundamentals/\">Ubuntu Server 22.04 Fundamentals</a></td></tr>"
              +"<tr><td class=\"coll-1 name\"><a href=\"/torrent/1699436/Ubuntu-16-04-1-LTS-Desktop-64-bit/\">Ubuntu 16.04.1 LTS Desktop 64-bit</a></td></tr></table></body></html>";
            List<String> liveRequests=java.util.Collections.synchronizedList(new ArrayList<>());
            OneThreeThreeSevenXSource live=new OneThreeThreeSevenXSource(url->{liveRequests.add(url);
                if(url.endsWith("/search/ubuntu/1/"))return liveRowsHtml.getBytes(StandardCharsets.UTF_8);
                if(url.contains("/torrent/5649144/"))return Files.readAllBytes(dir.resolve("detail-5649144.html"));
                if(url.contains("/torrent/1699436/"))return Files.readAllBytes(dir.resolve("detail-1699436.html"));
                throw new IOException("unexpected URL "+url);});
            List<SearchCore.Result> liveRows=live.search("ubuntu",1);
            check(liveRows.size()==2,"real detail fixtures yield two results");
            check(liveRows.get(0).key.contains("3abd948f77ccc121133a993a05def3afe38e9d99"),"first real BTIH normalized");
            check(liveRows.get(1).key.contains("9f9165d9a281a9b8e782cd5176bbcc8256fd1871"),"second real BTIH normalized");
            check(liveRequests.contains("https://1337x.st/torrent/5649144/-/") && liveRequests.contains("https://1337x.st/torrent/1699436/-/"),"requests use canonical detail paths");
        }
        Path stDir=Path.of(args[0],"1337x");
        String solvedSearch=new String(Files.readAllBytes(stDir.resolve("search-ubuntu-st.html")),StandardCharsets.UTF_8);
        List<String> solvedRequests=java.util.Collections.synchronizedList(new ArrayList<>());
        OneThreeThreeSevenXSource solved=new OneThreeThreeSevenXSource(url->{
            solvedRequests.add(url);
            if(url.endsWith("/search/ubuntu/1/"))return solvedSearch.getBytes(StandardCharsets.UTF_8);
            if(url.contains("/torrent/2099267/"))return Files.readAllBytes(stDir.resolve("detail-2099267-st.html"));
            throw new IOException("unexpected URL "+url);});
        List<SearchCore.Result> solvedRows=solved.search("ubuntu",1);
        check(solvedRequests.get(0).equals("https://1337x.st/search/ubuntu/1/"),"solved search uses the current 1337x.st mirror");
        check(solvedRows.size()==1 && solvedRows.get(0).key.contains("d0f23c109d8662a3fe9338f75839af8d57e5d4a9"),
            "solved 1337x.st search and detail yield the real BTIH");
        // 0.1.975: the live x1337x.ws mirror. 1337x is under a sustained attack and auto-bans
        // high-request IPs, so 1337x.st / 1337x.to answer 403 with "验证成功。正在等待 1337x.st 响应".
        // x1337x.ws returns a 403 list page that still contains 20 /torrent/ links and a 200
        // detail page carrying a real magnet anchor. MainActivity now passes this origin.
        Path xwsDir = Path.of(args[0], "1337x");
        if (Files.isRegularFile(xwsDir.resolve("search-ubuntu-x1337xws.html"))) {
            String xwsSearch = new String(Files.readAllBytes(xwsDir.resolve("search-ubuntu-x1337xws.html")), StandardCharsets.UTF_8);
            String xwsDetail = new String(Files.readAllBytes(xwsDir.resolve("detail-2099267-x1337xws.html")), StandardCharsets.UTF_8);
            check(xwsSearch.contains("table-list") && xwsSearch.contains("/torrent/"),
                "x1337x.ws list fixture is a real table-list page");
            List<String> xwsRequests = java.util.Collections.synchronizedList(new ArrayList<>());
            OneThreeThreeSevenXSource xws = new OneThreeThreeSevenXSource(
                url -> { xwsRequests.add(url);
                         if (url.endsWith("/search/ubuntu/1/")) return xwsSearch.getBytes(StandardCharsets.UTF_8);
                         if (url.contains("/torrent/")) return xwsDetail.getBytes(StandardCharsets.UTF_8);
                         throw new IOException("unexpected URL " + url); },
                2, 30_000L, "https://x1337x.ws");
            List<SearchCore.Result> xwsRows = xws.search("ubuntu", 1);
            check(xwsRequests.get(0).equals("https://x1337x.ws/search/ubuntu/1/"),
                "x1337x.ws is used as the search origin");
            check(xwsRows.size() >= 1, "x1337x.ws 403 list plus 200 detail yields a result");
            check(xwsRows.get(0).key.contains("d0f23c109d8662a3fe9338f75839af8d57e5d4a9"),
                "x1337x.ws detail yields the real BTIH");
        }
        String twoRows="<html><head><title>Download ubuntu Torrents | 1337x</title></head><body><table>"
          +"<tr><td><a href='/torrent/900001/A/'>A</a></td></tr><tr><td><a href='/torrent/900002/B/'>B</a></td></tr></table></body></html>";
        long slowStart=System.currentTimeMillis();
        List<SearchCore.Result> slowRows=new OneThreeThreeSevenXSource(
            url -> twoRows.getBytes(StandardCharsets.UTF_8),
            url -> { try{Thread.sleep(350);}catch(InterruptedException e){throw new RuntimeException(e);}
                     String body=url.contains("900002")?DETAIL.replace("D0F23C109D8662A3FE9338F75839AF8D57E5D4A9","1A2B3C4D5E6F708192A3B4C5D6E7F8091A2B3C4D"):DETAIL;
                     return body.getBytes(StandardCharsets.UTF_8); }).search("ubuntu",1);
        long slowElapsed=System.currentTimeMillis()-slowStart;
        check(slowRows.size()==2,"both slow detail pages yield real BTIH");
        check(slowElapsed<700,"two detail solves run concurrently ("+slowElapsed+" ms)");
        Path a109=Path.of(args[0],"1337x");
        String a109Search=new String(Files.readAllBytes(a109.resolve("search-ubuntu-a109.html")),StandardCharsets.UTF_8);
        List<String> sessionCalls=java.util.Collections.synchronizedList(new ArrayList<>());
        OneThreeThreeSevenXSource.SessionPages pages=new OneThreeThreeSevenXSource.SessionPages(){
            @Override public SolverBridge.Solved solve(String target){
                sessionCalls.add("solve "+target);
                return new SolverBridge.Solved(a109Search,new java.util.HashMap<>(),"Mozilla/5.0", "ms-a109");
            }
            @Override public byte[] get(String session,String target) throws IOException {
                sessionCalls.add("get "+session+" "+target);
                if(!session.equals("ms-a109"))throw new IOException("wrong session");
                if(target.contains("/torrent/2099267/"))return Files.readAllBytes(a109.resolve("detail-2099267-a109.html"));
                if(target.contains("/torrent/6536505/"))return Files.readAllBytes(a109.resolve("detail-6536505-a109.html"));
                throw new IOException("unexpected detail "+target);
            }
            @Override public void close(String session){sessionCalls.add("close "+session);}
        };
        List<SearchCore.Result> sessionRows=new OneThreeThreeSevenXSource(url->{throw new IOException("search must use the solved session");},pages).search("ubuntu",1);
        check(sessionRows.size()==2,"named solver session yields two real 1337x results");
        check(sessionRows.get(0).key.contains("d0f23c109d8662a3fe9338f75839af8d57e5d4a9")
            && sessionRows.get(1).key.contains("45bb7b3ac77116ef4e7ec743e2a8319caddf87b1"),"both session detail BTIHs are real");
        check(sessionCalls.size()==4 && sessionCalls.get(0).equals("solve https://1337x.st/search/ubuntu/1/")
            && sessionCalls.contains("get ms-a109 https://1337x.st/torrent/2099267/-/")
            && sessionCalls.contains("get ms-a109 https://1337x.st/torrent/6536505/-/")
            && sessionCalls.contains("close ms-a109"),"one browser session covers search, details and cleanup");
        List<String> retryCalls=java.util.Collections.synchronizedList(new ArrayList<>());
        OneThreeThreeSevenXSource.SessionPages retryPages=new OneThreeThreeSevenXSource.SessionPages(){
            @Override public SolverBridge.Solved solve(String target){
                retryCalls.add("solve");
                String body=retryCalls.size()==1
                    ? "<html><head><title>Download ubuntu Torrents | 1337x</title></head><body>home</body></html>"
                    : a109Search;
                return new SolverBridge.Solved(body,new java.util.HashMap<>(),"Mozilla/5.0","ms-retry"+retryCalls.size());
            }
            @Override public byte[] get(String session,String target) throws IOException {
                retryCalls.add("get "+session);
                if(target.contains("/torrent/2099267/"))return Files.readAllBytes(a109.resolve("detail-2099267-a109.html"));
                if(target.contains("/torrent/6536505/"))return Files.readAllBytes(a109.resolve("detail-6536505-a109.html"));
                throw new IOException("unexpected detail "+target);
            }
            @Override public void close(String session){retryCalls.add("close "+session);}
        };
        List<SearchCore.Result> retryRows=new OneThreeThreeSevenXSource(url->{throw new IOException("search must use the solved session");},retryPages).search("ubuntu",1);
        check(retryRows.size()==2 && retryCalls.get(0).equals("solve") && retryCalls.get(2).equals("solve"),
            "a solved home page triggers one fresh session and then succeeds");
        check(retryCalls.stream().filter(x -> x.startsWith("close ")).count()==2,
            "both solver sessions are closed");
        List<String> fallbackCalls=java.util.Collections.synchronizedList(new ArrayList<>());
        OneThreeThreeSevenXSource.SessionPages brokenPages=new OneThreeThreeSevenXSource.SessionPages(){
            @Override public SolverBridge.Solved solve(String target) throws IOException { throw new IOException("solver down"); }
            @Override public byte[] get(String session,String target) throws IOException { throw new IOException("solver down"); }
            @Override public void close(String session){}
        };
        List<SearchCore.Result> fallbackRows=new OneThreeThreeSevenXSource(url->{
            fallbackCalls.add(url);
            if(url.endsWith("/search/ubuntu/1/"))return a109Search.getBytes(StandardCharsets.UTF_8);
            if(url.contains("/torrent/2099267/"))return Files.readAllBytes(a109.resolve("detail-2099267-a109.html"));
            if(url.contains("/torrent/6536505/"))return Files.readAllBytes(a109.resolve("detail-6536505-a109.html"));
            throw new IOException("unexpected URL "+url);},brokenPages).search("ubuntu",1);
        check(fallbackRows.size()>0 && fallbackCalls.get(0).equals("https://1337x.st/search/ubuntu/1/"),
            "solver outage falls back to the ordinary fetcher");
        // A reused solver session can answer every detail URL with the same generic page.
        // The fresh-session fallback must still recover a real BTIH from that detail.
        List<String> genericCalls=java.util.Collections.synchronizedList(new ArrayList<>());
        final int[] freshSeq={0};
        OneThreeThreeSevenXSource.SessionPages genericPages=new OneThreeThreeSevenXSource.SessionPages(){
            @Override public SolverBridge.Solved solve(String target){
                genericCalls.add("solve "+target);
                if(target.contains("/torrent/")){
                    try{return new SolverBridge.Solved(new String(Files.readAllBytes(a109.resolve("detail-1699436-fresh.html")),StandardCharsets.UTF_8),
                        new java.util.HashMap<>(),"Mozilla/5.0","fresh-"+(++freshSeq[0]));}
                    catch(IOException e){throw new java.lang.RuntimeException(e);}
                }
                return new SolverBridge.Solved(a109Search,new java.util.HashMap<>(),"Mozilla/5.0","generic-session");
            }
            @Override public byte[] get(String session,String target) throws IOException {
                genericCalls.add("get "+session);
                if(!session.equals("generic-session"))throw new IOException("wrong session");
                return "<html><head><title>generic</title></head><body>no magnet here</body></html>".getBytes(StandardCharsets.UTF_8);
            }
            @Override public void close(String session){genericCalls.add("close "+session);}
        };
        List<SearchCore.Result> genericRows=new OneThreeThreeSevenXSource(url->{throw new IOException("search must use the solved session");},genericPages).search("ubuntu",1);
        check(genericRows.size()>0 && genericRows.get(0).key.contains("9f9165d9a281a9b8e782cd5176bbcc8256fd1871"),
            "fresh solver session recovers BTIH when reused session serves a generic detail page");
        check(genericCalls.stream().anyMatch(x -> x.startsWith("solve https://1337x.st/torrent/"))
            && genericCalls.stream().anyMatch(x -> x.startsWith("close fresh-")),
            "each fresh detail solve is closed after use");
        try{new OneThreeThreeSevenXSource(url->"<html><head><title>Just a moment...</title></head></html>".getBytes(StandardCharsets.UTF_8)).search("x",1);
            throw new AssertionError("challenge accepted");}catch(IOException expected){check(true,"challenge remains an error");}
    }
}
