package org.magnetscope.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java magnet search toolkit: tracker enrichment/inspection, clipboard batch extraction,
 * release quality tag extraction, anti-spam heuristics, inline query operators, and local filtering.
 */
public final class MagnetToolkit {
    private MagnetToolkit() {}

    /** Curated public open BitTorrent trackers used only when the user opts into tracker enrichment. */
    public static final List<String> DEFAULT_PUBLIC_TRACKERS = Collections.unmodifiableList(Arrays.asList(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://tracker.openbittorrent.com:6969/announce",
        "udp://explodie.org:6969/announce",
        "udp://tracker.tiny-vps.com:6969/announce",
        "udp://open.demonii.com:1337/announce",
        "https://tracker.moeking.me:443/announce",
        "udp://bt1.archive.org:6969/announce"
    ));

    private static final Pattern MAGNET_SCAN = Pattern.compile("(?i)magnet:\\?[^\\s\"'<>\\]\\)`{}|\\\\）】（「」『』《》“”‘’、，。；]+");
    private static final Pattern BTMH68_SCAN = Pattern.compile("(?i)(?<![a-f0-9])1220[a-f0-9]{64}(?![a-f0-9])");
    private static final Pattern HEX40_SCAN = Pattern.compile("(?i)(?<![a-f0-9])[a-f0-9]{40}(?![a-f0-9])");
    private static final Pattern BASE32_UPPER_SCAN = Pattern.compile("(?<![A-Za-z0-9_/-])[A-Z2-7]{32}(?![A-Za-z0-9_/=-])");

    /** Zero-allocation count of `tr=` parameters in a normalized magnet URI (used on UI cards). */
    public static int countTrackers(String magnet) {
        if (magnet == null || magnet.length() < 12) return 0;
        int count = 0, len = magnet.length(), pos = 8;
        while (pos < len) {
            int amp = magnet.indexOf('&', pos);
            int end = amp < 0 ? len : amp;
            if (end - pos > 3 && magnet.regionMatches(true, pos, "tr=", 0, 3)) count++;
            if (amp < 0) break;
            pos = amp + 1;
        }
        return count;
    }

    /** Extract deduplicated decoded tracker URLs from a magnet URI. */
    public static List<String> extractTrackers(String magnet) {
        if (magnet == null || magnet.length() < 8 || !magnet.regionMatches(true, 0, "magnet:?", 0, 8)) {
            return Collections.emptyList();
        }
        Set<String> trackers = new LinkedHashSet<>();
        int len = magnet.length();
        int pos = 8;
        while (pos <= len) {
            int amp = magnet.indexOf('&', pos);
            int end = amp < 0 ? len : amp;
            if (end - pos > 3 && magnet.regionMatches(true, pos, "tr=", 0, 3)) {
                try {
                    String decoded = SearchCore.decode(magnet.substring(pos + 3, end)).trim();
                    if (!decoded.isEmpty()) trackers.add(decoded);
                } catch (IllegalArgumentException ignored) { }
            }
            if (amp < 0) break;
            pos = amp + 1;
        }
        return new ArrayList<>(trackers);
    }

    /** Return the bare 40-char BTIH hex or 1220... BTMH hash from a normalized magnet URI. */
    public static String extractInfoHash(String magnet) {
        if (magnet == null) return "";
        try {
            String id = SearchCore.identity(SearchCore.normalizeMagnet(magnet));
            if (id.startsWith("urn:btih:")) return id.substring(9);
            if (id.startsWith("urn:btmh:")) return id.substring(9);
            return id;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /** Strip all tracker/webseed parameters leaving only normalized xt= and dn=. */
    public static String stripTrackers(String magnet) {
        String norm = SearchCore.normalizeMagnet(magnet);
        int len = norm.length();
        int pos = 8;
        StringBuilder out = new StringBuilder("magnet:?");
        boolean first = true;
        while (pos <= len) {
            int amp = norm.indexOf('&', pos);
            int end = amp < 0 ? len : amp;
            if (norm.regionMatches(pos, "xt=", 0, 3) || norm.regionMatches(pos, "dn=", 0, 3)) {
                if (!first) out.append('&');
                out.append(norm, pos, end);
                first = false;
            }
            if (amp < 0) break;
            pos = amp + 1;
        }
        return out.toString();
    }

    private static final int MAX_ENRICHED_LEN = 28000;

    /** Append public trackers without duplicating existing ones; stays within safe magnet length bounds. */
    public static String enrichWithTrackers(String magnet, List<String> extraTrackers) {
        if (magnet == null || magnet.isEmpty()) return "";
        String norm = SearchCore.normalizeMagnet(magnet);
        List<String> list = (extraTrackers == null || extraTrackers.isEmpty()) ? DEFAULT_PUBLIC_TRACKERS : extraTrackers;
        Set<String> existing = new LinkedHashSet<>();
        for (String t : extractTrackers(norm)) existing.add(normalizeTrackerForDedup(t));
        StringBuilder out = new StringBuilder(norm);
        for (String raw : list) {
            if (raw == null) continue;
            String tr = raw.trim();
            if (tr.isEmpty()) continue;
            if (!tr.startsWith("udp://") && !tr.startsWith("http://") && !tr.startsWith("https://") && !tr.startsWith("wss://")) continue;
            String dedupKey = normalizeTrackerForDedup(tr);
            if (existing.add(dedupKey)) {
                String encoded = "&tr=" + SearchCore.enc(tr);
                if (out.length() + encoded.length() > MAX_ENRICHED_LEN) break;
                out.append(encoded);
            }
        }
        return out.toString();
    }

    private static String normalizeTrackerForDedup(String raw) {
        int schemeEnd = raw.indexOf("://");
        if (schemeEnd <= 0) return raw;
        int pathStart = raw.indexOf('/', schemeEnd + 3);
        if (pathStart < 0) return raw.toLowerCase(Locale.ROOT);
        String head = raw.substring(0, pathStart).toLowerCase(Locale.ROOT);
        String path = raw.substring(pathStart);
        while (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
        return head + path;
    }

    /** Cap excess tracker parameters so external downloader Intents never fail on oversized URIs. */
    public static String capTrackers(String magnet, int maxTrackers) {
        if (magnet == null || magnet.length() < 12 || maxTrackers < 0) return magnet == null ? "" : magnet;
        int len = magnet.length(), pos = 8, keptTr = 0;
        StringBuilder out = new StringBuilder("magnet:?");
        boolean first = true;
        while (pos <= len) {
            int amp = magnet.indexOf('&', pos);
            int end = amp < 0 ? len : amp;
            if (end > pos) {
                boolean isTr = end - pos > 3 && magnet.regionMatches(true, pos, "tr=", 0, 3);
                if (!isTr || keptTr < maxTrackers) {
                    if (!first) out.append('&');
                    out.append(magnet, pos, end);
                    first = false;
                    if (isTr) keptTr++;
                }
            }
            if (amp < 0) break;
            pos = amp + 1;
        }
        return out.toString();
    }

    /** Parse custom tracker lines entered by user (one URL per line or whitespace-separated). */
    public static List<String> parseCustomTrackers(String text) {
        if (text == null || text.trim().isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (String line : text.split("[\\r\\n\\s]+")) {
            String tr = line.trim();
            if (tr.startsWith("udp://") || tr.startsWith("http://") || tr.startsWith("https://") || tr.startsWith("wss://")) {
                out.add(tr);
            }
        }
        return out;
    }

    /** Parse user-configured global blocklist terms (newline, comma, or semicolon separated). */
    public static List<String> parseBlocklist(String raw) {
        if (raw == null || raw.trim().isEmpty()) return Collections.emptyList();
        Set<String> unique = new LinkedHashSet<>();
        for (String token : raw.split("[\\r\\n,，;；]+")) {
            String clean = SearchCore.foldedText(token).trim();
            if (!clean.isEmpty()) unique.add(clean);
        }
        return new ArrayList<>(unique);
    }

    /** True when a result's title or published filenames match any user-blocked keyword (short-circuits before folding filenames). */
    public static boolean matchesBlocklist(SearchCore.Result r, List<String> blockTerms) {
        if (r == null || blockTerms == null || blockTerms.isEmpty()) return false;
        String title = r.cachedFoldedTitle();
        for (int i = 0, n = blockTerms.size(); i < n; i++) {
            String term = blockTerms.get(i);
            if (term != null && !term.isEmpty() && title.contains(term)) return true;
        }
        if (r.sourceFileNames.isEmpty()) return false;
        String files = r.cachedFoldedFiles();
        if (files.isEmpty()) return false;
        for (int i = 0, n = blockTerms.size(); i < n; i++) {
            String term = blockTerms.get(i);
            if (term != null && !term.isEmpty() && files.contains(term)) return true;
        }
        return false;
    }

    /** Format public magnet results into a clean UTF-8 .txt export compatible with downloaders & re-import. */
    public static String formatExportText(List<SearchCore.Result> items, List<String> extraTrackers, boolean enrichTrackers) {
        if (items == null || items.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int exported = 0;
        for (SearchCore.Result r : items) {
            if (r == null || r.privateTorrent || r.magnet == null || r.magnet.isEmpty()) continue;
            exported++;
            String title = r.title == null ? "" : r.title.replace('\r', ' ').replace('\n', ' ').trim();
            sb.append("# ").append(exported).append(". ").append(title);
            if (r.sizeBytes >= 0) sb.append(" | ").append(formatExportSize(r.sizeBytes));
            if (r.seeders >= 0) sb.append(" | S:").append(r.seeders);
            if (!r.sources.isEmpty()) sb.append(" | ").append(SearchCore.join(",", r.sources));
            sb.append('\n');
            String link = enrichTrackers ? enrichWithTrackers(r.magnet, extraTrackers) : r.magnet;
            sb.append(link).append("\n\n");
        }
        return sb.toString();
    }

    private static String formatExportSize(long bytes) {
        if (bytes >= 1_000_000_000_000L) return String.format(Locale.ROOT, "%.2f TB", bytes / 1e12);
        if (bytes >= 1_000_000_000L) return String.format(Locale.ROOT, "%.2f GB", bytes / 1e9);
        if (bytes >= 1_000_000L) return String.format(Locale.ROOT, "%.1f MB", bytes / 1e6);
        if (bytes >= 1_000L) return String.format(Locale.ROOT, "%.1f kB", bytes / 1e3);
        return bytes + " B";
    }

    private static final Pattern EXPORT_HEADER_LINE = Pattern.compile("^#\\s*\\d+\\.\\s+(.+)$");

    /**
     * Batch-extract all valid magnet links and standalone 40-hex BTIH hashes from arbitrary text
     * (clipboard dumps, forum posts, or exported magnet lists — preserving `# N. Title | Size | S:Seeds` headers).
     */
    public static List<SearchCore.Result> extractMagnetsFromText(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) return Collections.emptyList();
        Map<String, SearchCore.Result> unique = new LinkedHashMap<>();
        StringBuilder masked = new StringBuilder(rawText);

        // Pre-index "# N. Title | Size | S:Seeds | Sources" header lines so exported .txt files re-import losslessly.
        int[] headerEnds = null;
        String[] headerLines = null;
        if (rawText.contains("# ")) {
            List<Integer> ends = new ArrayList<>();
            List<String> hdrs = new ArrayList<>();
            int pos = 0, rLen = rawText.length();
            while (pos < rLen) {
                int nl = rawText.indexOf('\n', pos);
                int lineEnd = nl < 0 ? rLen : nl;
                String line = rawText.substring(pos, lineEnd).trim();
                Matcher hm = EXPORT_HEADER_LINE.matcher(line);
                if (hm.matches()) {
                    ends.add(lineEnd);
                    hdrs.add(hm.group(1));
                }
                if (nl < 0) break;
                pos = nl + 1;
            }
            if (!ends.isEmpty()) {
                headerEnds = new int[ends.size()];
                headerLines = hdrs.toArray(new String[0]);
                for (int i = 0; i < ends.size(); i++) headerEnds[i] = ends.get(i);
            }
        }

        Matcher mm = MAGNET_SCAN.matcher(rawText);
        while (mm.find()) {
            String candidate = mm.group();
            while (candidate.length() > 12) {
                char last = candidate.charAt(candidate.length() - 1);
                if (last == '.' || last == ',' || last == ';' || last == '。' || last == '，') {
                    candidate = candidate.substring(0, candidate.length() - 1);
                } else break;
            }
            try {
                String norm = SearchCore.normalizeMagnet(candidate);
                String title = extractDisplayName(norm);
                String hdrTitle = "";
                long hdrSize = -1L;
                int hdrSeeds = -1;
                String hdrSrc = "剪贴板提取";
                if (headerEnds != null) {
                    int mStart = mm.start();
                    for (int hIdx = headerEnds.length - 1; hIdx >= 0; hIdx--) {
                        if (headerEnds[hIdx] <= mStart && mStart - headerEnds[hIdx] <= 16) {
                            boolean onlyWs = true;
                            for (int k = headerEnds[hIdx]; k < mStart; k++) {
                                if (!Character.isWhitespace(rawText.charAt(k))) { onlyWs = false; break; }
                            }
                            if (onlyWs) {
                                String[] cols = headerLines[hIdx].split("\\s*\\|\\s*");
                                if (cols.length > 0 && !cols[0].isEmpty()) hdrTitle = cols[0].trim();
                                for (int c = 1; c < cols.length; c++) {
                                    String col = cols[c].trim();
                                    if (col.startsWith("S:")) {
                                        int sd = SearchCore.parseInt(col.substring(2));
                                        if (sd >= 0) hdrSeeds = sd;
                                    } else if (hdrSize < 0) {
                                        long sz = SearchCore.parseSize(col);
                                        if (sz >= 0) { hdrSize = sz; continue; }
                                        if (!col.isEmpty()) hdrSrc = col.split(",")[0].trim();
                                    } else if (!col.isEmpty()) {
                                        hdrSrc = col.split(",")[0].trim();
                                    }
                                }
                            }
                            break;
                        }
                    }
                }
                String chosenTitle = !hdrTitle.isEmpty() ? hdrTitle : (title.isEmpty() ? "剪贴板磁链" : title);
                SearchCore.Result r = new SearchCore.Result(
                    chosenTitle,
                    norm, "", hdrSrc.isEmpty() ? "剪贴板提取" : hdrSrc, "已规范化哈希 · 未测做种状态"
                );
                if (hdrSize >= 0 && r.sizeBytes < 0) r.sizeBytes = hdrSize;
                if (hdrSeeds >= 0 && r.seeders < 0) r.seeders = hdrSeeds;
                SearchCore.Result prev = unique.putIfAbsent(r.key, r);
                if (prev != null) prev.merge(r);
                for (int i = mm.start(); i < mm.end(); i++) masked.setCharAt(i, ' ');
            } catch (IllegalArgumentException ignored) { }
        }

        Matcher bm = BTMH68_SCAN.matcher(masked.toString());
        while (bm.find()) {
            String btmh = bm.group();
            if (isAllSameChar(btmh.substring(4))) continue;
            try {
                String norm = SearchCore.normalizeMagnet(btmh);
                SearchCore.Result r = new SearchCore.Result(
                    "v2 哈希 " + btmh.substring(0, 14).toLowerCase(Locale.ROOT) + "…",
                    norm, "", "剪贴板提取", "由 BEP-52 v2 BTMH 自动补全为磁链 · 未测做种状态"
                );
                unique.putIfAbsent(r.key, r);
                for (int i = bm.start(); i < bm.end(); i++) masked.setCharAt(i, ' ');
            } catch (IllegalArgumentException ignored) { }
        }

        Matcher hm = HEX40_SCAN.matcher(masked.toString());
        while (hm.find()) {
            String hash = hm.group();
            if (isAllSameChar(hash)) continue;
            try {
                String norm = SearchCore.normalizeMagnet(hash);
                SearchCore.Result r = new SearchCore.Result(
                    "哈希 " + hash.substring(0, 10).toLowerCase(Locale.ROOT) + "…",
                    norm, "", "剪贴板提取", "由 40 位 BTIH 自动补全为磁链 · 未测做种状态"
                );
                unique.putIfAbsent(r.key, r);
                for (int i = hm.start(); i < hm.end(); i++) masked.setCharAt(i, ' ');
            } catch (IllegalArgumentException ignored) { }
        }

        Matcher b32 = BASE32_UPPER_SCAN.matcher(masked.toString());
        while (b32.find()) {
            String raw32 = b32.group();
            if (isAllSameChar(raw32)) continue;
            try {
                String norm = SearchCore.normalizeMagnet(raw32);
                SearchCore.Result r = new SearchCore.Result(
                    "哈希 " + raw32.substring(0, 10) + "…",
                    norm, "", "剪贴板提取", "由 32 位 Base32 BTIH 自动补全为磁链 · 未测做种状态"
                );
                unique.putIfAbsent(r.key, r);
            } catch (IllegalArgumentException ignored) { }
        }
        return new ArrayList<>(unique.values());
    }

    private static boolean isAllSameChar(String s) {
        if (s.isEmpty()) return true;
        char first = Character.toLowerCase(s.charAt(0));
        for (int i = 1; i < s.length(); i++) {
            if (Character.toLowerCase(s.charAt(i)) != first) return false;
        }
        return true;
    }

    /** Extract decoded dn= display name from a normalized magnet URI, or empty string if absent. */
    public static String extractDisplayName(String normMagnet) {
        int len = normMagnet.length(), pos = 8;
        while (pos <= len) {
            int amp = normMagnet.indexOf('&', pos);
            int end = amp < 0 ? len : amp;
            if (end - pos > 3 && normMagnet.regionMatches(pos, "dn=", 0, 3)) {
                try {
                    String dn = SearchCore.decode(normMagnet.substring(pos + 3, end)).trim();
                    if (!dn.isEmpty()) return dn;
                } catch (IllegalArgumentException ignored) { }
            }
            if (amp < 0) break;
            pos = amp + 1;
        }
        return "";
    }

    /** Cached release quality / language micro-tags for card display (capped at 3 pills) so ListView scrolling is O(1). */
    public static List<String> extractMediaTags(SearchCore.Result r) {
        if (r == null) return Collections.emptyList();
        String raw = r.title == null ? "" : r.title;
        if (raw.equals(r.mediaTagsSource) && r.filesRev == r.mediaTagsFilesRev && r.mediaTagsCache != null) {
            return r.mediaTagsCache;
        }
        List<String> all = extractAllMediaTags(r);
        List<String> tags = all.size() <= 3 ? all : new ArrayList<>(all.subList(0, 3));
        r.mediaTagsSource = raw;
        r.mediaTagsFilesRev = r.filesRev;
        r.mediaTagsCache = tags;
        return tags;
    }

    /** Complete uncapped media tags from title + published filenames (when title omits quality tokens). */
    public static List<String> extractAllMediaTags(SearchCore.Result r) {
        if (r == null) return Collections.emptyList();
        List<String> base = extractAllMediaTags(r.title);
        if (r.sourceFileNames.isEmpty() || base.size() >= 4) return base;
        StringBuilder fb = new StringBuilder();
        int cap = 0;
        for (String fn : r.sourceFileNames) {
            if (fn != null && !fn.isEmpty()) {
                if (fb.length() > 0) fb.append(' ');
                fb.append(fn);
                if (++cap >= 20) break;
            }
        }
        if (fb.length() == 0) return base;
        List<String> fromFiles = extractAllMediaTags(fb.toString());
        if (fromFiles.isEmpty()) return base;
        if (base.isEmpty()) return fromFiles;
        LinkedHashSet<String> merged = new LinkedHashSet<>(base);
        // Only add resolution from files if title didn't already establish a resolution tag
        boolean hasRes = merged.contains("4K") || merged.contains("1080P") || merged.contains("720P");
        for (String t : fromFiles) {
            if (hasRes && ("4K".equals(t) || "1080P".equals(t) || "720P".equals(t))) continue;
            merged.add(t);
        }
        return new ArrayList<>(merged);
    }

    /** Zero-regex release quality / language micro-tags for card display (capped at 3 pills). */
    public static List<String> extractMediaTags(String title) {
        List<String> all = extractAllMediaTags(title);
        return all.size() <= 3 ? all : new ArrayList<>(all.subList(0, 3));
    }

    /** Complete uncapped list of release quality / subtitle tags for accurate local filtering without truncation. */
    public static List<String> extractAllMediaTags(String title) {
        if (title == null || title.isEmpty()) return Collections.emptyList();
        String lower = title.toLowerCase(Locale.ROOT);
        List<String> tags = new ArrayList<>(5);
        boolean hasRes = false;
        if (hasToken(lower, "2160p") || hasToken(lower, "4k") || hasToken(lower, "uhd")) { tags.add("4K"); hasRes = true; }
        else if (hasToken(lower, "1080p") || hasToken(lower, "1080i")) { tags.add("1080P"); hasRes = true; }
        else if (hasToken(lower, "720p")) { tags.add("720P"); hasRes = true; }

        boolean hasBluray = hasToken(lower, "remux") || hasToken(lower, "bluray") || hasToken(lower, "blu-ray") || hasToken(lower, "bdrip") || title.contains("蓝光");
        boolean hasHevc = hasToken(lower, "x265") || hasToken(lower, "h265") || hasToken(lower, "hevc") || hasToken(lower, "av1");
        boolean videoContext = hasRes || hasBluray || hasHevc || hasToken(lower, "web-dl") || hasToken(lower, "webrip")
            || hasToken(lower, "x264") || hasToken(lower, "h264") || lower.contains(".mkv") || lower.contains(".mp4");

        if (hasToken(lower, "hdr") || hasToken(lower, "hdr10") || hasToken(lower, "dovi")
                || (videoContext && hasToken(lower, "dv"))) {
            tags.add("HDR");
        }
        if (hasBluray) {
            tags.add("蓝光");
        }
        if (hasHevc) {
            tags.add("HEVC");
        }
        boolean nonVideoPkg = !videoContext && (lower.endsWith(".iso") || lower.endsWith(".exe") || lower.endsWith(".msi")
            || lower.endsWith(".dmg") || lower.endsWith(".apk") || lower.endsWith(".deb") || lower.endsWith(".rpm"));
        if (title.contains("中字") || title.contains("中文字幕") || title.contains("简繁") || title.contains("双语") || title.contains("国语")
                || (!nonVideoPkg && (hasToken(lower, "chs") || hasToken(lower, "cht")))) {
            tags.add("中字");
        }
        return tags;
    }

    private static boolean hasToken(String lower, String token) {
        int idx = 0, tLen = token.length(), len = lower.length();
        while ((idx = lower.indexOf(token, idx)) >= 0) {
            boolean leftOk = idx == 0 || !isAsciiAlnum(lower.charAt(idx - 1));
            int end = idx + tLen;
            boolean rightOk = end == len || !isAsciiAlnum(lower.charAt(end));
            if (leftOk && rightOk) return true;
            idx++;
        }
        return false;
    }

    private static boolean isAsciiAlnum(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
    }

    /** Flag classic fake/decoy/ad torrent rows so users can optionally hide them (cached per Result). */
    public static boolean isLikelySpam(SearchCore.Result r) {
        if (r == null) return false;
        String title = r.title == null ? "" : r.title;
        int fCount = r.sourceFileNames.size();
        if (r.spamCheckVal != 0 && title.equals(r.spamCheckTitle) && r.sizeBytes == r.spamCheckSize && fCount == r.spamCheckFiles) {
            return r.spamCheckVal > 0;
        }
        boolean spam = computeLikelySpam(r, title);
        r.spamCheckTitle = title;
        r.spamCheckSize = r.sizeBytes;
        r.spamCheckFiles = fCount;
        r.spamCheckVal = spam ? (byte) 1 : (byte) -1;
        return spam;
    }

    private static boolean computeLikelySpam(SearchCore.Result r, String title) {
        String lower = title.toLowerCase(Locale.ROOT);
        if (title.contains("加微信") || title.contains("扫码观看") || title.contains("点击领取")
                || title.contains("澳门新葡京") || title.contains("在线荷官")) {
            return true;
        }
        boolean claimsHeavyMedia = hasToken(lower, "1080p") || hasToken(lower, "2160p") || hasToken(lower, "4k")
            || hasToken(lower, "bluray") || hasToken(lower, "remux") || lower.contains(".mkv")
            || lower.contains(".mp4") || lower.contains(".iso") || title.contains("完整版") || title.contains("高清");
        if (r.sizeBytes >= 0 && r.sizeBytes < 200_000L && claimsHeavyMedia) {
            return true;
        }
        if (claimsHeavyMedia) {
            for (String fn : r.sourceFileNames) {
                String fl = fn.toLowerCase(Locale.ROOT);
                if (fl.endsWith(".scr") || fl.endsWith(".lnk") || fl.endsWith(".vbs")
                        || fl.endsWith(".pif") || fl.endsWith(".bat") || fl.endsWith(".exe")) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Inline power-query parser:
     *   "@nyaa frieren -720p min:500MB max:5GB" or "site:btdig ubuntu 24.04 -beta min:1GB"
     * -> targetSource="nyaa", upstreamQuery="frieren", excludes=["720p"], minSizeBytes=500MB, maxSizeBytes=5GB.
     * Hyphens inside words like "ubuntu-24.04" or emails like "a@b.com" are preserved untouched.
     */
    public static final class QuerySpec {
        public final String rawQuery;
        public final String upstreamQuery;
        public final List<String> excludeTerms;
        public final List<String> exactPhrases;
        public final long minSizeBytes;
        public final long maxSizeBytes;
        public final int minSeeders;
        public final String targetSource;
        public final List<String> targetSources;
        public final boolean explicitSitePrefix;

        QuerySpec(String rawQuery, String upstreamQuery, List<String> excludeTerms, long minSizeBytes, long maxSizeBytes) {
            this(rawQuery, upstreamQuery, excludeTerms, minSizeBytes, maxSizeBytes, "", -1, Collections.<String>emptyList(), Collections.<String>emptyList(), false);
        }

        QuerySpec(String rawQuery, String upstreamQuery, List<String> excludeTerms, long minSizeBytes, long maxSizeBytes, String targetSource) {
            this(rawQuery, upstreamQuery, excludeTerms, minSizeBytes, maxSizeBytes, targetSource, -1, Collections.<String>emptyList(),
                targetSource == null || targetSource.isEmpty() ? Collections.<String>emptyList() : Collections.singletonList(targetSource), false);
        }

        QuerySpec(String rawQuery, String upstreamQuery, List<String> excludeTerms, long minSizeBytes, long maxSizeBytes,
                  String targetSource, int minSeeders, List<String> exactPhrases) {
            this(rawQuery, upstreamQuery, excludeTerms, minSizeBytes, maxSizeBytes, targetSource, minSeeders, exactPhrases,
                targetSource == null || targetSource.isEmpty() ? Collections.<String>emptyList() : Collections.singletonList(targetSource), false);
        }

        QuerySpec(String rawQuery, String upstreamQuery, List<String> excludeTerms, long minSizeBytes, long maxSizeBytes,
                  String targetSource, int minSeeders, List<String> exactPhrases, List<String> targetSources, boolean explicitSitePrefix) {
            this.rawQuery = rawQuery;
            this.upstreamQuery = upstreamQuery;
            this.excludeTerms = Collections.unmodifiableList(excludeTerms);
            this.exactPhrases = Collections.unmodifiableList(exactPhrases == null ? Collections.<String>emptyList() : exactPhrases);
            this.minSizeBytes = minSizeBytes;
            this.maxSizeBytes = maxSizeBytes;
            this.minSeeders = minSeeders;
            this.targetSource = targetSource == null ? "" : targetSource;
            this.targetSources = Collections.unmodifiableList(targetSources == null ? Collections.<String>emptyList() : targetSources);
            this.explicitSitePrefix = explicitSitePrefix;
        }

        public boolean hasOperators() {
            return !excludeTerms.isEmpty() || !exactPhrases.isEmpty()
                || minSizeBytes > 0 || maxSizeBytes > 0 || minSeeders > 0 || !targetSource.isEmpty();
        }

        public static QuerySpec parse(String raw) {
            String trimmed = raw == null ? "" : raw.trim();
            if (trimmed.isEmpty() || trimmed.regionMatches(true, 0, "magnet:", 0, 7)
                    || trimmed.regionMatches(true, 0, "urn:btmh:1220", 0, 13)
                    || SearchCore.isHex40(trimmed) || SearchCore.isBase32_32(trimmed) || SearchCore.isBtmhHex68(trimmed)
                    || trimmed.equalsIgnoreCase("eztv:latest")) {
                return new QuerySpec(trimmed, trimmed, Collections.<String>emptyList(), -1L, -1L, "", -1, Collections.<String>emptyList());
            }
            List<String> tokens = splitQueryTokens(trimmed);
            List<String> keep = new ArrayList<>();
            List<String> excludes = new ArrayList<>();
            List<String> phrases = new ArrayList<>();
            List<String> targets = new ArrayList<>();
            boolean explicitSite = false;
            long minSz = -1L, maxSz = -1L;
            int minSeeds = -1;
            String target = "";
            for (String tok : tokens) {
                if (tok.isEmpty()) continue;
                if (tok.length() >= 4 && tok.charAt(0) == '-' && tok.charAt(1) == '"' && tok.charAt(tok.length() - 1) == '"') {
                    String exPhrase = SearchCore.foldedText(tok.substring(2, tok.length() - 1)).trim();
                    if (containsAlnum(exPhrase)) excludes.add(exPhrase);
                    continue;
                }
                if (tok.length() >= 3 && tok.charAt(0) == '"' && tok.charAt(tok.length() - 1) == '"') {
                    String inner = tok.substring(1, tok.length() - 1).trim();
                    if (!inner.isEmpty()) {
                        keep.add(inner);
                        String foldedPhrase = SearchCore.foldedText(inner).trim();
                        if (!foldedPhrase.isEmpty()) phrases.add(foldedPhrase);
                    }
                    continue;
                }
                if (tok.startsWith("@") && tok.length() >= 2 && tokens.size() > 1) {
                    for (String sub : tok.substring(1).split(",")) {
                        String t = sub.startsWith("@") ? sub.substring(1).trim() : sub.trim();
                        if (!t.isEmpty()) {
                            if (target.isEmpty()) target = t;
                            if (!targets.contains(t)) targets.add(t);
                        }
                    }
                    continue;
                }
                if (tok.regionMatches(true, 0, "site:", 0, 5) && tok.length() > 5 && tokens.size() > 1) {
                    for (String sub : tok.substring(5).split(",")) {
                        String t = sub.trim();
                        if (!t.isEmpty()) {
                            explicitSite = true;
                            if (target.isEmpty()) target = t;
                            if (!targets.contains(t)) targets.add(t);
                        }
                    }
                    continue;
                }
                if (tok.startsWith("-") && tok.length() > 1 && tok.charAt(1) != '-' && !isSignedDecimalNumber(tok)) {
                    String ex = SearchCore.foldedText(tok.substring(1)).trim();
                    if (containsAlnum(ex)) excludes.add(ex);
                    continue;
                }
                if (tok.regionMatches(true, 0, "min:", 0, 4) && tok.length() > 4) {
                    long parsed = parseOperatorSize(tok.substring(4));
                    if (parsed >= 0) { if (parsed > 0) minSz = parsed; continue; }
                }
                if (tok.regionMatches(true, 0, "max:", 0, 4) && tok.length() > 4) {
                    long parsed = parseOperatorSize(tok.substring(4));
                    if (parsed >= 0) { if (parsed > 0) maxSz = parsed; continue; }
                }
                if ((tok.regionMatches(true, 0, "seeds:", 0, 6) && tok.length() > 6)
                        || (tok.regionMatches(true, 0, "seed:", 0, 5) && tok.length() > 5)) {
                    int colon = tok.indexOf(':');
                    int parsedSeeds = parseOperatorSeeds(tok.substring(colon + 1));
                    if (parsedSeeds >= 0) { if (parsedSeeds > 0) minSeeds = parsedSeeds; continue; }
                }
                keep.add(tok);
            }
            if (keep.isEmpty()) {
                return new QuerySpec(trimmed, trimmed, Collections.<String>emptyList(), -1L, -1L, "", -1, Collections.<String>emptyList());
            }
            String upstream = SearchCore.join(" ", keep);
            return new QuerySpec(trimmed, upstream, excludes, minSz, maxSz, target, minSeeds, phrases, targets, explicitSite);
        }

        /** Remove @source and site:source tokens from a raw query while preserving all keywords and inline operators. */
        public static String stripTargetTokens(String raw) {
            if (raw == null || raw.trim().isEmpty()) return "";
            List<String> tokens = splitQueryTokens(raw.trim());
            List<String> out = new ArrayList<>(tokens.size());
            for (String tok : tokens) {
                if (tok.isEmpty()) continue;
                if (tok.startsWith("@") && tok.length() >= 2) continue;
                if (tok.regionMatches(true, 0, "site:", 0, 5) && tok.length() > 5) continue;
                out.add(tok);
            }
            return SearchCore.join(" ", out).trim();
        }

        private static boolean isSignedDecimalNumber(String tok) {
            // Preserve movie/version titles like "Godzilla -1.0" while keeping "-720p" or "-265" as excludes.
            int dot = tok.indexOf('.', 2);
            if (dot <= 1 || dot == tok.length() - 1) return false;
            for (int i = 1; i < tok.length(); i++) {
                if (i == dot) continue;
                char c = tok.charAt(i);
                if (c < '0' || c > '9') return false;
            }
            return true;
        }

        private static boolean containsAlnum(String s) {
            for (int i = 0; i < s.length(); ) {
                int cp = s.codePointAt(i);
                if (Character.isLetterOrDigit(cp)) return true;
                i += Character.charCount(cp);
            }
            return false;
        }

        private static int parseOperatorSeeds(String rawSeeds) {
            if (rawSeeds == null || rawSeeds.isEmpty()) return -1;
            String clean = rawSeeds.endsWith("+") ? rawSeeds.substring(0, rawSeeds.length() - 1) : rawSeeds;
            try {
                int v = Integer.parseInt(clean);
                return v >= 0 ? v : -1;
            } catch (NumberFormatException e) {
                return -1;
            }
        }

        private static char closingQuoteFor(char open) {
            if (open == '"') return '"';
            if (open == '\u201C') return '\u201D';
            if (open == '「') return '」';
            return 0;
        }

        static List<String> splitQueryTokens(String input) {
            List<String> out = new ArrayList<>();
            int n = input.length(), i = 0;
            while (i < n) {
                while (i < n && Character.isWhitespace(input.charAt(i))) i++;
                if (i >= n) break;
                char c0 = input.charAt(i);
                char closeQuote = closingQuoteFor(c0);
                if (closeQuote != 0) {
                    int close = input.indexOf(closeQuote, i + 1);
                    if (close > i) {
                        out.add("\"" + input.substring(i + 1, close) + "\"");
                        i = close + 1;
                        continue;
                    }
                } else if (c0 == '-' && i + 1 < n) {
                    char cq = closingQuoteFor(input.charAt(i + 1));
                    if (cq != 0) {
                        int close = input.indexOf(cq, i + 2);
                        if (close > i + 1) {
                            out.add("-\"" + input.substring(i + 2, close) + "\"");
                            i = close + 1;
                            continue;
                        }
                    }
                }
                int start = i;
                while (i < n && !Character.isWhitespace(input.charAt(i))) i++;
                out.add(input.substring(start, i));
            }
            return out;
        }

        private static long parseOperatorSize(String rawSize) {
            if ("0".equals(rawSize)) return 0L;
            long parsed = SearchCore.parseSize(rawSize);
            if (parsed >= 0) return parsed;
            if (rawSize != null && rawSize.length() >= 2) {
                char last = Character.toUpperCase(rawSize.charAt(rawSize.length() - 1));
                if (last == 'K' || last == 'M' || last == 'G' || last == 'T') {
                    return SearchCore.parseSize(rawSize + "B");
                }
            }
            return -1L;
        }
    }

    private static String normalizeSourceNeedle(String rawTarget) {
        if (rawTarget == null) return "";
        String t = rawTarget.trim().toLowerCase(Locale.ROOT);
        if (t.startsWith("https://")) t = t.substring(8);
        else if (t.startsWith("http://")) t = t.substring(7);
        int slash = t.indexOf('/');
        if (slash >= 0) t = t.substring(0, slash);
        if (t.startsWith("www.") && t.length() > 4) t = t.substring(4);
        return t.trim();
    }

    /** Resolve an inline @source or site:source token against runnable sources (exact id -> domain/prefix -> label). */
    public static SearchCore.Source resolveTargetSource(List<SearchCore.Source> sources, String target) {
        if (sources == null || target == null || target.trim().isEmpty()) return null;
        String needle = normalizeSourceNeedle(target);
        if (needle.isEmpty()) return null;
        SearchCore.Source matched = resolveTargetPass(sources, needle);
        if (matched != null) return matched;
        int dot = needle.indexOf('.');
        if (dot >= 2) {
            return resolveTargetPass(sources, needle.substring(0, dot));
        }
        return null;
    }

    private static SearchCore.Source resolveTargetPass(List<SearchCore.Source> sources, String needle) {
        SearchCore.Source prefixMatch = null;
        SearchCore.Source labelMatch = null;
        for (SearchCore.Source s : sources) {
            if (s == null || !s.isRunnable()) continue;
            String id = s.id() == null ? "" : s.id().toLowerCase(Locale.ROOT);
            String label = s.label() == null ? "" : s.label().toLowerCase(Locale.ROOT);
            String csvDom = "";
            if (s instanceof CsvSiteRegistry.RegisteredSource) {
                CsvSiteRegistry.Entry e = ((CsvSiteRegistry.RegisteredSource) s).entry();
                if (e != null && e.domain != null) csvDom = e.domain.toLowerCase(Locale.ROOT);
            }
            if (id.equals(needle) || label.equals(needle) || (!csvDom.isEmpty() && csvDom.equals(needle))) return s;
            if (prefixMatch == null && id.startsWith(needle)) prefixMatch = s;
            if (labelMatch == null && (id.contains(needle) || label.contains(needle) || (!csvDom.isEmpty() && csvDom.contains(needle)))) {
                labelMatch = s;
            }
        }
        return prefixMatch != null ? prefixMatch : labelMatch;
    }

    /** Suggest runnable sources for live @source / site:source search-box autocomplete. */
    public static List<SearchCore.Source> suggestTargetSources(List<SearchCore.Source> sources, String prefix, int limit) {
        if (sources == null || limit <= 0) return Collections.emptyList();
        String needle = prefix == null ? "" : prefix.trim().toLowerCase(Locale.ROOT);
        List<SearchCore.Source> exact = new ArrayList<>();
        List<SearchCore.Source> starts = new ArrayList<>();
        List<SearchCore.Source> contains = new ArrayList<>();
        for (SearchCore.Source s : sources) {
            if (s == null || !s.isRunnable()) continue;
            if (needle.isEmpty()) {
                starts.add(s);
                if (starts.size() >= limit) break;
                continue;
            }
            String id = s.id() == null ? "" : s.id().toLowerCase(Locale.ROOT);
            String label = s.label() == null ? "" : s.label().toLowerCase(Locale.ROOT);
            if (id.equals(needle) || label.equals(needle)) exact.add(s);
            else if (id.startsWith(needle) || label.startsWith(needle)) starts.add(s);
            else if (id.contains(needle) || label.contains(needle)) contains.add(s);
        }
        List<SearchCore.Source> out = new ArrayList<>(Math.min(limit, exact.size() + starts.size() + contains.size()));
        for (SearchCore.Source s : exact) if (out.size() < limit) out.add(s);
        for (SearchCore.Source s : starts) if (out.size() < limit) out.add(s);
        for (SearchCore.Source s : contains) if (out.size() < limit) out.add(s);
        return out;
    }

    private static final Pattern CLEAN_BRACKET_PREFIX = Pattern.compile("^(?:\\s*(?:\\[[^\\]]{1,40}\\]|【[^】]{1,40}】|\\([^)]{1,30}\\)))+");
    private static final Pattern CLEAN_BRACKET_SUFFIX = Pattern.compile("(?:\\s*(?:\\[[^\\]]{1,40}\\]|【[^】]{1,40}】|\\([^)]{1,30}\\)))+$");
    private static final Pattern CLEAN_BRACKET_ITEM = Pattern.compile("\\[([^\\]]{1,60})\\]|【([^】]{1,60})】");
    private static final Pattern CLEAN_PURE_META_BRACKET = Pattern.compile(
        "(?i)^(?:\\d{1,3}(?:v\\d)?(?:-\\d{1,3})?|s\\d{1,2}(?:e\\d{1,3})?|ep?\\d{1,3}|第\\d{1,3}[集话話期季]|2160p|1080[pi]|720p|480p|4k|uhd|hdr10?\\+?|hevc|av1|x264|x265|aac|flac|mp4|mkv|bdrip|webrip|web-dl|cht|chs|gb|big5|简繁.*|简体.*|繁体.*|中字.*|内嵌.*|内封.*|双语.*)$");
    private static final Pattern CLEAN_FILE_EXT = Pattern.compile("(?i)\\.(?:mkv|mp4|avi|mov|wmv|flv|ts|m2ts|rmvb|webm|iso|img|zip|rar|7z|tar|gz|xz|flac|mp3|wav|ape|pdf|epub|mobi|azw3|apk|exe|dmg|pkg)$");
    private static final Pattern CLEAN_CUT_MARKER = Pattern.compile(
        "(?i)(?:^|[\\s._-])(?:2160p|1080[pi]|720p|480p|4k|uhd|hdr10?\\+?|dolby|dv|bluray|blu-ray|bdrip|brrip|web-dl|webdl|webrip|hdtv|hdrip|dvdrip|remux|x264|x265|h\\.?264|h\\.?265|hevc|avc|av1|10bit|8bit|aac|ac3|ddp?5\\.?1|dts(?:-hd)?|atmos|truehd|flac|mp3|dual-?audio|multi|repack|proper|unrated|directors?\\.?cut|extended[\\s._-]+(?:cut|edition)|complete[\\s._-]+(?:series|season|bluray|bd|collection)|s\\d{1,2}e\\d{1,3}|s\\d{1,2}(?=$|[\\s._-]+(?:complete|1080|2160|720|bluray|web|bdrip|remux|x26|h26|hevc))|ep?\\d{1,3}|第\\d{1,3}[集话話期季])(?:$|[\\s._-]).*$");
    private static final Pattern CLEAN_SEPS = Pattern.compile("[._]+");
    private static final Pattern CLEAN_TRAILING_PUNCT = Pattern.compile("[\\-–—|:：/]+$");
    private static final Pattern CLEAN_MULTI_SPACE = Pattern.compile("\\s{2,}");

    /**
     * Strip release tags (resolution, codec, source, fansub brackets, file extension) so users can
     * one-tap re-search a cleaner base title for alternative versions or subtitles.
     */
    public static String cleanSearchTitle(String rawTitle) {
        if (rawTitle == null) return "";
        String original = rawTitle.trim();
        if (original.isEmpty()) return "";
        String noExt = CLEAN_FILE_EXT.matcher(original).replaceFirst("").trim();
        String s = CLEAN_BRACKET_PREFIX.matcher(noExt).replaceFirst("").trim();
        s = CLEAN_BRACKET_SUFFIX.matcher(s).replaceFirst("").trim();
        s = CLEAN_CUT_MARKER.matcher(s).replaceFirst("").trim();
        s = CLEAN_SEPS.matcher(s).replaceAll(" ").trim();
        s = CLEAN_TRAILING_PUNCT.matcher(s).replaceFirst("").trim();
        s = CLEAN_MULTI_SPACE.matcher(s).replaceAll(" ").trim();
        if (s.length() < 2) {
            String rescued = rescueBracketedAnimeTitle(noExt);
            if (rescued.length() >= 2) s = rescued;
        }
        if (s.length() < 2) return original;
        return s.length() > 80 ? s.substring(0, 80).trim() : s;
    }

    private static String rescueBracketedAnimeTitle(String noExt) {
        Matcher m = CLEAN_BRACKET_ITEM.matcher(noExt);
        List<String> groups = new ArrayList<>();
        while (m.find()) {
            String item = m.group(1) != null ? m.group(1) : m.group(2);
            if (item != null && !item.trim().isEmpty()) groups.add(item.trim());
        }
        if (groups.size() < 2) return "";
        for (int i = 1; i < groups.size(); i++) {
            String cand = groups.get(i);
            if (CLEAN_PURE_META_BRACKET.matcher(cand).matches()) continue;
            int slash = cand.indexOf('/');
            if (slash >= 2) cand = cand.substring(0, slash).trim();
            cand = CLEAN_SEPS.matcher(cand).replaceAll(" ").trim();
            cand = CLEAN_MULTI_SPACE.matcher(cand).replaceAll(" ").trim();
            if (cand.length() >= 2) return cand;
        }
        return "";
    }

    /** Build a compact file-type count summary (e.g. "视频 12 · 压缩包 2 · 其他 3") for detail previews. */
    public static String summarizeFileTypes(java.util.Collection<String> fileNames) {
        if (fileNames == null || fileNames.isEmpty()) return "";
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String name : fileNames) {
            if (name == null || name.trim().isEmpty()) continue;
            String type = SearchCore.primaryFileType(name);
            Integer c = counts.get(type);
            counts.put(type, c == null ? 1 : c + 1);
        }
        if (counts.isEmpty()) return "";
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(counts.entrySet());
        sorted.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        StringBuilder sb = new StringBuilder();
        int cap = Math.min(5, sorted.size());
        for (int i = 0; i < cap; i++) {
            if (i > 0) sb.append(" · ");
            sb.append(sorted.get(i).getKey()).append(' ').append(sorted.get(i).getValue());
        }
        return sb.toString();
    }

    /**
     * Stable partition moving user-marked dead hashes to the bottom of a sorted result list
     * without dropping any entry or disturbing relative order among alive/dead subsets.
     */
    public static List<SearchCore.Result> demoteDead(List<SearchCore.Result> sorted, Set<String> deadKeys) {
        if (sorted == null || sorted.isEmpty() || deadKeys == null || deadKeys.isEmpty()) return sorted;
        List<SearchCore.Result> alive = null;
        List<SearchCore.Result> dead = null;
        for (int i = 0; i < sorted.size(); i++) {
            SearchCore.Result r = sorted.get(i);
            if (r != null && deadKeys.contains(r.key)) {
                if (dead == null) {
                    alive = new ArrayList<>(sorted.size());
                    for (int j = 0; j < i; j++) alive.add(sorted.get(j));
                    dead = new ArrayList<>();
                }
                dead.add(r);
            } else if (alive != null) {
                alive.add(r);
            }
        }
        if (dead == null) return sorted;
        alive.addAll(dead);
        return alive;
    }

    /** Local result filter applied instantaneously over already-fetched search results. */
    public static final class ResultFilter {
        public String textQuery = "";
        public String tagFilter = "";
        public long minSizeBytes = -1L;
        public long maxSizeBytes = -1L;
        public int minSeeders = -1;
        public boolean seedersOnly = false;
        public boolean directOnly = false;
        public boolean hasFilesOnly = false;
        public boolean hideSpam = false;
        public boolean relaxedKeywordMatch = false;
        public String sourceFilter = "";
        public final List<String> inlineExcludes = new ArrayList<>();
        public final List<String> inlinePhrases = new ArrayList<>();

        public void reset() {
            textQuery = "";
            tagFilter = "";
            minSizeBytes = -1L;
            maxSizeBytes = -1L;
            minSeeders = -1;
            seedersOnly = false;
            directOnly = false;
            hasFilesOnly = false;
            hideSpam = false;
            relaxedKeywordMatch = false;
            sourceFilter = "";
            inlineExcludes.clear();
            inlinePhrases.clear();
        }

        public ResultFilter copy() {
            ResultFilter c = new ResultFilter();
            c.copyFrom(this);
            return c;
        }

        public void copyFrom(ResultFilter other) {
            if (other == null) { reset(); return; }
            this.textQuery = other.textQuery == null ? "" : other.textQuery;
            this.tagFilter = other.tagFilter == null ? "" : other.tagFilter;
            this.minSizeBytes = other.minSizeBytes;
            this.maxSizeBytes = other.maxSizeBytes;
            this.minSeeders = other.minSeeders;
            this.seedersOnly = other.seedersOnly;
            this.directOnly = other.directOnly;
            this.hasFilesOnly = other.hasFilesOnly;
            this.hideSpam = other.hideSpam;
            this.relaxedKeywordMatch = other.relaxedKeywordMatch;
            this.sourceFilter = other.sourceFilter == null ? "" : other.sourceFilter;
            this.inlineExcludes.clear();
            this.inlineExcludes.addAll(other.inlineExcludes);
            this.inlinePhrases.clear();
            this.inlinePhrases.addAll(other.inlinePhrases);
        }

        public void applyQueryOperators(QuerySpec spec) {
            inlineExcludes.clear();
            inlinePhrases.clear();
            minSizeBytes = -1L;
            maxSizeBytes = -1L;
            minSeeders = -1;
            if (spec == null) return;
            inlineExcludes.addAll(spec.excludeTerms);
            inlinePhrases.addAll(spec.exactPhrases);
            if (spec.minSeeders > 0) minSeeders = spec.minSeeders;
            if (spec.minSizeBytes > 0 && spec.maxSizeBytes > 0 && spec.minSizeBytes > spec.maxSizeBytes) {
                minSizeBytes = spec.maxSizeBytes;
                maxSizeBytes = spec.minSizeBytes;
            } else {
                if (spec.minSizeBytes > 0) minSizeBytes = spec.minSizeBytes;
                if (spec.maxSizeBytes > 0) maxSizeBytes = spec.maxSizeBytes;
            }
        }

        public int activeCount() {
            int c = 0;
            if (textQuery != null && !textQuery.trim().isEmpty()) c++;
            if (tagFilter != null && !tagFilter.isEmpty()) c++;
            if (minSizeBytes > 0 || maxSizeBytes > 0) c++;
            if (seedersOnly || minSeeders > 0) c++;
            if (directOnly) c++;
            if (hasFilesOnly) c++;
            if (hideSpam) c++;
            if (relaxedKeywordMatch) c++;
            if (sourceFilter != null && !sourceFilter.isEmpty()) c++;
            if (!inlineExcludes.isEmpty()) c++;
            if (!inlinePhrases.isEmpty()) c++;
            return c;
        }

        public boolean matches(SearchCore.Result r) {
            if (r == null) return false;
            if (directOnly && !SearchCore.hasDirectTorrent(r)) return false;
            if (seedersOnly && r.seeders <= 0) return false;
            if (minSeeders > 0 && r.seeders < minSeeders) return false;
            if (hasFilesOnly && r.sourceFileNames.isEmpty()) return false;
            if (hideSpam && isLikelySpam(r)) return false;
            long effMin = minSizeBytes, effMax = maxSizeBytes;
            if (effMin > 0 && effMax > 0 && effMin > effMax) {
                effMin = maxSizeBytes;
                effMax = minSizeBytes;
            }
            if (effMin > 0 && (r.sizeBytes < 0 || r.sizeBytes < effMin)) return false;
            if (effMax > 0 && (r.sizeBytes < 0 || r.sizeBytes > effMax)) return false;
            if (sourceFilter != null && !sourceFilter.isEmpty() && !r.sources.contains(sourceFilter)) return false;
            if (tagFilter != null && !tagFilter.isEmpty()) {
                List<String> tags = extractAllMediaTags(r);
                if (!tags.contains(tagFilter)) return false;
            }
            String hay = null;
            if (!inlineExcludes.isEmpty()) {
                hay = foldedHaystack(r);
                for (String ex : inlineExcludes) {
                    if (hay.contains(ex)) return false;
                }
            }
            if (!inlinePhrases.isEmpty()) {
                if (hay == null) hay = foldedHaystack(r);
                for (String ph : inlinePhrases) {
                    if (!hay.contains(ph)) return false;
                }
            }
            if (textQuery != null && !textQuery.trim().isEmpty()) {
                if (hay == null) hay = foldedHaystack(r);
                for (String rawTok : QuerySpec.splitQueryTokens(textQuery.trim())) {
                    if (rawTok.isEmpty()) continue;
                    if (rawTok.length() >= 4 && rawTok.charAt(0) == '-' && rawTok.charAt(1) == '"' && rawTok.charAt(rawTok.length() - 1) == '"') {
                        String exPh = SearchCore.foldedText(rawTok.substring(2, rawTok.length() - 1)).trim();
                        if (!exPh.isEmpty() && hay.contains(exPh)) return false;
                    } else if (rawTok.length() >= 3 && rawTok.charAt(0) == '"' && rawTok.charAt(rawTok.length() - 1) == '"') {
                        String ph = SearchCore.foldedText(rawTok.substring(1, rawTok.length() - 1)).trim();
                        if (!ph.isEmpty() && !hay.contains(ph)) return false;
                    } else if (rawTok.startsWith("-") && rawTok.length() > 1 && rawTok.charAt(1) != '-' && !QuerySpec.isSignedDecimalNumber(rawTok)) {
                        String ex = SearchCore.foldedText(rawTok.substring(1));
                        if (!ex.isEmpty() && hay.contains(ex)) return false;
                    } else {
                        String inc = SearchCore.foldedText(rawTok.startsWith("+") ? rawTok.substring(1) : rawTok);
                        if (!inc.isEmpty() && !hay.contains(inc)) return false;
                    }
                }
            }
            return true;
        }

        private static String foldedHaystack(SearchCore.Result r) {
            String title = r.cachedFoldedTitle();
            String files = r.cachedFoldedFiles();
            return files.isEmpty() ? title : (title + " " + files);
        }
    }
}
