package org.magnetscope.app;
import org.json.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public final class ArchiveSource implements SearchCore.Source {
    interface Fetcher { byte[] get(String url) throws java.io.IOException; }
    interface BatchFetcher { java.util.List<byte[]> getBatch(java.util.List<String> urls) throws java.io.IOException; }
    private final Fetcher fetcher;
    private final BatchFetcher batcher;
    public ArchiveSource(){this(SearchCore::get,null);}
    public ArchiveSource(Fetcher fetcher){this(fetcher,null);}
    public ArchiveSource(Fetcher fetcher,BatchFetcher batcher){this.fetcher=fetcher;this.batcher=batcher;}
    public String id(){return "archive";}public String label(){return "Internet Archive";}
    @Override public int timeoutMs(){return 120000;}
    public List<SearchCore.Result> search(String query,int page)throws Exception {
        return run(query,page,null,false);
    }
    @Override public void search(String query,int page,List<SearchCore.Result> sink)throws Exception {
        run(query,page,sink,true);
    }
    static String escapeLuceneQuery(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' || c == ':' || c == '/' || c == '"' || c == '(' || c == ')' || c == '[' || c == ']') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString().trim();
    }

    private List<SearchCore.Result> run(String query,int page,List<SearchCore.Result> sink,boolean incremental)throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String safeQuery = escapeLuceneQuery(query.trim());
        String url="https://archive.org/advancedsearch.php?q="+SearchCore.enc("("+safeQuery+") AND format:BitTorrent")+"&fl%5B%5D=identifier&fl%5B%5D=title&rows=8&page="+page+"&output=json";
        JSONObject data=new JSONObject(new String(fetcher.get(url),StandardCharsets.UTF_8));
        JSONArray docs=data.getJSONObject("response").getJSONArray("docs");
        if(docs.length()==0)return new ArrayList<>();
        final java.util.function.Consumer<SearchCore.Result> live=ParallelFetch.live();
        List<SearchCore.Result> results=new ArrayList<>(); int failed=0;
        if(batcher!=null) return runBatch(query,docs,sink,incremental,live);
        ExecutorService pool=ParallelFetch.scopedPool(Math.min(8,docs.length()));
        java.util.concurrent.CompletionService<Outcome> completion=new java.util.concurrent.ExecutorCompletionService<>(pool);
        Map<java.util.concurrent.Future<Outcome>,Integer> indexes=new HashMap<>();
        try {
            for(int i=0;i<docs.length();i++) {
                final JSONObject item=docs.getJSONObject(i);
                indexes.put(completion.submit(()->{
                    if(Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled())return Outcome.cancelled();
                    String id=item.getString("identifier");
                    try {
                        JSONObject metadata=new JSONObject(new String(fetcher.get("https://archive.org/metadata/"+SearchCore.enc(id)),StandardCharsets.UTF_8));
                        return Outcome.ok(parseItem(item,metadata));
                    }catch(java.io.IOException e){
                        if(SearchCore.isCancellation(e))return Outcome.cancelled();
                        return Outcome.failed();
                    }catch(JSONException e){return Outcome.failed();}
                }),i);
            }
            Outcome[] outcomes=new Outcome[docs.length()];
            for(int done=0;done<docs.length();done++) {
                if(Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled())throw new java.io.InterruptedIOException("已取消");
                java.util.concurrent.Future<Outcome> future;
                try{future=completion.take();}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new java.io.InterruptedIOException("已取消");}
                Outcome outcome;
                try{outcome=future.get();}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new java.io.InterruptedIOException("已取消");}
                catch(java.util.concurrent.ExecutionException e){outcome=Outcome.failed();}
                outcomes[indexes.get(future)]=outcome;
                if(outcome.cancelled)throw new java.io.InterruptedIOException("已取消");
                if(outcome.failed)failed++;
                else if(outcome.result!=null){
                    if(incremental&&sink!=null)sink.add(outcome.result);
                    if(live!=null)live.accept(outcome.result);
                    if(!incremental)results.add(outcome.result);
                }
            }
            if(!incremental)for(Outcome outcome:outcomes){
                // Preserve deterministic input order for callers that request a plain list.
                if(outcome!=null&&outcome.result!=null&&!results.contains(outcome.result))results.add(outcome.result);
            }
        } finally {
            pool.shutdownNow();
        }
        if(failed>0)throw new PartialResults(incremental?Collections.emptyList():results,
            failed+" 个馆藏元数据请求失败；其余结果已保留");
        return results;
    }

    /** One bridge round trip for all metadata pages, ordered to match the search docs. */
    private List<SearchCore.Result> runBatch(String query,JSONArray docs,List<SearchCore.Result> sink,
            boolean incremental,java.util.function.Consumer<SearchCore.Result> live)throws Exception {
        List<String> urls=new ArrayList<>();
        for(int i=0;i<docs.length();i++)urls.add("https://archive.org/metadata/"+SearchCore.enc(docs.getJSONObject(i).getString("identifier")));
        List<byte[]> bodies;
        try{bodies=batcher.getBatch(urls);}
        catch(java.io.IOException failure){
            if(SearchCore.isCancellation(failure))throw new java.io.InterruptedIOException("已取消");
            throw new PartialResults(incremental?Collections.emptyList():new ArrayList<>(),"馆藏元数据批量请求失败："+failure.getMessage());
        }
        if(bodies==null)throw new PartialResults(incremental?Collections.emptyList():new ArrayList<>(),"馆藏元数据批量请求未返回正文列表");
        List<SearchCore.Result> results=new ArrayList<>();
        int failed=0;
        for(int i=0;i<docs.length();i++){
            if(Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled())throw new java.io.InterruptedIOException("已取消");
            JSONObject item=docs.getJSONObject(i);
            byte[] body=i<bodies.size()?bodies.get(i):null;
            if(body==null||body.length==0){failed++;continue;}
            try{
                SearchCore.Result r=parseItem(item,new JSONObject(new String(body,StandardCharsets.UTF_8)));
                if(r!=null){
                    if(incremental&&sink!=null)sink.add(r);
                    if(live!=null)live.accept(r);
                    if(!incremental)results.add(r);
                }
            }catch(JSONException|java.io.IOException e){failed++;}
        }
        if(failed>0)throw new PartialResults(incremental?Collections.emptyList():results,failed+" 个馆藏元数据请求失败；其余结果已保留");
        return results;
    }
    static SearchCore.Result parseItem(JSONObject item,JSONObject metadata)throws Exception {
        if(metadata.has("error")||metadata.optBoolean("is_dark",false))throw new java.io.IOException("馆藏元数据不可用");
        JSONArray files=metadata.optJSONArray("files");
        if(files==null)throw new java.io.IOException("馆藏响应缺少 files 列表");
        String id=item.getString("identifier"),title=item.optString("title",id);
        String torrentName=null;
        for(int j=0;j<files.length();j++) {
            JSONObject file=files.getJSONObject(j);
            String name=file.optString("name","");
            if (name.isEmpty() || name.contains("/")) continue;
            if (!"Archive BitTorrent".equals(file.optString("format",""))) continue;
            if (name.toLowerCase(Locale.ROOT).endsWith(".torrent")) torrentName=name;
        }
        for(int j=0;j<files.length();j++) {
            JSONObject file=files.getJSONObject(j);String h=file.optString("btih","");
            if(!file.optString("format","").equals("Archive BitTorrent")||!h.matches("(?i)[a-f0-9]{40}"))continue;
            SearchCore.Result result=new SearchCore.Result(title,"magnet:?xt=urn:btih:"+h+"&dn="+SearchCore.enc(title),"https://archive.org/details/"+SearchCore.enc(id),"Internet Archive","馆藏提供种子哈希与直链 · 未测做种状态");
            if (torrentName!=null) result.torrentUrl="https://archive.org/download/"+SearchCore.enc(id)+"/"+SearchCore.enc(torrentName);
            long total=0;
            for(int k=0;k<files.length();k++) {
                JSONObject member=files.getJSONObject(k);
                String name=member.optString("name","");
                if (name.isEmpty()) continue;
                String fmt = member.optString("format", "");
                String src = member.optString("source", "");
                if ("Archive BitTorrent".equals(fmt) || "Metadata".equalsIgnoreCase(fmt)) continue;
                if (name.contains("/") && "derivative".equalsIgnoreCase(src)) continue;
                result.addFileName(name);
                Object size=member.opt("size");
                try {
                    if (size!=null) {
                        long sz = Long.parseLong(String.valueOf(size));
                        if (sz > 0) {
                            total += sz;
                            result.sourceFileSizes.put(name, sz);
                        }
                    }
                } catch (NumberFormatException ignored) { }
            }
            if (total>0) result.sizeBytes=total;
            String published=metadata.optString("publicdate",metadata.optString("date",""));
            if (published.length()>=10) result.dateMs=SearchCore.parseDateIso(published.substring(0,10));
            return result;
        }
        return null;
    }
    private static final class Outcome {
        final SearchCore.Result result; final boolean failed; final boolean cancelled;
        private Outcome(SearchCore.Result result,boolean failed,boolean cancelled){this.result=result;this.failed=failed;this.cancelled=cancelled;}
        static Outcome ok(SearchCore.Result result){return new Outcome(result,false,false);}
        static Outcome failed(){return new Outcome(null,true,false);}
        static Outcome cancelled(){return new Outcome(null,false,true);}
    }

    public static final class PartialResults extends java.io.IOException {
        public final List<SearchCore.Result> results;
        PartialResults(List<SearchCore.Result> results,String message){super(message);this.results=results;}
    }
}
