package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class OciliSourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args)throws Exception {
        Path dir=Path.of(args[0]); final List<String> urls=new ArrayList<String>(); final String[] query={"ubuntu"};
        OciliSource source=new OciliSource(url->{urls.add(url);
            if(url.contains("/search?q=")){
                if(url.contains("q=debian"))query[0]="debian";
                else if(url.contains("%20piece"))query[0]="one_piece";
                else query[0]="ubuntu";
            }
            String name;
            if(url.contains("/search?q="))name=query[0]+"-search.html";
            else {String id=url.substring(url.lastIndexOf('/')+1);name=query[0]+"-"+id+".html";}
            Path f=dir.resolve(name);
            if(!Files.exists(f))throw new IOException("missing fixture "+name);
            return Files.readAllBytes(f);
        });
        List<SearchCore.Result> ubuntu=source.search("ubuntu",1);
        check(ubuntu.size()==12,"ØMagnet ubuntu yields 12 real BTIH from detail pages");
        check(urls.get(0).equals(OciliSource.searchUrl("ubuntu")),"ØMagnet uses the observed search route");
        check(ubuntu.get(0).magnet.startsWith("magnet:?xt=urn:btih:"),"ØMagnet keeps the publisher magnet");
        check(ubuntu.get(0).sizeBytes>0,"ØMagnet preserves the reported size");
        List<SearchCore.Result> debian=source.search("debian",1);
        check(debian.size()==6&&Collections.disjoint(keys(ubuntu),keys(debian)),"ØMagnet keyword change returns disjoint BTIH");
        List<SearchCore.Result> onePiece=source.search("one piece",1);
        check(onePiece.size()==12&&Collections.disjoint(keys(ubuntu),keys(onePiece)),"ØMagnet multiword query returns disjoint BTIH");
        check(!source.supportsPagination(),"ØMagnet declares no server-side pagination");
        boolean invalid=false;
        try{OciliSource.parseSearch("<html><body>Just a moment...</body></html>","https://0cili.org/search?q=ubuntu");}
        catch(Exception e){invalid=true;}
        check(!invalid&&OciliSource.parseSearch("<html><body>Just a moment...</body></html>","https://0cili.org/search?q=ubuntu").isEmpty(),"ØMagnet rejects a challenge body as empty");
    }
}
