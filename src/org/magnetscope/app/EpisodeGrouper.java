package org.magnetscope.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java series / anime episode detector and grouper.
 * Collapses duplicate quality/subbing encodes of the same episode (e.g. S01E01, 第01集, EP01, [08])
 * while preserving the user's chosen sort order, isolating distinct shows and seasons, and leaving
 * non-episodic torrents untouched.
 */
public final class EpisodeGrouper {
    private EpisodeGrouper() {}

    private static final Pattern PAT_SE = Pattern.compile("(?i)(?:^|[^a-z0-9])S(\\d{1,2})[\\s._-]*E(\\d{1,3})(?:[\\s._-]*(?:-|~|–)E?(\\d{1,3}))?(?![0-9])");
    private static final Pattern PAT_NXM = Pattern.compile("(?i)(?:^|[^a-z0-9])(\\d{1,2})x(\\d{2,3})(?:-(?:\\d{1,2}x)?(\\d{2,3}))?(?![0-9])");
    private static final Pattern PAT_CJK_EP = Pattern.compile("第\\s*([0-9零〇一二两三四五六七八九十百千]{1,8})(?:\\s*[-~–]\\s*([0-9零〇一二两三四五六七八九十百千]{1,8}))?\\s*[集话話期回]");
    private static final Pattern PAT_EP = Pattern.compile("(?i)(?:^|[^a-z0-9])(?:EP|Episode)[\\s._-]?(\\d{1,4})(?:[\\s._-]*(?:-|~|–)(?:EP)?(\\d{1,4}))?(?![0-9])");
    private static final Pattern PAT_OVA_SP = Pattern.compile("(?i)(?:^|[^a-z0-9])(OVA|OAD|SP|Special)(?!\\s*(?:edition|features?|cut|release|pack|collector|extended|bonus|soundtrack|ost|issue|report)\\b)[\\s._\\[\\]【】-]*(\\d{1,2})?(?=[^a-z0-9]|$)");
    private static final Pattern PAT_SEASON_PACK = Pattern.compile("(?i)(?:^|[^a-z0-9])S(\\d{1,2})(?=[\\s._\\-\\]]|$)|第\\s*([0-9零〇一二两三四五六七八九十]{1,4})\\s*季|全\\s*([0-9零〇一二两三四五六七八九十百千]{1,8})\\s*[集话話]");
    private static final Pattern PAT_SEASON_HINT = Pattern.compile("(?i)(?:(?:^|[^a-z0-9])S(\\d{1,2})(?=[\\s._\\-\\]第]|$)|Season[\\s._-]*(\\d{1,2})(?![0-9])|(\\d{1,2})(?:st|nd|rd|th)[\\s._-]+Season|第\\s*([0-9零〇一二两三四五六七八九十]{1,4})\\s*季)");
    private static final Pattern PAT_ANIME_BRACKET = Pattern.compile(
        "(?i)(?:\\[(\\d{2,3})(?:v\\d)?(?:\\s*[-~–]\\s*(\\d{2,3}))?\\]|【(\\d{2,3})(?:v\\d)?(?:\\s*[-~–]\\s*(\\d{2,3}))?】|\\s-\\s(\\d{2,3})(?:v\\d)?(?:\\s*[-~–]\\s*(\\d{2,3}))?(?=\\s*(?:\\[|【|\\(|v\\d|1080|720|2160|480|4k|uhd|web|bd|aac|flac|x26|h26|hevc|av1|\\.(?:mkv|mp4|avi)|$)))(?!\\s*(?:bit|gb|mb|tb|kb|hz|fps|x\\d))");
    private static final Pattern PAT_NON_EPISODIC_SOFTWARE = Pattern.compile(
        "(?i)(?:\\.(?:iso|dmg|exe|msi|deb|rpm|img|ova|vhd|flac|mp3|wav|ape|m4a|m4b|ogg|opus|epub|pdf|mobi|azw3|cbz|cbr)|\\b(?:amd64|x86_64|i386|i686|arm64|aarch64|ubuntu|debian|fedora|centos|linux|windows|macos|win10|win11|win7|winxp|office|sql[\\s._-]*server|service[\\s._-]*pack|sharepoint|exchange|visual[\\s._-]*studio|flac|mp3|320kbps)\\b)");
    private static final Pattern PAT_HARDWARE_OR_ICON = Pattern.compile(
        "(?i)\\b(?:galaxy[\\s._-]+s\\d{1,2}|audi[\\s._-]+s\\d{1,2}|geforce|radeon|thinkpad|icons?|cursors?|sprites?|textures?)\\b");
    private static final Pattern PAT_ICON_DIMENSION = Pattern.compile(
        "(?i)(?:^|[^a-z0-9])(?:16|24|32|48|64|128|256|512)x(?:16|24|32|48|64|128|256|512)(?![0-9])");
    private static final Pattern PAT_MEDIA_EXT = Pattern.compile("(?i)\\.(?:mkv|mp4|avi|mov|wmv|flv|ts|m2ts|rmvb|webm|iso|zip|rar|7z)$");
    private static final Pattern PAT_LEADING_GROUPS = Pattern.compile("^(?:\\s*(?:\\[[^\\]]{1,36}\\]|【[^】]{1,36}】|\\([^)]{1,24}\\)))+");
    private static final Pattern PAT_BRACKET_GROUP = Pattern.compile("\\[([^\\]]{1,60})\\]|【([^】]{1,60})】");
    private static final Pattern PAT_META_ONLY_BRACKET = Pattern.compile(
        "(?i)^(?:\\d{1,4}(?:v\\d)?(?:[-~–]\\d{1,4})?|s\\d{1,2}(?:e\\d{1,3})?|ep?\\d{1,4}|ova\\d*|oad\\d*|sp\\d*|special\\d*|第[0-9零〇一二两三四五六七八九十百千]{1,8}[集话話期回季]|2160p|1080[pi]|720p|480p|4k|uhd|hdr10?\\+?|hevc|av1|x264|x265|10bit|8bit|aac|flac|mp4|mkv|bdrip|webrip|web-dl|cht|chs|gb|big5|简繁.*|简体.*|繁体.*|中字.*|内嵌.*|内封.*|双语.*)$");
    private static final Pattern[] CUT_PATTERNS = {
        PAT_SE, PAT_NXM, PAT_CJK_EP, PAT_EP, PAT_OVA_SP, PAT_SEASON_PACK, PAT_SEASON_HINT, PAT_ANIME_BRACKET
    };
    private static final Pattern[] BRACKET_CUT_PATTERNS = {
        PAT_SE, PAT_CJK_EP, PAT_EP, PAT_SEASON_HINT
    };

    public static final class EpisodeTag {
        public final String key;
        public final String label;

        EpisodeTag(String key, String label) {
            this.key = key;
            this.label = label;
        }
    }

    public static final class Group {
        public final SearchCore.Result primary;
        public final EpisodeTag episode;
        public final List<SearchCore.Result> variants;
        public final boolean sameTitleGroup;

        Group(SearchCore.Result primary, EpisodeTag episode, List<SearchCore.Result> variants) {
            this(primary, episode, variants, false);
        }

        Group(SearchCore.Result primary, EpisodeTag episode, List<SearchCore.Result> variants, boolean sameTitleGroup) {
            this.primary = primary;
            this.episode = episode;
            this.variants = Collections.unmodifiableList(variants);
            this.sameTitleGroup = sameTitleGroup;
        }

        public int extraCount() {
            return Math.max(0, variants.size() - 1);
        }
    }

    /** Cached per-Result lookup invalidated automatically if Result.title mutates after merge. */
    static EpisodeTag tagFor(SearchCore.Result r) {
        if (r == null) return null;
        String raw = r.title == null ? "" : r.title;
        if (r.episodeTagComputed && raw.equals(r.episodeTagSource)) return r.episodeTagCache;
        EpisodeTag tag = parseEpisodeTag(raw);
        r.episodeTagSource = raw;
        r.episodeTagCache = tag;
        r.episodeTagComputed = true;
        return tag;
    }

    /** Cached per-Result series bucket key so repeated UI renders never re-run regex/ICU normalization. */
    static String seriesBucketKey(SearchCore.Result r) {
        if (r == null) return "";
        EpisodeTag tag = tagFor(r);
        if (tag == null) return "";
        String raw = r.title == null ? "" : r.title;
        if (raw.equals(r.seriesBucketSource) && r.seriesBucketCache != null) return r.seriesBucketCache;
        String computed = seriesBucketKey(raw, tag);
        r.seriesBucketSource = raw;
        r.seriesBucketCache = computed;
        return computed;
    }

    /** Cached per-Result exact-title key for O(1) same-title archiving. */
    static String exactTitleKey(SearchCore.Result r) {
        if (r == null) return "";
        String raw = r.title == null ? "" : r.title;
        if (raw.equals(r.exactTitleSource) && r.exactTitleCache != null) return r.exactTitleCache;
        String computed = exactTitleKey(raw);
        r.exactTitleSource = raw;
        r.exactTitleCache = computed;
        return computed;
    }

    /** Extract a canonical episode tag from a torrent title, or null if non-episodic. */
    public static EpisodeTag parseEpisodeTag(String title) {
        if (title == null || title.isEmpty()) return null;
        int len = title.length();
        boolean hasDigit = false, hasS = false, hasX = false, hasE = false, hasO = false, hasDi = false, hasQuan = false, hasJi = false, hasBracketOrDash = false;
        for (int i = 0; i < len; i++) {
            char c = title.charAt(i);
            if (c >= '0' && c <= '9') hasDigit = true;
            else if (c == 's' || c == 'S') hasS = true;
            else if (c == 'x' || c == 'X') hasX = true;
            else if (c == 'e' || c == 'E') hasE = true;
            else if (c == 'o' || c == 'O') hasO = true;
            else if (c == '第') hasDi = true;
            else if (c == '季') hasJi = true;
            else if (c == '全') hasQuan = true;
            else if (c == '[' || c == '【' || c == '-') hasBracketOrDash = true;
        }
        if (!hasDigit && !hasJi && !hasDi && !hasQuan && !hasO && !hasS) return null;

        if (hasS && hasE) {
            Matcher m = PAT_SE.matcher(title);
            if (m.find()) {
                int s = parseSafeInt(m.group(1));
                int e = parseSafeInt(m.group(2));
                int eEnd = parseSafeInt(m.group(3));
                if (s >= 0 && e >= 0) {
                    if (eEnd > e) {
                        String lbl = String.format(Locale.ROOT, "S%02dE%02d-%02d", s, e, eEnd);
                        return new EpisodeTag(lbl, lbl);
                    }
                    String lbl = String.format(Locale.ROOT, "S%02dE%02d", s, e);
                    return new EpisodeTag(lbl, lbl);
                }
            }
        }

        if (hasX) {
            Matcher m = PAT_NXM.matcher(title);
            if (m.find()) {
                int s = parseSafeInt(m.group(1));
                int e = parseSafeInt(m.group(2));
                int eEnd = parseSafeInt(m.group(3));
                if (s >= 1 && s <= 50 && e >= 0 && e <= 999
                        && !(s == e && (s == 16 || s == 24 || s == 32 || s == 48 || s == 64))
                        && !(PAT_ICON_DIMENSION.matcher(title).find() && PAT_HARDWARE_OR_ICON.matcher(title).find())) {
                    if (eEnd > e) {
                        String lbl = String.format(Locale.ROOT, "S%02dE%02d-%02d", s, e, eEnd);
                        return new EpisodeTag(lbl, lbl);
                    }
                    String lbl = String.format(Locale.ROOT, "S%02dE%02d", s, e);
                    return new EpisodeTag(lbl, lbl);
                }
            }
        }

        int seasonHint = (hasS || hasJi) ? detectSeasonHint(title) : -1;

        if (hasDi) {
            Matcher m = PAT_CJK_EP.matcher(title);
            if (m.find()) {
                int e = parseCjkOrDigits(m.group(1));
                int eEnd = parseCjkOrDigits(m.group(2));
                if (e >= 0 && e <= 5000) {
                    if (eEnd > e) {
                        String key = seasonHint >= 0
                            ? String.format(Locale.ROOT, "S%02dE%02d-%02d", seasonHint, e, eEnd)
                            : String.format(Locale.ROOT, "EP%02d-%02d", e, eEnd);
                        String lbl = seasonHint >= 0
                            ? String.format(Locale.ROOT, "S%02d·%d-%d集", seasonHint, e, eEnd)
                            : ("第" + e + "-" + eEnd + "集");
                        return new EpisodeTag(key, lbl);
                    }
                    if (seasonHint >= 0) {
                        String key = String.format(Locale.ROOT, "S%02dE%02d", seasonHint, e);
                        return new EpisodeTag(key, String.format(Locale.ROOT, "S%02d·第%d集", seasonHint, e));
                    }
                    String key = String.format(Locale.ROOT, "EP%02d", e);
                    return new EpisodeTag(key, "第" + e + "集");
                }
            }
        }

        if (hasE) {
            Matcher m = PAT_EP.matcher(title);
            if (m.find()) {
                int e = parseSafeInt(m.group(1));
                int eEnd = parseSafeInt(m.group(2));
                if (e >= 0 && e <= 5000) {
                    if (eEnd > e) {
                        String lbl = seasonHint >= 0
                            ? String.format(Locale.ROOT, "S%02dE%02d-%02d", seasonHint, e, eEnd)
                            : String.format(Locale.ROOT, "EP%02d-%02d", e, eEnd);
                        return new EpisodeTag(lbl, lbl);
                    }
                    String lbl = seasonHint >= 0
                        ? String.format(Locale.ROOT, "S%02dE%02d", seasonHint, e)
                        : String.format(Locale.ROOT, "EP%02d", e);
                    return new EpisodeTag(lbl, lbl);
                }
            }
        }

        if ((hasO || hasS) && !PAT_NON_EPISODIC_SOFTWARE.matcher(title).find()) {
            Matcher om = PAT_OVA_SP.matcher(title);
            if (om.find()) {
                String kindRaw = om.group(1).toUpperCase(Locale.ROOT);
                String kind = kindRaw.startsWith("SP") ? "SP" : kindRaw;
                int num = parseSafeInt(om.group(2));
                String lbl = num >= 0 ? String.format(Locale.ROOT, "%s%02d", kind, num) : kind;
                return new EpisodeTag(lbl, lbl);
            }
        }

        if (hasBracketOrDash && !PAT_NON_EPISODIC_SOFTWARE.matcher(title).find()) {
            Matcher m = PAT_ANIME_BRACKET.matcher(title);
            while (m.find()) {
                int end = m.end();
                if (end < title.length() && title.charAt(end) == '.') continue;
                String gStart = m.group(1) != null ? m.group(1) : (m.group(3) != null ? m.group(3) : m.group(5));
                String gEnd = m.group(1) != null ? m.group(2) : (m.group(3) != null ? m.group(4) : m.group(6));
                int n = parseSafeInt(gStart);
                int nEnd = parseSafeInt(gEnd);
                if (n >= 1 && n <= 999 && !isCommonTechnicalNumber(n)) {
                    if (nEnd > n && nEnd <= 999) {
                        String lbl = seasonHint >= 0
                            ? String.format(Locale.ROOT, "S%02dE%02d-%02d", seasonHint, n, nEnd)
                            : String.format(Locale.ROOT, "EP%02d-%02d", n, nEnd);
                        return new EpisodeTag(lbl, lbl);
                    }
                    String lbl = seasonHint >= 0
                        ? String.format(Locale.ROOT, "S%02dE%02d", seasonHint, n)
                        : String.format(Locale.ROOT, "EP%02d", n);
                    return new EpisodeTag(lbl, lbl);
                }
            }
        }

        if ((hasS || hasJi || hasQuan) && !PAT_NON_EPISODIC_SOFTWARE.matcher(title).find()
                && !PAT_HARDWARE_OR_ICON.matcher(title).find()) {
            Matcher m = PAT_SEASON_PACK.matcher(title);
            if (m.find()) {
                String sStr = m.group(1);
                String cjkSeason = m.group(2);
                if (sStr != null || cjkSeason != null) {
                    int s = sStr != null ? parseSafeInt(sStr) : parseCjkOrDigits(cjkSeason);
                    if (s >= 1 && s <= 50) {
                        String key = String.format(Locale.ROOT, "SEASON%02d", s);
                        return new EpisodeTag(key, String.format(Locale.ROOT, "S%02d合集", s));
                    }
                } else {
                    int total = parseCjkOrDigits(m.group(3));
                    if (total >= 2) {
                        return new EpisodeTag("COMPLETE_" + total, "全" + total + "集");
                    }
                }
            }
        }
        return null;
    }

    private static int detectSeasonHint(String title) {
        Matcher m = PAT_SEASON_HINT.matcher(title);
        if (!m.find()) return -1;
        for (int g = 1; g <= 3; g++) {
            String d = m.group(g);
            if (d != null) {
                int s = parseSafeInt(d);
                return (s >= 0 && s <= 50) ? s : -1;
            }
        }
        String cjk = m.group(4);
        if (cjk != null) {
            int s = parseCjkOrDigits(cjk);
            return (s >= 0 && s <= 50) ? s : -1;
        }
        return -1;
    }

    private static int cjkDigitVal(char c) {
        switch (c) {
            case '零': case '〇': return 0;
            case '一': return 1;
            case '二': case '两': return 2;
            case '三': return 3;
            case '四': return 4;
            case '五': return 5;
            case '六': return 6;
            case '七': return 7;
            case '八': return 8;
            case '九': return 9;
            default: return -1;
        }
    }

    static int parseCjkOrDigits(String s) {
        if (s == null || s.isEmpty()) return -1;
        int plain = parseSafeInt(s);
        if (plain >= 0) return plain;
        // Pure positional CJK digits like "零一" or "一二"
        boolean allDigits = true;
        int posVal = 0;
        for (int i = 0; i < s.length(); i++) {
            int d = cjkDigitVal(s.charAt(i));
            if (d < 0) { allDigits = false; break; }
            posVal = posVal * 10 + d;
        }
        if (allDigits) return posVal;
        int total = 0, current = 0;
        boolean any = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int d = cjkDigitVal(c);
            if (d >= 0) {
                current = d;
                any = true;
            } else if (c == '千') {
                total += (current == 0 ? 1 : current) * 1000;
                current = 0;
                any = true;
            } else if (c == '百') {
                total += (current == 0 ? 1 : current) * 100;
                current = 0;
                any = true;
            } else if (c == '十') {
                total += (current == 0 ? 1 : current) * 10;
                current = 0;
                any = true;
            } else {
                return -1;
            }
        }
        return any ? (total + current) : -1;
    }

    private static boolean isCommonTechnicalNumber(int n) {
        return n == 264 || n == 265 || n == 420 || n == 422 || n == 444
            || n == 480 || n == 540 || n == 576 || n == 720 || n == 1080;
    }

    /** Build a series-scoped bucket key so S01E01 or [08].mkv of different shows/seasons never collide. */
    static String seriesBucketKey(String rawTitle, EpisodeTag tag) {
        if (tag == null) return "";
        String noExt = rawTitle == null ? "" : PAT_MEDIA_EXT.matcher(rawTitle.trim()).replaceFirst("").trim();
        if (!noExt.isEmpty()) {
            String stripped = PAT_LEADING_GROUPS.matcher(noExt).replaceFirst("").trim();
            String candidate;
            if (countAlnumCjk(stripped) >= 2) {
                candidate = stripped;
                int cut = candidate.length();
                int leadingTagEnd = -1;
                for (Pattern p : CUT_PATTERNS) {
                    Matcher m = p.matcher(candidate);
                    if (m.find()) {
                        if (m.start() > 0 && m.start() < cut) cut = m.start();
                        else if (m.start() == 0 && m.end() > leadingTagEnd) leadingTagEnd = m.end();
                    }
                }
                if (cut < candidate.length()) {
                    candidate = candidate.substring(0, cut);
                } else if (leadingTagEnd > 0 && leadingTagEnd < candidate.length()) {
                    candidate = candidate.substring(leadingTagEnd);
                }
            } else {
                // Fully-bracketed anime release like "[桜都字幕组][葬送的芙莉莲][08][1080P].mkv" -> rescue bracket #2!
                candidate = rescueBracketSeriesTitle(noExt);
                if (candidate.isEmpty()) candidate = noExt;
            }
            String prefix = SearchCore.foldedText(candidate);
            int slash = prefix.indexOf(" / ");
            if (slash > 1) prefix = prefix.substring(0, slash);
            StringBuilder clean = new StringBuilder(prefix.length());
            for (int i = 0; i < prefix.length(); ) {
                int cp = prefix.codePointAt(i);
                if (Character.isLetterOrDigit(cp)) clean.appendCodePoint(cp);
                i += Character.charCount(cp);
            }
            if (clean.length() > 0) return clean.toString() + "|" + tag.key;
        }
        return "_|" + tag.key;
    }

    private static int countAlnumCjk(String s) {
        if (s == null || s.isEmpty()) return 0;
        int n = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (Character.isLetterOrDigit(cp)) n++;
            i += Character.charCount(cp);
        }
        return n;
    }

    private static String rescueBracketSeriesTitle(String noExt) {
        Matcher m = PAT_BRACKET_GROUP.matcher(noExt);
        List<String> groups = new ArrayList<>();
        while (m.find()) {
            String g = m.group(1) != null ? m.group(1) : m.group(2);
            if (g != null && !g.trim().isEmpty()) groups.add(g.trim());
        }
        if (groups.size() < 2) return "";
        for (int i = 1; i < groups.size(); i++) {
            String cand = groups.get(i);
            if (PAT_META_ONLY_BRACKET.matcher(cand).matches()) continue;
            int cut = cand.length();
            for (Pattern p : BRACKET_CUT_PATTERNS) {
                Matcher pm = p.matcher(cand);
                if (pm.find() && pm.start() > 0 && pm.start() < cut) cut = pm.start();
            }
            cand = cand.substring(0, cut).trim();
            if (countAlnumCjk(cand) >= 2) return cand;
        }
        return "";
    }

    private static int parseSafeInt(String s) {
        if (s == null || s.isEmpty()) return -1;
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return -1; }
    }

    /**
     * Group sorted results by canonical series + episode tag while preserving exact primary ordering.
     * Singletons (non-episodic items or unique episodes) appear unchanged in place.
     */
    public static List<Group> group(List<SearchCore.Result> sorted) {
        return group(sorted, false, null);
    }

    @SuppressWarnings("unchecked")
    private static void appendBucket(Map<String, Object> buckets, Map<String, Integer> slots,
                                     List<Group> out, String key, SearchCore.Result r) {
        Object existing = buckets.get(key);
        if (existing == null) {
            buckets.put(key, r);
            slots.put(key, out.size());
            out.add(null);
        } else if (existing instanceof SearchCore.Result) {
            List<SearchCore.Result> list = new ArrayList<>(4);
            list.add((SearchCore.Result) existing);
            list.add(r);
            buckets.put(key, list);
        } else {
            ((List<SearchCore.Result>) existing).add(r);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<SearchCore.Result> materializeBucket(Object val, Set<String> deadKeys, boolean hasDead) {
        if (val instanceof SearchCore.Result) {
            return Collections.singletonList((SearchCore.Result) val);
        }
        return partitionDeadIfNeeded((List<SearchCore.Result>) val, deadKeys, hasDead);
    }

    /**
     * Episode grouping with optional exact-same-title archiving for non-episodic items (movies, ISOs, books)
     * and dead-hash demotion within multi-variant buckets.
     */
    public static List<Group> group(List<SearchCore.Result> sorted, boolean archiveSameTitleNonEpisodic, Set<String> deadKeys) {
        if (sorted == null || sorted.isEmpty()) return Collections.emptyList();
        boolean hasDead = deadKeys != null && !deadKeys.isEmpty();
        int cap = Math.min(sorted.size() * 4 / 3 + 4, 4096);
        List<Group> result = new ArrayList<>(sorted.size());
        Map<String, Object> episodeBuckets = new LinkedHashMap<>(cap);
        Map<String, EpisodeTag> episodeTags = new LinkedHashMap<>(cap);
        Map<String, Integer> groupSlot = new LinkedHashMap<>(cap);

        Map<String, Object> titleBuckets = archiveSameTitleNonEpisodic ? new LinkedHashMap<String, Object>(cap) : null;
        Map<String, Integer> titleSlots = archiveSameTitleNonEpisodic ? new LinkedHashMap<String, Integer>(cap) : null;

        for (SearchCore.Result r : sorted) {
            if (r == null) continue;
            EpisodeTag tag = tagFor(r);
            if (tag == null) {
                if (archiveSameTitleNonEpisodic) {
                    String tk = exactTitleKey(r);
                    if (!tk.isEmpty()) {
                        appendBucket(titleBuckets, titleSlots, result, tk, r);
                        continue;
                    }
                }
                result.add(new Group(r, null, Collections.singletonList(r)));
                continue;
            }
            String bucketKey = seriesBucketKey(r);
            if (!episodeTags.containsKey(bucketKey)) episodeTags.put(bucketKey, tag);
            appendBucket(episodeBuckets, groupSlot, result, bucketKey, r);
        }
        for (Map.Entry<String, Integer> entry : groupSlot.entrySet()) {
            String key = entry.getKey();
            List<SearchCore.Result> bucket = materializeBucket(episodeBuckets.get(key), deadKeys, hasDead);
            result.set(entry.getValue(), new Group(bucket.get(0), episodeTags.get(key), bucket));
        }
        if (archiveSameTitleNonEpisodic) {
            for (Map.Entry<String, Integer> entry : titleSlots.entrySet()) {
                List<SearchCore.Result> bucket = materializeBucket(titleBuckets.get(entry.getKey()), deadKeys, hasDead);
                result.set(entry.getValue(), new Group(bucket.get(0), null, bucket, bucket.size() > 1));
            }
        }
        return result;
    }

    private static List<SearchCore.Result> partitionDeadIfNeeded(List<SearchCore.Result> bucket, Set<String> deadKeys, boolean hasDead) {
        if (!hasDead || bucket.size() <= 1) return bucket;
        List<SearchCore.Result> alive = new ArrayList<>(bucket.size());
        List<SearchCore.Result> dead = new ArrayList<>();
        for (SearchCore.Result item : bucket) {
            if (deadKeys.contains(item.key)) dead.add(item);
            else alive.add(item);
        }
        if (!alive.isEmpty() && !dead.isEmpty()) {
            alive.addAll(dead);
            return alive;
        }
        return bucket;
    }

    /** Count how many duplicate episode rows would be collapsed if episode grouping is turned on. */
    public static int collapsibleCount(List<SearchCore.Result> sorted) {
        if (sorted == null || sorted.size() < 2) return 0;
        Map<String, Integer> seen = new LinkedHashMap<>();
        int extra = 0;
        for (SearchCore.Result r : sorted) {
            if (r == null) continue;
            EpisodeTag tag = tagFor(r);
            if (tag == null) continue;
            String bucketKey = seriesBucketKey(r);
            Integer prev = seen.get(bucketKey);
            if (prev == null) seen.put(bucketKey, 1);
            else {
                seen.put(bucketKey, prev + 1);
                extra++;
            }
        }
        return extra;
    }

    /**
     * Exact same-title normalization key for archiving identical torrent titles that carry
     * different magnet InfoHashes (trim + collapse internal whitespace + lowercase).
     * Never merges blank, bare-hash, or generic placeholder titles.
     */
    public static String exactTitleKey(String title) {
        if (title == null) return "";
        int len = title.length();
        StringBuilder sb = new StringBuilder(len);
        boolean prevSpace = true;
        for (int i = 0; i < len; i++) {
            char c = title.charAt(i);
            if (Character.isWhitespace(c)) {
                if (!prevSpace) {
                    sb.append(' ');
                    prevSpace = true;
                }
            } else {
                sb.append(Character.toLowerCase(c));
                prevSpace = false;
            }
        }
        int end = sb.length();
        if (end > 0 && sb.charAt(end - 1) == ' ') sb.setLength(end - 1);
        String key = sb.toString();
        if (key.length() < 2
                || key.startsWith("urn:btih:") || key.startsWith("urn:btmh:")
                || SearchCore.isHex40(key) || SearchCore.isBase32_32(key) || SearchCore.isBtmhHex68(key)
                || "剪贴板磁链".equals(key) || "导入的磁力".equals(key)
                || "未命名种子".equals(key) || "未知资源".equals(key)
                || key.startsWith("哈希 ")) {
            return "";
        }
        return key;
    }

    /**
     * Archive results whose normalized title is strictly identical but whose magnet hashes differ.
     */
    public static List<Group> groupByExactTitle(List<SearchCore.Result> sorted) {
        return groupByExactTitle(sorted, null);
    }

    /**
     * Same-title archiving with optional user-marked dead-hash demotion: within each archived group,
     * hashes not marked dead float ahead of dead hashes while preserving relative order among each subset.
     */
    public static List<Group> groupByExactTitle(List<SearchCore.Result> sorted, Set<String> deadKeys) {
        if (sorted == null || sorted.isEmpty()) return Collections.emptyList();
        boolean hasDead = deadKeys != null && !deadKeys.isEmpty();
        int cap = Math.min(sorted.size() * 4 / 3 + 4, 4096);
        List<Group> out = new ArrayList<>(sorted.size());
        Map<String, Object> buckets = new LinkedHashMap<>(cap);
        Map<String, Integer> slots = new LinkedHashMap<>(cap);

        for (SearchCore.Result r : sorted) {
            if (r == null) continue;
            String tk = exactTitleKey(r);
            if (tk.isEmpty()) {
                out.add(new Group(r, null, Collections.singletonList(r), false));
                continue;
            }
            appendBucket(buckets, slots, out, tk, r);
        }
        for (Map.Entry<String, Integer> e : slots.entrySet()) {
            List<SearchCore.Result> bucket = materializeBucket(buckets.get(e.getKey()), deadKeys, hasDead);
            out.set(e.getValue(), new Group(bucket.get(0), null, bucket, bucket.size() > 1));
        }
        return out;
    }

    /** Count how many exact-same-title alternate magnet rows would be archived together. */
    public static int sameTitleCollapsibleCount(List<SearchCore.Result> sorted) {
        if (sorted == null || sorted.size() < 2) return 0;
        java.util.HashSet<String> seen = new java.util.HashSet<>(sorted.size());
        int extra = 0;
        for (SearchCore.Result r : sorted) {
            if (r == null) continue;
            String tk = exactTitleKey(r);
            if (tk.isEmpty()) continue;
            if (!seen.add(tk)) extra++;
        }
        return extra;
    }
}
