package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class Clm50SourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]); final List<String> urls=new ArrayList<String>(); final String[] current={"ubuntu"};
        Clm50Source source=new Clm50Source(url->{urls.add(url);
            if(url.contains("/search?")){
                current[0]=url.contains("b25lIHBpZWNl")?"one_piece":"ubuntu";
                return Files.readAllBytes(dir.resolve("search-"+current[0]+".html"));
            }
            String id=url.substring(url.lastIndexOf('/')+1);
            return Files.readAllBytes(dir.resolve("detail-"+current[0]+"-"+id+".html"));
        },4);
        List<SearchCore.Result> ubuntu=source.search("ubuntu",1);
        check(ubuntu.size()==4,"clm50 ubuntu yields 4 BTIH from decoded detail payloads");
        check(ubuntu.get(0).magnet.startsWith("magnet:?xt=urn:btih:"),"clm50 keeps the decoded original magnet");
        check(urls.get(0).equals(Clm50Source.searchUrl("ubuntu")),"clm50 uses base64url word parameter");
        List<SearchCore.Result> one=source.search("one piece",1);
        check(one.size()==4&&Collections.disjoint(keys(ubuntu),keys(one)),"clm50 keyword change returns disjoint BTIH");
        check(!source.supportsPagination(),"clm50 declares no server-side pagination");
    }
}
