package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;
import org.jsoup.parser.Parser;

/** LibreY's public JSON API; t=3 is torrent search and p is the zero-based page offset. */
public final class LibreySource implements SearchCore.Source {
    interface Fetcher { byte[] get(String url) throws IOException; }
    private static final String ORIGIN = "https://librey.private.coffee";
    private final Fetcher fetcher;
    public LibreySource(){this(SearchCore::get);}
    LibreySource(Fetcher fetcher){this.fetcher=fetcher;}
    public String id(){return "librey";}
    public String label(){return "LibreY";}
    @Override public boolean supportsPagination(){return false;}
    public List<SearchCore.Result> search(String query,int page)throws Exception {
        SearchCore.requirePage(page);
        if(page>1)return new ArrayList<>();
        if(query==null||query.trim().isEmpty())throw new IllegalArgumentException("搜索词不能为空");
        String url=searchUrl(query.trim());
        String body=new String(fetcher.get(url),StandardCharsets.UTF_8);
        return parse(body,url);
    }
    static String searchUrl(String query){
        return ORIGIN+"/api.php?q="+SearchCore.enc(query)+"&p=0&t=3";
    }
    public static List<SearchCore.Result> parse(String body,String url)throws IOException {
        if(body==null||body.trim().isEmpty())throw new IOException("LibreY 响应为空");
        Object parsed;
        try{parsed=new JSONTokener(body).nextValue();}catch(JSONException e){throw new IOException("LibreY 不是 JSON 响应；可能被验证页替换");}
        if(parsed instanceof JSONObject){
            JSONObject error=((JSONObject)parsed).optJSONObject("error");
            String message=error==null?"LibreY 返回对象而非结果数组":error.optString("message","站点报告错误");
            throw new IOException("LibreY："+message);
        }
        if(!(parsed instanceof JSONArray))throw new IOException("LibreY 响应格式不可识别");
        JSONArray rows=(JSONArray)parsed;
        LinkedHashMap<String,SearchCore.Result> results=new LinkedHashMap<>();
        int unsupported=0;
        for(int i=0;i<rows.length();i++){
            JSONObject item=rows.optJSONObject(i);
            if(item==null){unsupported++;continue;}
            String magnet=Parser.unescapeEntities(item.optString("magnet",""),false);
            String title=item.optString("name","").trim();
            if(title.isEmpty())title=Parser.unescapeEntities(item.optString("title",""),false).trim();
            if(!magnet.startsWith("magnet:?xt=urn:btih:")){unsupported++;continue;}
            try{
                String size=item.optString("size","").trim();
                String seeders=item.optString("seeders","").trim();
                String leechers=item.optString("leechers","").trim();
                String upstream=item.optString("source","").trim();
                String note="站点报告大小 "+(size.isEmpty()?"未知":size)
                    +" · 做种 "+(seeders.isEmpty()?"未知":seeders)
                    +" · 下载 "+(leechers.isEmpty()?"未知":leechers)+"（非本机实测）";
                if(!upstream.isEmpty())note+=" · 上游 "+upstream;
                SearchCore.Result r=new SearchCore.Result(title,magnet,url,"LibreY",note);
                r.sizeBytes=SearchCore.parseSize(size);
                r.seeders=SearchCore.parseInt(seeders);
                SearchCore.Result old=results.get(r.key);
                if(old==null)results.put(r.key,r);else old.merge(r);
            }catch(IllegalArgumentException e){unsupported++;}
        }
        if(results.isEmpty()&&unsupported>0)throw new IOException("LibreY 条目缺少有效磁链；格式可能已变更");
        return new ArrayList<>(results.values());
    }
}
