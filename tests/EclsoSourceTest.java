package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public final class EclsoSourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args)throws Exception {
        Path dir=Path.of(args[0]);
        EclsoSource source=new EclsoSource(url->{
            String name="ubuntu-p1.html";
            if(url.contains("debian"))name="debian-p1.html";
            else if(url.contains("%20piece"))name="one_piece-p1.html";
            else if(url.contains("_rel_2"))name="ubuntu-p2.html";
            else if(url.contains("_rel_3"))name="ubuntu-p3.html";
            Path f=dir.resolve(name);
            if(!Files.exists(f))throw new IOException("missing fixture "+name);
            return Files.readAllBytes(f);
        });
        List<SearchCore.Result> p1=source.search("ubuntu",1);
        check(p1.size()==10,"btmovi ubuntu page 1 yields 10 real BTIH");
        check(p1.get(0).magnet.startsWith("magnet:?xt=urn:btih:"),"btmovi constructs a valid magnet");
        check(p1.get(0).sizeBytes>0,"btmovi preserves reported size");
        check(!p1.get(0).sourceFileNames.isEmpty(),"btmovi preserves published file names");
        List<SearchCore.Result> p2=source.search("ubuntu",2),p3=source.search("ubuntu",3);
        check(p2.size()==10&&p3.size()==10,"btmovi pages 2 and 3 yield 10 each");
        check(Collections.disjoint(keys(p1),keys(p2))&&Collections.disjoint(keys(p1),keys(p3))&&Collections.disjoint(keys(p2),keys(p3)),"btmovi pages are disjoint");
        List<SearchCore.Result> debian=source.search("debian",1),one=source.search("one piece",1);
        check(debian.size()==10&&one.size()==10,"btmovi debian and one piece yield 10 each");
        check(Collections.disjoint(keys(p1),keys(debian))&&Collections.disjoint(keys(p1),keys(one)),"btmovi keyword change returns disjoint BTIH");
        check(source.supportsPagination(),"btmovi declares server-side pagination");
        boolean invalid=false;
        try{EclsoSource.parse("<html><body>Just a moment...</body></html>","http://eclso.fun/soso/ubuntu.html");}catch(IOException e){invalid=true;}
        check(invalid,"btmovi rejects a challenge body");
    }
}
