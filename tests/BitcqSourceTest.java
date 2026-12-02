package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class BitcqSourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args)throws Exception {
        Path dir=Path.of(args[0]); final List<String> urls=new ArrayList<String>(); final String[] fixture={"ubuntu-p1"};
        BitcqSource source=new BitcqSource(url->{urls.add(url);
            if(url.contains("q=debian"))fixture[0]="debian-p1";
            else if(url.contains("q=one%20piece"))fixture[0]="one-piece-p1";
            else if(url.contains("page=2"))fixture[0]="ubuntu-p2";
            else fixture[0]="ubuntu-p1";
            return Files.readAllBytes(dir.resolve(fixture[0]+".html"));
        });
        List<SearchCore.Result> ubuntu=source.search("ubuntu",1);
        check(ubuntu.size()==15,"BitCQ ubuntu page one yields 15 BTIH from real HTML");
        check(urls.get(0).equals(BitcqSource.searchUrl("ubuntu",1)),"BitCQ uses the observed search route");
        check(ubuntu.get(0).magnet.startsWith("magnet:?xt=urn:btih:"),"BitCQ keeps the publisher magnet");
        check(ubuntu.get(0).sizeBytes>0,"BitCQ preserves the reported size");
        List<SearchCore.Result> second=source.search("ubuntu",2);
        check(second.size()==15&&Collections.disjoint(keys(ubuntu),keys(second)),"BitCQ page two returns a disjoint set");
        List<SearchCore.Result> debian=source.search("debian",1);
        check(debian.size()==15&&Collections.disjoint(keys(ubuntu),keys(debian)),"BitCQ keyword change returns disjoint BTIH");
        List<SearchCore.Result> onePiece=source.search("one piece",1);
        check(onePiece.size()==15&&Collections.disjoint(keys(ubuntu),keys(onePiece)),"BitCQ multiword query returns disjoint BTIH");
        check(source.supportsPagination(),"BitCQ declares server-side pagination");
        boolean invalid=false;
        try{BitcqSource.parse("<html><body>Just a moment...</body></html>","https://bitcq.com/search?q=ubuntu&page=1");}
        catch(IOException e){invalid=true;}
        check(invalid,"BitCQ rejects a non-search body");
    }
}
