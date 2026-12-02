package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class CrackingPatchingSourceTest {
    private static void check(boolean condition,String description){
        if(!condition)throw new AssertionError(description);
        System.out.println("PASS "+description);
    }
    private static byte[] read(Path folder,String name){
        try{return Files.readAllBytes(folder.resolve(name));}catch(IOException e){throw new RuntimeException(e);}
    }
    public static void main(String[] args) throws Exception {
        Path fixtures=Path.of(args[0]).resolve("crackingpatching");
        CrackingPatchingSource source=new CrackingPatchingSource(url->{
            if(url.contains("paged=2"))return new byte[0];
            if(url.contains("/?s="))return read(fixtures,"page1.html");
            if(url.endsWith("serial-key-4.html"))return read(fixtures,"detail-1.html");
            if(url.endsWith("serial-key-3.html"))return read(fixtures,"detail-2.html");
            if(url.endsWith("serial-key-2.html"))return read(fixtures,"detail-3.html");
            throw new IOException("unexpected "+url);
        });
        check(source.id().equals("crackingpatching")&&source.label().equals("CrackingPatching")
            &&source.enabledByDefault()&&source.supportsPagination(),"CrackingPatching identity, default enable and pagination");
        check(CrackingPatchingSource.searchUrl("windows 11",2).contains("&paged=2"),"page two uses WordPress paged");
        List<SearchCore.Result> rows=source.search("windows 11",1);
        check(rows.size()==3,"three real search articles were read");
        Set<String> keys=new HashSet<>();
        for(SearchCore.Result row:rows)keys.add(row.key);
        check(keys.size()==2,"duplicate publisher BTIH collapses to two unique results");
        SearchCore.Result head=rows.get(0);
        check(head.key.equals("urn:btih:b7749a1ee7c900a34e77848378a46c08a0243f7c"),"real BTIH from the publisher article");
        check(head.title.contains("TweakNow")&&head.note.contains("公开磁链"),"published title and magnet note survive");
        check(source.search("windows 11",2).isEmpty(),"empty page two ends pagination");
        CrackingPatchingSource bridged=new CrackingPatchingSource(url->{
            if(url.contains("/?s="))return read(fixtures,"page1.html");
            if(url.endsWith("serial-key-4.html"))return read(fixtures,"detail-1.html");
            if(url.endsWith("serial-key-3.html"))return read(fixtures,"detail-2.html");
            if(url.endsWith("serial-key-2.html"))return read(fixtures,"detail-3.html");
            throw new IOException("unexpected bridged "+url);
        });
        check(bridged.search("windows 11",1).size()==3,"bridge-supplied body parses through the published article contract");
    }
}
