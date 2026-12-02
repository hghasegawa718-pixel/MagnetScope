package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import org.json.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.jsoup.select.Elements;

/** Parses public, server-rendered CiLiGeGe search results. */
public final class CiLiGeGeSource implements SearchCore.Source {
    private static final String SIZE_LABEL="文件大小：";
    private static final String DATE_LABEL="时间：";
    interface Fetcher {byte[] get(String url)throws IOException;}
    private final Fetcher fetcher;
    public CiLiGeGeSource(){this(SearchCore::get);}
    CiLiGeGeSource(Fetcher fetcher){this.fetcher=fetcher;}
    public String id(){return "ciligege";}
    public String label(){return "CiLiGeGe";}
    public List<SearchCore.Result> search(String query,int page)throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String url="https://www.ciligege.com/search/"+SearchCore.enc(query.trim())+"/"+page;
        return parse(new String(fetcher.get(url),StandardCharsets.UTF_8),url);
    }
    private static final Pattern COUNT_PATTERN = Pattern.compile("^大约有\\s*(\\d+)\\s*个相关内容(?:,第\\s*\\d+\\s*页)?$");
    public static List<SearchCore.Result> parse(String body,String url)throws IOException {
        Document doc=Jsoup.parse(body,url);
        Element list=doc.selectFirst(".bt-list");
        Element total=list==null?null:list.selectFirst(".search-total");
        if(total==null)throw new IOException("CiLiGeGe 页面格式不可识别；可能是加载壳、验证页或站点变更");
        Matcher count=COUNT_PATTERN.matcher(total.text());
        if(!count.matches())throw new IOException("CiLiGeGe 缺少明确结果计数，不能判为空页");
        boolean zero=count.group(1).matches("0+");
        long parsedTotal;
        try { parsedTotal = Long.parseLong(count.group(1)); }
        catch (NumberFormatException e) { throw new IOException("CiLiGeGe 搜索结果总数无效", e); }
        Elements cards=list.select(".bt-card");
        List<SearchCore.Result> current=parseCurrent(doc,cards,parsedTotal);
        if(current!=null)return current;
        if(cards.isEmpty()){
            if(!zero)throw new IOException("CiLiGeGe 声称有结果但没有可识别条目");
            requireEmptyJson(doc);
            return Collections.emptyList();
        }
        if(zero)throw new IOException("CiLiGeGe 零计数与结果条目矛盾");
        LinkedHashMap<String,SearchCore.Result> result=new LinkedHashMap<>();
        for(Element card:cards){
            Element title=card.selectFirst("a.bt-title[href]");
            if(title==null||!title.attr("href").matches("/search/hash/[a-fA-F0-9]{40}")||title.text().trim().isEmpty())
                throw new IOException("CiLiGeGe 条目缺少已验证的标题或信息哈希路径");
            String hash=title.attr("href").substring("/search/hash/".length()).toLowerCase(Locale.ROOT);
            // Public detail component constructs magnet:?xt=urn:btih:${data.infoHash}.
            // Our live detail request was HTTP500: this is explicitly synthesized index metadata.
            String note="索引哈希（按站方公开格式生成磁链） · 未测元数据或做种状态";
            String metadata=card.select(".bt-card-body span").text();
            if(!metadata.isEmpty())note+=" · 站方字段 "+metadata;
            SearchCore.Result row=new SearchCore.Result(title.text(),"magnet:?xt=urn:btih:"+hash+"&dn="+SearchCore.enc(title.text()),title.absUrl("href"),"CiLiGeGe",note);
            for(Element field:card.select(".bt-card-body span")){
                String text=field.text();
                if(text.startsWith(SIZE_LABEL))row.sizeBytes=SearchCore.parseSize(text.substring(SIZE_LABEL.length()));
                if(text.startsWith(DATE_LABEL))row.dateMs=SearchCore.parseDateIso(text.substring(DATE_LABEL.length()));
            }
            SearchCore.Result previous=result.get(row.key);
            if(previous==null)result.put(row.key,row);else previous.merge(row);
        }
        return new ArrayList<>(result.values());
    }
    private static List<SearchCore.Result> parseCurrent(Document doc,Elements cards,long total)throws IOException {
        if(doc.selectFirst(".bt-list .filters")==null)return null;
        try {
            Element script=doc.getElementById("__NUXT_DATA__");
            if(script==null||!"application/json".equals(script.attr("type")))
                throw new IOException("CiLiGeGe 缺少公开结果 JSON");
            JSONArray pool=new JSONArray(script.data());
            JSONObject root=(JSONObject)unwrap(pool,0);
            if(!Boolean.TRUE.equals(field(pool,root,"serverRendered")))
                throw new IOException("CiLiGeGe 尚未完成服务端渲染");
            JSONObject data=(JSONObject)field(pool,root,"data");
            JSONObject page=null;
            Iterator<String> keys=data.keys();
            while(keys.hasNext()){
                Object value=field(pool,data,keys.next());
                if(value instanceof JSONObject&&((JSONObject)value).has("items")){
                    if(page!=null)throw new IOException("CiLiGeGe 结果数据不唯一");
                    page=(JSONObject)value;
                }
            }
            if(page==null||!(field(pool,page,"total") instanceof Number)
                    ||((Number)field(pool,page,"total")).longValue()!=total)
                throw new IOException("CiLiGeGe 页面与结果总数不一致");
            JSONArray items=(JSONArray)field(pool,page,"items");
            if(items.length()!=cards.size()||(total==0)!=(items.length()==0))
                throw new IOException("CiLiGeGe 页面与结果条目不一致");
            LinkedHashMap<String,SearchCore.Result> results=new LinkedHashMap<>();
            for(int i=0;i<items.length();i++){
                JSONObject item=(JSONObject)unwrap(pool,items.getInt(i));
                String hash=(String)field(pool,item,"hash");
                String name=(String)field(pool,item,"name");
                String magnet=(String)field(pool,item,"magnet");
                Element title=cards.get(i).selectFirst("a.bt-title[href]");
                String normName = name.replace('\u00a0', ' ').replaceAll("\\s+", " ").trim();
                String normTitle = title == null ? "" : title.text().replace('\u00a0', ' ').replaceAll("\\s+", " ").trim();
                if(!hash.matches("[a-fA-F0-9]{40}")||title==null||normName.isEmpty()
                        ||!title.attr("href").equals("/magnet/"+hash)||!normTitle.equals(normName))
                    throw new IOException("CiLiGeGe 标题与公开信息哈希不一致");
                SearchCore.Result row;
                try {
                    row = new SearchCore.Result(normName, magnet, title.absUrl("href"), "CiLiGeGe",
                            "站方公开磁链 · 未测元数据或做种状态");
                } catch (IllegalArgumentException bad) {
                    row = new SearchCore.Result(normName, "magnet:?xt=urn:btih:" + hash.toLowerCase(Locale.ROOT) + "&dn=" + SearchCore.enc(normName),
                            title.absUrl("href"), "CiLiGeGe", "站方公开磁链 · 未测元数据或做种状态");
                }
                if(!row.key.equals("urn:btih:"+hash.toLowerCase(Locale.ROOT)))
                    throw new IOException("CiLiGeGe 磁链与条目哈希不一致");
                Object bytes=field(pool,item,"size");
                if(bytes instanceof Integer||bytes instanceof Long)row.sizeBytes=Math.max(-1,((Number)bytes).longValue());
                Object added=field(pool,item,"addedAt");
                if(added instanceof String&&((String)added).matches("[0-9]{1,12}"))
                    row.dateMs=Long.parseLong((String)added)*1000L;
                SearchCore.Result previous=results.putIfAbsent(row.key,row);
                if(previous!=null)previous.merge(row);
            }
            return new ArrayList<>(results.values());
        }catch(IOException e){throw e;}
        catch(Exception e){throw new IOException("CiLiGeGe 公开结果 JSON 格式不可识别",e);}
    }
    private static void requireEmptyJson(Document doc)throws IOException {
        Element script=doc.getElementById("__NUXT_DATA__");
        if(script==null||!script.tagName().equals("script")||!script.attr("type").equals("application/json"))
            throw new IOException("CiLiGeGe 零结果缺少原始JSON佐证");
        String raw=script.data();
        if(raw.length()>65536)throw new IOException("CiLiGeGe 空页JSON格式超出已验证范围");
        try{
            JSONArray pool=new JSONArray(raw);
            JSONObject root=(JSONObject)unwrap(pool,0);
            if(root.has("error")||!Boolean.TRUE.equals(field(pool,root,"serverRendered")))throw new IOException("CiLiGeGe 返回服务错误或未完成渲染");
            JSONObject data=(JSONObject)field(pool,root,"data");
            JSONObject hashes=(JSONObject)field(pool,data,"hashList");
            Object total=field(pool,hashes,"total"),rows=field(pool,hashes,"rows"),code=field(pool,hashes,"code");
            if(!(total instanceof Number)||((Number)total).doubleValue()!=0d||!(rows instanceof JSONArray)||((JSONArray)rows).length()!=0
                    ||!(code instanceof Number)||((Number)code).doubleValue()!=200d)
                throw new IOException("CiLiGeGe 空页JSON未确认total0、rows为空和成功状态");
        }catch(IOException e){throw e;}
        catch(Exception e){throw new IOException("CiLiGeGe 空页JSON不可识别；不能当作无结果",e);}
    }
    private static Object field(JSONArray pool,JSONObject object,String key)throws Exception {
        Object ref=object.get(key);
        if(!(ref instanceof Number)||((Number)ref).doubleValue()!=((Number)ref).intValue())throw new IOException("CiLiGeGe JSON引用不是整数");
        return unwrap(pool,((Number)ref).intValue());
    }
    private static Object unwrap(JSONArray pool,int ref)throws Exception {
        for(int depth=0;depth<16;depth++){
            if(ref<0||ref>=pool.length())throw new IOException("CiLiGeGe JSON引用越界");
            Object value=pool.get(ref);
            if(value instanceof JSONArray){
                JSONArray wrapper=(JSONArray)value;
                if(wrapper.length()==2&&wrapper.opt(0) instanceof String
                        &&(wrapper.getString(0).equals("ShallowReactive")||wrapper.getString(0).equals("Reactive"))){
                    Object next=wrapper.get(1);
                    if(!(next instanceof Number)||((Number)next).doubleValue()!=((Number)next).intValue())throw new IOException("CiLiGeGe JSON包装引用无效");
                    ref=((Number)next).intValue();continue;
                }
            }
            return value;
        }
        throw new IOException("CiLiGeGe JSON引用循环或层级过深");
    }
}
