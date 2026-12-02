package org.magnetscope.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class SearchSchedulingTest {
    private static int checks=0;
    private static void check(boolean condition,String description){
        if(!condition)throw new AssertionError(description);
        checks++;System.out.println("PASS "+description);
    }
    private static SearchCore.Source source(final String id){
        return new SearchCore.Source(){
            public String id(){return id;}
            public String label(){return id;}
            public List<SearchCore.Result> search(String query,int page){return new ArrayList<SearchCore.Result>();}
        };
    }
    private static List<String> ids(List<SearchCore.Source> sources){
        List<String> out=new ArrayList<String>();
        for(SearchCore.Source s:sources)out.add(s.id());
        return out;
    }
    public static void main(String[] args){
        List<SearchCore.Source> sources=Arrays.asList(source("slow"),source("fast"),source("unknown"),source("also-fast"));
        Map<String,Long> scores=new HashMap<String,Long>();
        scores.put("slow",50000L);scores.put("fast",900L);scores.put("also-fast",900L);
        check(ids(SearchScheduling.fastestFirst(sources,scores)).equals(Arrays.asList("also-fast","fast","unknown","slow")),
            "known fast sources are scheduled before slow and unknown sources");
        java.util.Set<String> bridges=new java.util.HashSet<String>(Arrays.asList("slow","unknown"));
        List<String> bridgeOrder=ids(SearchScheduling.bridgeFirst(sources,scores,bridges,true));
        check(bridgeOrder.get(0).equals("unknown")||bridgeOrder.get(0).equals("slow"),
            "bridge-backed sources get the first worker slots when a solver is configured");
        check(bridgeOrder.subList(2,bridgeOrder.size()).containsAll(Arrays.asList("fast","also-fast")),
            "direct sources keep their latency ordering after bridge sources");
        check(ids(SearchScheduling.bridgeFirst(sources,scores,bridges,false)).equals(
            ids(SearchScheduling.fastestFirst(sources,scores))),
            "without a bridge the original latency order is unchanged");
        SourceHealth.clear();
        List<String> dispatched=ids(SearchScheduling.dispatchOrder(sources,scores,bridges,true,1000L));
        check(dispatched.get(0).equals("fast")||dispatched.get(0).equals("also-fast"),
            "all-on dispatch gives fast direct sources the first worker slots");
        check(dispatched.indexOf("fast")<dispatched.indexOf("unknown"),
            "bridge sources no longer starve direct sources");
        SourceHealth.record("fast",false,1000L);
        SourceHealth.record("fast",false,1000L);
        SourceHealth.record("fast",false,1000L);
        check(SourceHealth.cooling("fast",1000L),"three failures open a source cooldown");
        check(!SourceHealth.cooling("fast",1000L+SourceHealth.COOLDOWN_MS+1L),"cooldown expires");
        check(!ids(SearchScheduling.dispatchOrder(sources,scores,bridges,true,1000L)).get(0).equals("fast"),
            "cooling sources are moved behind healthy ones");
        SourceHealth.record("fast",true,2000L);
        check(SourceHealth.failures("fast")==0 && !SourceHealth.cooling("fast",2000L),
            "a success clears the circuit breaker");
        check(SearchScheduling.UNKNOWN_SCORE_MS==6000L,"unknown sources use a bounded default score");
        check(SearchScheduling.nextScore(null,800L,true)==800L,"first useful sample is retained");
        long decayed=SearchScheduling.nextScore(4000L,800L,true);
        check(decayed>800L&&decayed<4000L,"successful samples decay the previous estimate");
        long failed=SearchScheduling.nextScore(800L,1000L,false);
        check(failed>=12000L,"failed sources are deprioritized");
        check(SearchScheduling.nextScore(110000L,119000L,false)<=120000L,"score is bounded");
        check(Arrays.equals(SearchScheduling.visibleWindow(730,60),new int[]{60,670}),
            "large result sets render an initial window and report the remainder");
        check(Arrays.equals(SearchScheduling.visibleWindow(12,60),new int[]{12,0}),
            "small result sets render every row");
        System.out.println("CHECKS "+checks);
    }
}
