package org.magnetscope.app;

import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class TorrentKittyTest {
    static int checks=0;
    static void ok(boolean value,String label){checks++;if(!value)throw new AssertionError(label);System.out.println("PASS "+label);}
    public static void main(String[] args)throws Exception {
        Path fixtures=Path.of(args[0]);
        String positive=Files.readString(fixtures.resolve("torrentkitty-positive.html"));
        ok(TorrentKittySource.parse(Files.readString(fixtures.resolve("torrentkitty-current-empty.html")),
                "https://www.torrentkitty.best/search/Big%20Buck%20Bunny/2").isEmpty(),
                "actual terminal page with explicit No result row is empty");
        List<SearchCore.Result> result=TorrentKittySource.parse(positive,"https://www.torrentkitty.best/search/ubuntu/");
        ok(result.size()==20,"real page yields 20 distinct hashes");
        ok(result.stream().anyMatch(r->r.title.equals("ubuntu-26.04-live-server-amd64.iso")),"title extracted from td.name");
        SearchCore.Result first=result.get(0);
        ok(first.sizeBytes==-1&&first.note.contains("Torrent Size 223.04 kb"),"descriptor size stays out of payload-size sorting");
        ok(first.dateMs>0,"date parsed from td.date");
        ok(first.note.contains("未测做种状态"),"note keeps the not-a-seeding-test boundary");
        org.jsoup.nodes.Document emptied=org.jsoup.Jsoup.parse(positive);
        emptied.select("#archiveResult tr:has(td.name)").remove();
        ok(TorrentKittySource.parse(emptied.outerHtml(),"https://www.torrentkitty.best/search/none/").isEmpty(),"recognized header alone permits an empty result");
        // Pagination URL contract.
        List<String> urls=java.util.Collections.synchronizedList(new ArrayList<>());
        TorrentKittySource fake=new TorrentKittySource(url->{urls.add(url);return positive.getBytes(StandardCharsets.UTF_8);});
        fake.search("ubuntu",1);
        fake.search("ubuntu",2);
        java.util.Set<String> urlSet=new java.util.HashSet<>(urls);
        ok(urlSet.contains("https://www.torrentkitty.cam/search/ubuntu/"),"page 1 includes the verified cam origin");
        ok(urlSet.contains("https://www.torrentkitty.cam/search/ubuntu/2/"),"page 2 includes the verified numbered route");
        List<SearchCore.Result> live1=TorrentKittySource.parse(Files.readString(fixtures.resolve("torrentkitty-cam-p1.html")),
                "https://www.torrentkitty.cam/search/ubuntu/");
        List<SearchCore.Result> live2=TorrentKittySource.parse(Files.readString(fixtures.resolve("torrentkitty-cam-p2.html")),
                "https://www.torrentkitty.cam/search/ubuntu/2/");
        ok(live1.size()==20&&live2.size()==20,"live cam fixtures yield 20 results on each page");
        java.util.Set<String> p1=new java.util.HashSet<>();
        for(SearchCore.Result r:live1)p1.add(r.key);
        boolean overlap=false;
        for(SearchCore.Result r:live2)if(p1.contains(r.key))overlap=true;
        ok(!overlap,"live cam page two carries different BTIHs from page one");
        ok(TorrentKittySource.parse(Files.readString(fixtures.resolve("torrentkitty-cam-control.html")),
                "https://www.torrentkitty.cam/search/zzzznotarealterm/").isEmpty(),
                "live unrelated control word returns no magnet rows");
        List<SearchCore.Result> a111=TorrentKittySource.parse(Files.readString(fixtures.resolve("torrentkitty-a111-solved.html")),
                "https://www.torrentkitty.cam/search/ubuntu/");
        ok(a111.size()==20,"newly solved cam search page yields 20 real results");
        ok(a111.stream().anyMatch(r->r.key.equals("urn:btih:32310b4db84de5c023bfcb9f40648d8c9e7ca16e")),
                "solved page carries the observed real BTIH");
        int[] calls={0};
        TorrentKittySource failover=new TorrentKittySource(url->{calls[0]++;if(url.contains(".cam"))throw new IOException("mirror down");return positive.getBytes(StandardCharsets.UTF_8);});
        ok(failover.search("ubuntu",1).size()==20&&calls[0]==2,"mirrors are both queried and a failed origin does not prevent results");
        int beforeInvalid=urls.size();
        try{fake.search("x",0);throw new AssertionError("zero page accepted");}catch(IllegalArgumentException e){ok(urls.size()==beforeInvalid,"invalid page rejected before fetch");}
        System.out.println("ALL "+checks+" TORRENTKITTY CHECKS PASSED");
    }
}
