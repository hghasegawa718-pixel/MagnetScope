package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class ZskyClmclmSourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]); final List<String> urls=new ArrayList<String>();
        ZskyIndexSource source=new ZskyIndexSource("clmclm","MagnetCat（clmclm）","https://clmclm.com",url->{
            urls.add(url);
            if(url.contains("debian"))return Files.readAllBytes(dir.resolve("debian.html"));
            if(url.contains("-2.html"))return Files.readAllBytes(dir.resolve("page2.html"));
            return Files.readAllBytes(dir.resolve("ubuntu.html"));
        });
        List<SearchCore.Result> ubuntu=source.search("ubuntu",1);
        check(ubuntu.size()==20,"clmclm ubuntu page yields twenty real BTIH");
        check(ubuntu.get(0).key.startsWith("urn:btih:"),"clmclm result has BTIH key");
        check(urls.get(0).equals("https://clmclm.com/search-ubuntu-0-0-1.html"),"clmclm uses the observed GET search route");
        check(ubuntu.get(0).sizeBytes>0 && ubuntu.get(0).dateMs>0,"clmclm preserves size and indexed date");
        List<SearchCore.Result> debian=source.search("debian",1);
        check(debian.size()==20,"clmclm debian page yields twenty real BTIH");
        check(Collections.disjoint(keys(ubuntu),keys(debian)),"clmclm keyword change returns disjoint results");
        List<SearchCore.Result> page2=source.search("ubuntu",2);
        check(page2.size()==20 && Collections.disjoint(keys(ubuntu),keys(page2)),"clmclm page two returns new BTIH");
    }
}
