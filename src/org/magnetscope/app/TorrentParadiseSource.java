package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/** TorrentParadise: /data.php?page=N&q= rows link to /single.php?d= details carrying publisher magnets. */
public final class TorrentParadiseSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("/single\\.php\\?d=(\\d+)");
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    private static final String ORIGIN="https://torrentparadise.la";
    private static final String LABEL="TorrentParadise";
    private static final int LIMIT=24;
    private static final Pattern HASH=Pattern.compile("(?i)urn:btih:([a-f0-9]{40})");
    private static final Pattern SIZE=Pattern.compile("([0-9][0-9.,]*\\s*[KMGTPE]?B)",Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE=Pattern.compile("(\\d{4}-\\d{2}-\\d{2})");
    public TorrentParadiseSource(){this(SearchCore::get);}
    TorrentParadiseSource(Fetcher fetcher){this.fetcher=fetcher;}
    public String id(){return "torrentparadise";}
    public String label(){return LABEL;}
    public boolean supportsPagination(){return true;}

    static String searchUrl(String query,int page){return ORIGIN+"/data.php?page="+page+"&q="+SearchCore.enc(query.trim());}
    static String detailUrl(String id){return ORIGIN+"/single.php?d="+id;}
    private String get(String url)throws IOException{return new String(fetcher.get(url),StandardCharsets.UTF_8);}

    public List<SearchCore.Result> search(String query,int page)throws Exception {
        SearchCore.requirePage(page);
        if(query==null||query.trim().isEmpty())throw new IllegalArgumentException("搜索词不能为空");
        String url=searchUrl(query,page);
        List<Ref> refs=parseRows(get(url),url);
        if(refs.isEmpty())throw new IOException("TorrentParadise 本页没有可解析条目");
        int count=Math.min(refs.size(),LIMIT);
        List<ParallelFetch.Attempt<SearchCore.Result>> details=ParallelFetch.map(count,8,index->{
            SearchCore.Result r=parseDetail(get(detailUrl(refs.get(index).id)),refs.get(index));
            if(r==null)throw new IOException("TorrentParadise 详情页没有可用磁链");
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
        if(rows.isEmpty())throw new IOException("TorrentParadise 详情页没有可用真实 BTIH");
        return new ArrayList<>(rows.values());
    }

    static List<Ref> parseRows(String html,String requestUrl){
        Document doc=Jsoup.parseBodyFragment("<table>"+html+"</table>",requestUrl);
        List<Ref> out=new ArrayList<>();
        for(Element a:doc.select("a[href]")){
            Matcher id=PAT_HOISTED_1.matcher(a.attr("href"));
            if(!id.find())continue;
            String title=a.attr("title").isEmpty()?a.text().trim():a.attr("title").trim();
            if(title.isEmpty())continue;
            Ref ref=new Ref(id.group(1),title,a.absUrl("href").isEmpty()?detailUrl(id.group(1)):a.absUrl("href"));
            Element row=a.closest("tr");
            if(row!=null){
                Elements cells=row.select("td");
                if(cells.size()>=4){
                    Matcher size=SIZE.matcher(cells.get(2).text());
                    if(size.find()){ref.sizeText=size.group(1);ref.size=SearchCore.parseSize(ref.sizeText);}
                    Matcher date=DATE.matcher(cells.get(3).text());
                    if(date.find())ref.date=SearchCore.parseDateIso(date.group(1));
                    if(cells.size()>=5)ref.seeders=cells.get(4).text().trim();
                    if(cells.size()>=6)ref.leechers=cells.get(5).text().trim();
                }
            }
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
        magnet=safeMagnet(magnet);
        Matcher h=HASH.matcher(magnet);
        if(!h.find())return null;
        String note = "站点报告大小 "+(ref.sizeText.isEmpty()?"未知":ref.sizeText)+" · 做种 "+(ref.seeders.isEmpty()?"未知":ref.seeders)+"（非本机实测）";
        SearchCore.Result r;
        try {
            r=new SearchCore.Result(ref.title,magnet,ref.detail,LABEL,note);
        } catch (IllegalArgumentException bad) {
            r=new SearchCore.Result(ref.title,"magnet:?xt=urn:btih:"+h.group(1).toLowerCase(Locale.ROOT)+"&dn="+SearchCore.enc(ref.title),ref.detail,LABEL,note);
        }
        r.sizeBytes=ref.size;r.dateMs=ref.date;
        int seeds=SearchCore.parseInt(ref.seeders);
        if(seeds>=0)r.seeders=seeds;
        return r;
    }

    /** The publisher occasionally emits truncated percent escapes in tracker parameters; drop only those parameters. */
    static String safeMagnet(String magnet){
        String[] parts=magnet.split("&");
        StringBuilder out=new StringBuilder();
        for(String part:parts){
            int eq=part.indexOf('=');
            if(eq<0)continue;
            try{SearchCore.decode(part.substring(eq+1));}
            catch(IllegalArgumentException bad){continue;}
            if(out.length()>0)out.append('&');
            out.append(part);
        }
        return out.toString();
    }
    static final class Ref {
        final String id,title,detail;
        String seeders="",leechers="",sizeText="";
        long size=-1,date=-1;
        Ref(String id,String title,String detail){this.id=id;this.title=title;this.detail=detail;}
    }
}




