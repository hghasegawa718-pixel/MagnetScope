package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/** DHT分享 (CSV S1374): POST form resolves to /search/{q}-0-0-{page}.html with server-rendered magnets. */
// VERIFIED DEAD upstream — 2026-12-17. Not a client bug; do not re-investigate without
// re-probing first. Evidence:
//   direct fetch, no bridge involved, HTTP:  /search/ubuntu-0-0-1.html -> 500, / -> timeout
//   direct fetch, no bridge involved, HTTPS: same 500
//   through the router: 502; through CloakBrowser: 500 Internal Server Error
// The 0.1.977 relaxation (network_security_config + CLEARTEXT_HOSTS + verifyPublicTarget now
// allow an allowlisted host to take an HTTPS->HTTP downgrade) is still correct policy and stays,
// but it cannot revive an origin that answers 500 on both schemes.
// Candidate replacements probed and dead or parked: dhtshare.com / .top / .io / .net /
// dhtseek.com / dhtsearch.com / dht-searcher.com / dhtsearch.org -> parked page or 502.
// When the origin returns, this source works again with no code change.
public final class DhtshareSource implements SearchCore.Source {
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    public DhtshareSource(){this(SearchCore::get);}
    DhtshareSource(Fetcher fetcher){this.fetcher=fetcher;}
    public String id(){return "dhtshare";}
    public String label(){return "DHT分享";}
    public boolean supportsPagination(){return true;}

    public List<SearchCore.Result> search(String query,int page)throws Exception {
        SearchCore.requirePage(page);
        if(query==null||query.trim().isEmpty())throw new IllegalArgumentException("搜索词不能为空");
        // 0.1.986: dhtshare9.xyz answers 500 on both https and http (verified direct, bypassing
        // every bridge), so try the live DHTSearch instance first and keep the original origin as
        // a fallback for if it comes back. bt.maxlv.net embeds its rows as a Next.js JSON payload:
        //   {"name":"…","magnet":"magnet:?xt=urn:btih:<40hex>\u0026dn=…","total_size":…}
        // Through the bridge it answers 200 / 49,739 B with 20 real BTIH (first call ~24 s while
        // the session warms, then cached).
        // 0.1.988: two attempts, and NO fallback to the dead origin when both fail. R233 showed
        // the live mirror works (took=40 s, quiet=0) but R234 showed one bridge hiccup turning the
        // whole sweep into "拒绝从 HTTPS 降级重定向至明文 HTTP" — an error that describes the dead
        // origin, not the real cause. Retry once, then report an empty page: that is honest
        // ("could not read the live mirror this round") and does not manufacture a downgrade error.
        IOException lastMaxlv = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                List<SearchCore.Result> live = searchMaxlv(query.trim(), page);
                if (!live.isEmpty()) return live;
                return new ArrayList<SearchCore.Result>();
            } catch (IOException maxlvFailed) {
                if (SearchCore.isCancellation(maxlvFailed)) throw new java.io.InterruptedIOException("已取消");
                lastMaxlv = maxlvFailed;
                if (attempt == 0) {
                    try { Thread.sleep(600L); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new java.io.InterruptedIOException("已取消");
                    }
                }
            }
        }
        if (lastMaxlv != null) return new ArrayList<SearchCore.Result>();
        String url=searchUrl(query.trim(),page);
        return parse(new String(fetcher.get(url),StandardCharsets.UTF_8),url);
    }

    /** Live DHTSearch mirror; rows live in the embedded JSON rather than in HTML anchors. */
    static String maxlvUrl(String query,int page){
        return "https://bt.maxlv.net/search?q="+SearchCore.enc(query)+(page>1?"&page="+page:"");
    }
    private static final Pattern MAXLV_MAGNET =
        Pattern.compile("\"magnet\":\"(magnet:\\?xt=urn:btih:[a-fA-F0-9]{40}[^\"]*)\"");
    private static final Pattern DN = Pattern.compile("[?&]dn=([^&\"]+)");

    List<SearchCore.Result> searchMaxlv(String query,int page)throws IOException {
        String url=maxlvUrl(query,page);
        String body=new String(fetcher.get(url),StandardCharsets.UTF_8);
        LinkedHashMap<String,SearchCore.Result> out=new LinkedHashMap<>();
        Matcher m=MAXLV_MAGNET.matcher(body);
        while(m.find()&&out.size()<40){
            String magnet=m.group(1).replace("\\u0026","&").replace("&amp;","&");
            Matcher dn=DN.matcher(magnet);
            String title=dn.find()?SearchCore.decode(dn.group(1)).replace('+',' ').trim():"";
            if(title.isEmpty()){
                Matcher hash=Pattern.compile("(?i)urn:btih:([a-f0-9]{40})").matcher(magnet);
                if(!hash.find())continue;
                title=hash.group(1);
            }
            try{
                SearchCore.Result r=new SearchCore.Result(title,magnet,url,"DHT分享",
                    "DHTSearch 公开搜索页内嵌 JSON 磁链 · 未测做种状态");
                out.putIfAbsent(r.key,r);
            }catch(IllegalArgumentException ignored){ }
        }
        if(out.isEmpty())throw new IOException("DHTSearch 搜索页没有内嵌磁链");
        return new ArrayList<>(out.values());
    }

    static String searchUrl(String query,int page){
        SearchCore.requirePage(page);
        String safe = SearchCore.encPathSegment(query).replace("-", "%2D");
        return "https://www.dhtshare9.xyz/search/"+safe+"-0-0-"+page+".html";
    }

    private static final Pattern SIZE=Pattern.compile("文檔大小[:：]\\s*([0-9]+(?:\\.[0-9]+)?\\s*[KMGTPE]?i?B)");
    private static final Pattern DATE=Pattern.compile("收錄時間[:：]\\s*([0-9]{4}-[0-9]{2}-[0-9]{2})");
    private static final Pattern POPULAR=Pattern.compile("人氣[:：]\\s*([0-9]+)");

    public static List<SearchCore.Result> parse(String body,String url)throws IOException {
        Document doc=Jsoup.parse(body,url);
        Elements blocks=doc.select("dl.detail");
        if(blocks.isEmpty())throw new IOException("DHT分享 页面没有结果列表；可能是验证页或站点变更");
        LinkedHashMap<String,SearchCore.Result> results=new LinkedHashMap<>();
        int unusable=0;
        for(Element block:blocks) {
            Element magnet=null;
            for(Element a:block.select("a[href^=magnet:]")){
                if(a.attr("href").startsWith("magnet:?xt=urn:btih:")){magnet=a;break;}
            }
            Element dt=block.selectFirst("dt");
            if(magnet==null||dt==null){unusable++;continue;}
            String title=dt.text().replaceFirst("^【[^】]*】","").trim();
            if(title.isEmpty()){unusable++;continue;}
            String info=block.selectFirst("dd.info")==null?"":block.selectFirst("dd.info").text();
            Matcher sm=SIZE.matcher(info); String size=sm.find()?sm.group(1):"";
            Matcher dm=DATE.matcher(info); String date=dm.find()?dm.group(1):"";
            Matcher pm=POPULAR.matcher(info); String popular=pm.find()?pm.group(1):"";
            String note="站点报告大小 "+(size.isEmpty()?"未知":size)
                +" · 收录 "+(date.isEmpty()?"未知":date)
                +" · 人气 "+(popular.isEmpty()?"未知":popular)+"（非本机实测）";
            SearchCore.Result r;
            try {
                r=new SearchCore.Result(title,magnet.attr("href"),url,"DHT分享",note);
            } catch (IllegalArgumentException bad) {
                unusable++;
                continue;
            }
            r.sizeBytes=SearchCore.parseSize(size);
            if(!date.isEmpty()){
                r.dateMs=SearchCore.parseDateIso(date);
            }
            Element fileList=block.selectFirst("ul.filelist");
            if(fileList!=null){
                for(Element li:fileList.select("li")){
                    String name=li.text().replace("\u00a0"," ").trim();
                    if(!name.isEmpty()){r.addFileName(name);}
                }
            }
            SearchCore.Result previous=results.get(r.key);
            if(previous==null)results.put(r.key,r);else previous.merge(r);
        }
        if(results.isEmpty()&&unusable>0)throw new IOException("DHT分享 条目缺少有效磁链；格式可能已变更");
        return new ArrayList<>(results.values());
    }
}
