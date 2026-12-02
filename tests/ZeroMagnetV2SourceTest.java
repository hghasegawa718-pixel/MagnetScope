package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class ZeroMagnetV2SourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]); final List<String> urls=new ArrayList<String>(); final String[] current={"one_piece"};
        ZeroMagnetV2Source source=new ZeroMagnetV2Source(url->{urls.add(url);
            if(url.contains("/search?")){current[0]=url.contains("one%20piece")?"one_piece":"ubuntu";}
            String q=current[0];
            if(url.contains("/search?"))return Files.readAllBytes(dir.resolve("search-"+q+".html"));
            String shortId=url.substring(url.lastIndexOf('/')+2);
            return Files.readAllBytes(dir.resolve("detail-"+q+"-"+shortId+".html"));
        },6);
        List<SearchCore.Result> one=source.search("one piece",1);
        check(one.size()==6,"0Magnet one piece yields 6 BTIH from real detail pages");
        check(one.get(0).magnet.startsWith("magnet:?xt=urn:btih:")&&one.get(0).magnet.contains("&dn="),"0Magnet keeps the publisher magnet with display name");
        check(one.get(0).sizeBytes>0&&one.get(0).dateMs>0,"0Magnet preserves search-row size and date");
        check(urls.get(0).equals(ZeroMagnetV2Source.searchUrl("one piece")),"0Magnet uses the observed search route");
        List<SearchCore.Result> ubuntu=source.search("ubuntu",1);
        check(ubuntu.size()==6&&Collections.disjoint(keys(one),keys(ubuntu)),"0Magnet keyword change returns disjoint BTIH");
        check(!source.supportsPagination(),"0Magnet search page has no server-side pagination");
        final List<String> nineUrls=new ArrayList<String>();
        ZeroMagnetV2Source nine=new ZeroMagnetV2Source("https://9mag.net","zeromagnet_9mag","ØMagnet（9mag）",url->{
            nineUrls.add(url);
            if(url.contains("/search?"))return Files.readAllBytes(dir.resolve("search-one_piece.html"));
            String shortId=url.substring(url.lastIndexOf('/')+2);
            return Files.readAllBytes(dir.resolve("detail-one_piece-"+shortId+".html"));
        },6);
        List<SearchCore.Result> nineRows=nine.search("one piece",1);
        check(nine.id().equals("zeromagnet_9mag")&&nineUrls.get(0).startsWith("https://9mag.net/search?q="),"9mag mirror uses its own origin");
        check(nineRows.size()==6&&keys(nineRows).equals(keys(one)),"9mag mirror yields the same published BTIH set");
    }
}
