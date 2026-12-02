package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class MagnetSearchApiSourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]); final List<String> urls=new ArrayList<String>();
        MagnetSearchApiSource source=new MagnetSearchApiSource("magnetsearch","Magnet-Search","https://magnet-search.com",url->{
            urls.add(url);
            if(url.contains("/api/searchByKeyword/")){
                if(url.contains("debian"))return Files.readAllBytes(dir.resolve("debian.json"));
                if(url.contains("page=2"))return Files.readAllBytes(dir.resolve("ubuntu-p2.json"));
                return Files.readAllBytes(dir.resolve("ubuntu.json"));
            }
            return Files.readAllBytes(dir.resolve("page.html"));
        });
        List<SearchCore.Result> ubuntu=source.search("ubuntu",1);
        check(ubuntu.size()==20,"Magnet-Search ubuntu API yields twenty BTIH");
        check(ubuntu.get(0).key.equals("urn:btih:0e0df921a15178e306629d4c8147c16b0ca6b938"),"Magnet-Search keeps the published first BTIH");
        check(ubuntu.get(0).sizeBytes>0 && ubuntu.get(0).dateMs>0,"Magnet-Search preserves size and index date");
        check(urls.get(0).startsWith("https://magnet-search.com/ubuntu?category=all&timeSpan=all&_="),"Magnet-Search reads a fresh page for the salt");
        check(urls.get(1).contains("sign="),"Magnet-Search calls the signed keyword API");
        List<SearchCore.Result> debian=source.search("debian",1);
        check(debian.size()==20 && Collections.disjoint(keys(ubuntu),keys(debian)),"Magnet-Search keyword change returns disjoint BTIH");
        List<SearchCore.Result> p2=source.search("ubuntu",2);
        check(p2.size()==20 && Collections.disjoint(keys(ubuntu),keys(p2)),"Magnet-Search page two returns new BTIH");
        int saltCalls=0; for(String u:urls) if(!u.contains("/api/")) saltCalls++;
        check(saltCalls==1,"Magnet-Search caches the page salt across pages");
    }
}
