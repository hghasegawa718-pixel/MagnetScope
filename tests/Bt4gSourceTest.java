package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;

public final class Bt4gSourceTest {
    private static void check(boolean b,String d){if(!b)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static String rss(String hash,String title,String size){
        return "<rss version=\"2.0\"><channel><title>BT4G - Search RSS</title><item>"
          +"<title>"+title+"</title>"
          +"<link>magnet:?xt=urn:btih:"+hash+"&amp;dn="+title+"</link>"
          +"<guid isPermaLink=\"true\">https://bt4gprx.com/magnet/"+hash+"</guid>"
          +"<pubDate>Mon,16 Nov 2026 19:35:50 -0000</pubDate>"
          +"<description><![CDATA["+title+"<br>"+size+"<br>Archive file<br>"+hash+"]]></description>"
          +"</item></channel></rss>";
    }
    private static final String A=rss("4a3f5e08bcef825718eda30637230585e3330599","Ubuntu 24.04.iso","5.78 GB");
    private static final String B=rss("98723ce67687c2db85eb2542be12fe008a82abdb","Ubuntu 26.04.iso","6.04GB");
    private static final String CHALLENGE="<html><head><title>Just a moment...</title></head></html>";
    public static void main(String[]args)throws Exception{
        List<String> requests=java.util.Collections.synchronizedList(new ArrayList<>());
        Bt4gSource source=new Bt4gSource(url->{requests.add(url);
            if(url.contains("orderby=seeders"))return (A+B).getBytes(StandardCharsets.UTF_8);
            return A.getBytes(StandardCharsets.UTF_8);});
        check(source.id().equals("bt4g")&&source.label().equals("BT4G"),"BT4G identity");
        check(!source.supportsPagination(),"RSS feed is a bounded single page");
        List<SearchCore.Result> rows=source.search("ubuntu",1);
        check(rows.size()==2,"order variants merge unique BTIH");
        check(requests.size()==4 && requests.contains("https://bt4gprx.com/search?q=ubuntu&page=rss")
          && requests.contains("https://bt4gprx.com/search?q=ubuntu&page=rss&orderby=relevance")
          && requests.contains("https://bt4gprx.com/search?q=ubuntu&page=rss&orderby=seeders"),"four RSS order endpoints");
        SearchCore.Result r=rows.get(0);
        check(r.key.equals("urn:btih:4a3f5e08bcef825718eda30637230585e3330599"),"BTIH normalized identity");
        check(r.title.equals("Ubuntu 24.04.iso"),"HTML entity decoded");
        check(r.sizeBytes>0,"RSS description size parsed");
        check(r.dateMs>0,"RFC822 date parsed");
        check(r.page.equals("https://bt4gprx.com/magnet/4a3f5e08bcef825718eda30637230585e3330599"),"guid is detail URL");
        check(!r.magnet.contains("&amp;"),"magnet uses literal ampersands");
        List<String> paged=new ArrayList<>();
        Bt4gSource bounded=new Bt4gSource(url->{paged.add(url);return A.getBytes(StandardCharsets.UTF_8);});
        check(bounded.search("ubuntu",2).isEmpty() && paged.isEmpty(),"page two has no RSS request");
        try{new Bt4gSource(url->CHALLENGE.getBytes(StandardCharsets.UTF_8)).search("x",1);
            throw new AssertionError("challenge accepted");}catch(IOException expected){check(true,"challenge remains an error");}
        Path folder=Path.of(args[0]);
        List<String> readerUrls=java.util.Collections.synchronizedList(new ArrayList<>());
        List<Map<String,String>> readerHeaders=java.util.Collections.synchronizedList(new ArrayList<>());
        Bt4gSource readerSource=new Bt4gSource(url->{throw new IOException("origin unreachable");},(url,headers)->{
            readerUrls.add(url);readerHeaders.add(new LinkedHashMap<>(headers));
            if(url.contains("orderby=seeders"))return fixture(folder,"rss-jina-seeders.xml");
            if(url.contains("/search?q="))return fixture(folder,"rss-jina-default.xml");
            return "<rss version=\"2.0\"><channel></channel></rss>".getBytes(StandardCharsets.UTF_8);
        });
        List<SearchCore.Result> readerRows=readerSource.search("Breaking Bad",1);
        check(readerRows.size()==29,"captured Jina RSS fixtures merge 29 normalized BTIH (one case-variant duplicate)");
        check(readerUrls.size()==4 && readerUrls.stream().allMatch(u->u.startsWith("https://r.jinaai.cn/")),"preferred Jina mirror serves every order");
        check(readerHeaders.stream().allMatch(h->"html".equals(h.get("X-Return-Format")) && "30".equals(h.get("X-Timeout"))),"reader requests ask for raw html");
        check(readerRows.stream().allMatch(row->row.magnet.startsWith("magnet:?xt=urn:btih:")),"reader rows carry real BTIH magnets");
        List<String> firstUrls=java.util.Collections.synchronizedList(new ArrayList<>());
        Bt4gSource readerFirst=new Bt4gSource(
            url->{throw new IOException("origin unreachable");},
            (url,headers)->{
                firstUrls.add(url);
                if(url.contains("orderby=seeders"))return fixture(folder,"rss-jina-seeders.xml");
                if(url.contains("/search?q="))return fixture(folder,"rss-jina-default.xml");
                return "<rss version=\"2.0\"><channel></channel></rss>".getBytes(StandardCharsets.UTF_8);
            },true);
        check(readerFirst.search("ubuntu",1).size()==29
            && firstUrls.size()==4
            && firstUrls.stream().allMatch(u->u.startsWith("https://r.jinaai.cn/")),
            "installed reader-first path serves all four orders without an origin request");
        List<String> fallbackUrls=java.util.Collections.synchronizedList(new ArrayList<>());
        Bt4gSource afterReaderFailure=new Bt4gSource(
            url->{
                if(url.startsWith("https://r.jina"))throw new IOException("reader unavailable");
                fallbackUrls.add(url);return A.getBytes(StandardCharsets.UTF_8);
            },
            (url,headers)->{throw new IOException("reader unavailable");},true);
        check(afterReaderFailure.search("ubuntu",1).size()==1
            && fallbackUrls.size()==4
            && fallbackUrls.stream().allMatch(u->u.startsWith("https://bt4gprx.com/")),
            "origin still serves RSS when every reader mirror fails");
        List<String> alternateUrls = java.util.Collections.synchronizedList(new ArrayList<>());
        Bt4gSource alternate = new Bt4gSource(url -> {
            if (url.startsWith("https://bt4gprx.com/")) throw new IOException("primary unavailable");
            alternateUrls.add(url);
            return fixture(folder, "bt4g/rss-bt4g-org.xml");
        });
        List<SearchCore.Result> alternateRows = alternate.search("ubuntu", 1);
        check(alternateRows.size() == 15 && alternateRows.stream().allMatch(row -> row.magnet.startsWith("magnet:?xt=urn:btih:")),
            "captured bt4g.org RSS yields 15 real BTIH when the configured host is unavailable");
        check(alternateUrls.size() == 4 && alternateUrls.stream().allMatch(u -> u.startsWith("https://bt4g.org/")),
            "fallback host serves the same four RSS order endpoints");
        bridgePreTest(Path.of(args[0]));
    }
    private static void bridgePreTest(Path folder)throws Exception{
        String wrapped=new String(fixture(folder,"rss-bridge-pre.xml"),StandardCharsets.UTF_8);
        check(wrapped.contains("&lt;rss"),"bridge fixture is an escaped HTML <pre> page");
        String raw=Bt4gSource.normalizeFeed(wrapped);
        check(raw.contains("<rss") && !raw.contains("&lt;rss"),"bridge HTML <pre> unwraps to raw RSS");
        Bt4gSource bridged=new Bt4gSource(url->wrapped.getBytes(StandardCharsets.UTF_8));
        check(bridged.search("ubuntu",1).size()==15,"origin fetch through bridge wrapper returns 15 rows");
    }
    private static byte[] fixture(Path folder,String name)throws IOException{
        Path direct=folder.resolve("bt4g").resolve(name);
        if(Files.isRegularFile(direct))return Files.readAllBytes(direct);
        return Files.readAllBytes(folder.resolve(name));
    }
}



