package org.magnetscope.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Scenario-based source presets that partition MagnetScope's runnable sources
 * for faster, higher-signal searches without losing full aggregate access.
 */
public final class SourcePresets {
    private SourcePresets() {}

    public enum Preset {
        ALL("all", "全部"),
        FAST("fast", "极速精选"),
        VERIFIED_FAST("local_fast", "本机畅通"),
        VIDEO("video", "影视剧集"),
        ANIME("anime", "动漫番剧"),
        CHINESE("chinese", "中文磁力"),
        SOFTWARE("software", "软件镜像"),
        BOOKS_AUDIO("books", "书籍音频");

        public final String id;
        public final String label;
        Preset(String id, String label) { this.id = id; this.label = label; }

        public static Preset fromId(String raw) {
            if (raw != null) {
                for (Preset p : values()) if (p.id.equalsIgnoreCase(raw.trim())) return p;
            }
            return ALL;
        }
    }

    private static final Set<String> FAST_IDS = setOf(
        "btdig", "torrentscsv", "piratebay", "knaben", "nyaa", "dmhy", "bangumimoe",
        "yts", "eztvx", "torrentio", "comet_feels", "comet_weebs", "solidtorrents",
        "bitsearch", "archive", "btcltt_zsky", "zsky_cn", "clmclm", "bt52", "bt52_zsky",
        "linuxtracker", "academictorrents", "torrentdownload", "limetorrents",
        "anirena", "subsplease", "mikan", "tokyotosho", "torlock", "torrentdownloads",
        "animetosho", "snowfl", "extratorrent", "ciligege-com"
    );

    static boolean isFastId(String id) {
        return id != null && FAST_IDS.contains(id);
    }

    private static final Set<String> VIDEO_IDS = setOf(
        "yts", "eztvx", "torrentio", "comet_feels", "piratebay", "1337x", "solidtorrents",
        "knaben", "btdig", "bitsearch", "limetorrents", "limetorrents_info", "limetorrents_cc",
        "torrentdownload", "torrentscsv", "rutor", "torrentgalaxy", "torrentgalaxy-info",
        "showrss", "torlock", "torrentdownloads", "yourbittorrent", "torrentfunk",
        "therarbg", "rarbggo", "oxtorrent", "torrent9", "extto", "uindex", "snowfl",
        "bt4g", "magnetdl-app", "torrentproject2", "extratorrent", "kickass", "kickasssx",
        "nnmclub", "jacred", "bigfangroup", "bitcq", "btsow", "exfreedomist", "jtorrent"
    );

    private static final Set<String> ANIME_IDS = setOf(
        "nyaa", "dmhy", "bangumimoe", "mikan", "subsplease", "anirena", "aniliberty",
        "tokyotosho", "anisource", "animetosho", "comet_weebs", "shizaproject",
        "anibt", "nekobt", "aniraws", "knaben", "btdig"
    );

    private static final Set<String> CHINESE_IDS = setOf(
        "btdig", "btcltt_zsky", "zsky_cn", "zsky2048", "zsky91", "zsky1024", "clmclm",
        "bt52", "bt52_zsky", "zsky_yhg007", "xccl", "cilixiazai", "cilisousuo", "cilisousuo-com",
        "cilisous", "ciligege", "ciligege1", "ciligege-com", "cilipa-search",
        "cilibofang", "cililianjie", "magnetcat", "magnetcat_oxcz", "magnetcat_lv5",
        "magnetcat_ypb", "magnetdog_clg38", "magnetdog_relay", "taocili", "btdirectory", "sobt",
        "zzb", "ssbc", "clb12", "clm41", "clm50", "clg66", "clgou_api", "clttfour", "ocili",
        "sokitty", "yuhuage", "zhongziso", "zhongzidi", "heimacili", "wuji",
        "dhtso", "dhtshare", "btsow", "clg66", "langzhu", "btmovi_eclso", "clmm", "dmhy", "bangumimoe", "mikan"
    );

    private static final Set<String> SOFTWARE_IDS = setOf(
        "linuxtracker", "academictorrents", "archive", "fitgirl", "byrutor",
        "crackingpatching", "vstorrent", "plugintorrent", "vsthouse", "torrentscsv",
        "btdig", "knaben", "piratebay", "1337x", "solidtorrents", "rutor", "nnmclub",
        "torrentdownload", "bitsearch", "pandacd", "bitcq", "exfreedomist", "jtorrent"
    );

    private static final Set<String> BOOKS_AUDIO_IDS = setOf(
        "epublibre", "audiobookbay", "archive", "academictorrents", "publicdomaintorrents",
        "bigfangroup", "nnmclub", "rutor", "btdig", "knaben", "torrentscsv",
        "piratebay", "1337x", "vstorrent", "plugintorrent", "vsthouse"
    );

    private static final Set<String> VIDEO_ONLY_SOURCE_IDS = setOf(
        "yts", "eztvx", "torrentio", "comet_feels", "comet_weebs", "showrss",
        "subsplease", "anirena", "aniliberty", "shizaproject", "mikan", "dmhy",
        "bangumimoe", "animetosho", "anibt", "nekobt", "aniraws",
        "publicdomaintorrents", "mypornclub", "pornxlab", "ptorrents", "freejavtorrent",
        "projectjav", "ijavtorrent"
    );
    private static final Set<String> AUDIO_ONLY_SOURCE_IDS = setOf("audiobookbay", "pandacd");
    private static final Set<String> DOC_ONLY_SOURCE_IDS = setOf("epublibre");
    private static final Set<String> IMAGE_DISC_ONLY_SOURCE_IDS = setOf("linuxtracker");

    /**
     * Domain-level fallback file category for dedicated vertical sites whose results are guaranteed
     * to be one media category even when titles omit explicit extensions. Returns null for general sites.
     */
    public static String defaultCategoryForSource(String sourceId) {
        if (sourceId == null || sourceId.isEmpty()) return null;
        String id = sourceId.toLowerCase(Locale.ROOT);
        if (VIDEO_ONLY_SOURCE_IDS.contains(id)) return "视频";
        if (AUDIO_ONLY_SOURCE_IDS.contains(id)) return "音频";
        if (DOC_ONLY_SOURCE_IDS.contains(id)) return "文档";
        if (IMAGE_DISC_ONLY_SOURCE_IDS.contains(id)) return "镜像";
        return null;
    }

    private static Set<String> setOf(String... items) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(items)));
    }

    /** Minimum observed fast sources before VERIFIED_FAST drops the curated FAST_IDS floor. */
    public static final int MIN_VERIFIED_FAST_POOL = 8;

    /**
     * Effective pool for VERIFIED_FAST in app UI: keep curated FAST_IDS merged in until at least
     * MIN_VERIFIED_FAST_POOL sources have succeeded quickly, preventing a single-source search
     * (e.g. eztv:latest or @archive) from collapsing the fast preset to 1 source.
     */
    public static Set<String> effectiveVerifiedFast(Set<String> verifiedFastIds) {
        if (verifiedFastIds == null || verifiedFastIds.isEmpty()) {
            return Collections.emptySet();
        }
        if (verifiedFastIds.size() >= MIN_VERIFIED_FAST_POOL) {
            return verifiedFastIds;
        }
        Set<String> merged = new LinkedHashSet<>(FAST_IDS);
        merged.addAll(verifiedFastIds);
        return merged;
    }

    /** True when the source belongs to the given scenario preset. */
    public static boolean matches(SearchCore.Source source, Preset preset) {
        return matches(source, preset, null);
    }

    /** True when the given source is an adult-oriented index (kept enabled in ALL and @id, excluded from non-ALL general presets). */
    public static boolean isAdultSource(SearchCore.Source source) {
        if (source == null) return false;
        String id = source.id() == null ? "" : source.id().toLowerCase(Locale.ROOT);
        String label = source.label() == null ? "" : source.label();
        String csvDomain = "";
        if (source instanceof CsvSiteRegistry.RegisteredSource) {
            CsvSiteRegistry.Entry entry = ((CsvSiteRegistry.RegisteredSource) source).entry();
            if (entry != null && entry.domain != null) csvDomain = entry.domain.toLowerCase(Locale.ROOT);
        }
        return isAdultDomainOrLabel(id, csvDomain, label);
    }

    private static boolean isAdultDomainOrLabel(String id, String domain, String label) {
        if ("sukebei".equals(id) || "u3c3".equals(id) || "fanhaolou".equals(id)
                || "pornxlab".equals(id) || "ptorrents".equals(id) || "mypornclub".equals(id)
                || "freejavtorrent".equals(id) || "projectjav".equals(id) || "ijavtorrent".equals(id)
                || "sexypics".equals(id) || "zeromagnet".equals(id) || "zeromagnetv2".equals(id)
                || "zeromagnet_9mag".equals(id) || "mole".equals(id) || "naizi".equals(id)
                || "ggbases".equals(id)) {
            return true;
        }
        if (label != null && (label.contains("（成人）") || label.contains("(成人)"))) return true;
        if (domain == null || domain.isEmpty()) return false;
        String d = domain.toLowerCase(Locale.ROOT);
        return d.contains("xxxclub") || d.contains("xxxtor") || d.contains("pornotorrent")
            || d.contains("25img.") || d.contains("u3c3.") || d.contains("mnmnmnmnmn.")
            || d.contains("rintor.") || d.startsWith("sukebei.") || d.contains("16mag.")
            || d.contains("9mag.") || d.contains("avbase.");
    }

    /** True when the source belongs to the given scenario preset, with optional user-observed fast pool. */
    public static boolean matches(SearchCore.Source source, Preset preset, Set<String> verifiedFastIds) {
        if (source == null || !source.isRunnable()) return false;
        if (preset == null || preset == Preset.ALL) return true;
        String id = source.id() == null ? "" : source.id().toLowerCase(Locale.ROOT);
        String label = source.label() == null ? "" : source.label();
        String csvDomain = "";
        String csvCategory = "";
        if (source instanceof CsvSiteRegistry.RegisteredSource) {
            CsvSiteRegistry.Entry entry = ((CsvSiteRegistry.RegisteredSource) source).entry();
            if (entry != null) {
                csvDomain = entry.domain == null ? "" : entry.domain.toLowerCase(Locale.ROOT);
                csvCategory = entry.category == null ? "" : entry.category;
            }
        }
        boolean isAdult = isAdultDomainOrLabel(id, csvDomain, label);
        switch (preset) {
            case FAST:
                return !isAdult && FAST_IDS.contains(id);
            case VERIFIED_FAST:
                if (verifiedFastIds != null && !verifiedFastIds.isEmpty()) {
                    return !isAdult && verifiedFastIds.contains(id);
                }
                return !isAdult && FAST_IDS.contains(id);
            case VIDEO:
                if (isAdult) return false;
                return VIDEO_IDS.contains(id) || id.contains("movie") || id.contains("yts") || id.contains("eztv")
                    || csvDomain.contains("yts.") || csvDomain.contains("pirate") || csvDomain.contains("tpb")
                    || csvDomain.contains("mirrorbay") || csvDomain.contains("rutor") || csvDomain.contains("kickass")
                    || csvDomain.contains("limetorrent") || csvDomain.contains("torrentgalaxy")
                    || csvDomain.contains("oxtorrent") || csvDomain.contains("torrent911")
                    || csvDomain.contains("sharkibox") || csvDomain.contains("vidlox") || csvDomain.contains("worldivx")
                    || csvDomain.contains("workino") || csvDomain.contains("darkfox") || csvDomain.contains("wikibox")
                    || csvDomain.contains("selezen") || csvDomain.contains("ultradox")
                    || csvDomain.contains("apachetorrents") || csvDomain.contains("redestorrents")
                    || csvDomain.contains("megapeer") || csvDomain.contains("torrentclaw");
            case ANIME:
                if (isAdult) return false;
                return ANIME_IDS.contains(id) || id.contains("anime") || id.contains("nyaa")
                    || id.contains("bangumi") || id.contains("mikan") || label.contains("动漫") || label.contains("字幕")
                    || csvDomain.contains("nyaa.") || csvDomain.contains("anime")
                    || csvDomain.contains("dmhy") || csvDomain.equals("ebb.la") || csvDomain.contains("tsukihime");
            case CHINESE:
                if (isAdult) return false;
                return CHINESE_IDS.contains(id) || id.contains("cili") || id.contains("zsky")
                    || id.contains("zhongzi") || id.contains("magnetcat") || id.contains("clg")
                    || id.contains("clm") || hasChineseBaseLabel(label)
                    || "中文磁力站".equals(csvCategory)
                    || csvDomain.contains("cilig") || csvDomain.contains("clmm") || csvDomain.contains("btmovi")
                    || csvDomain.contains("dhtshare") || csvDomain.contains("iyuhuage") || csvDomain.contains("btfox")
                    || csvDomain.contains("529075.xyz") || csvDomain.startsWith("cn.") || csvDomain.startsWith("tw.")
                    || csvDomain.contains("dmhy") || csvDomain.equals("ebb.la");
            case SOFTWARE:
                if (isAdult) return false;
                return SOFTWARE_IDS.contains(id) || id.contains("linux") || id.contains("vst")
                    || id.contains("plugin") || id.contains("game") || id.contains("fitgirl")
                    || csvDomain.contains("vst") || csvDomain.contains("looptorrent") || csvDomain.contains("blueroms")
                    || csvDomain.contains("rutor") || csvDomain.contains("pirate") || csvDomain.contains("tpb")
                    || csvDomain.contains("kickass");
            case BOOKS_AUDIO:
                if (isAdult) return false;
                return BOOKS_AUDIO_IDS.contains(id) || id.contains("book") || id.contains("epub")
                    || id.contains("audio") || id.contains("music")
                    || csvDomain.contains("vst") || csvDomain.contains("looptorrent")
                    || csvDomain.contains("rutor") || csvDomain.contains("pirate") || csvDomain.contains("tpb");
            default:
                return true;
        }
    }

    /** Count how many runnable sources match a preset. */
    public static int count(List<SearchCore.Source> sources, Preset preset) {
        return count(sources, preset, null);
    }

    /** Count how many runnable sources match a preset using an optional observed fast pool. */
    public static int count(List<SearchCore.Source> sources, Preset preset, Set<String> verifiedFastIds) {
        int n = 0;
        if (sources == null) return 0;
        for (SearchCore.Source s : sources) if (matches(s, preset, verifiedFastIds)) n++;
        return n;
    }

    /** Filter runnable sources by preset while preserving order. */
    public static List<SearchCore.Source> filter(List<SearchCore.Source> sources, Preset preset) {
        return filter(sources, preset, null);
    }

    /** Filter runnable sources by preset with optional observed fast pool while preserving order. */
    public static List<SearchCore.Source> filter(List<SearchCore.Source> sources, Preset preset, Set<String> verifiedFastIds) {
        List<SearchCore.Source> out = new ArrayList<>();
        if (sources == null) return out;
        for (SearchCore.Source s : sources) if (matches(s, preset, verifiedFastIds)) out.add(s);
        return out;
    }

    /** Curated diverse probe candidates used by one-tap connectivity health check. */
    public static List<SearchCore.Source> probeCandidates(List<SearchCore.Source> sources, int limit) {
        List<SearchCore.Source> out = new ArrayList<>();
        if (sources == null || limit <= 0) return out;
        Set<String> seen = new HashSet<>();
        for (SearchCore.Source s : sources) {
            if (s != null && s.isRunnable() && FAST_IDS.contains(s.id().toLowerCase(Locale.ROOT)) && seen.add(s.id())) {
                out.add(s);
                if (out.size() >= limit) return out;
            }
        }
        for (SearchCore.Source s : sources) {
            if (s != null && s.isRunnable() && s.enabledByDefault() && seen.add(s.id())) {
                out.add(s);
                if (out.size() >= limit) return out;
            }
        }
        return out;
    }

    /** Ignore parenthetical UI annotations like "（西班牙语）" / "（app 镜像）" / "· 目录项" when detecting CJK sites. */
    static boolean hasChineseBaseLabel(String rawLabel) {
        if (rawLabel == null || rawLabel.isEmpty()) return false;
        String s = rawLabel.trim();
        if (s.startsWith("[CSV] ")) s = s.substring(6).trim();
        int pipe = s.indexOf(" | ");
        if (pipe >= 0) s = s.substring(0, pipe);
        int dot = s.indexOf(" · ");
        if (dot >= 0) s = s.substring(0, dot);
        StringBuilder base = new StringBuilder(s.length());
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(' || c == '（') depth++;
            else if (c == ')' || c == '）') { if (depth > 0) depth--; }
            else if (depth == 0) base.append(c);
        }
        return containsChinese(base.toString());
    }

    private static boolean containsChinese(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }
}
