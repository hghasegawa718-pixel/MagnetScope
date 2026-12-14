package org.magnetscope.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Deterministic fan-out ordering and latency scoring for source searches. */
public final class SearchScheduling {
    public static final long UNKNOWN_SCORE_MS=6000L;
    /** CSV generic clones whose exact domain is already covered by a richer dedicated native adapter. */
    public static final Map<String, String> CSV_BACKUP_TO_NATIVE_PRIMARY;
    static {
        java.util.LinkedHashMap<String, String> map = new java.util.LinkedHashMap<String, String>();
        map.put("csv_s1290", "magnetq");
        map.put("csv_s1320", "torrenttop");
        map.put("csv_c0003", "bt52_zsky");
        map.put("csv_c0015", "btfox20");
        map.put("csv_c0114", "u3c3");
        map.put("csv_c0133", "dhtshare");
        map.put("csv_c0135", "yuhuage");
        map.put("csv_c0145", "torrent911");
        CSV_BACKUP_TO_NATIVE_PRIMARY = Collections.unmodifiableMap(map);
    }
    /** Secondary exact-host / mirror-family clones deferred on Wave 1 when their primary is active. */
    static final Map<String, String> MIRROR_FAMILY_PRIMARY;
    static {
        java.util.LinkedHashMap<String, String> m = new java.util.LinkedHashMap<String, String>();
        m.put("csv_c0009", "animetosho");
        m.put("csv_c0122", "btdig");
        m.put("csv_c0131", "clmm");
        m.put("csv_c0023", "dmhy");
        m.put("csv_c0052", "rutor");
        m.put("csv_c0140", "oxtorrent");
        m.put("csv_c0144", "torrent9");
        m.put("csv_c0092", "torrentgalaxy");
        m.put("csv_c0126", "ciligege-com");
        // Nyaa, Sukebei & YTS CSV clones
        m.put("csv_c0020", "nyaa");
        m.put("csv_c0054", "nyaa");
        m.put("csv_c0055", "nyaa");
        m.put("csv_c0057", "nyaa");
        m.put("csv_c0073", "sukebei");
        m.put("csv_c0075", "sukebei");
        m.put("csv_c0164", "yts");
        m.put("csv_c0170", "yts");
        m.put("csv_c0171", "yts");
        // ThatCdn family: mirrors of the same Cloudflare-protected catalogue.
        // Solving all of them concurrently exhausts the shared browser session.
        m.put("xiongmaogb", "xiongmaozz");
        m.put("xiongmaoun", "xiongmaozz");
        m.put("xiongmaoso_top", "xiongmaozz");
        m.put("lemonsoso", "lemon");
        m.put("lemonuo", "lemon");
        m.put("wuqiandb", "wuqian");
        m.put("laowangbt", "laowangso");
        m.put("laowangso_top", "laowangso");
        m.put("laowangun", "laowangso");
        m.put("skrbtcc", "skrbt");
        m.put("skrbtun", "skrbt");
        // ThePirateBay CSV & sweep clones
        m.put("tpb10", "piratebay");
        m.put("csv_c0048", "piratebay");
        m.put("csv_c0058", "piratebay");
        m.put("csv_c0059", "piratebay");
        m.put("csv_c0060", "piratebay");
        m.put("csv_c0061", "piratebay");
        m.put("csv_c0077", "piratebay");
        m.put("csv_c0078", "piratebay");
        m.put("csv_c0080", "piratebay");
        m.put("csv_c0081", "piratebay");
        m.put("csv_c0082", "piratebay");
        m.put("csv_c0083", "piratebay");
        m.put("csv_c0084", "piratebay");
        m.put("csv_c0085", "piratebay");
        m.put("csv_c0086", "piratebay");
        m.put("csv_c0107", "piratebay");
        // U3C3 / 25img / mnmnmnmnmn mirror family
        m.put("csv_c0044", "u3c3");
        m.put("csv_c0045", "u3c3");
        m.put("csv_c0111", "u3c3");
        m.put("csv_c0112", "u3c3");
        m.put("csv_c0113", "u3c3");
        // Sharkibox French detail-mirror family (keep exact pairs + collapse extra www.*.ws clones)
        m.put("csv_c0142", "csv_c0070");
        m.put("csv_c0132", "csv_c0070");
        m.put("csv_c0146", "csv_c0070");
        m.put("csv_c0160", "csv_c0070");
        m.put("csv_c0161", "csv_c0070");
        m.put("csv_c0162", "csv_c0119");
        m.put("csv_c0163", "csv_c0120");
        // Korean torrenttip & btmovi & limetorrent CSV mirror families (single-hop primaries)
        m.put("csv_s1316", "csv_c0104");
        m.put("csv_s1321", "csv_c0104");
        m.put("csv_s1271", "btmovi_eclso");
        m.put("csv_c9901", "limetorrents");
        m.put("csv_c0103", "torrentzota");
        // TorrentKitty CSV mirror family (single CSV primary csv_c0095, no multi-hop chains)
        // 0.1.1010: csv_c0019 was aliased to csv_c0095 back when it was a catalogue-only
        // duplicate. It is now clgclg.com (磁力狗) with its own live contract
        // (/search?q= -> 20 /hash/ links), so the alias is removed or the source never registers.

        m.put("csv_c0021", "csv_c0095");
        m.put("csv_c0022", "csv_c0095");
        m.put("csv_c0034", "csv_c0095");
        m.put("csv_c0035", "csv_c0095");
        m.put("csv_c0039", "csv_c0095");
        m.put("csv_c0040", "csv_c0095");
        m.put("csv_c0089", "csv_c0095");
        m.put("csv_c0094", "csv_c0095");
        m.put("csv_c0098", "csv_c0095");
        m.put("csv_c0099", "csv_c0095");
        m.put("csv_c0100", "csv_c0095");
        m.put("csv_c0101", "csv_c0095");
        m.put("csv_c0102", "csv_c0095");
        m.put("csv_c0109", "csv_c0095");
        m.put("csv_c0110", "csv_c0095");
        m.put("csv_c0150", "csv_c0095");
        m.put("csv_c0151", "csv_c0095");
        m.put("csv_c0154", "csv_c0095");
        m.put("csv_c0155", "csv_c0095");
        m.put("csv_c0156", "csv_c0095");
        m.put("csv_c0157", "csv_c0095");
        m.put("csv_c0158", "csv_c0095");
        m.put("csv_c0159", "csv_c0095");
        // TorrentClaw & XXXClub CSV mirror families
        m.put("csv_c0091", "csv_c0090");
        m.put("csv_c0167", "csv_c0166");
        m.put("csv_c0168", "csv_c0166");
        // Redundant native mirror secondaries already covered by multi-origin/API primaries
        m.put("limetorrents_info", "limetorrents");
        m.put("limetorrents_cc", "limetorrents");
        m.put("zsky2048", "zsky_cn");
        m.put("zsky91", "zsky_cn");
        m.put("zsky1024", "zsky_cn");
        m.put("zsky_pending_mirrors_20261127", "zsky_cn");
        m.put("magnetcat", "clmclm");
        m.put("magnetcat_oxcz", "clmclm");
        m.put("magnetcat_lv5", "clmclm");
        m.put("magnetcat_ypb", "clmclm");
        m.put("bt52", "bt52_zsky");
        m.put("ciligege", "ciligege-com");
        m.put("ciligege1", "ciligege-com");
        m.put("cilisousuo", "cilisousuo-com");
        m.put("kickasssx", "kickass");
        m.put("torrentgalaxy-info", "torrentgalaxy");
        m.put("zhongzidi", "zhongziso");
        m.put("m888net", "m888");
        m.put("openbtao", "openbt");
        m.put("magnetdog_relay", "magnetdog_clg38");
        m.put("magnetdog_clg34", "magnetdog_clg38");
        m.put("zeromagnet", "zeromagnetv2");
        m.put("zeromagnet_9mag", "zeromagnetv2");
        m.put("mnplay", "magnetsearch");
        m.put("torrentrj", "torrentzota");
        m.put("torrenttop", "torrentzota");
        m.put("torrenty", "toorgle");
        m.put("ptorrents", "pornxlab");
        m.put("missbt", "missbt-api");
        m.put("filepirates", "filepirates-api");
        MIRROR_FAMILY_PRIMARY = Collections.unmodifiableMap(m);
    }
    private SearchScheduling(){}

    /** Returns the dedicated native primary source ID covering the same domain as a CSV clone, or null. */
    public static String nativePrimaryForBackup(String sourceId) {
        if (sourceId == null) return null;
        return CSV_BACKUP_TO_NATIVE_PRIMARY.get(sourceId);
    }

    /** Returns the primary source ID for any CSV-to-native or mirror-family secondary source, or null. */
    public static String primaryForBackup(String sourceId) {
        if (sourceId == null) return null;
        String primary = CSV_BACKUP_TO_NATIVE_PRIMARY.get(sourceId);
        return primary != null ? primary : MIRROR_FAMILY_PRIMARY.get(sourceId);
    }

    /**
     * Avoid double-hitting the same domain/mirror family on Page 1 when the primary adapter is already active.
     * On RETRY batches (or when the primary source is disabled/cooling), the backup runs normally.
     */
    public static boolean shouldDeferBackup(String sourceId, java.util.Set<String> activePrimaryIds, boolean isRetryBatch) {
        if (isRetryBatch || sourceId == null || activePrimaryIds == null || activePrimaryIds.isEmpty()) return false;
        String primary = primaryForBackup(sourceId);
        return primary != null && activePrimaryIds.contains(primary);
    }

    /** Bridge-backed sources share one browser session; start them before direct hosts so they do not queue at the display deadline. */
    public static List<SearchCore.Source> bridgeFirst(List<SearchCore.Source> sources, Map<String,Long> scores,
                                                       java.util.Set<String> bridgeIds, boolean bridgeConfigured){
        if (!bridgeConfigured || bridgeIds == null || bridgeIds.isEmpty()) return fastestFirst(sources, scores);
        List<SearchCore.Source> bridge=new ArrayList<SearchCore.Source>();
        List<SearchCore.Source> direct=new ArrayList<SearchCore.Source>();
        for (SearchCore.Source source:sources) {
            if (bridgeIds.contains(source.id())) bridge.add(source); else direct.add(source);
        }
        List<SearchCore.Source> ordered=new ArrayList<SearchCore.Source>();
        ordered.addAll(fastestFirst(bridge, scores));
        ordered.addAll(fastestFirst(direct, scores));
        return ordered;
    }

    /** Tiered dispatch: fast direct sources, then bridge/slow sources, then cooling sources. */
    public static List<SearchCore.Source> dispatchOrder(List<SearchCore.Source> sources, Map<String,Long> scores,
                                                        java.util.Set<String> bridgeIds, boolean bridgeConfigured,
                                                        long now) {
        List<SearchCore.Source> fast=new ArrayList<SearchCore.Source>();
        List<SearchCore.Source> slow=new ArrayList<SearchCore.Source>();
        List<SearchCore.Source> cooling=new ArrayList<SearchCore.Source>();
        for (SearchCore.Source source:sources) {
            if (SourceHealth.cooling(source.id(),now)) cooling.add(source);
            else if ((bridgeIds!=null && bridgeIds.contains(source.id()) && (bridgeConfigured || !SourcePresets.isFastId(source.id())))
                     || score(scores,source.id())>=12000L) slow.add(source);
            else fast.add(source);
        }
        List<SearchCore.Source> ordered=new ArrayList<SearchCore.Source>();
        ordered.addAll(fastestFirst(fast,scores));
        ordered.addAll(fastestFirst(slow,scores));
        ordered.addAll(fastestFirst(cooling,scores));
        return ordered;
    }

    /** Fast or previously successful sources take the first worker slots. */
    public static List<SearchCore.Source> fastestFirst(List<SearchCore.Source> sources,Map<String,Long> scores){
        List<SearchCore.Source> ordered=new ArrayList<SearchCore.Source>(sources);
        Collections.sort(ordered,new Comparator<SearchCore.Source>(){
            @Override public int compare(SearchCore.Source a,SearchCore.Source b){
                long left=score(scores,a.id()),right=score(scores,b.id());
                if(left!=right)return left<right?-1:1;
                return a.id().compareTo(b.id());
            }
        });
        return ordered;
    }

    /** EWMA keeps recent network conditions visible without forgetting older successes. */
    public static long nextScore(Long previous,long observedMs,boolean useful){
        long sample=useful?Math.max(250L,observedMs):Math.max(12000L,observedMs);
        if(previous==null||previous<=0L)return sample;
        long next=(previous*3L+sample)/4L;
        return Math.max(250L,Math.min(useful?next:Math.max(sample,next),120000L));
    }

    /**
     * Health-aware EWMA latency scoring: a healthy 0-hit response (e.g. searching a Linux distro on an
     * anime-only tracker) reflects real network speed instead of receiving a 12,000ms failure penalty.
     */
    public static long nextScore(Long previous, long observedMs, boolean healthy, boolean useful) {
        if (!healthy) return nextScore(previous, observedMs, false);
        if (useful) return nextScore(previous, observedMs, true);
        long sample = Math.max(250L, Math.min(observedMs, UNKNOWN_SCORE_MS));
        if (previous == null || previous <= 0L) return sample;
        long next = (previous * 3L + sample) / 4L;
        return Math.max(250L, Math.min(next, 120000L));
    }

    /** [rendered, remaining] for a bounded result window. */
    public static int[] visibleWindow(int total,int limit){
        if(total<=0||limit<=0)return new int[]{0,0};
        int shown=Math.min(total,limit);
        return new int[]{shown,total-shown};
    }

    private static long score(Map<String,Long> scores,String id){
        Long value=scores==null?null:scores.get(id);
        if (value!=null && value>0L) return value;
        if (id != null) {
            if (SourcePresets.isFastId(id)) return 2200L;
            if (SearchCore.isSlowBridgeSource(id)) return 11500L;
            if (id.startsWith("csv_")) return 7800L;
        }
        return UNKNOWN_SCORE_MS;
    }
}
