package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** ØMagnet 0cili.org: search rows link to detail pages carrying publisher magnet links. */
public final class OciliSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})");
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    private static final String ORIGIN="https://0cili.org";
    private static final String LABEL="ØMagnet（0cili）";
    private static final int LIMIT=24;
    private static final Pattern HASH=Pattern.compile("(?i)urn:btih:([a-f0-9]{40})");
    private static final Pattern SIZE=Pattern.compile("([0-9][0-9.,]*\\s*[KMGTPE]?B)",Pattern.CASE_INSENSITIVE);
    public OciliSource(){this(SearchCore::get);}
    OciliSource(Fetcher fetcher){this.fetcher=fetcher;}
    public String id(){return "ocili";}
    public String label(){return LABEL;}
    public boolean supportsPagination(){return false;}

    static String searchUrl(String query){return ORIGIN+"/search?q="+SearchCore.enc(query.trim());}
    private String get(String url)throws IOException{return new String(fetcher.get(url),StandardCharsets.UTF_8);}

    public List<SearchCore.Result> search(String query,int page)throws Exception {
        SearchCore.requirePage(page);
        if(page>1)return Collections.emptyList();
        if(query==null||query.trim().isEmpty())throw new IllegalArgumentException("搜索词不能为空");
        String url=searchUrl(query);
        List<Ref> refs=parseSearch(get(url),url);
        if(refs.isEmpty())throw new IOException("ØMagnet 搜索页没有可解析条目");
        int count=Math.min(refs.size(),LIMIT);
        List<ParallelFetch.Attempt<SearchCore.Result>> details=ParallelFetch.map(count,8,index->{
            SearchCore.Result r=parseDetail(get(refs.get(index).detail),refs.get(index));
            if(r==null)throw new IOException("ØMagnet 详情页没有可用磁链");
            return r;
        });
        LinkedHashMap<String,SearchCore.Result> rows=new LinkedHashMap<>();
        for(int i=0;i<count;i++){
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("已取消");
            ParallelFetch.Attempt<SearchCore.Result> attempt=details.get(i);
            if(attempt==null||attempt.value==null)continue;
            SearchCore.Result r=attempt.value;
            SearchCore.Result previous=rows.putIfAbsent(r.key,r);
            if(previous!=null)previous.merge(r);
        }
        if(rows.isEmpty())throw new IOException("ØMagnet 详情页没有可用真实 BTIH");
        return new ArrayList<>(rows.values());
    }

    static List<Ref> parseSearch(String html,String requestUrl){
        Document doc=Jsoup.parse(html,requestUrl);
        List<Ref> out=new ArrayList<>();
        for(Element row:doc.select("table.file-list tr")){
            Element link=row.selectFirst("td.result-title a[href]");
            if(link==null)continue;
            String title=link.text().trim();
            String href=link.attr("href");
            if(title.isEmpty()||href.isEmpty())continue;
            Ref ref=new Ref(title,link.absUrl("href").isEmpty()?ORIGIN+href:link.absUrl("href"));
            Element meta=row.selectFirst("td.result-meta");
            String info=meta==null?"":meta.text();
            Matcher size=SIZE.matcher(info);
            if(size.find())ref.size=SearchCore.parseSize(size.group(1));
            Matcher date=PAT_HOISTED_1.matcher(info);
            if(date.find())ref.date=SearchCore.parseDateIso(date.group(1));
            out.add(ref);
        }
        return out;
    }

    static SearchCore.Result parseDetail(String html,Ref ref){
        Document doc=Jsoup.parse(html);
        String magnet=null;
        for(Element a:doc.select("a[href^=magnet:]")){
            Matcher m=HASH.matcher(a.attr("href"));
            if(m.find()){magnet=a.attr("href").replace("&amp;","&");break;}
        }
        if(magnet==null||ref.title.isEmpty())return null;
        Matcher h=HASH.matcher(magnet);
        if(!h.find())return null;
        SearchCore.Result r;
        try {
            r=new SearchCore.Result(ref.title,magnet,ref.detail,LABEL,"站点提供官方磁链 · 未测做种状态");
        } catch (IllegalArgumentException bad) {
            r=new SearchCore.Result(ref.title,"magnet:?xt=urn:btih:"+h.group(1).toLowerCase(Locale.ROOT)+"&dn="+SearchCore.enc(ref.title),ref.detail,LABEL,"站点提供官方磁链 · 未测做种状态");
        }
        r.sizeBytes=ref.size;r.dateMs=ref.date;
        return r;
    }

    static final class Ref {
        final String title,detail;
        long size=-1,date=-1;
        Ref(String title,String detail){this.title=title;this.detail=detail;}
    }
}
