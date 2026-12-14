package org.magnetscope.app;

import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import org.json.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;

/** One representative of the observed highly overlapping Chinese index family. */
public final class RotationSource implements SearchCore.Source {
    private static final String RELEASE="https://xn--tfr402b76o.com";
    private static final String ALPHABET="abcdefghijklmnopqrstuvwxyz0123456789";
    private static final Object RATE_LOCK=new Object();
    private static long nextRequestNanos=0;
    interface Fetcher {byte[] get(String url)throws IOException;}
    interface Clock {long millis();}
    private final Fetcher fetcher;
    private final Fetcher fallback;
    private final Clock clock;
    private Config config;
    private long configExpires;
    public RotationSource(){this(SearchCore::get,null,System::currentTimeMillis);}
    RotationSource(Fetcher fetcher,Clock clock){this(fetcher,null,clock);}
    RotationSource(Fetcher fetcher,Fetcher fallback,Clock clock){this.fetcher=fetcher;this.fallback=fallback;this.clock=clock;}
    public String id(){return "rotation";}
    public String label(){return "磁力搜 · 中文索引组";}

    private byte[] request(String url)throws IOException {
        // Keep all instances of this source at least two seconds apart. No mirror retry on 429.
        synchronized(RATE_LOCK) {
            long wait=nextRequestNanos-System.nanoTime();
            if(wait>0)try{Thread.sleep(wait/1000000L,(int)(wait%1000000L));}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException("已取消");}
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("已取消");
            nextRequestNanos=System.nanoTime()+2000000000L;
        }
        try {
            return fetcher.get(url);
        } catch (IOException failure) {
            if (SearchCore.isCancellation(failure)) throw new InterruptedIOException("已取消");
            if (failure.getMessage() == null || !failure.getMessage().contains("503")) throw failure;
            return fetcher.get(url);
        }
    }
    public List<SearchCore.Result> search(String query,int page)throws Exception {
        SearchCore.requirePage(page);
        synchronized(this) {
            if(config==null||clock.millis()>=configExpires) {
                config=parseConfig(new String(request(RELEASE),StandardCharsets.UTF_8));
                configExpires=clock.millis()+30L*60*1000;
            }
        }
        String origin=config.origin(clock.millis());
        String pathQuery=SearchCore.encPathSegment(query.trim()).replace("-","%2D");
        String url=page==1?origin+"/search?q="+SearchCore.enc(query)
            :origin+"/search-"+pathQuery+"-0-0-"+page+".html?lang=zh_CN&pager_direction=next";
        String body=new String(request(url),StandardCharsets.UTF_8);
        try {
            return parse(body,url);
        } catch (IOException parseFailure) {
            // A device-side direct response can be an HTML error page without
            // any challenge marker. Retry the same exact URL through the
            // configured solved browser before reporting a failed source.
            if(fallback==null)throw parseFailure;
            byte[] solved=fallback.get(url);
            if(solved==null||solved.length==0)throw parseFailure;
            String solvedText=new String(solved,StandardCharsets.UTF_8);
            try{
                return parse(solvedText,url);
            }catch(IOException second){
                String head=solvedText.substring(0,Math.min(140,solvedText.length())).replace('\n',' ');
                throw new IOException("bridge fallback len="+solved.length+" head="+head+" :: "+second.getMessage(),second);
            }
        }
    }
    static final class Config {
        final String host,path,salt;
        final int intervalMinutes,codeLength;
        Config(String host,String path,String salt,int interval,int length){this.host=host;this.path=path;this.salt=salt;this.intervalMinutes=interval;this.codeLength=length;}
        String origin(long epochMillis){long slot=Math.floorDiv(epochMillis,intervalMinutes*60000L);return "https://"+code(salt+"|"+host+"|"+slot+"|0",codeLength)+"."+host+path;}
    }
    static String code(String seed,int length) {
        int state=(int)2166136261L;
        // Java char has the same UTF-16 code-unit semantics as JavaScript charCodeAt.
        for(int i=0;i<seed.length();i++){state^=seed.charAt(i);state*=16777619;}
        if(state==0)state=1;
        StringBuilder out=new StringBuilder();
        for(int i=0;i<length;i++){state^=state<<13;state^=state>>>17;state^=state<<5;out.append(ALPHABET.charAt((int)((state&0xffffffffL)%ALPHABET.length())));}
        return out.toString();
    }
    private static final Pattern PAT_CONFIG_BLOCK=Pattern.compile("const\\s+CONFIG\\s*=\\s*\\{([^}]+)\\}");
    private static final Pattern PAT_DOMAINS=Pattern.compile("domains\\s*:\\s*(\\[[^\\]]+\\])");
    private static final Pattern PAT_INTERVAL=Pattern.compile("intervalMinutes\\s*:\\s*([0-9]{1,4})(?![0-9])");
    private static final Pattern PAT_CODE_LEN=Pattern.compile("codeLength\\s*:\\s*([0-9]{1,2})(?![0-9])");
    private static final Pattern PAT_SALT=Pattern.compile("salt\\s*:\\s*(\"(?:[^\"\\\\]|\\\\.)*\")");
    private static final Pattern PAT_HASH_LINK=Pattern.compile("/hash/([a-fA-F0-9]{40})\\.html");
    private static final Pattern PAT_EMPTY=Pattern.compile("共\\s*0\\s*条");

    static Config parseConfig(String body)throws IOException {
        // Extract data literals only. Never evaluate the publisher's JavaScript.
        for(Element script:Jsoup.parse(body).select("script")) {
            String source=script.data();
            Matcher block=PAT_CONFIG_BLOCK.matcher(source);
            if(!block.find())continue;
            String c=block.group(1);
            Matcher domains=PAT_DOMAINS.matcher(c);
            Matcher interval=PAT_INTERVAL.matcher(c);
            Matcher length=PAT_CODE_LEN.matcher(c);
            Matcher salt=PAT_SALT.matcher(c);
            if(!domains.find()||!interval.find()||!length.find()||!salt.find())continue;
            try {
                JSONArray list=new JSONArray(domains.group(1));
                String domain=list.getString(0).trim();
                URI parsed=new URI(domain.matches("(?i)^https?://.*")?domain:"https://"+domain);
                String host=parsed.getHost();
                if(host==null||parsed.getUserInfo()!=null||parsed.getPort()!=-1||parsed.getQuery()!=null||parsed.getFragment()!=null
                    ||!host.matches("(?i)[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?"))throw new IOException("发布页域名无效");
                String path=parsed.getPath()==null?"":parsed.getPath().replaceFirst("/$","");
                if(!path.matches("[a-zA-Z0-9/_-]*"))throw new IOException("发布页路径格式已变更");
                int minutes=Integer.parseInt(interval.group(1)),len=Integer.parseInt(length.group(1));
                if(minutes<1||minutes>1440||len<1||len>63)throw new IOException("发布页轮换参数无效");
                String saltText=new JSONArray("["+salt.group(1)+"]").getString(0);
                return new Config(host.toLowerCase(Locale.ROOT),path,saltText,minutes,len);
            }catch(IOException e){throw e;}catch(Exception e){throw new IOException("发布页配置不可解析",e);}
        }
        throw new IOException("发布页未找到受支持的地址配置");
    }
    public static List<SearchCore.Result> parse(String body,String url)throws IOException {
        Document doc=Jsoup.parse(body,url);
        LinkedHashMap<String,SearchCore.Result> rows=new LinkedHashMap<>();
        for(Element article:doc.select("article.resource")) {
            Element link=article.selectFirst("h2 a[href]");if(link==null)continue;
            Matcher m=PAT_HASH_LINK.matcher(link.attr("href"));if(!m.find())continue;
            Element title=link.clone();title.select(".zsky-result-category").remove();
            String text=title.text(),note="索引哈希 · 未测做种状态";
            String sizeText=null;
            long added=-1;
            for(Element metadata:article.select(".resource-meta span")){
                String value=metadata.text();
                if(value.startsWith("大小：")){note="站点报告"+value+" · 未测做种状态";sizeText=value;}
                if(value.startsWith("添加时间："))added=SearchCore.parseDateIso(value.substring("添加时间：".length()));
            }
            SearchCore.Result result=new SearchCore.Result(text,"magnet:?xt=urn:btih:"+m.group(1)+"&dn="+SearchCore.enc(text),link.absUrl("href"),"磁力搜 · 中文索引组",note);
            result.sizeBytes=SearchCore.parseSize(sizeText);
            result.dateMs=added;
            SearchCore.Result existing=rows.get(result.key);if(existing==null)rows.put(result.key,result);else existing.merge(result);
        }
        boolean empty=doc.selectFirst("form.search input[name=q]")!=null
            &&PAT_EMPTY.matcher(doc.select("p.sub").text()).find();
        if(rows.isEmpty()&&!empty){
            String sub=doc.select("p.sub").text();
            throw new IOException("中文索引页面无可识别结果；articles="+doc.select("article").size()
                +" resources="+doc.select("article.resource").size()
                +" links="+doc.select("a[href^=/hash/]").size()
                +" sub="+sub.substring(0,Math.min(80,sub.length()))
                +" title="+doc.title());
        }
        return new ArrayList<>(rows.values());
    }
}
