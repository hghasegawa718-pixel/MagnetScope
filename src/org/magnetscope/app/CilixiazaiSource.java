package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** 磁力下载 (cilixiazai9.xyz): zSky-style search pages publish magnets in .ssbox rows. */
public final class CilixiazaiSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("熱度\\s*:\\s*(\\d+)");
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    private static final String ORIGIN="https://cilixiazai9.xyz";
    private static final String LABEL="磁力下载（cilixiazai）";
    private static final Pattern HASH=Pattern.compile("(?i)urn:btih:([a-f0-9]{40})");
    private static final Pattern SIZE=Pattern.compile("([0-9][0-9.,]*\\s*(?:[KMGTPE]i?B|B))(?![a-zA-Z0-9])",Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE=Pattern.compile("(\\d{4}-\\d{2}-\\d{2})");
    public CilixiazaiSource(){this(SearchCore::get);}
    CilixiazaiSource(Fetcher fetcher){this.fetcher=fetcher;}
    public String id(){return "cilixiazai";}
    public String label(){return LABEL;}
    public boolean supportsPagination(){return true;}

    static String searchUrl(String query,int page){
        String safe = SearchCore.encPathSegment(query.trim()).replace("-", "%2D");
        return ORIGIN+"/search/"+safe+"-0-0-"+page+".html";
    }

    public List<SearchCore.Result> search(String query,int page)throws Exception {
        SearchCore.requirePage(page);
        if(query==null||query.trim().isEmpty())throw new IllegalArgumentException("搜索词不能为空");
        String url=searchUrl(query,page);
        return parse(new String(fetcher.get(url),StandardCharsets.UTF_8),url);
    }

    static List<SearchCore.Result> parse(String body,String requestUrl)throws IOException {
        Document doc=Jsoup.parse(body,requestUrl);
        if(body.contains("Just a moment")||doc.select("div.ssbox").isEmpty())throw new IOException("磁力下载 页面没有可识别结果");
        LinkedHashMap<String,SearchCore.Result> rows=new LinkedHashMap<>();
        for(Element box:doc.select("div.ssbox")){
            Element title=box.selectFirst("div.title h3 a[href]");
            Element mag=box.selectFirst("div.sbar a[href^=magnet:]");
            if(title==null||mag==null)continue;
            Matcher h=HASH.matcher(mag.attr("href"));
            if(!h.find())continue;
            String name=title.text().trim();
            if(name.isEmpty())continue;
            String magnet=mag.attr("href").replace("&amp;","&");
            String itemPage = title.absUrl("href").isEmpty()?requestUrl:title.absUrl("href");
            SearchCore.Result r;
            try {
                r=new SearchCore.Result(name,magnet,itemPage,LABEL,"BTIH 与文件列表来自站点搜索页 · 未测做种状态");
            } catch (IllegalArgumentException bad) {
                r=new SearchCore.Result(name,"magnet:?xt=urn:btih:"+h.group(1).toLowerCase(Locale.ROOT)+"&dn="+SearchCore.enc(name),itemPage,LABEL,"BTIH 与文件列表来自站点搜索页 · 未测做种状态");
            }
            String sbar=box.selectFirst("div.sbar")==null?"":box.selectFirst("div.sbar").text();
            Matcher size=SIZE.matcher(sbar);if(size.find())r.sizeBytes=SearchCore.parseSize(size.group(1));
            Matcher date=DATE.matcher(sbar);if(date.find())r.dateMs=SearchCore.parseDateIso(date.group(1));
            Matcher seeds=PAT_HOISTED_1.matcher(sbar);if(seeds.find())r.seeders=SearchCore.parseInt(seeds.group(1));
            for(Element li:box.select("div.slist li")){
                String file=li.text().trim();
                long fBytes=-1L;
                Matcher fs=SIZE.matcher(file);
                if(fs.find()){
                    fBytes=SearchCore.parseSize(fs.group(1));
                    file=file.substring(0,fs.start()).trim();
                }
                if(!file.isEmpty()){r.addFileName(file,fBytes);}
            }
            SearchCore.Result previous=rows.putIfAbsent(r.key,r);
            if(previous!=null)previous.merge(r);
        }
        if(rows.isEmpty())throw new IOException("磁力下载 页面没有可用真实 BTIH");
        return new ArrayList<>(rows.values());
    }
}
