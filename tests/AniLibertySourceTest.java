package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class AniLibertySourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]);
        final String[] current={""}; final List<String> urls=new ArrayList<String>();
        AniLibertySource source=new AniLibertySource(url->{urls.add(url);
            if(url.contains("/search/releases?")){
                current[0]=url.contains("one%20piece")?"one":url.contains("jujutsu%20kaisen")?"jujutsu":"";
                return Files.readAllBytes(dir.resolve("releases-"+current[0]+".json"));
            }
            int slash=url.lastIndexOf('/'); int q=url.indexOf('?',slash);
            String id=url.substring(slash+1,q);
            return Files.readAllBytes(dir.resolve("torrents-"+id+".json"));
        });
        List<SearchCore.Result> one=source.search("one piece",1);
        check(one.size()==10,"AniLiberty one piece page one yields 10 BTIH from real API responses");
        check(one.get(0).magnet.startsWith("magnet:?xt=urn:btih:")&&one.get(0).magnet.contains("&tr="),"AniLiberty keeps the publisher magnet with trackers");
        check(one.get(0).sizeBytes>0&&one.get(0).seeders>=0&&one.get(0).dateMs>0,"AniLiberty preserves size seeders and time");
        check(urls.get(0).equals(AniLibertySource.releasesUrl("one piece")),"AniLiberty calls the observed release search route");
        List<SearchCore.Result> oneTwo=source.search("one piece",2);
        check(oneTwo.size()==7&&Collections.disjoint(keys(one),keys(oneTwo)),"AniLiberty page two returns new BTIH");
        List<SearchCore.Result> juju=source.search("jujutsu kaisen",1);
        check(juju.size()==8&&Collections.disjoint(keys(one),keys(juju)),"AniLiberty keyword change returns disjoint BTIH");
        check(source.supportsPagination()&&juju.get(0).page.contains("aniliberty.top/anime/"),"AniLiberty declares pagination and keeps detail links");
    }
}
