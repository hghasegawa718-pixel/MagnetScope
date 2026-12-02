package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.jsoup.select.Elements;

/** Public HTML search contract observed on 2026-11-26: GET /search?q=&page= with server-rendered magnets. */
public final class BitcqSource implements SearchCore.Source {
    interface Fetcher { byte[] get(String url) throws IOException; }
    interface PageFetcher { byte[] get(String query, int page) throws IOException; }
    private final Fetcher fetcher;
    private final PageFetcher pageFetcher;
    public BitcqSource(){this(SearchCore::get);}
    BitcqSource(Fetcher fetcher){this(fetcher,null);}
    private BitcqSource(Fetcher fetcher,PageFetcher pageFetcher){this.fetcher=fetcher;this.pageFetcher=pageFetcher;}
    public static BitcqSource withBridge(String bridge){
        return withBridge(bridge, SearchCore::get);
    }
    public static BitcqSource withBridge(String bridge, Fetcher fallbackFetcher){
        return new BitcqSource(fallbackFetcher != null ? fallbackFetcher : SearchCore::get,
            (query,page)->SolverBridge.getBitcqPage(bridge,query,page));
    }
    public String id(){return "bitcq";}
    public String label(){return "BitCQ";}
    public List<SearchCore.Result> search(String query,int page)throws Exception {
        SearchCore.requirePage(page);
        if(query==null||query.trim().isEmpty())throw new IllegalArgumentException("搜索词不能为空");
        String url=searchUrl(query.trim(),page);
        byte[] raw=null;
        if(pageFetcher!=null){
            try{raw=pageFetcher.get(query.trim(),page);}
            catch(IOException bridgeErr){
                if(SearchCore.isCancellation(bridgeErr))throw new java.io.InterruptedIOException("已取消");
                if(fetcher==null)throw bridgeErr;
            }
        }
        if(raw==null)raw=fetcher.get(url);
        return parse(new String(raw,StandardCharsets.UTF_8),url);
    }
    static String searchUrl(String query,int page){
        SearchCore.requirePage(page);
        return "https://bitcq.com/search?q="+SearchCore.enc(query)+"&page="+page;
    }
    public static List<SearchCore.Result> parse(String body,String url)throws IOException {
        if (SolverBridge.isChallenge(body)) throw new IOException("BitCQ 返回访问验证页");
        Document doc=Jsoup.parse(body,url);
        Element table=doc.selectFirst("table.table.table-hover");
        String headers=table==null?"":table.select("thead th").text();
        if(table==null||table.selectFirst("tbody")==null||!headers.contains("Size")||!headers.contains("Peers")) {
            if (body.contains("BitCQ") && doc.selectFirst("form[action*=/search], input[name=q]") != null) {
                return Collections.emptyList();
            }
            throw new IOException("BitCQ 页面格式不可识别；可能是验证页或站点变更");
        }
        LinkedHashMap<String,SearchCore.Result> results=new LinkedHashMap<>();
        Elements rows=table.select("tbody > tr");
        int unsupported=0;
        for(Element row:rows) {
            Element magnet=null;
            for(Element a:row.select("a[href^=magnet:]")){
                if(a.attr("href").startsWith("magnet:?xt=urn:btih:")){magnet=a;break;}
            }
            Elements cells=row.select("td");
            if(magnet==null||cells.size()<5){unsupported++;continue;}
            String title=cells.get(1).text().trim();
            if(title.isEmpty()){unsupported++;continue;}
            Element detailAnchor = cells.get(1).selectFirst("a[href^=/torrent/]");
            String detailUrl = detailAnchor != null ? ("https://bitcq.com" + detailAnchor.attr("href").trim()) : url;
            String category=cells.get(2).text().trim();
            String size=cells.get(3).text().trim();
            String peers=cells.get(4).text().trim();
            try {
                String note="站点报告大小 "+(size.isEmpty()?"未知":size)
                    +" · 分类 "+(category.isEmpty()?"未标注":category)
                    +" · Peers "+(peers.isEmpty()?"未知":peers)+"（非本机实测）";
                SearchCore.Result r=new SearchCore.Result(title,magnet.attr("href"),detailUrl,"BitCQ",note);
                r.sizeBytes=SearchCore.parseSize(size);
                SearchCore.Result previous=results.get(r.key);
                if(previous==null)results.put(r.key,r);else previous.merge(r);
            }catch(IllegalArgumentException e){unsupported++;}
        }
        if(results.isEmpty()&&unsupported>0)throw new IOException("BitCQ 条目缺少有效磁链；格式可能已变更");
        return new ArrayList<>(results.values());
    }
}
