package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class SokittySourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[]args)throws Exception{
        Path dir=Path.of(args[0]); final List<String> urls=new ArrayList<String>(); final String[] fixture={"ubuntu"};
        SokittySource source=new SokittySource(url->{urls.add(url);
            if(url.contains("ZGViaWFu"))fixture[0]="debian";
            else if(url.contains("b25lIHBpZWNl"))fixture[0]="one_piece";
            else fixture[0]="ubuntu";
            return Files.readAllBytes(dir.resolve(fixture[0]+".html"));
        });
        List<SearchCore.Result> ubuntu=source.search("ubuntu",1);
        check(ubuntu.size()==15,"SoKitty ubuntu yields 15 real BTIH from saved HTML");
        check(urls.get(0).equals(SokittySource.searchUrl("ubuntu")),"SoKitty uses the observed base64url route");
        check(ubuntu.get(0).magnet.startsWith("magnet:?xt=urn:btih:"),"SoKitty publishes BTIH magnets");
        check(ubuntu.get(0).sizeBytes>0,"SoKitty preserves the reported size");
        check(!ubuntu.get(0).sourceFileNames.isEmpty(),"SoKitty keeps published file names");
        List<SearchCore.Result> onePiece=source.search("one piece",1);
        check(onePiece.size()==15&&Collections.disjoint(keys(ubuntu),keys(onePiece)),"SoKitty keyword change returns disjoint BTIH");
        List<SearchCore.Result> debian=source.search("debian",1);
        check(debian.isEmpty(),"SoKitty reports no results for debian instead of inventing them");
        check(!source.supportsPagination(),"SoKitty does not claim working pagination");
        boolean invalid=false;
        try{SokittySource.parse("<html><body>Just a moment...</body></html>","https://w1.sokitty.me/search?word=x");}
        catch(IOException e){invalid=true;}
        check(!invalid,"SoKitty returns empty results for a challenge body");
    }
}
