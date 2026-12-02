package org.magnetscope.app;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.jsoup.select.Elements;

/** A public aggregation entry point; upstream labels are site claims, not independent-index proof. */
public final class BtGoogleSource implements SearchCore.Source {
    private static final String ORIGIN="https://btgoogle.com";
    private static final String SEARCH_ROUTE="/partials/search/results?q=";
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    public BtGoogleSource(){this(SearchCore::get);}
    public BtGoogleSource(Fetcher fetcher){this.fetcher=fetcher;}
    public String id(){return "btgoogle";}
    public String label(){return "BTGoogle（聚合）";}
    public static final class PendingResults extends IOException {
        PendingResults(){super("BTGoogle 上游仍在生成结果，请稍后重试（不是空结果）");}
    }
    public List<SearchCore.Result> search(String query,int page)throws Exception {
        SearchCore.requirePage(page);
        String tail="&sort=relevance&page="+page;
        String route=SEARCH_ROUTE+SearchCore.enc(query)+tail;
        String url=ORIGIN+route;
        Document response=Jsoup.parse(new String(fetcher.get(url),StandardCharsets.UTF_8),url);
        for(int pollStep=1;pollStep<=3;pollStep++){
            try{return parse(response);}
            catch(PendingResults pending){
                Element poll=response.selectFirst("#resultsList .empty[hx-get][hx-trigger='load delay:2s']");
                String next=route+"&poll="+pollStep;
                if(poll==null||!matchesFirstPoll(poll.attr("hx-get"),query,tail+"&poll="+pollStep))throw pending;
                // Allow bounded follow-ups matching the page's own 2s hx-trigger delay while other sources run independently.
                Thread.sleep(2000);
                String nextUrl=ORIGIN+next;
                response=Jsoup.parse(new String(fetcher.get(nextUrl),StandardCharsets.UTF_8),nextUrl);
            }
        }
        return parse(response);
    }

    private static boolean matchesFirstPoll(String offered,String query,String suffix)throws IOException {
        if(!offered.startsWith(SEARCH_ROUTE)||!offered.endsWith(suffix))return false;
        String encoded=offered.substring(SEARCH_ROUTE.length(),offered.length()-suffix.length());
        if(encoded.indexOf('&')>=0||encoded.indexOf('#')>=0)return false;
        try{return URLDecoder.decode(encoded,"UTF-8").equals(query);}
        catch(IllegalArgumentException e){return false;}
    }

    public static List<SearchCore.Result> parse(String body,String url)throws IOException {
        return parse(Jsoup.parse(body,url));
    }

    private static List<SearchCore.Result> parse(Document doc)throws IOException {
        Element list=doc.getElementById("resultsList"),heading=doc.selectFirst(".bar h2.cnt");
        if(list==null||heading==null||!heading.text().matches("(?s)(Found \\d+ results for .+|No results for .+)"))
            throw new IOException("BTGoogle 页面格式不可识别；可能是验证页或站点变更");
        // A zero-result heading may describe a crawler that is still active.
        if(list.selectFirst(".empty[hx-get], .spin[role=status]")!=null)throw new PendingResults();
        Elements rows=list.select("div.row");
        LinkedHashMap<String,SearchCore.Result> results=new LinkedHashMap<>();
        for(Element row:rows){
            Element title=row.selectFirst("a.rname[href]"),button=row.selectFirst("button[data-magnet]");
            if(title==null||button==null||!title.attr("href").matches("(?i)/info/[a-f0-9]{40}|/info/[a-z2-7]{32}"))
                throw new IOException("BTGoogle 条目缺少已验证的标题或磁链字段");
            try{
                Elements upstream=row.select("span.src");
                Element size=row.selectFirst("span.size"),seed=row.selectFirst("span.seed");
                String note="站方来源 "+(upstream.isEmpty()?"未提供":upstream.first().text())
                    +" · 站方大小字段 "+(size==null?"未知":size.text())+"（含义未核验）"
                    +" · 站方做种 "+(seed==null?"未知":seed.text())+"（非本机实测）";
                SearchCore.Result result=new SearchCore.Result(title.text(),button.attr("data-magnet"),title.absUrl("href"),"BTGoogle（聚合）",note);
                result.seeders=SearchCore.parseInt(seed==null?null:seed.text());
                String detailHash=SearchCore.hash(title.attr("href").substring(6));
                if(!result.key.equals("urn:btih:"+detailHash))throw new IOException("BTGoogle 详情哈希与磁链不一致");
                SearchCore.Result previous=results.get(result.key);
                if(previous==null)results.put(result.key,result);
                else{previous.merge(result);if(!previous.note.equals(result.note))previous.note+="；"+result.note;}
            }catch(IllegalArgumentException e){throw new IOException("BTGoogle 返回了无效或冲突的磁链",e);}
        }
        if(rows.isEmpty()){
            Element empty=list.selectFirst(".empty h2");
            if(empty==null||!empty.text().startsWith("No results for "))
                throw new IOException("BTGoogle 缺少明确空结果标记，不能判为空页");
        }
        return new ArrayList<>(results.values());
    }
}
