package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.jsoup.select.Elements;

/** Public HTML search contract observed on 2026-11-03; no login or challenge bypass. */
public final class KnabenSource implements SearchCore.Source {
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;
    public KnabenSource(){this(SearchCore::get);}
    public KnabenSource(Fetcher fetcher){this.fetcher=fetcher;}
    public String id(){return "knaben";}
    public String label(){return "Knaben";}
    public List<SearchCore.Result> search(String query,int page)throws Exception {
        SearchCore.requirePage(page);
        String url="https://knaben.org/search/"+SearchCore.enc(query)+"/0/"+page+"/seeders";
        return parse(new String(fetcher.get(url),StandardCharsets.UTF_8),url);
    }
    public static List<SearchCore.Result> parse(String body,String url)throws IOException {
        Document doc=Jsoup.parse(body,url);
        Element table=doc.selectFirst("table.table-darker.caption-top");
        if(table==null||!table.select("thead th").text().contains("Seeders")
                ||table.selectFirst("tbody")==null)
            throw new IOException("Knaben 页面格式不可识别；可能是验证页或站点变更");
        LinkedHashMap<String,SearchCore.Result> results=new LinkedHashMap<>();
        Elements rows=table.select("tbody > tr");
        int unsupported=0;
        for(Element row:rows) {
            Elements cells=row.children();
            if(cells.size()<7){unsupported++;continue;}
            Element name=cells.get(1).selectFirst("a[title]");
            Element link=cells.get(1).selectFirst("a[href^=magnet:]");
            if(name==null||link==null){unsupported++;continue;}
            try {
                String title=name.attr("title");
                if(title.trim().isEmpty())title=name.text();
                String note="站点报告大小 "+cells.get(2).text()+" · 做种 "+cells.get(4).text()+"（非本机实测）";
                String upstream=cells.get(6).text();
                if(!upstream.isEmpty())note+=" · 上游 "+upstream;
                SearchCore.Result result=new SearchCore.Result(title,link.attr("href"),url,"Knaben",note);
                result.sizeBytes=SearchCore.parseSize(cells.get(2).text());
                result.dateMs=SearchCore.parseDateIso(cells.get(3).text());
                result.seeders=SearchCore.parseInt(cells.get(4).text());
                SearchCore.Result previous=results.get(result.key);
                if(previous==null)results.put(result.key,result);else previous.merge(result);
            }catch(IllegalArgumentException e){unsupported++;}
        }
        // An intact server-rendered search table with no rows is the observed empty contract.
        // A table containing only unsupported rows is a schema failure, not an empty search.
        if(results.isEmpty()&&unsupported>0)throw new IOException("Knaben 条目缺少有效磁链；格式可能已变更");
        return new ArrayList<>(results.values());
    }
}
