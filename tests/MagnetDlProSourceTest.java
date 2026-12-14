package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

public final class MagnetDlProSourceTest {
    static int checks=0;
    static void ok(boolean value,String label){checks++;if(!value)throw new AssertionError(label);System.out.println("PASS "+label);}
    public static void main(String[] args) throws Exception {
        Path f=Path.of(args[0]).resolve("magnetdlpro");
        List<String> urls=new ArrayList<>();
        MagnetDlProSource source=new MagnetDlProSource(url->{
            urls.add(url);
            if(url.contains("q=zzzznotarealterm"))return Files.readAllBytes(f.resolve("data-control-p1.html"));
            if(url.contains("page=3"))return Files.readAllBytes(f.resolve("data-p3.html"));
            if(url.contains("page=2"))return Files.readAllBytes(f.resolve("data-p2.html"));
            return Files.readAllBytes(f.resolve("data-p1.html"));
        });
        List<SearchCore.Result> p1=source.search("ubuntu",1);
        List<SearchCore.Result> p2=source.search("ubuntu",2);
        List<SearchCore.Result> p3=source.search("ubuntu",3);
        ok(p1.size()==10&&p2.size()==10&&p3.size()==10,"three live mirror pages each yield ten results");
        ok(urls.get(0).equals("https://magnetdl.pro/data.php?page=1&q=ubuntu")
            && urls.get(1).equals("https://magnetdl.pro/data.php?page=2&q=ubuntu"),"data.php page contract reaches fetcher");
        Set<String> keys=new HashSet<>();
        for(SearchCore.Result r:p1)keys.add(r.key);
        boolean overlap=false;
        for(SearchCore.Result r:p2)if(keys.contains(r.key))overlap=true;
        for(SearchCore.Result r:p3)if(keys.contains(r.key))overlap=true;
        ok(!overlap,"mirror pages carry distinct BTIHs");
        SearchCore.Result first=p1.get(0);
        ok(first.key.matches("urn:btih:[a-f0-9]{40}"),"published BTIH becomes result identity");
        ok(first.title.contains("Ubuntu")&&first.page.contains("/single/"),"published title and detail page survive parsing");
        ok(first.sizeBytes>0&&first.seeders>=0,"site size and seeder count feed sorting size="+first.sizeBytes+" seeds="+first.seeders);
        List<SearchCore.Result> flat = new MagnetDlProSource(url ->
            Files.readAllBytes(Path.of(args[0]).resolve("magnetdlpro/data-flat-20261207.html")))
            .search("ubuntu", 1);
        ok(flat.size() >= 10 && flat.stream().allMatch(r -> r.key.matches("urn:btih:[a-f0-9]{40}")),
            "live flat MagnetDL response yields ten real BTIHs");
        ok(source.search("zzzznotarealterm",1).isEmpty(),"unmatched keyword returns an empty page");
        System.out.println("ALL "+checks+" MAGNETDLPRO CHECKS PASSED");
    }
}
