package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.jsoup.select.Elements;

/** Public HTML contract observed 2026-11-04. Index metadata is not a download test. */
public final class FanhaolouSource implements SearchCore.Source {
    private static final Pattern PAT_HOISTED_1 = Pattern.compile("^搜索到\\s*(\\d+)\\s*个磁力链接，搜索.+用时[0-9.]+秒。$");
    private static final Pattern PAT_HOISTED_2 = Pattern.compile("^Found\\s+(\\d+)\\s+magnet links? for\\s+.+\\s+in\\s+[0-9.]+\\s+seconds?\\.$",Pattern.CASE_INSENSITIVE);
    private static final String ORIGIN="https://m.fanhaolou.com";
    interface Fetcher { byte[] get(String url) throws IOException; }
    interface HeaderFetcher { byte[] get(String url, java.util.Map<String,String> headers) throws IOException; }
    interface PageFetcher { byte[] get(String query, int page) throws IOException; }
    private static final String[] READERS = {"https://r.jinaai.cn/", "https://r.jina.ai/"};
    private final Fetcher fetcher;
    private final HeaderFetcher headerFetcher;
    private final PageFetcher pageFetcher;
    public FanhaolouSource(){this(SearchCore::get, SearchCore::readerGet);}
    FanhaolouSource(Fetcher fetcher){this(fetcher,null);}
    FanhaolouSource(Fetcher fetcher, HeaderFetcher headerFetcher){this(fetcher,headerFetcher,null);}
    private FanhaolouSource(Fetcher fetcher, HeaderFetcher headerFetcher, PageFetcher pageFetcher){this.fetcher=fetcher;this.headerFetcher=headerFetcher;this.pageFetcher=pageFetcher;}
    public static FanhaolouSource withBridge(String bridge){
        return new FanhaolouSource(SearchCore::get, SearchCore::readerGet,
            (query,page)->SolverBridge.getFanhaolouPage(bridge,query,page));
    }
    public String id(){return "fanhaolou";}
    public String label(){return "番号楼";}
    @Override public boolean supportsPagination() { return true; }
    @Override public boolean enabledByDefault() { return true; }

    static String queryUrl(String query,int page)throws IOException {
        SearchCore.requirePage(page);
        if(query==null||query.trim().isEmpty())throw new IllegalArgumentException("请输入搜索关键词");
        StringBuilder hex=new StringBuilder();
        // The captured normal form uses str2hex(utf16to8(value)). That legacy
        // encoder works on UTF-16 units, so supplementary characters use two
        // three-byte sequences rather than Java's four-byte UTF-8 encoding.
        for(int i=0;i<query.length();i++){
            char c=query.charAt(i);
            if(Character.isISOControl(c))throw new IllegalArgumentException("搜索关键词不能包含控制字符");
            if(Character.isHighSurrogate(c)){
                if(i+1==query.length()||!Character.isLowSurrogate(query.charAt(i+1)))
                    throw new IllegalArgumentException("搜索关键词包含不完整的Unicode字符");
            }else if(Character.isLowSurrogate(c)&&(i==0||!Character.isHighSurrogate(query.charAt(i-1))))
                throw new IllegalArgumentException("搜索关键词包含不完整的Unicode字符");
            if(c<=0x7f)hex.append(Integer.toHexString(c));
            else if(c<=0x7ff)hex.append(Integer.toHexString(0xc0|(c>>6))).append(Integer.toHexString(0x80|(c&63)));
            else hex.append(Integer.toHexString(0xe0|(c>>12))).append(Integer.toHexString(0x80|((c>>6)&63)))
                .append(Integer.toHexString(0x80|(c&63)));
        }
        return ORIGIN+"/search/"+hex+"-"+page+"-id-s.html";
    }
    public List<SearchCore.Result> search(String query,int page)throws Exception {
        String url=queryUrl(query,page);
        if(pageFetcher!=null){
            try {
                String bridged=new String(pageFetcher.get(query.trim(),page),StandardCharsets.UTF_8);
                if(!isChallenge(bridged))return parse(bridged,url);
                if(fetcher==null)throw new IOException("番号楼返回访问验证页");
            } catch (IOException bridgeErr) {
                if(SearchCore.isCancellation(bridgeErr))throw new java.io.InterruptedIOException("已取消");
                if(fetcher==null)throw bridgeErr;
            }
        }
        IOException directFailure=null;
        try {
            String body=new String(fetcher.get(url),StandardCharsets.UTF_8);
            if(!isChallenge(body))return parse(body,url);
            directFailure=new IOException("番号楼返回访问验证页");
        } catch(IOException failure) {
            if(SearchCore.isCancellation(failure)){
                if(failure instanceof java.io.InterruptedIOException)throw (java.io.InterruptedIOException)failure;
                throw new java.io.InterruptedIOException("已取消");
            }
            directFailure=failure;
        }
        if(headerFetcher!=null){
            java.util.Map<String,String> headers=new java.util.LinkedHashMap<>();
            headers.put("X-Return-Format","html");
            headers.put("X-Respond-With","html");
            headers.put("X-No-Cache","true");
            headers.put("X-Cache-Tolerance","0");
            headers.put("X-Timeout","30");
            for(String reader:READERS){
                if(Thread.currentThread().isInterrupted()||SearchCore.isScopeCancelled())throw new java.io.InterruptedIOException("已取消");
                try {
                    String body=new String(headerFetcher.get(reader+url,headers),StandardCharsets.UTF_8);
                    if(!isChallenge(body))return parse(body,url);
                } catch(IOException ignored) {
                    if(SearchCore.isCancellation(ignored))throw new java.io.InterruptedIOException("已取消");
                }
            }
        }
        throw directFailure;
    }
    private static boolean isChallenge(String body){
        return body.contains("Just a moment...")||body.contains("cf-challenge");
    }
    public static List<SearchCore.Result> parse(String body,String url)throws IOException {
        // The observed response starts with a UTF-8 BOM. Strip the decoded marker
        // before parsing; otherwise the HTML parser can move head content into body.
        if(body.startsWith("\uFEFF"))body=body.substring(1);
        Document doc=Jsoup.parse(body,url);
        Elements lists=doc.select(".content .list-area");
        Element list=lists.size()==1?lists.first():null;
        Elements infos=list==null?new Elements():list.select("> .info");
        String pageTitle=doc.title();
        boolean knownTitle=pageTitle.endsWith(" - 番号楼")||pageTitle.endsWith(" - Fanhaolou");
        if(!knownTitle||infos.size()!=1)
            throw new IOException("番号楼返回格式不可识别（标题："+(pageTitle.length()>80?pageTitle.substring(0,80):pageTitle)+"，条目容器："+infos.size()+"）");
        Element info=infos.first();
        String infoText=info.text();
        Matcher count=PAT_HOISTED_1.matcher(infoText);
        Matcher english=PAT_HOISTED_2.matcher(infoText);
        String countText=count.matches()?count.group(1):(english.matches()?english.group(1):null);
        if(countText==null)throw new IOException("番号楼缺少明确结果计数，不能当作空页");
        boolean zero=countText.matches("0+");
        Elements cards=list.select("> dl.item");
        if(zero&&!cards.isEmpty()||!zero&&cards.isEmpty())
            throw new IOException("番号楼计数与结果条目矛盾");
        LinkedHashMap<String,SearchCore.Result> results=new LinkedHashMap<>();
        for(Element card:cards){
            Element title=card.selectFirst("> dt > a[href]");
            if(title==null||title.text().trim().isEmpty()||!title.attr("href").matches("/hash/[a-fA-F0-9]{40}\\.html"))
                throw new IOException("番号楼条目缺少已验证的标题或信息哈希");
            String hash=title.attr("href").substring(6,46).toLowerCase(Locale.ROOT);
            String note="索引哈希（按已核验详情格式生成磁链） · 未测元数据或做种状态 · 公开 HTML 搜索页";
            Element attr=card.selectFirst("dd.attr");
            if(attr!=null)note+=" · 站方字段 "+attr.text();
            // href is an observed root-relative hash path. Do not let an
            // untrusted <base> element change the result's detail origin.
            SearchCore.Result row=new SearchCore.Result(title.text(),"magnet:?xt=urn:btih:"+hash+"&dn="+SearchCore.enc(title.text()),ORIGIN+title.attr("href"),"番号楼",note);
            row.sizeBytes=SearchCore.parseSize(attr==null?null:attr.text());
            SearchCore.Result previous=results.get(row.key);
            if(previous==null)results.put(row.key,row);else previous.merge(row);
        }
        return new ArrayList<>(results.values());
    }
}
