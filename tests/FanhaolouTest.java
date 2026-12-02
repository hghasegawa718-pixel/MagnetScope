package org.magnetscope.app;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

public final class FanhaolouTest {
    static int checks;
    static void ok(boolean value,String name){if(!value)throw new AssertionError(name);checks++;System.out.println("PASS "+name);}
    interface Throwing {void run()throws Exception;}
    static void rejected(Throwing op,String name)throws Exception {try{op.run();throw new AssertionError(name);}catch(IOException|IllegalArgumentException expected){checks++;System.out.println("PASS "+name);}}
    static String read(Path p)throws Exception{return new String(Files.readAllBytes(p),StandardCharsets.UTF_8);}
    static Document document(String body,String url){return Jsoup.parse(body.replace("\uFEFF",""),url);}
    public static void main(String[] args)throws Exception {
        ok(new FanhaolouSource().enabledByDefault(),"device-verified source is enabled by default");
        ok(new FanhaolouSource().supportsPagination(),"numbered pages are supported by the public search route");
        Path p=Paths.get(args[0]);String positive=read(p.resolve("positive.html")),empty=read(p.resolve("empty.html")),wide=read(p.resolve("hyphenated-wide.html"));
        String url=FanhaolouSource.queryUrl("Big Buck Bunny",1);
        ok(url.equals("https://m.fanhaolou.com/search/426967204275636b2042756e6e79-1-id-s.html"),"observed ASCII UTF8hex route");
        ok(FanhaolouSource.queryUrl("ubuntu",2).endsWith("-2-id-s.html"),"second page uses observed numbered route");
        ok(FanhaolouSource.queryUrl("ubuntu",3).endsWith("-3-id-s.html"),"third page uses observed numbered route");
        ok(FanhaolouSource.queryUrl("ubuntu",4).endsWith("-4-id-s.html"),"fourth page uses observed numbered route");
        ok(FanhaolouSource.queryUrl("中文",1).contains("e4b8ade69687"),"UTF8 bytes encoded rather than UTF16 code units");
        ok(FanhaolouSource.queryUrl("😀",1).equals("https://m.fanhaolou.com/search/eda0bdedb880-1-id-s.html"),"supplementary character follows captured legacy form encoder, not standard4byteUTF8");
        ok(FanhaolouSource.queryUrl("a/b?&",1).contains("/612f623f26-1-id-s.html"),"query punctuation stays inside encoded path segment");
        rejected(()->FanhaolouSource.queryUrl(null,1),"missing query rejected");
        rejected(()->FanhaolouSource.queryUrl("  ",1),"blank query rejected");
        rejected(()->FanhaolouSource.queryUrl("a\nb",1),"control characters rejected instead of ambiguous unpadded hex");
        rejected(()->FanhaolouSource.queryUrl("\ud83d",1),"unpaired high surrogate not replaced with question mark");
        rejected(()->FanhaolouSource.queryUrl("\ude00",1),"unpaired low surrogate rejected");
        List<SearchCore.Result> rows=FanhaolouSource.parse(positive,url);
        ok(rows.size()==10,"actual page1 has10 unique rows despite advertised18");
        ok(!FanhaolouSource.parse(positive.replace(" - 番号楼</title>"," - Fanhaolou</title>"),url).isEmpty(),"current English title suffix is accepted");
        ok(FanhaolouSource.parse(read(p.resolve("current-english.html")),FanhaolouSource.queryUrl("ubuntu",1)).size()==10,"current live English page yields 10 real rows");
        ok(FanhaolouSource.parse(positive.replace("\uFEFF",""),url).size()==10,"same contract with or without observed BOM");
        List<String> expected=Files.readAllLines(p.resolve("expected-btih.txt"),StandardCharsets.UTF_8);
        List<String> actual=new ArrayList<>();for(SearchCore.Result row:rows)actual.add(row.key.substring("urn:btih:".length()));
        ok(actual.equals(expected),"all10 observed result hashes retained in order and normalized to lowercase");
        ok(rows.get(0).key.equals("urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c"),"detail-verified first hash");
        ok(rows.get(0).title.equals("Big Buck Bunny"),"highlight markup stripped");
        ok(rows.get(0).note.contains("未测元数据或做种状态"),"no speed/download claim");
        ok(rows.get(0).note.contains("站方字段")&&rows.get(0).note.contains("263.34 MB"),"station fields labeled as reported metadata");
        ok(rows.get(0).sources.equals(Collections.singleton("番号楼")),"source attribution retained");
        Element detailMagnet=Jsoup.parse(read(p.resolve("detail.html"))).selectFirst(".dd.magnet a[href]");
        ok(detailMagnet!=null&&SearchCore.identity(SearchCore.normalizeMagnet(detailMagnet.attr("href"))).equals(rows.get(0).key),"actual detail magnet matches observed result path hash");
        String based=positive.replace("<title>","<base href='https://wrong.invalid/elsewhere/'><title>");
        ok(FanhaolouSource.parse(based,url).get(0).page.equals("https://m.fanhaolou.com/hash/dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c.html"),"page base cannot redirect observed root-relative detail path");
        Document duplicate=document(positive,url);Element duplicateList=duplicate.selectFirst(".content .list-area");
        duplicateList.appendChild(duplicateList.selectFirst("> dl.item").clone());
        ok(FanhaolouSource.parse(duplicate.outerHtml(),url).size()==10,"duplicate hash card does not create an extra result");
        ok(FanhaolouSource.parse(empty,url).isEmpty(),"actual explicit0 and no cards accepted");
        ok(!FanhaolouSource.parse(wide,url).isEmpty(),"hyphenated nonexistent query is actual broad results, not guessed empty");
        rejected(()->FanhaolouSource.parse(read(p.resolve("homepage.html")),url),"actual homepage searchform is not an empty result page");
        rejected(()->FanhaolouSource.parse("<html><title>Just a moment...</title></html>",url),"challenge not empty");
        rejected(()->FanhaolouSource.parse(positive.replace("搜索到 18 个", "搜索到 0 个"),url),"zero count with cards rejected");
        rejected(()->FanhaolouSource.parse(empty.replace("搜索到 0 个", "搜索到 1 个"),url),"positive count without cards rejected");
        rejected(()->FanhaolouSource.parse(positive.replace("/hash/dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c.html","/other/dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c.html"),url),"unverified detail route rejected");
        rejected(()->FanhaolouSource.parse(positive.replace("dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c","zz8255ecdc7ca55fb0bbf81323d87062db1f6d1c"),url),"nonhex detail identity rejected rather than synthesized");
        rejected(()->FanhaolouSource.parse(positive.replace(" - 番号楼"," - Another site"),url),"matching cards with wrong site title rejected");
        Document ambiguous=document(positive,url);ambiguous.selectFirst(".content").appendChild(ambiguous.selectFirst(".list-area").clone());
        rejected(()->FanhaolouSource.parse(ambiguous.outerHtml(),url),"ambiguous multiple result containers rejected");
        Document stale=document(positive,url);stale.selectFirst(".list-area").appendChild(stale.selectFirst(".info").clone());
        rejected(()->FanhaolouSource.parse(stale.outerHtml(),url),"multiple result summaries are not silently selected");
        Document missing=document(positive,url);missing.selectFirst(".item dt a").text("");
        rejected(()->FanhaolouSource.parse(missing.outerHtml(),url),"missing result title prevents silently truncated success");
        String outside=empty+"<a href='/hash/dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c.html'>advertisement</a>";
        ok(FanhaolouSource.parse(outside,url).isEmpty(),"unrelated hash link outside results cannot manufacture a hit");
        final int[] successCalls={0};final String[] requested={null};
        FanhaolouSource working=new FanhaolouSource(u->{successCalls[0]++;requested[0]=u;return positive.getBytes(StandardCharsets.UTF_8);});
        ok(working.search("Big Buck Bunny",1).size()==10&&successCalls[0]==1&&url.equals(requested[0]),"production search uses one observed normal form GET and parsed real response");
        final int[] calls={0};FanhaolouSource source=new FanhaolouSource(u->{calls[0]++;throw new IOException("HTTP429");});
        rejected(()->source.search("x",0),"invalid page rejected before request");
        rejected(()->source.search("x",0),"page0 rejected before request");ok(calls[0]==0,"invalid page makes no request");
        rejected(()->source.search("x",1),"HTTP failure propagated");ok(calls[0]==1,"no hidden retry");
        final InterruptedIOException cancelled=new InterruptedIOException("cancelled");
        FanhaolouSource interrupted=new FanhaolouSource(u->{throw cancelled;});
        try{interrupted.search("x",1);throw new AssertionError("expected cancellation");}
        catch(InterruptedIOException error){ok(error==cancelled,"cancellation preserved without fallback or retry");}
        // Real live HTML for pages 1-4 fetched through the public reader mirror. The
        // numbered route is part of the response URL, not an app-side guess.
        List<Set<String>> livePages=new ArrayList<>();
        for(int page=1;page<=4;page++){
            List<SearchCore.Result> live=FanhaolouSource.parse(
                read(p.resolve("live-p"+page+".html")),FanhaolouSource.queryUrl("ubuntu",page));
            ok(live.size()==10,"live page"+page+" has 10 real hash rows");
            Set<String> hashes=new HashSet<>();for(SearchCore.Result row:live)hashes.add(row.key);
            livePages.add(hashes);
        }
        for(int i=0;i<livePages.size();i++)for(int j=i+1;j<livePages.size();j++){
            Set<String> overlap=new HashSet<>(livePages.get(i));overlap.retainAll(livePages.get(j));
            ok(overlap.isEmpty(),"live pages "+(i+1)+" and "+(j+1)+" are disjoint");
        }
        final List<String> readerRequests=new ArrayList<>();final int[] directCalls={0};
        FanhaolouSource paged=new FanhaolouSource(
            u->{directCalls[0]++;throw new IOException("direct connect timeout");},
            (u,h)->{readerRequests.add(u);return Files.readAllBytes(p.resolve("live-p3.html"));});
        List<SearchCore.Result> pagedRows=paged.search("ubuntu",3);
        ok(pagedRows.size()==10,"reader fallback returns real third-page rows");
        ok(directCalls[0]==1&&readerRequests.size()==1,"one direct attempt then one reader request");
        ok(readerRequests.get(0).endsWith("/search/7562756e7475-3-id-s.html"),"reader request preserves numbered route");
        System.out.println("ALL "+checks+" FANHAOLOU CHECKS PASSED");
    }
}

