package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public final class CilixiazaiSourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args)throws Exception {
        Path dir=Path.of(args[0]);
        CilixiazaiSource source=new CilixiazaiSource(url->{
            String name;
            if(url.contains("debian-"))name="debian-p1.html";
            else if(url.contains("one%20piece"))name="one_piece-p1.html";
            else if(url.contains("-0-0-2"))name="ubuntu-p2.html";
            else if(url.contains("-0-0-3"))name="ubuntu-p3.html";
            else name="ubuntu-p1.html";
            Path f=dir.resolve(name);
            if(!Files.exists(f))throw new IOException("missing fixture "+name);
            return Files.readAllBytes(f);
        });
        List<SearchCore.Result> p1=source.search("ubuntu",1);
        check(p1.size()==20,"磁力下载 ubuntu page 1 yields 20 real BTIH");
        check(p1.get(0).magnet.startsWith("magnet:?xt=urn:btih:"),"磁力下载 keeps the publisher magnet");
        check(p1.get(0).sizeBytes>0,"磁力下载 preserves reported size");
        check(!p1.get(0).sourceFileNames.isEmpty(),"磁力下载 preserves published file names");
        List<SearchCore.Result> p2=source.search("ubuntu",2),p3=source.search("ubuntu",3);
        check(p2.size()==20&&p3.size()==20,"磁力下载 pages 2 and 3 yield 20 each");
        check(Collections.disjoint(keys(p1),keys(p2))&&Collections.disjoint(keys(p1),keys(p3))&&Collections.disjoint(keys(p2),keys(p3)),"磁力下载 pages are disjoint");
        List<SearchCore.Result> debian=source.search("debian",1),one=source.search("one piece",1);
        check(debian.size()==20&&one.size()==20,"磁力下载 debian and one piece yield 20 each");
        check(Collections.disjoint(keys(p1),keys(debian))&&Collections.disjoint(keys(p1),keys(one)),"磁力下载 keyword change returns disjoint BTIH");
        check(source.supportsPagination(),"磁力下载 declares server-side pagination");
        boolean invalid=false;
        try{CilixiazaiSource.parse("<html><body>Just a moment...</body></html>","https://cilixiazai9.xyz/search/ubuntu-0-0-1.html");}catch(IOException e){invalid=true;}
        check(invalid,"磁力下载 rejects a challenge body");
    }
}

