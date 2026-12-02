package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class LibreySourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args)throws Exception {
        Path dir=Path.of(args[0]).resolve("librey"); final List<String> urls=new ArrayList<String>(); final String[] current={"librey-ubuntu-p0"};
        LibreySource source=new LibreySource(url->{urls.add(url);
            if(url.contains("q=one%20piece"))current[0]="librey-onepiece-p0";
            else if(url.contains("q=debian"))current[0]="librey-debian-p0";
            else current[0]="librey-ubuntu-p0";
            return Files.readAllBytes(dir.resolve(current[0]+".json"));
        });
        List<SearchCore.Result> ubuntu=source.search("ubuntu",1);
        check(ubuntu.size()==201,"LibreY ubuntu API yields 201 unique BTIH");
        check(urls.get(0).equals(LibreySource.searchUrl("ubuntu")),"LibreY uses t=3 torrent API");
        check(ubuntu.get(0).magnet.startsWith("magnet:?xt=urn:btih:")&&!ubuntu.get(0).magnet.contains("&amp;"),"HTML entities are decoded in publisher magnets");
        check(ubuntu.get(0).sizeBytes>0&&ubuntu.get(0).seeders>=0,"LibreY size and seeders feed sorting");
        check(ubuntu.get(0).note.contains("上游")&&ubuntu.get(0).note.contains("非本机实测"),"upstream and measured status remain distinct");
        List<SearchCore.Result> one=source.search("one piece",1);
        check(one.size()==315,"LibreY multiword query yields 315 unique BTIH");
        check(Collections.disjoint(keys(ubuntu),keys(one)),"keyword change returns disjoint BTIH");
        List<SearchCore.Result> debian=source.search("debian",1);
        check(debian.size()==104&&!Collections.disjoint(keys(ubuntu),keys(debian)),"different keyword keeps genuine cross-term duplicates");
        check(!source.supportsPagination(),"LibreY API returned the same page for p=10; pagination is not claimed");
        boolean invalid=false;
        try{LibreySource.parse("{\"error\":{\"message\":\"No results found. Unable to fallback to other instances.\"}}","x");}
        catch(IOException e){invalid=e.getMessage().contains("No results found");}
        check(invalid,"API error object is reported instead of an empty result set");
    }
}
