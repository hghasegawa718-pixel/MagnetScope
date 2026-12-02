package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class Zsky52BtTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]); final List<String> urls=new ArrayList<String>();
        ZskyIndexSource source=new ZskyIndexSource("bt52","52BT","https://71zlavfb.529075.xyz",url->{
            urls.add(url);
            String word=url.contains("ubuntu")?"ubuntu":"debian";
            String page=url.contains("-0-2.html")?"p2":"p1";
            return Files.readAllBytes(dir.resolve(word+"-"+page+".html"));
        });
        List<SearchCore.Result> one=source.search("ubuntu",1);
        check(one.size()==20,"52BT ubuntu page one yields 20 BTIH from real zSky response");
        check(urls.get(0).equals("https://71zlavfb.529075.xyz/search-ubuntu-0-0-1.html"),"52BT uses the observed zSky route");
        List<SearchCore.Result> two=source.search("ubuntu",2);
        check(two.size()==20&&Collections.disjoint(keys(one),keys(two)),"52BT page two returns disjoint BTIH");
        List<SearchCore.Result> debian=source.search("debian",1);
        check(debian.size()==20&&Collections.disjoint(keys(one),keys(debian)),"52BT keyword change returns disjoint BTIH");
    }
}
