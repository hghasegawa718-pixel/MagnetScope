package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class DhtshareSourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args)throws Exception {
        Path dir=Path.of(args[0]); final List<String> urls=new ArrayList<String>(); final String[] fixture={"ubuntu-p1"};
        DhtshareSource source=new DhtshareSource(url->{urls.add(url);
            if(url.contains("debian-0-0-1"))fixture[0]="debian-p1";
            else if(url.contains("%20piece")||url.contains("one-piece"))fixture[0]="one-piece-p1";
            else if(url.contains("-0-0-2"))fixture[0]="ubuntu-p2";
            else fixture[0]="ubuntu-p1";
            return Files.readAllBytes(dir.resolve(fixture[0]+".html"));
        });
        List<SearchCore.Result> ubuntu=source.search("ubuntu",1);
        check(ubuntu.size()==20,"DHT分享 ubuntu page one yields 20 BTIH from real HTML");
        check(urls.get(0).equals(DhtshareSource.searchUrl("ubuntu",1)),"DHT分享 uses the observed search route");
        check(ubuntu.get(0).magnet.startsWith("magnet:?xt=urn:btih:"),"DHT分享 keeps the publisher magnet");
        check(ubuntu.get(0).sizeBytes>0,"DHT分享 preserves the reported size");
        check(!ubuntu.get(0).sourceFileNames.isEmpty(),"DHT分享 keeps the file names published with the result");
        List<SearchCore.Result> second=source.search("ubuntu",2);
        check(second.size()==20&&Collections.disjoint(keys(ubuntu),keys(second)),"DHT分享 page two returns a disjoint set");
        List<SearchCore.Result> debian=source.search("debian",1);
        check(debian.size()==20&&Collections.disjoint(keys(ubuntu),keys(debian)),"DHT分享 keyword change returns disjoint BTIH");
        List<SearchCore.Result> onePiece=source.search("one piece",1);
        check(onePiece.size()==20&&Collections.disjoint(keys(ubuntu),keys(onePiece)),"DHT分享 multiword query returns disjoint BTIH");
        check(source.supportsPagination(),"DHT分享 declares server-side pagination");
        boolean invalid=false;
        try{DhtshareSource.parse("<html><body>Just a moment...</body></html>","https://www.dhtshare9.xyz/search/ubuntu-0-0-1.html");}
        catch(IOException e){invalid=true;}
        check(invalid,"DHT分享 rejects a challenge body");
    }
}
