package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.jsoup.select.Elements;

/** RUTOR's public HTTPS search uses zero-based pages with up to 100 results per page. */
public final class RutorSource implements SearchCore.Source {
    private static final int PAGE_SIZE=100;
    private static final Pattern COUNT_PATTERN=Pattern.compile("Результатов поиска\\s+(\\d+)");
    private static final Pattern SEARCH_PATH=Pattern.compile("/search/(\\d{1,10})/0/000/0/.+");
    private static final Pattern POSTED_DATE=Pattern.compile("(\\d{1,2}) ([А-Я][а-я]{2}) (\\d{2})");
    private static final List<String> MONTHS=Arrays.asList("Янв", "Фев", "Мар", "Апр", "Май", "Июн", "Июл", "Авг", "Сен", "Окт", "Ноя", "Дек");
    /** Both hosts are published by the tracker and Jackett's current definition. */
    private static final String[] ORIGINS={"https://rutor.is","https://rutor.info"};
    /** Reader paths keep the original host so archived reader fixtures remain valid. */
    private static final String READER_ORIGIN="https://rutor.info";
    private static final String[] READERS={"https://r.jinaai.cn/","https://r.jina.ai/"};
    interface Fetcher { byte[] get(String url) throws IOException; }
    interface HeaderFetcher { byte[] get(String url, Map<String, String> headers) throws IOException; }
    private final Fetcher fetcher;
    private final HeaderFetcher headerFetcher;
    public RutorSource(){this(SearchCore::get,SearchCore::readerGet);}
    RutorSource(Fetcher fetcher){this(fetcher,null);}
    RutorSource(Fetcher fetcher,HeaderFetcher headerFetcher){this.fetcher=fetcher;this.headerFetcher=headerFetcher;}
    public String id(){return "rutor";}
    public String label(){return "RUTOR";}
    public List<SearchCore.Result> search(String query,int page)throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String path="/search/"+(page-1)+"/0/000/0/"+SearchCore.enc(query.trim());
        IOException directFailure=null;
        for(String origin:ORIGINS){
            String url=origin+path;
            try{return parse(new String(fetcher.get(url),StandardCharsets.UTF_8),url);}
            catch(IOException failure){
                if(SearchCore.isCancellation(failure))throw new java.io.InterruptedIOException("已取消");
                directFailure=failure;
            }
        }
        IOException readerFailure=null;
        for(String reader:READERS){
            Map<String,String> headers=new LinkedHashMap<>();
            headers.put("X-Respond-With","html");
            headers.put("X-Timeout","30");
            String url=READER_ORIGIN+path;
            try{
                byte[] raw=headerFetcher!=null?headerFetcher.get(reader+url,headers):fetcher.get(reader+url);
                return parse(new String(raw,StandardCharsets.UTF_8),url);
            }catch(IOException ignored){
                if(SearchCore.isCancellation(ignored))throw new java.io.InterruptedIOException("已取消");
                readerFailure=ignored;
            }
        }
        if(readerFailure!=null)throw new IOException("RUTOR Reader 回退失败："+SearchCore.describeFailure(readerFailure)+"；直连："+SearchCore.describeFailure(directFailure),readerFailure);
        throw directFailure;
    }
    public static List<SearchCore.Result> parse(String body,String url)throws IOException {
        Document doc=Jsoup.parse(body,url);
        Element index=doc.getElementById("index");
        if(index==null||index.selectFirst("table > tbody > tr.backgr, table > tr.backgr")==null)
            throw new IOException("RUTOR 页面格式不可识别；可能是验证页或站点变更");
        Matcher count=COUNT_PATTERN.matcher(index.text());
        if(!count.find())throw new IOException("RUTOR 缺少搜索结果计数，不能判为空页");
        int total;
        try{total=Integer.parseInt(count.group(1));}
        catch(NumberFormatException e){throw new IOException("RUTOR 搜索结果计数无效",e);}
        LinkedHashMap<String,SearchCore.Result> results=new LinkedHashMap<>();
        Elements rows=index.select("tr.gai, tr.tum");
        int unsupported=0;
        for(Element row:rows){
            Elements cells=row.children();
            Element title=row.selectFirst("a[href^=/torrent/]");
            Element magnet=null;
            for(Element a:row.select("a[href]"))if(a.attr("href").regionMatches(true,0,"magnet:",0,7)){magnet=a;break;}
            if(cells.size()<4||title==null||magnet==null){unsupported++;continue;}
            try{
                String size=cells.get(cells.size()-2).text();
                Element seed=row.selectFirst("span.green");
                String note="站点报告大小 "+size+" · 做种 "+(seed==null?"未知":seed.text())+"（非本机实测）";
                SearchCore.Result result=new SearchCore.Result(title.text(),magnet.attr("href"),title.absUrl("href"),"RUTOR",note);
                result.sizeBytes=SearchCore.parseSize(size);
                result.seeders=SearchCore.parseInt(seed==null?null:seed.text());
                result.dateMs=postedDate(cells.first().text());
                SearchCore.Result previous=results.get(result.key);
                if(previous==null)results.put(result.key,result);else previous.merge(result);
            }catch(IllegalArgumentException e){unsupported++;}
        }
        if(unsupported>0)throw new IOException("RUTOR 部分结果缺少有效磁链，格式可能已变更");
        if(results.isEmpty()&&total>0&&!isPastLastPage(url,total))throw new IOException("RUTOR 声称有结果但未提供可识别条目");
        if(!results.isEmpty()&&total==0)throw new IOException("RUTOR 结果计数与条目矛盾");
        return new ArrayList<>(results.values());
    }

    private static boolean isPastLastPage(String url,int total)throws IOException {
        Matcher path=SEARCH_PATH.matcher(new java.net.URL(url).getPath());
        if(!path.matches())return false;
        try { return Long.parseLong(path.group(1))*PAGE_SIZE>=total; }
        catch(NumberFormatException e){ return false; }
    }

    private static long postedDate(String text){
        Matcher date=POSTED_DATE.matcher(text);
        if(!date.matches())return -1;
        int month=MONTHS.indexOf(date.group(2))+1;
        return month==0?-1:SearchCore.parseDateSlash(month+"/"+date.group(1)+"/20"+date.group(3));
    }
}
