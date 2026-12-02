package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** btmovi publishing mirror eclso.fun: search rows carry the BTIH in /cili/{hash}.html. */
public final class EclsoSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("下载热度\\s*[:：]\\s*(\\d+)");
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    private static final String ORIGIN="http://eclso.fun";
    private static final String LABEL="btmovi（eclso）";
    private static final Pattern HASH=Pattern.compile("(?i)/cili/([a-f0-9]{40})\\.html");
    private static final Pattern SIZE=Pattern.compile("([0-9][0-9.,]*\\s*[KMGTPE]?B)",Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE=Pattern.compile("(\\d{4}-\\d{2}-\\d{2})");
    public EclsoSource(){this(SearchCore::get);}
    EclsoSource(Fetcher fetcher){this.fetcher=fetcher;}
    public String id(){return "btmovi_eclso";}
    public String label(){return LABEL;}
    public boolean supportsPagination(){return true;}

    static String searchUrl(String query,int page){
        String q=SearchCore.enc(query.trim());
        return ORIGIN+"/soso/"+q+(page>1?"_rel_"+page:"")+".html";
    }

    public List<SearchCore.Result> search(String query,int page)throws Exception {
        SearchCore.requirePage(page);
        if(query==null||query.trim().isEmpty())throw new IllegalArgumentException("搜索词不能为空");
        String url=searchUrl(query,page);
        return parse(new String(fetcher.get(url),StandardCharsets.UTF_8),url);
    }

    static List<SearchCore.Result> parse(String body,String requestUrl)throws IOException {
        Document doc=Jsoup.parse(body,requestUrl);
        LinkedHashMap<String,SearchCore.Result> rows=new LinkedHashMap<>();
        for(Element item:doc.select("div.search-item")){
            Element link=item.selectFirst("div.item-title h3 a[href]");
            if(link==null)continue;
            Matcher h=HASH.matcher(link.absUrl("href").isEmpty()?link.attr("href"):link.absUrl("href"));
            if(!h.find())continue;
            String title=link.text().trim();
            if(title.isEmpty())continue;
            String magnet="magnet:?xt=urn:btih:"+h.group(1).toLowerCase(Locale.ROOT)+"&dn="+SearchCore.enc(title);
            SearchCore.Result r=new SearchCore.Result(title,magnet,
                link.absUrl("href").isEmpty()?ORIGIN+link.attr("href"):link.absUrl("href"),LABEL,
                "BTIH 来自站点列表，大小与日期来自同一行 · 未测做种状态");
            String info=item.selectFirst("div.item-bar")==null?"":item.selectFirst("div.item-bar").text();
            Matcher size=SIZE.matcher(info);if(size.find())r.sizeBytes=SearchCore.parseSize(size.group(1));
            Matcher date=DATE.matcher(info);if(date.find())r.dateMs=SearchCore.parseDateIso(date.group(1));
            Matcher seeds=PAT_HOISTED_1.matcher(info);if(seeds.find())r.seeders=SearchCore.parseInt(seeds.group(1));
            Element files=item.selectFirst("div.item-list");
            if(files!=null)for(String fileName:files.text().split(";")){
                String clean=fileName.trim();
                if(!clean.isEmpty()){r.addFileName(clean);}
            }
            SearchCore.Result previous=rows.putIfAbsent(r.key,r);
            if(previous!=null)previous.merge(r);
        }
        if(rows.isEmpty())throw new IOException("btmovi（eclso）没有可用真实 BTIH");
        return new ArrayList<>(rows.values());
    }
}
