package org.magnetscope.app;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;

public final class NewSourcesTest {
    static int checks=0;
    static void ok(boolean v,String message){checks++;if(!v)throw new AssertionError(message);System.out.println("PASS "+message);}
    interface Throwing{void run()throws Exception;}
    static void fails(Throwing f,String fragment,String message)throws Exception{
        try{f.run();throw new AssertionError(message+" did not fail");}catch(IOException e){ok(e.getMessage().contains(fragment),message);}
    }
    public static void main(String[] args)throws Exception{
        Path fixtures=Path.of(args[0]);
        String bt=Files.readString(fixtures.resolve("btgoogle-positive.html")),pending=Files.readString(fixtures.resolve("btgoogle-pending.html")),empty=Files.readString(fixtures.resolve("btgoogle-empty.html")),exhausted=Files.readString(fixtures.resolve("btgoogle-exhausted.html"));
        String rutor=Files.readString(fixtures.resolve("rutor-positive.html")),re=Files.readString(fixtures.resolve("rutor-empty.html")),challenge=Files.readString(fixtures.resolve("challenge.html")),shell=Files.readString(fixtures.resolve("btgoogle-loading-shell.html"));
        List<SearchCore.Result> b=BtGoogleSource.parse(bt,"https://btgoogle.com/partials/search/results");
        ok(b.size()==2,"real BBB fragment yields2 distinct BTGoogle hashes");
        ok(b.get(0).key.equals("urn:btih:d2f65248e7ae718b6beb035ff4434c0b41931fc4"),"actual data-magnet normalized from uppercase BTIH");
        ok(b.get(0).title.equals("big_buck_bunny_480p_stereo.ogg"),"actual title retained");
        ok(b.get(0).magnet.contains("tr=http%3A%2F%2Ftracker.ktxp.com%3A6868%2Fannounce"),"HTML entities decoded and complete tracker retained");
        ok(b.get(0).page.equals("https://btgoogle.com/info/d2f65248e7ae718b6beb035ff4434c0b41931fc4"),"relative detail resolved overHTTPS");
        ok(b.get(0).note.contains("TorrentKitty")&&b.get(0).note.contains("12.9 KB")&&b.get(0).note.contains("含义未核验")&&b.get(0).note.contains("非本机实测"),"upstream and uncertain site fields explicitly labeled");
        ok(b.get(0).sizeBytes<0,"unverified BTGoogle size is excluded from payload sorting");
        String base32Page=Files.readString(fixtures.resolve("btgoogle-base32.html"));
        List<SearchCore.Result> base32=BtGoogleSource.parse(base32Page,"https://btgoogle.com/partials/search/results?q=ubuntu&sort=relevance&page=2");
        ok(base32.size()>=15,"live BTGoogle page two with Base32 BTIH rows is accepted");
        ok(base32.stream().anyMatch(r->r.key.equals("urn:btih:"+SearchCore.hash("4ubtdifijgozl34oxvkgce6naijhlsdx"))),
            "Base32 detail hash is normalized to the same BTIH as the magnet");
        ok(BtGoogleSource.parse(exhausted,"https://btgoogle.com/").isEmpty(),"real exhausted page2 accepted despite totalcount2");
        try{BtGoogleSource.parse(pending,"https://btgoogle.com/");throw new AssertionError("pending lost");}catch(BtGoogleSource.PendingResults e){ok(e.getMessage().contains("不是空结果"),"crawler pending is distinguishable from genuine empty");}
        fails(()->BtGoogleSource.parse(challenge,"https://btgoogle.com/"),"格式不可识别","challenge cannot become empty result");
        fails(()->BtGoogleSource.parse(shell,"https://btgoogle.com/"),"格式不可识别","loading shell cannot become empty result");
        fails(()->BtGoogleSource.parse(bt.replace("urn:btih:","urn:bad:"),"https://btgoogle.com/"),"无效","malformed magnet rejected");
        fails(()->BtGoogleSource.parse(bt.replace("/info/d2f65248e7ae718b6beb035ff4434c0b41931fc4","/info/0000000000000000000000000000000000000000"),"https://btgoogle.com/"),"不一致","detail identity mismatch rejected");
        Document duplicated=Jsoup.parse(bt);Element clone=duplicated.selectFirst("div.row").clone();Element button=clone.selectFirst("button[data-magnet]");button.attr("data-magnet",button.attr("data-magnet")+"&tr=https%3A%2F%2Fexample.invalid%2Fannounce");duplicated.getElementById("resultsList").appendChild(clone);
        List<SearchCore.Result> merged=BtGoogleSource.parse(duplicated.outerHtml(),"https://btgoogle.com/");ok(merged.size()==2&&merged.get(0).magnet.contains("example.invalid"),"duplicate information hash merges complete tracker set");
        List<String> urls=new ArrayList<>();BtGoogleSource fake=new BtGoogleSource(url->{urls.add(url);return empty.getBytes(StandardCharsets.UTF_8);});fake.search("维基 /?&",2);
        ok(urls.get(0).equals("https://btgoogle.com/partials/search/results?q=%E7%BB%B4%E5%9F%BA%20%2F%3F%26&sort=relevance&page=2"),"query encoding and one-based page preserved");
        BtGoogleSource waiting=new BtGoogleSource(url->{urls.add(url);return pending.getBytes(StandardCharsets.UTF_8);});int prior=urls.size();fails(()->waiting.search("test",1),"仍在生成","mismatched pending URL is rejected");ok(urls.size()==prior+1,"no follow-up for unrelated query");
        String pendingQuery="MagnetScopeNoSuchTitle20261103f70e9a";
        String firstPoll="https://btgoogle.com/partials/search/results?q="+pendingQuery+"&sort=relevance&page=1&poll=1";
        prior=urls.size();
        fails(()->waiting.search(pendingQuery,1),"仍在生成","bounded follow-up preserves a genuinely pending state");
        ok(urls.size()==prior+2&&urls.get(prior+1).equals(firstPoll),"one normal follow-up on the observed poll route");
        BtGoogleSource resolved=new BtGoogleSource(url->(url.equals(firstPoll)?empty:pending).getBytes(StandardCharsets.UTF_8));
        ok(resolved.search(pendingQuery,1).isEmpty(),"terminal empty result accepted after a published poll");
        BtGoogleSource blocked=new BtGoogleSource(url->{throw new IOException("HTTP 429");});fails(()->blocked.search("test",1),"429","rate limit propagates without mirror retry");
        List<SearchCore.Result> r=RutorSource.parse(rutor,"https://rutor.info/b.php?search=Big%20Buck%20Bunny");
        ok(r.size()==5,"real RUTOR BBB table yields5distinct hashes");
        ok(r.get(0).key.equals("urn:btih:796b8657636372a822bae19e4af9defabdffd476"),"RUTOR actual first row hash");
        ok(r.get(0).title.contains("Big Buck Bunny")&&r.get(0).note.contains("667.05")&&r.get(0).note.contains("非本机实测"),"title and site-reported fields preserved honestly");
        ok(r.get(0).page.startsWith("https://rutor.info/torrent/384544/"),"RUTOR detail HTTPS resolution");
        ok(r.get(0).dateMs==SearchCore.parseDateSlash("10/14/2014"),"RUTOR added-date feeds time sorting");
        ok(RutorSource.parse(re,"https://rutor.info/").isEmpty(),"real intact zero-result RUTOR table accepted");
        fails(()->RutorSource.parse(challenge,"https://rutor.info/"),"格式不可识别","RUTOR challenge rejected");
        fails(()->RutorSource.parse(rutor.replace("urn:btih:","urn:bad:"),"https://rutor.info/"),"缺少有效","nonempty corrupted rows not silently empty");
        fails(()->RutorSource.parse(re.replace("поиска 0","поиска 7"),"https://rutor.info/"),"声称有结果","positive count with no rows rejected");
        String rutorExhausted=Files.readString(fixtures.resolve("rutor-exhausted.html"));
        ok(RutorSource.parse(rutorExhausted,"https://rutor.info/search/3/0/000/0/Ubuntu").isEmpty(),"real page after the last is empty despite the overall result count");
        fails(()->RutorSource.parse(rutorExhausted,"https://rutor.info/search/2/0/000/0/Ubuntu"),"声称有结果","empty response inside the advertised page range is ambiguous");
        RutorSource rf=new RutorSource(url->{urls.add(url);return re.getBytes(StandardCharsets.UTF_8);});prior=urls.size();rf.search("test",2);ok(urls.get(urls.size()-1).equals("https://rutor.is/search/1/0/000/0/test"),"RUTOR page2 follows the public zero-based route");
        rf.search("Big Buck Bunny /?",1);ok(urls.get(urls.size()-1).equals("https://rutor.is/search/0/0/000/0/Big%20Buck%20Bunny%20%2F%3F"),"RUTOR first-page route encodes the query");
        RutorSource cancel=new RutorSource(url->{throw new InterruptedIOException("cancelled");});try{cancel.search("x",1);throw new AssertionError("cancel lost");}catch(InterruptedIOException e){ok(true,"RUTOR cancellation remains InterruptedIOException");}
        try{fake.search("x",0);throw new AssertionError("zero page");}catch(IllegalArgumentException e){ok(true,"invalid page rejected");}
        System.out.println("ALL "+checks+" NEW SOURCE CHECKS PASSED");
    }
}
