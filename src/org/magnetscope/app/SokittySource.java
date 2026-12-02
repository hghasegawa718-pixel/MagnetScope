package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** SoKitty: /search?word=base64url(q)&sort=time&p=1 publishes the BTIH in /bt/{hash} links. */
public final class SokittySource implements SearchCore.Source {
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    private static final String ORIGIN="https://w1.sokitty.me";
    private static final Pattern HASH=Pattern.compile("(?i)/bt/([a-f0-9]{40})");
    private static final Pattern SIZE=Pattern.compile("([0-9][0-9.,]*\\s*[KMGTPE]?B)",Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE=Pattern.compile("(\\d{4}-\\d{2}-\\d{2})");
    public SokittySource(){this(SearchCore::get);}
    SokittySource(Fetcher fetcher){this.fetcher=fetcher;}
    public String id(){return "sokitty";}
    public String label(){return "SoKitty";}
    public boolean supportsPagination(){return false;}

    static String searchUrl(String query){
        String token=B64.urlEncodeNoPad(query.trim().getBytes(StandardCharsets.UTF_8));
        return ORIGIN+"/search?word="+token+"&sort=time&p=1";
    }

    public List<SearchCore.Result> search(String query,int page)throws Exception {
        SearchCore.requirePage(page);
        if(page>1)return Collections.emptyList();
        if(query==null||query.trim().isEmpty())throw new IllegalArgumentException("搜索词不能为空");
        String url=searchUrl(query);
        return parse(new String(fetcher.get(url),StandardCharsets.UTF_8),url);
    }

    public static List<SearchCore.Result> parse(String body,String url)throws IOException {
        Document doc=Jsoup.parse(body,url);
        LinkedHashMap<String,SearchCore.Result> results=new LinkedHashMap<>();
        int malformed=0;
        for(Element panel:doc.select("div.panel.search-panel")){
            Element title=panel.selectFirst("a.list-title");
            if(title==null)continue;
            Matcher h=HASH.matcher(title.attr("href"));
            if(!h.find()){malformed++;continue;}
            String name=title.text().trim();
            if(name.isEmpty()){malformed++;continue;}
            String info=panel.selectFirst("div.panel-footer")==null?"":panel.selectFirst("div.panel-footer").text();
            Matcher sm=SIZE.matcher(info); String size=sm.find()?sm.group(1):"";
            Matcher dm=DATE.matcher(info); String date=dm.find()?dm.group(1):"";
            SearchCore.Result r=new SearchCore.Result(name,"magnet:?xt=urn:btih:"+h.group(1).toLowerCase(Locale.ROOT),
                title.absUrl("href").isEmpty()?ORIGIN+title.attr("href"):title.absUrl("href"),"SoKitty",
                "站点报告大小 "+(size.isEmpty()?"未知":size)+" · 收录 "+(date.isEmpty()?"未知":date)+"（非本机实测）");
            r.sizeBytes=SearchCore.parseSize(size);
            if(!date.isEmpty()){
                r.dateMs=SearchCore.parseDateIso(date);
            }
            for(Element li:panel.select("li.list-file")){
                Element span=li.selectFirst("span");
                if(span!=null){String fileName=span.text().trim();if(!fileName.isEmpty()){r.addFileName(fileName);}}
            }
            SearchCore.Result previous=results.get(r.key);
            if(previous==null)results.put(r.key,r);else previous.merge(r);
        }
        if(results.isEmpty()&&malformed>0)throw new IOException("SoKitty 结果条目缺少 BTIH；格式可能已变更");
        return new ArrayList<>(results.values());
    }
}

