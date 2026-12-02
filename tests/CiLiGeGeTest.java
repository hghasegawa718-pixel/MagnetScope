package org.magnetscope.app;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;

public final class CiLiGeGeTest {
    static int checks;
    static void ok(boolean value,String message){checks++;if(!value)throw new AssertionError(message);System.out.println("PASS "+message);}
    interface Call{void run()throws Exception;}
    static void fails(Call call,String part,String message)throws Exception{try{call.run();throw new AssertionError(message+" did not fail");}catch(IOException e){ok(e.getMessage().contains(part),message);}}
    static String changedPool(String empty,int slot,Object value){Document d=Jsoup.parse(empty);Element s=d.getElementById("__NUXT_DATA__");JSONArray pool=new JSONArray(s.data());pool.put(slot,value);s.empty().appendChild(new DataNode(pool.toString()));return d.outerHtml();}
    public static void main(String[] args)throws Exception{
        Path f=Path.of(args[0]);String positive=Files.readString(f.resolve("positive.html")),empty=Files.readString(f.resolve("empty.html")),shell=Files.readString(f.resolve("shell.html")),server=Files.readString(f.resolve("server-error.html")),rate=Files.readString(f.resolve("rate-limit.html"));
        String current=Files.readString(f.resolve("current-first.html"));
        List<SearchCore.Result> currentFirst=CiLiGeGeSource.parse(current,"https://www.ciligege.com/search/big%20buck%20bunny/1");
        List<SearchCore.Result> currentSecond=CiLiGeGeSource.parse(Files.readString(f.resolve("current-second.html")),"https://www.ciligege.com/search/big%20buck%20bunny/2");
        Set<String> firstHashes=new HashSet<>();
        for(SearchCore.Result row:currentFirst)firstHashes.add(row.key);
        ok(currentFirst.size()==20&&currentSecond.size()==20&&currentSecond.stream().noneMatch(row->firstHashes.contains(row.key)),
                "current public pages retain 40 distinct published magnet hashes");
        ok(currentFirst.get(0).sizeBytes==382564227L&&currentFirst.get(0).dateMs==1496140906000L,
                "current structured payload bytes and added time feed sorting");
        ok(CiLiGeGeSource.parse(Files.readString(f.resolve("current-empty.html")),"https://www.ciligege.com/").isEmpty(),
                "current zero-result JSON agrees with page count");
        fails(()->CiLiGeGeSource.parse(current.replace("urn:btih:26912f2a8e71aff75753d3d9aeccf4616b1adc5d","urn:btih:1549f17f2c51d68f93c30817436dbe60b1c274f4"),"https://www.ciligege.com/"),
                "哈希不一致","current title and magnet mismatch is rejected");
        List<SearchCore.Result> result=CiLiGeGeSource.parse(positive,"https://www.ciligege.com/search/Big%20Buck%20Bunny/1");
        ok(result.size()==24,"realSSR firstpage yields24 distinct information hashes");
        ok(result.get(0).key.equals("urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c"),"first actual DOM title remains paired with its hash");
        ok(result.get(0).title.equals("Big Buck Bunny"),"highlight markup becomes plain title");
        ok(result.get(0).magnet.equals("magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c&dn=Big%20Buck%20Bunny"),"synthesized magnet uses explicitBTIH and realtitle only");
        ok(result.get(0).page.equals("https://www.ciligege.com/search/hash/dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c"),"detail remains observedHTTPS path without fetching it");
        ok(result.get(0).note.contains("索引哈希")&&result.get(0).note.contains("未测元数据或做种状态")&&result.get(0).note.contains("站方字段 文件大小：263.64MB"),"index origin and unverifiedmetadata/peers are explicit");
        ok(result.get(0).sizeBytes==263640000L&&result.get(0).dateMs==SearchCore.parseDateIso("2026-06-10"),"labeled result size and date populate their sort fields");
        ok(CiLiGeGeSource.parse(empty,"https://www.ciligege.com/").isEmpty(),"actualSSR zero DOM and JSONtotal0rowsEmptycode200 accepted");
        fails(()->CiLiGeGeSource.parse(shell,"https://www.ciligege.com/"),"页面格式不可识别","home loading shell not accepted as empty");
        fails(()->CiLiGeGeSource.parse(server,"https://www.ciligege.com/"),"页面格式不可识别","real500detail body not accepted as empty");
        fails(()->CiLiGeGeSource.parse(rate,"https://www.ciligege.com/"),"页面格式不可识别","real429verification body not accepted as empty");
        Document noJson=Jsoup.parse(empty);noJson.getElementById("__NUXT_DATA__").remove();fails(()->CiLiGeGeSource.parse(noJson.outerHtml(),"https://www.ciligege.com/"),"缺少原始JSON","zero DOM alone cannot be accepted");
        fails(()->CiLiGeGeSource.parse(empty.replace("application/json","text/javascript"),"https://www.ciligege.com/"),"缺少原始JSON","script code is never evaluated as data");
        fails(()->CiLiGeGeSource.parse(changedPool(empty,5,1),"https://www.ciligege.com/"),"未确认","DOM0 with JSONpositive total rejected");
        fails(()->CiLiGeGeSource.parse(changedPool(empty,6,new JSONArray().put(7)),"https://www.ciligege.com/"),"未确认","JSONnonempty rows cannot become empty");
        fails(()->CiLiGeGeSource.parse(changedPool(empty,7,500),"https://www.ciligege.com/"),"未确认","JSONbackend error cannot become empty");
        fails(()->CiLiGeGeSource.parse(changedPool(empty,14,false),"https://www.ciligege.com/"),"未完成渲染","unrendered payload rejected");
        fails(()->CiLiGeGeSource.parse(changedPool(empty,0,new JSONArray().put("ShallowReactive").put(0)),"https://www.ciligege.com/"),"引用循环","cyclic data references bounded without evaluation");
        fails(()->CiLiGeGeSource.parse(changedPool(empty,0,new JSONArray().put("ShallowReactive").put(9999)),"https://www.ciligege.com/"),"引用越界","out of range reference rejected");
        Document duplicate=Jsoup.parse(positive);duplicate.selectFirst(".bt-list").appendChild(duplicate.selectFirst(".bt-card").clone());ok(CiLiGeGeSource.parse(duplicate.outerHtml(),"https://www.ciligege.com/").size()==24,"duplicate DOMhash merges rather than inflates count");
        Document advertisement=Jsoup.parse(positive);advertisement.body().appendElement("a").attr("href","/search/hash/0000000000000000000000000000000000000000").text("outside result");ok(CiLiGeGeSource.parse(advertisement.outerHtml(),"https://www.ciligege.com/").size()==24,"hashlike links outside resultcards ignored");
        Document falseZero=Jsoup.parse(positive);falseZero.selectFirst(".search-total").text("大约有0个相关内容");fails(()->CiLiGeGeSource.parse(falseZero.outerHtml(),"https://www.ciligege.com/"),"矛盾","zero counter with resultcards rejected");
        Document missing=Jsoup.parse(positive);missing.select(".bt-card").remove();fails(()->CiLiGeGeSource.parse(missing.outerHtml(),"https://www.ciligege.com/"),"没有可识别条目","positivecounter without rows rejected");
        String malicious=positive.replace("href=\"/search/hash/dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c\"","href=\"/redirect?url=/search/hash/dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c\"");fails(()->CiLiGeGeSource.parse(malicious,"https://www.ciligege.com/"),"信息哈希路径","embeddedhash in unrelated route rejected");
        List<String> urls=new ArrayList<>();CiLiGeGeSource fake=new CiLiGeGeSource(url->{urls.add(url);return empty.getBytes(StandardCharsets.UTF_8);});fake.search("维基 /?&",1);ok(urls.get(0).equals("https://www.ciligege.com/search/%E7%BB%B4%E5%9F%BA%20%2F%3F%26/1"),"observed navigation encodesquery safely");
        fake.search("x",2);ok(urls.get(1).equals("https://www.ciligege.com/search/x/2"),"page2 uses numbered route");
        CiLiGeGeSource blocked=new CiLiGeGeSource(url->{throw new IOException("HTTP 429");});fails(()->blocked.search("x",1),"429","429propagates without retry or alternateAPI");
        CiLiGeGeSource cancel=new CiLiGeGeSource(url->{throw new InterruptedIOException("cancelled");});try{cancel.search("x",1);throw new AssertionError("cancelhidden");}catch(InterruptedIOException e){ok(true,"cancellation retains its exception type");}
        try{fake.search("x",0);throw new AssertionError("page0accepted");}catch(IllegalArgumentException e){ok(urls.size()==2,"invalid page rejected before network");}
        System.out.println("ALL "+checks+" CILIGEGE CHECKS PASSED");
    }
}
