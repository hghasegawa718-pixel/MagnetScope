package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** CrackingPatching article pages publish the publisher's own BTIH magnet. */
public final class CrackingPatchingSource implements SearchCore.Source {
    private static final String ORIGIN = "https://crackingpatching.com";
    private static final String LABEL = "CrackingPatching";
    private static final int MAX_ROWS = 10;
    private static final Pattern BTIH = Pattern.compile("magnet:\\?xt=urn:btih:([a-fA-F0-9]{40})");

    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public CrackingPatchingSource() { this(SearchCore::get); }
    CrackingPatchingSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "crackingpatching"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return true; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        List<SearchCore.Result> sink=new ArrayList<>();
        search(query,page,sink);
        return sink;
    }

    @Override public void search(String query, int page, List<SearchCore.Result> sink) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        final List<SearchCore.Result> target=sink==null?new ArrayList<>():sink;
        String url=searchUrl(query.trim(),page);
        List<Row> rows=parse(new String(fetcher.get(url),StandardCharsets.UTF_8),url);
        if(rows.isEmpty())return;
        ParallelFetch.map(rows.size(),4,index->{
            Row row=rows.get(index);
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("已取消");
            String detail=new String(fetcher.get(row.page),StandardCharsets.UTF_8);
            Matcher magnet=BTIH.matcher(detail);
            if(!magnet.find())throw new IOException("文章没有公开磁链");
            SearchCore.Result result=new SearchCore.Result(row.title,
                "magnet:?xt=urn:btih:"+magnet.group(1),row.page,LABEL,
                "信息哈希来自站点文章公开磁链 · 未测做种状态");
            return result;
        },target::add);
        if(target.isEmpty())throw new IOException("CrackingPatching 未取得有效磁链");
    }

    static String searchUrl(String query,int page){
        SearchCore.requirePage(page);
        return ORIGIN+"/?s="+SearchCore.enc(query)+(page>1?"&paged="+page:"");
    }

    static List<Row> parse(String body,String requestUrl) throws IOException {
        if(body==null)throw new IOException("CrackingPatching 响应为空");
        Document doc=Jsoup.parse(body,requestUrl);
        List<Row> rows=new ArrayList<>();
        for(Element article:doc.select("article.post-entry")){
            if(rows.size()>=MAX_ROWS)break;
            Element link=article.selectFirst("h2 a[href]");
            if(link==null)continue;
            String title=link.text().replace('\u00a0',' ').trim();
            if(title.isEmpty())continue;
            String page=link.absUrl("href");
            if(page.isEmpty())page=link.attr("href");
            if(!page.startsWith(ORIGIN+"/"))continue;
            Row row=new Row();row.title=title;row.page=page;rows.add(row);
        }
        return rows;
    }

    static final class Row { String title,page; }
}
