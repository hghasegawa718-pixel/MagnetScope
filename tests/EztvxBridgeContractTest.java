package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.json.*;

/** Live browser-bridge contract: EZTVx keyword page plus compact detail magnets. */
public final class EztvxBridgeContractTest {
    private static void check(boolean b,String d){if(!b)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Path fixtures;
    private static List<SolverBridge.MagnetHit> hits(String word)throws Exception{
        JSONArray rows=new JSONArray(new String(Files.readAllBytes(fixtures.resolve("bridge-details-"+word+".json")),StandardCharsets.UTF_8));
        List<SolverBridge.MagnetHit> out=new ArrayList<>();
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            JSONArray found=row.optJSONArray("hits");
            if(found==null)continue;
            for(int j=0;j<found.length();j++){
                JSONObject hit=found.getJSONObject(j);
                out.add(new SolverBridge.MagnetHit(hit.optString("magnet"),hit.optString("title")));
            }
        }
        return out;
    }
    public static void main(String[]args)throws Exception{
        fixtures=Path.of(args[0]);
        Map<String,List<SearchCore.Result>> sets=new HashMap<>();
        for(String word:new String[]{"breaking-bad","friends"}){
            final String html=new String(Files.readAllBytes(fixtures.resolve("bridge-search-"+word+".html")),StandardCharsets.UTF_8);
            final List<SolverBridge.MagnetHit> detailHits=hits(word);
            final List<String> batchUrls=new ArrayList<>();
            EztvxSource.BatchFetcher batch=urls->{batchUrls.addAll(urls);return Collections.singletonList(html.getBytes(StandardCharsets.UTF_8));};
            EztvxSource.MagnetBatch magnets=urls->{
                List<SolverBridge.MagnetHit> selected=new ArrayList<>();
                if(!urls.isEmpty()&&urls.get(0).contains("/ep/"))selected.addAll(detailHits);
                return selected;
            };
            List<SearchCore.Result> rows=EztvxSource.combinedBatchSearch(batch,magnets,word);
            check(!rows.isEmpty(),"live EZTVx bridge search and detail magnets yield "+word+" results");
            check(batchUrls.size()==1&&batchUrls.get(0).startsWith("https://eztvx.to/search/"),"keyword page uses a current public mirror");
            check(rows.stream().allMatch(r->EztvxSource.matchesKeyword(r.title,word)),"result titles satisfy keyword guard for "+word);
            check(rows.stream().allMatch(r->r.magnet.matches("(?i)magnet:\\?xt=urn:btih:[a-f0-9]{40}.*")),"bridge detail magnet carries a real 40-hex BTIH");
            sets.put(word,rows);
        }
        Set<String> first=new HashSet<>();for(SearchCore.Result r:sets.get("breaking-bad"))first.add(r.key);
        check(sets.get("friends").stream().noneMatch(r->first.contains(r.key)),"changing keyword changes the EZTVx BTIH set");
    }
}
