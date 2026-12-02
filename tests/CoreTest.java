package org.magnetscope.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

/** Desktop JVM checks of actual HTTP fixtures and core behaviors; no Android device claim. */
public final class CoreTest {
    static int checks=0;
    static Path audit,test;
    static final String ZERO="0000000000000000000000000000000000000000";
    interface Work {void run() throws Exception;}
    static void ok(boolean value,String label){checks++;if(!value)throw new AssertionError(label);System.out.println("PASS "+label);}
    static void fails(Work work,Class<? extends Throwable> kind,String label)throws Exception {
        try{work.run();}catch(Throwable e){ok(kind.isInstance(e),label+" ["+e.getClass().getSimpleName()+"]");return;}
        throw new AssertionError("Expected rejection: "+label);
    }
    static String fixture(String name)throws IOException{return Files.readString(audit.resolve(name),StandardCharsets.UTF_8);}
    static byte[] utf(String text){return text.getBytes(StandardCharsets.UTF_8);}
    static String magnetFor(String urn){return "magnet:?xt="+urn;}
    static void magnets()throws Exception {
        ok(SearchCore.normalizeMagnet("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA").equals("magnet:?xt=urn:btih:"+ZERO),"base32 normalizes to equivalent 20-byte hex");
        String m=SearchCore.normalizeMagnet("MAGNET:?xt=urn:btih:"+ZERO+"&dn=Ubuntu%20%26%20Debian&tr=udp%3A%2F%2Ftracker.example%3A80%2Fannounce");
        ok(m.contains("dn=Ubuntu%20%26%20Debian")&&m.contains("tr=udp%3A"),"magnet scheme and URL-encoded values preserved");
        String v2="urn:btmh:1220"+String.join("",Collections.nCopies(64,"a"));
        ok(SearchCore.identity(SearchCore.normalizeMagnet("magnet:?xt="+v2)).equals(v2),"pure v2 identity preserved");
        fails(()->SearchCore.normalizeMagnet("magnet:?xt=urn:btih:"+ZERO+"&xt=urn:btih:"+String.join("",Collections.nCopies(40,"1"))),IllegalArgumentException.class,"conflicting v1 identities rejected");
        fails(()->SearchCore.normalizeMagnet("magnet:?xt="+v2+"&xt="+v2.replace('a','b')),IllegalArgumentException.class,"conflicting v2 identities rejected");
        fails(()->SearchCore.normalizeMagnet("magnet:?dn=missing"),IllegalArgumentException.class,"missing hash rejected");
        fails(()->SearchCore.normalizeMagnet("magnet:?xt=urn:btih:xyz"),IllegalArgumentException.class,"malformed hash rejected");
        fails(()->SearchCore.normalizeMagnet("magnet:?xt=urn:btih:"+ZERO+"&dn=%ZZ"),IllegalArgumentException.class,"malformed percent encoding rejected");
        SearchCore.Result a=new SearchCore.Result("a",m,"","one","");
        SearchCore.Result b=new SearchCore.Result("b","magnet:?xt=urn:btih:"+ZERO+"&xt="+v2+"&tr=https%3A%2F%2Ftracker.example%2Fannounce","","two","");
        a.merge(b);a.merge(b);
        ok(a.sources.size()==2&&a.magnet.contains(v2)&&a.magnet.contains("tr=https%3A"),"same hash merges sources, tracker set and hybrid identity");
        ok(a.magnet.indexOf("tr=https%3A")==a.magnet.lastIndexOf("tr=https%3A"),"duplicate merges do not duplicate trackers");
        ok(a.key.equals(SearchCore.identity(a.magnet)),"merged magnet keeps its map key identical to identity, so map lookup dedups in O(1)");
        SearchCore.Result pureV2=new SearchCore.Result("v2",magnetFor(v2),"","one","");
        SearchCore.Result pureV2b=new SearchCore.Result("v2b",magnetFor(v2)+"&tr=udp%3A%2F%2Fb.example%2Fannounce","","two","");
        pureV2.merge(pureV2b);
        ok(pureV2.key.equals(SearchCore.identity(pureV2.magnet)),"pure v2 merged magnet keeps stable key");
        fails(()->a.merge(new SearchCore.Result("x",v2.replace("urn:btmh:","magnet:?xt=urn:btmh:"),"","other","")),IllegalArgumentException.class,"different identities cannot be merged");
    }
    static void keywordScope()throws Exception {
        SearchCore.Result titleOnly=new SearchCore.Result("Ubuntu 22.04 DVD",magnetFor("urn:btih:"+ZERO),"","src","");
        ok(!SearchCore.matchesKeywordScope(titleOnly,"ubuntu",SearchCore.KEYWORD_SCOPE_FILES),"title fallback is not treated as a published file name");
        ok(titleOnly.fileNames.contains(titleOnly.title),"title fallback stays in fileNames for the existing type filter");
        SearchCore.Result r=new SearchCore.Result("Ubuntu 22.04 DVD",magnetFor("urn:btih:"+ZERO),"","src","");
        r.addFileName("installer.iso");
        ok(SearchCore.matchesKeywordScope(r,"ubuntu",SearchCore.KEYWORD_SCOPE_TITLE),"title-only scope matches title token");
        ok(!SearchCore.matchesKeywordScope(r,"ubuntu",SearchCore.KEYWORD_SCOPE_FILES),"title-only token does not match file-name scope");
        ok(SearchCore.matchesKeywordScope(r,"ubuntu",SearchCore.KEYWORD_SCOPE_BOTH),"both-fields scope matches title token");
        ok(!SearchCore.matchesKeywordScope(r,"installer",SearchCore.KEYWORD_SCOPE_TITLE),"file-only token does not match title scope");
        ok(SearchCore.matchesKeywordScope(r,"installer",SearchCore.KEYWORD_SCOPE_FILES),"file-name scope matches published file name");
        ok(SearchCore.matchesKeywordScope(r,"ubuntu installer",SearchCore.KEYWORD_SCOPE_BOTH),"both-fields scope accepts tokens split across title and file names");
        ok(SearchCore.matchesKeywordScope(r,"Ｕｂｕｎｔｕ",SearchCore.KEYWORD_SCOPE_TITLE),"full-width query is folded before matching");
        ok(SearchCore.matchesKeywordScope(r,ZERO,SearchCore.KEYWORD_SCOPE_FILES),"hash query bypasses keyword scope");
        ok(SearchCore.matchesKeywordScope(r,"magnet:?xt=urn:btih:"+ZERO,SearchCore.KEYWORD_SCOPE_TITLE),"magnet query bypasses keyword scope");
    }
    static void pages()throws Exception {
        List<SearchCore.Result> xccl=SearchCore.parseXccl(fixture("direct-ubuntu.html"),"https://www.xccl263.xyz");
        ok(xccl.size()==20,"real Xccl Ubuntu fixture parses 20 distinct rows");
        ok(xccl.stream().anyMatch(r->r.key.endsWith("f4f4b2530901b9ec81ae9cbea124a21a82826bfa")&&r.title.contains("MATE ISO")),"Xccl title and detail hash stay paired");
        ok(SearchCore.parseXccl(fixture("direct-bbb.html"),"https://www.xccl263.xyz").isEmpty(),"real Xccl 0-result fixture is not a network failure");
        ok(!new SearchCore.Xccl(Arrays.asList("https://www.xccl263.xyz")).enabledByDefault(),"access-restricted Xccl remains built in but disabled by default");
        fails(()->SearchCore.parseXccl("<html>没有权限，请验证</html>","https://example.test"),IOException.class,"challenge text containing 没有 is not a valid empty result");
        List<SearchCore.Result> bit=SearchCore.parseMagnetPage(fixture("extra-bitsearch.html"),"https://bitsearch.eu/search?q=Ubuntu","Bitsearch",true);
        ok(bit.size()==20,"real Bitsearch fixture deduplicates desktop/mobile magnets to 20");
        ok(bit.get(0).title.equals("ubuntu-19.04-desktop-amd64.iso")&&bit.get(0).magnet.contains("tr="),"HTML entities, display name and trackers parsed");
        String empty=Files.readString(test.resolve("bitsearch-empty.html"));
        ok(SearchCore.parseMagnetPage(empty,"https://bitsearch.eu","Bitsearch",true).isEmpty(),"real Bitsearch zero-result response recognized");
        fails(()->SearchCore.parseMagnetPage("<html>Please verify</html>","https://bitsearch.eu","Bitsearch",true),IOException.class,"200 challenge page is a source error");
        String noisy="<a href='magnet:?xt=urn:btih:"+ZERO+"&dn=%ZZ'>bad</a><a href='magnet:?xt=urn:btih:"+ZERO+"&dn=ok'>good</a>";
        ok(SearchCore.parseMagnetPage(noisy,"https://example.test","custom",false).size()==1,"one malformed magnet does not discard valid neighboring results");
        List<SearchCore.Result> nyaa=SearchCore.parseNyaa(fixture("extra-nyaa.html"));
        ok(nyaa.size()==1&&nyaa.get(0).key.endsWith("45008e48c8800b7d7643337b2e70a634e4c69f6a"),"actual Nyaa RSS infoHash parsed");
        ok(nyaa.get(0).note.contains("非本机实测")&&nyaa.get(0).note.contains("做种 0"),"RSS reported zero peers does not imply a download test");
        ok(SearchCore.parseNyaa("<rss><channel><title>Nyaa</title></channel></rss>").isEmpty(),"well-formed empty RSS is an empty result");
        fails(()->SearchCore.parseNyaa("<rss><channel><item><title>changed</title></item></channel></rss>"),IOException.class,"nonempty RSS without infoHash reports format failure");
        ok(new SearchCore.MagnetPage("x","x","https://example.test/?q={q}").search("test",2).isEmpty(),"custom source without page placeholder is not fetched repeatedly");
        fails(()->new SearchCore.Nyaa().search("test",0),IllegalArgumentException.class,"page zero rejected before networking");
    }
    static void archive()throws Exception {
        JSONObject item=new JSONObject().put("identifier","essential-ubuntu-packages-v-0.00.tar.xz").put("title","Essential Ubuntu Packages");
        JSONObject md=new JSONObject(fixture("extra-archive-metadata.html"));
        SearchCore.Result r=ArchiveSource.parseItem(item,md);
        ok(r!=null&&r.key.endsWith("5632e5e55e0c37a1759296b20a0dcb1fec676b3c"),"actual Archive metadata yields observed torrent btih");
        ok(ArchiveSource.parseItem(item,new JSONObject("{\"files\":[]}"))==null,"Archive item without torrent is skipped without a fabricated hash");
        fails(()->ArchiveSource.parseItem(item,new JSONObject("{\"error\":\"unavailable\"}")),IOException.class,"Archive API error object is not a zero-result response");
        List<String> urls=new ArrayList<>();
        ArchiveSource fake=new ArchiveSource(url->{urls.add(url);if(url.contains("advancedsearch"))return utf("{\"response\":{\"docs\":[{\"identifier\":\"ok\",\"title\":\"OK\"},{\"identifier\":\"failed\"},{\"identifier\":\"invalid\"}]}}");if(url.endsWith("/failed"))throw new IOException("fixture failure");if(url.endsWith("/invalid"))return utf("not JSON");return utf(md.toString());});
        try{fake.search("Ubuntu & Debian",2);throw new AssertionError("partial results expected");}
        catch(ArchiveSource.PartialResults e){ok(e.results.size()==1&&e.getMessage().startsWith("2 "),"Archive preserves valid results alongside HTTP and malformed-JSON failures");}
        ok(urls.get(0).contains("page=2")&&urls.get(0).contains("Ubuntu%20%26%20Debian"),"Archive page and encoded query reach the HTTP contract");
        ArchiveSource cancelled=new ArchiveSource(url->{if(url.contains("advancedsearch"))return utf("{\"response\":{\"docs\":[{\"identifier\":\"x\"}]}}");Thread.currentThread().interrupt();throw new InterruptedIOException("cancelled");});
        try{fails(()->cancelled.search("test",1),InterruptedIOException.class,"Archive cancellation is not converted into partial failure");}finally{Thread.interrupted();}
        ArchiveSource parallel=new ArchiveSource(url->{
            if(url.contains("advancedsearch"))return utf("{\"response\":{\"docs\":[{\"identifier\":\"a\"},{\"identifier\":\"b\"},{\"identifier\":\"c\"},{\"identifier\":\"d\"}]}}");
            try{Thread.sleep(300);}catch(InterruptedException e){throw new InterruptedIOException("cancelled");}
            return utf(md.toString());
        });
        long began=System.currentTimeMillis();
        List<SearchCore.Result> concurrent=parallel.search("ubuntu",1);
        long elapsed=System.currentTimeMillis()-began;
        ok(concurrent.size()==4&&elapsed<1000,"Archive metadata requests run concurrently ("+elapsed+"ms)");
    }
    static void torrents()throws Exception {
        String info="d6:lengthi0e4:name8:test.txt12:piece lengthi16384e6:pieces0:e";
        SearchCore.Result r=SearchCore.torrent(utf("d4:info"+info+"e"),"test");
        String expected=SearchCore.hex(MessageDigest.getInstance("SHA-1").digest(utf(info)));
        ok(r.key.equals("urn:btih:"+expected)&&r.title.equals("test.txt"),"torrent SHA-1 uses exact original info-dictionary bytes");
        String privateInfo=info.substring(0,info.length()-1)+"7:privatei1ee";
        SearchCore.Result restricted=SearchCore.torrent(utf("d4:info"+privateInfo+"e"),"test");
        ok(restricted.privateTorrent&&restricted.note.startsWith("私有种子"),"private torrent retains explicit flag and warning");
        SearchCore.Result copy=new SearchCore.Result("copy",restricted.magnet,"","other","");copy.merge(restricted);
        ok(copy.privateTorrent,"private torrent flag survives merging");
        fails(()->SearchCore.torrent(utf("d4:info"+info+"eTRAILING"),"test"),IOException.class,"trailing bencode data rejected");
        fails(()->SearchCore.torrent(utf("d4:info"+info+"4:info"+info+"e"),"test"),IOException.class,"duplicate info dictionary rejected");
        fails(()->SearchCore.torrent(utf("d4:infod6:pieces0:ee"),"test"),IOException.class,"non-torrent info dictionary rejected");
        fails(()->SearchCore.torrent(utf("d4:info"+info.replace("i0e","i-0e")+"e"),"test"),IOException.class,"noncanonical integer rejected");
        fails(()->SearchCore.torrent(utf("d4:info"+info.replace("6:pieces0:","6:pieces1:x")+"e"),"test"),IOException.class,"invalid v1 pieces byte count rejected");
        Thread.currentThread().interrupt();
        try{fails(()->SearchCore.get("https://example.invalid"),InterruptedIOException.class,"already-cancelled HTTP request performs no network call");}finally{Thread.interrupted();}
    }
    static void tokyoToshokan()throws Exception {
        List<SearchCore.Result> rows=TokyoToshokanSource.parse(fixture("tokyotosho-ubuntu.html"),"https://tokyotosho.info/search.php?terms=ubuntu&type=0");
        ok(rows.size()==13,"real Tokyo Toshokan page yields all 13 public results");
        SearchCore.Result first=rows.get(0);
        ok(first.key.matches("urn:btih:[a-f0-9]{40}"),"Base32 BTIH is normalized to a 40-hex result identity");
        ok(first.magnet.contains("xt=urn:btih:")&&first.magnet.contains("tr="),"published magnet and trackers are preserved");
        ok(first.sizeBytes>0&&first.seeders>=0&&first.dateMs>0,"published size, seed count and date feed sorting size="+first.sizeBytes+" seeds="+first.seeders+" date="+first.dateMs);
        ok(TokyoToshokanSource.parse(fixture("tokyotosho-empty.html"),"https://tokyotosho.info/search.php?terms=none&type=0").isEmpty(),
            "empty public response is not a source failure");
        fails(()->TokyoToshokanSource.parse("<html><head><title>Just a moment...</title></head></html>","https://tokyotosho.info/"),
            IOException.class,"challenge page remains a source failure");
        fails(()->TokyoToshokanSource.parse(fixture("tokyotosho-522.html"),"https://tokyotosho.info/"),
            IOException.class,"upstream 522 page is recognized as a failure");
        ok(TokyoToshokanSource.parse(fixture("tokyotosho-lastpage-empty.html"),
            "https://tokyo-tosho.net/search.php?terms=ubuntu&cat=0&page=2").isEmpty(),
            "site-reported empty last page is a valid empty result, not a source failure");
        List<String> urls=new ArrayList<>();
        TokyoToshokanSource source=new TokyoToshokanSource(url->{
            urls.add(url);
            return utf(fixture(url.contains("page=2")?"tokyotosho-mirror-page2.html":"tokyotosho-mirror-page1.html"));
        });
        List<SearchCore.Result> page1=source.search("one piece",1);
        List<SearchCore.Result> page2=source.search("one piece",2);
        ok(source.supportsPagination()&&page1.size()==49&&page2.size()==50,"real mirror pages yield 49 and 50 public results");
        java.util.Set<String> keys=new java.util.HashSet<>();
        for(SearchCore.Result row:page1)keys.add(row.key);
        boolean overlap=false;
        for(SearchCore.Result row:page2)if(keys.contains(row.key))overlap=true;
        ok(!overlap,"mirror page two does not duplicate page one");
        ok(urls.get(0).equals("https://tokyo-tosho.net/search.php?terms=one%20piece&cat=0")
            && urls.get(1).equals("https://tokyo-tosho.net/search.php?terms=one%20piece&cat=0&page=2"),
            "public mirror and page parameter reach the HTTP contract");
        int[] attempts={0};
        TokyoToshokanSource failover=new TokyoToshokanSource(url->{
            attempts[0]++;
            return utf(fixture(attempts[0]<3?"tokyotosho-522.html":"tokyotosho-ubuntu.html"));
        });
        ok(failover.search("ubuntu",1).size()==13&&attempts[0]==3,"two blocked public mirrors fall through to the third");
        int[] shellAttempts={0};
        TokyoToshokanSource retried=new TokyoToshokanSource(url->{
            shellAttempts[0]++;
            return utf(shellAttempts[0]==1?"<html><head><title>Tokyo Toshokan</title></head><body>short shell</body></html>":fixture("tokyotosho-ubuntu.html"));
        });
        ok(retried.search("ubuntu",1).size()==13&&shellAttempts[0]==2,"short solved shell is retried once before rotating mirrors");
    }    static void readerState(){
        ok(SearchCore.readerOrigin("https://r.jinaai.cn/https://www.projectjav.com/%3FsearchTerm%3Dubuntu%26page%3D2")
            .equals("https://www.projectjav.com/?searchTerm=ubuntu&page=2"),"encoded Reader target recovers the public origin URL");
        ok(SearchCore.readerOrigin("https://r.jina.ai/https://www.anirena.com/rss?q=ubuntu")
            .equals("https://www.anirena.com/rss?q=ubuntu"),"raw Reader target keeps the original query");
        ok(SearchCore.readerOrigin("https://www.example.com/search?q=ubuntu")==null,"ordinary URLs are not treated as Reader wrappers");
        SearchCore.resetReaderState();
        ok(SearchCore.readerAvailable(),"reader fallback starts available");
        SearchCore.noteReaderStatus("https://r.jinaai.cn/https://example.com",500);
        ok(SearchCore.readerAvailable("https://r.jinaai.cn/https://example.com"),"a server error leaves the reader host available");
        SearchCore.noteReaderStatus("https://r.jinaai.cn/https://example.com",401);
        ok(!SearchCore.readerAvailable("https://r.jinaai.cn/https://example.com"),"a rejected reader host is skipped");
        ok(SearchCore.readerAvailable("https://r.jina.ai/https://example.com"),"a second reader host remains available");
        SearchCore.noteReaderStatus("https://r.jina.ai/https://example.com",403);
        ok(!SearchCore.readerAvailable(),"all reader hosts rejected only after each host denies access");
        SearchCore.resetReaderState();
        ok(SearchCore.readerAvailable(),"reader state can be reset for a new session");
    }
    static void live()throws Exception {
        List<SearchCore.Source> sources=Arrays.asList(new SearchCore.Xccl(Arrays.asList("https://www.xccl263.xyz")),new SearchCore.MagnetPage("bitsearch","Bitsearch","https://bitsearch.eu/search?q={q}&page={page}"),new SearchCore.Nyaa(),new ArchiveSource());
        for(SearchCore.Source source:sources){long start=System.currentTimeMillis();try{List<SearchCore.Result> rs=source.search("Ubuntu",1);System.out.println("LIVE "+source.id()+" count="+rs.size()+" millis="+(System.currentTimeMillis()-start));if(!rs.isEmpty())System.out.println("LIVE_FIRST "+source.id()+" "+rs.get(0).key+" "+rs.get(0).title);}catch(ArchiveSource.PartialResults e){System.out.println("LIVE_PARTIAL "+source.id()+" count="+e.results.size()+" "+e.getMessage());}catch(Exception e){System.out.println("LIVE_ERROR "+source.id()+" "+e.getClass().getSimpleName()+": "+e.getMessage());}}
    }
    public static void main(String[] args)throws Exception {
        ok(SearchCore.relayUrl("http://10.0.2.2:8192/?url=", "https://a.example/x?q=1&p=2")
            .equals("http://10.0.2.2:8192/?url=https%3A%2F%2Fa.example%2Fx%3Fq%3D1%26p%3D2"),
            "body relay encodes the whole upstream URL as one parameter");
        SearchCore.setBodyRelay("");
        audit=Path.of(args[0]);test=Path.of(args[1]);
        if(args.length>2&&args[2].equals("--live")){live();return;}
        magnets();keywordScope();pages();archive();torrents();tokyoToshokan();readerState();System.out.println("ALL "+checks+" CHECKS PASSED");
    }
}

