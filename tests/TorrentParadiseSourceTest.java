package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public final class TorrentParadiseSourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args)throws Exception {
        Path dir=Path.of(args[0]); final String[] query={"ubuntu"};
        TorrentParadiseSource source=new TorrentParadiseSource(url->{final String[] page={"1"};
            if(url.contains("q=debian"))query[0]="debian";else if(url.contains("%20piece"))query[0]="one_piece";else query[0]="ubuntu";
            if(url.contains("page=2"))page[0]="2";else if(url.contains("page=3"))page[0]="3";else page[0]="1";
            String name;
            if(url.contains("/data.php?"))name=query[0]+"-p"+page[0]+".html";
            else name="detail-"+url.substring(url.lastIndexOf('=')+1)+".html";
            Path f=dir.resolve(name);
            if(!Files.exists(f))throw new IOException("missing fixture "+name);
            return Files.readAllBytes(f);
        });
        List<SearchCore.Result> p1=source.search("ubuntu",1);
        check(p1.size()==10,"TorrentParadise page 1 yields 10 real BTIH from detail pages");
        check(p1.get(0).magnet.startsWith("magnet:?xt=urn:btih:"),"TorrentParadise keeps the publisher magnet");
        check(p1.get(0).sizeBytes>0,"TorrentParadise preserves reported size");
        List<SearchCore.Result> p2=source.search("ubuntu",2);
        List<SearchCore.Result> p3=source.search("ubuntu",3);
        check(p2.size()==10&&p3.size()==10,"TorrentParadise pages 2 and 3 yield 10 each");
        check(Collections.disjoint(keys(p1),keys(p2))&&Collections.disjoint(keys(p1),keys(p3))&&Collections.disjoint(keys(p2),keys(p3)),"TorrentParadise pages are disjoint");
        List<SearchCore.Result> debian=source.search("debian",1);
        check(debian.size()==10&&Collections.disjoint(keys(p1),keys(debian)),"TorrentParadise keyword change returns disjoint BTIH");
        List<SearchCore.Result> one=source.search("one piece",1); check(one.size()==10&&Collections.disjoint(keys(p1),keys(one)),"TorrentParadise multiword query returns disjoint BTIH");
check(source.supportsPagination(),"TorrentParadise declares server-side pagination");
        check(TorrentParadiseSource.parseRows("<html><body>Just a moment...</body></html>","https://torrentparadise.la/data.php?page=1&q=ubuntu").isEmpty(),"TorrentParadise rejects a challenge body as empty");
    }
}



