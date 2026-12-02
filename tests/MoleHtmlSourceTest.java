package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class MoleHtmlSourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]); final List<String> urls=new ArrayList<String>();
        MoleHtmlSource source=new MoleHtmlSource(url->{urls.add(url);
            if(url.contains("&p=2"))return Files.readAllBytes(dir.resolve("one-piece-p2.html"));
            if(url.contains("CEMD"))return Files.readAllBytes(dir.resolve("other-p1.html"));
            return Files.readAllBytes(dir.resolve("one-piece-p1.html"));});
        List<SearchCore.Result> one=source.search("one piece",1);
        check(one.size()==75,"Mole one piece page yields 75 unique BTIH");
        check(one.get(0).magnet.startsWith("magnet:?xt=urn:btih:") && one.get(0).magnet.contains("&tr="),"Mole keeps the original magnet with trackers");
        check(one.get(0).sizeBytes>0 && one.get(0).dateMs>0,"Mole preserves size and indexed time");
        check(urls.get(0).equals("https://avbase.org/?q=one%20piece"),"Mole uses the observed SSR search route");
        List<SearchCore.Result> two=source.search("one piece",2);
        check(two.size()==75 && Collections.disjoint(keys(one),keys(two)),"Mole page two returns new BTIH");
        List<SearchCore.Result> other=source.search("CEMD-914",1);
        check(other.size()==4 && Collections.disjoint(keys(one),keys(other)),"Mole keyword change returns disjoint BTIH");
        check(source.supportsPagination(),"Mole declares pagination");
    }
}
