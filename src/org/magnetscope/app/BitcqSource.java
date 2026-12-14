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
        // 0.1.953: an empty parse used to end the whole source. Measured twice — page 20 took
        // 18,167 ms and page 71 took 29,405 ms (every other page is 1-2 s), and both came back
        // with zero rows, so the caller saw "no new keys" and stopped, costing 100+ pages of
        // tail. Re-probing those exact pages right after the run returns 30 magnets in 1.1-1.3 s,
        // i.e. that was a transient bad shell, not the real end of the index.
        // 0.1.958: one retry is not enough. Direct measurement of this endpoint (5 calls to page 1,
        // then pages 1-8) gave **2/5 and 4/8 healthy** — the rest returned 200 with a 0-byte body
        // after ~5 s. That is a 50% per-request failure rate, so a single retry only lifts the
        // page success rate to 75%. Three attempts lift it to ~88%, at a worst-case cost of two
        // extra ~5 s waits on a page that is genuinely exhausted.
        List<SearchCore.Result> rows=null;
        for(int attempt=0;attempt<3;attempt++){
            rows=fetchPage(query.trim(),page,url);
            if(rows!=null&&!rows.isEmpty()) return rows;
            if(attempt<2){
                try{Thread.sleep(900L);}catch(InterruptedException ie){
                    Thread.currentThread().interrupt();
                    throw new java.io.InterruptedIOException("已取消");
                }
            }
        }
        return rows==null?new ArrayList<SearchCore.Result>():rows;
    }

    private List<SearchCore.Result> fetchPage(String query,int page,String url)throws IOException{
        byte[] raw=null;
        if(pageFetcher!=null){
            try{raw=pageFetcher.get(query,page);}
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
        // 0.1.1017: a 502/503 shell is what the site actually served on 2026-12-18 (both bitcq.com and
        // bitcq.xyz, through every bridge and directly), and the generic message below sent me chasing a
        // "site redesign" that did not exist. Name the outage for what it is.
        String trimmed = body == null ? "" : body.trim();
        if (trimmed.isEmpty()) throw new IOException("BitCQ 返回空响应（站点 502/网关错误）");
        if (trimmed.length() < 2000 && (trimmed.contains("502 Bad Gateway") || trimmed.contains("503 Service")
                || trimmed.contains("504 Gateway"))) {
            throw new IOException("BitCQ 站点当前 5xx：" + trimmed.substring(0, Math.min(60, trimmed.length())));
        }
        Document doc=Jsoup.parse(body,url);
        Element table=doc.selectFirst("table.table.table-hover");
        String headers=table==null?"":table.select("thead th").text();
        if(table==null||table.selectFirst("tbody")==null||!headers.contains("Size")||!headers.contains("Peers")) {
            if (body.contains("BitCQ") && doc.selectFirst("form[action*=/search], input[name=q]") != null) {
                return Collections.emptyList();
            }
            throw new IOException("BitCQ 页面既无结果表也无搜索框（" + body.length() + " B）；站点可能 5xx 或换版");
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
