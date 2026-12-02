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
        String url=searchUrl(query.trim(),page);
        return parse(new String(fetcher.get(url),StandardCharsets.UTF_8),url);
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
