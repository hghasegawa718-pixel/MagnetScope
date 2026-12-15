package org.magnetscope.app;

import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.json.JSONObject;
import java.io.*;
import java.math.BigDecimal;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.security.cert.CertificateException;
import java.security.cert.CertPathValidatorException;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import javax.net.ssl.SSLException;

/** Independent implementation. No third-party app code, accounts, or signing secrets. */
public final class SearchCore {
    private static volatile String bodyRelay = "";
    /**
     * Jina Reader rejection is endpoint-scoped: this host's exit IP can receive 40103 while another
     * public Reader host still serves anonymous requests. Remember only the rejected host so a
     * source's next endpoint still gets a chance.
     */
    /**
     * Exact hosts that only publish a public search index over cleartext HTTP. The Android
     * network-security config carries the matching per-host cleartext exception; this set keeps
     * the same boundary in the Java client, so no other host can silently downgrade.
     */
    static final String USER_AGENT = "MagnetScope/0.1.1023 (public search client)";
    private static final Set<String> CLEARTEXT_HOSTS = new java.util.HashSet<String>(java.util.Arrays.asList(
        "eclso.fun", "ebb.la", "new-rutor.org", "www.dhtshare9.xyz", "dhtshare9.xyz", "m0m0m0m.mnmnmnmnmn.com", "m0m0m1m.mnmnmnmnmn.com"));
    static boolean cleartextAllowed(String host) {
        return host != null && CLEARTEXT_HOSTS.contains(host.toLowerCase(Locale.ROOT));
    }
    /** True only when the thread/scope was cancelled or caught a real cancellation exception (NOT SocketTimeoutException or Okio deadline timeout). */
    static boolean isCancellation(Throwable error) {
        if (Thread.currentThread().isInterrupted() || isScopeCancelled()) return true;
        if (error instanceof InterruptedException) return true;
        if ((error instanceof InterruptedIOException) && !(error instanceof SocketTimeoutException)) {
            String msg = error.getMessage();
            if (msg != null) {
                String low = msg.toLowerCase(Locale.ROOT);
                if (low.contains("timeout") || low.contains("timed out") || low.contains("deadline")) return false;
            }
            return true;
        }
        return false;
    }
    static boolean isLoopbackRelayHost(String rawHost) {
        if (rawHost == null) return false;
        String h = rawHost.trim().toLowerCase(Locale.ROOT);
        if ("127.0.0.1".equals(h) || "localhost".equals(h)) return true;
        return "10.0.2.2".equals(h) && !BridgeDetector.isPhysicalAndroidDevice();
    }
    /** Canonicalize DNS / IPv4 / IPv6 host syntax, rejecting backslashes, percent/zone IDs, bracketed domains, and IDNA spoofing. */
    private static String canonicalAsciiHost(String rawHost) {
        if (rawHost == null) return "";
        String h = rawHost.trim();
        if (h.isEmpty()) return "";
        boolean bracketedV6 = h.startsWith("[") && h.endsWith("]");
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            if (c <= 0x20 || c == '\\' || c == '/' || c == '?' || c == '#' || c == '@' || c == '%') return "";
        }
        if (bracketedV6) {
            String inner = h.substring(1, h.length() - 1);
            if (inner.indexOf(':') < 0 || parseIpv6Literal(inner) == null) return "";
            return h.toLowerCase(Locale.ROOT);
        }
        if (h.indexOf(':') >= 0) {
            return parseIpv6Literal(h) != null ? h.toLowerCase(Locale.ROOT) : "";
        }
        while (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        if (h.isEmpty()) return "";
        boolean nonAscii = false;
        for (int i = 0; i < h.length(); i++) {
            if (h.charAt(i) > 0x7F) { nonAscii = true; break; }
        }
        if (nonAscii) {
            try {
                h = IDN.toASCII(h, IDN.USE_STD3_ASCII_RULES);
            } catch (IllegalArgumentException badIdn) {
                return "";
            }
        }
        h = h.toLowerCase(Locale.ROOT);
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.')) return "";
        }
        if (h.startsWith(".") || h.contains("..")) return "";
        return h;
    }
    /** True when rawHost is empty, malformed, localhost/.local, or a private/loopback/link-local/reserved IPv4 or IPv6 literal. */
    public static boolean isBlockedHost(String rawHost) {
        String h = canonicalAsciiHost(rawHost);
        if (h.isEmpty()) return true;
        if (h.startsWith("[") && h.endsWith("]")) h = h.substring(1, h.length() - 1);
        if (h.isEmpty()) return true;
        if ("localhost".equals(h) || h.endsWith(".localhost") || h.endsWith(".local")) return true;
        if (h.indexOf(':') >= 0) {
            byte[] v6 = parseIpv6Literal(h);
            return v6 == null || isBlockedIpv6(v6);
        }
        long ipv4 = parseIpv4Literal(h);
        if (ipv4 >= 0) return isPrivateIpv4(ipv4);
        String tld = h.substring(h.lastIndexOf('.') + 1);
        if (!tld.isEmpty() && tld.charAt(0) >= '0' && tld.charAt(0) <= '9') return true;
        return false;
    }
    private static long ipv4FromBytes(byte[] b, int off) {
        return ((b[off] & 0xFFL) << 24)
            | ((b[off + 1] & 0xFFL) << 16)
            | ((b[off + 2] & 0xFFL) << 8)
            | (b[off + 3] & 0xFFL);
    }
    private static boolean isBlockedIpv6(byte[] b) {
        int b0 = b[0] & 0xFF, b1 = b[1] & 0xFF, b2 = b[2] & 0xFF, b3 = b[3] & 0xFF;
        // Multicast ff00::/8, Unique Local fc00::/7, Link-Local fe80::/10, Site-Local fec0::/10
        if (b0 == 0xFF || (b0 & 0xFE) == 0xFC) return true;
        if (b0 == 0xFE && ((b1 & 0xC0) == 0x80 || (b1 & 0xC0) == 0xC0)) return true;
        boolean prefix80Zero = true;
        for (int i = 0; i < 10; i++) if (b[i] != 0) { prefix80Zero = false; break; }
        if (prefix80Zero) {
            int b10 = b[10] & 0xFF, b11 = b[11] & 0xFF;
            // Unspecified ::/128, Loopback ::1/128, and IPv4-compatible ::w.x.y.z (/96)
            if (b10 == 0 && b11 == 0) {
                long low32 = ipv4FromBytes(b, 12);
                if (low32 == 0L || low32 == 1L) return true;
                return isPrivateIpv4(low32);
            }
            // IPv4-mapped ::ffff:w.x.y.z (/96)
            if (b10 == 0xFF && b11 == 0xFF) {
                return isPrivateIpv4(ipv4FromBytes(b, 12));
            }
        }
        // SIIT IPv4-translated ::ffff:0:w.x.y.z (/96)
        boolean prefix64Zero = true;
        for (int i = 0; i < 8; i++) if (b[i] != 0) { prefix64Zero = false; break; }
        if (prefix64Zero && (b[8] & 0xFF) == 0xFF && (b[9] & 0xFF) == 0xFF && b[10] == 0 && b[11] == 0) {
            return isPrivateIpv4(ipv4FromBytes(b, 12));
        }
        // NAT64 Well-Known 64:ff9b::/96 and Local-Use 64:ff9b:1::/48
        if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B) {
            if (b[4] == 0 && (b[5] & 0xFF) == 1) return true;
            return isPrivateIpv4(ipv4FromBytes(b, 12));
        }
        // 6to4 2002::/16 embeds IPv4 in bytes 2..5
        if (b0 == 0x20 && b1 == 0x02) {
            return isPrivateIpv4(ipv4FromBytes(b, 2));
        }
        // Teredo 2001:0000::/32 embeds bitwise-inverted client IPv4 in bytes 12..15
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) {
            return isPrivateIpv4((~ipv4FromBytes(b, 12)) & 0xFFFFFFFFL);
        }
        // IETF Protocol Assignments 2001:0000::/23 (incl. RFC 5180 Benchmarking 2001:2::/48), ORCHIDv2 2001:20::/28, and deprecated 6bone 3ffe::/16
        if (b0 == 0x20 && b1 == 0x01 && (b2 & 0xFE) == 0x00) return true;
        if (b0 == 0x20 && b1 == 0x01 && (b2 & 0xF0) == 0x20) return true;
        if (b0 == 0x3F && b1 == 0xFE) return true;
        // Discard-Only 100::/64 and Documentation 2001:db8::/32
        if (b0 == 0x01 && b1 == 0x00 && b2 == 0 && b3 == 0 && b[4] == 0 && b[5] == 0 && b[6] == 0 && b[7] == 0) return true;
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) return true;
        // ISATAP *:0000:5efe:w.x.y.z and *:0200:5efe:w.x.y.z
        if (((b[8] & 0xFD) == 0x00) && b[9] == 0x00 && (b[10] & 0xFF) == 0x5E && (b[11] & 0xFF) == 0xFE) {
            return isPrivateIpv4(ipv4FromBytes(b, 12));
        }
        return false;
    }
    /** Pure-Java zero-DNS RFC 4291 128-bit IPv6 literal parser (rejects zone IDs; supports :: compression and embedded IPv4). */
    private static byte[] parseIpv6Literal(String raw) {
        if (raw == null || raw.isEmpty() || raw.indexOf('%') >= 0) return null;
        String s = raw;
        if (s.length() < 2) return null;
        int dbl = s.indexOf("::");
        if (dbl >= 0 && s.indexOf("::", dbl + 2) >= 0) return null; // at most one ::
        if (dbl < 0 && (s.startsWith(":") || s.endsWith(":"))) return null;
        if (s.startsWith(":") && !s.startsWith("::")) return null;
        if (s.endsWith(":") && !s.endsWith("::")) return null;
        String leftPart = dbl >= 0 ? s.substring(0, dbl) : s;
        String rightPart = dbl >= 0 ? s.substring(dbl + 2) : "";
        String[] leftTokens = leftPart.isEmpty() ? new String[0] : leftPart.split(":", -1);
        String[] rightTokens = rightPart.isEmpty() ? new String[0] : rightPart.split(":", -1);
        long trailingV4 = -1L;
        if (rightTokens.length > 0 && rightTokens[rightTokens.length - 1].indexOf('.') >= 0) {
            trailingV4 = parseIpv4Literal(rightTokens[rightTokens.length - 1]);
            if (trailingV4 < 0) return null;
            rightTokens = Arrays.copyOf(rightTokens, rightTokens.length - 1);
        } else if (dbl < 0 && leftTokens.length > 0 && leftTokens[leftTokens.length - 1].indexOf('.') >= 0) {
            trailingV4 = parseIpv4Literal(leftTokens[leftTokens.length - 1]);
            if (trailingV4 < 0) return null;
            leftTokens = Arrays.copyOf(leftTokens, leftTokens.length - 1);
        }
        int v4Groups = trailingV4 >= 0 ? 2 : 0;
        int totalGroups = leftTokens.length + rightTokens.length + v4Groups;
        if (dbl >= 0 ? (totalGroups > 7) : (totalGroups != 8)) return null;
        byte[] out = new byte[16];
        int pos = 0;
        for (String tok : leftTokens) {
            int val = parseHexGroup16(tok);
            if (val < 0) return null;
            out[pos++] = (byte) ((val >>> 8) & 0xFF);
            out[pos++] = (byte) (val & 0xFF);
        }
        if (dbl >= 0) {
            int zeroGroups = 8 - totalGroups;
            pos += zeroGroups * 2;
        }
        for (String tok : rightTokens) {
            int val = parseHexGroup16(tok);
            if (val < 0) return null;
            out[pos++] = (byte) ((val >>> 8) & 0xFF);
            out[pos++] = (byte) (val & 0xFF);
        }
        if (trailingV4 >= 0) {
            out[pos++] = (byte) ((trailingV4 >>> 24) & 0xFF);
            out[pos++] = (byte) ((trailingV4 >>> 16) & 0xFF);
            out[pos++] = (byte) ((trailingV4 >>> 8) & 0xFF);
            out[pos++] = (byte) (trailingV4 & 0xFF);
        }
        return pos == 16 ? out : null;
    }
    private static int parseHexGroup16(String tok) {
        if (tok == null || tok.isEmpty() || tok.length() > 4) return -1;
        int v = 0;
        for (int i = 0; i < tok.length(); i++) {
            int d = hexVal(tok.charAt(i));
            if (d < 0) return -1;
            v = (v << 4) | d;
        }
        return v;
    }
    private static boolean isPrivateIpv4(long ip) {
        int a = (int) ((ip >>> 24) & 0xFF);
        int b = (int) ((ip >>> 16) & 0xFF);
        int c = (int) ((ip >>> 8) & 0xFF);
        return a == 0
            || a == 10
            || a == 127
            || (a == 100 && b >= 64 && b <= 127)
            || (a == 169 && b == 254)
            || (a == 172 && b >= 16 && b <= 31)
            || (a == 192 && b == 0 && (c == 0 || c == 2))
            || (a == 192 && b == 88 && c == 99)
            || (a == 192 && b == 168)
            || (a == 198 && (b == 18 || b == 19))
            || (a == 198 && b == 51 && c == 100)
            || (a == 203 && b == 0 && c == 113)
            || a >= 224;
    }
    /** Parse dotted, decimal, hex, or octal IPv4 literals without DNS network calls; returns -1 if domain name. */
    private static long parseIpv4Literal(String h) {
        if (h == null || h.isEmpty()) return -1L;
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || c == 'x' || c == '.')) return -1L;
        }
        String[] parts = h.split("\\.", -1);
        if (parts.length < 1 || parts.length > 4) return -1L;
        long[] nums = new long[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            if (p.isEmpty()) return -1L;
            try {
                if (p.startsWith("0x")) {
                    if (p.length() <= 2) return -1L;
                    int nz = 2;
                    while (nz < p.length() - 1 && p.charAt(nz) == '0') nz++;
                    String sig = p.substring(nz);
                    if (sig.isEmpty() || sig.length() > 8) return -1L;
                    nums[i] = Long.parseLong(sig, 16);
                } else if (p.length() > 1 && p.charAt(0) == '0') {
                    for (int k = 1; k < p.length(); k++) {
                        char oc = p.charAt(k);
                        if (oc < '0' || oc > '7') return -1L;
                    }
                    nums[i] = Long.parseLong(p, 8);
                } else {
                    for (int k = 0; k < p.length(); k++) {
                        char dc = p.charAt(k);
                        if (dc < '0' || dc > '9') return -1L;
                    }
                    nums[i] = Long.parseLong(p, 10);
                }
            } catch (NumberFormatException e) { return -1L; }
            if (nums[i] < 0) return -1L;
        }
        switch (parts.length) {
            case 1:
                return nums[0] <= 0xFFFFFFFFL ? nums[0] : -1L;
            case 2:
                if (nums[0] > 0xFFL || nums[1] > 0xFFFFFFL) return -1L;
                return (nums[0] << 24) | nums[1];
            case 3:
                if (nums[0] > 0xFFL || nums[1] > 0xFFL || nums[2] > 0xFFFFL) return -1L;
                return (nums[0] << 24) | (nums[1] << 16) | nums[2];
            case 4:
                if (nums[0] > 0xFFL || nums[1] > 0xFFL || nums[2] > 0xFFL || nums[3] > 0xFFL) return -1L;
                return (nums[0] << 24) | (nums[1] << 16) | (nums[2] << 8) | nums[3];
            default:
                return -1L;
        }
    }
    /** True when url uses http:// or https:// with a strict RFC 3986 authority, non-empty host, and no credentials, spaces, control chars, or authority backslashes. */
    public static boolean isHttpUrl(String url) {
        if (url == null) return false;
        String t = url.trim();
        if (!t.startsWith("https://") && !t.startsWith("http://")) return false;
        int schemeEnd = t.indexOf("://") + 3;
        boolean inAuthority = true;
        for (int i = schemeEnd; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c <= 0x20 || c == 0x7F) return false;
            if (inAuthority) {
                if (c == '/' || c == '?' || c == '#') {
                    inAuthority = false;
                } else if (c == '\\' || c == '@') {
                    return false;
                }
            }
        }
        try {
            URL u = new URL(t);
            String host = u.getHost();
            return host != null && !canonicalAsciiHost(host).isEmpty() && u.getUserInfo() == null;
        } catch (MalformedURLException e) { return false; }
    }
    /** True when SearchCore.get() is permitted to fetch this URL directly (public HTTPS or whitelisted cleartext). */
    public static boolean canFetchUrl(String url) {
        if (!isHttpUrl(url)) return false;
        try {
            URL u = new URL(url.trim());
            String host = u.getHost();
            if (isBlockedHost(host)) return false;
            return "https".equals(u.getProtocol()) || ("http".equals(u.getProtocol()) && cleartextAllowed(host));
        } catch (MalformedURLException e) { return false; }
    }
    private static final Set<String> rejectedReaderHosts = ConcurrentHashMap.newKeySet();
    public static boolean readerAvailable() { return rejectedReaderHosts.isEmpty(); }
    public static boolean readerAvailable(String url) { return !rejectedReaderHosts.contains(readerHost(url)); }
    public static void resetReaderState() { rejectedReaderHosts.clear(); }
    static String readerHost(String url) {
        try { return new URL(url).getHost().toLowerCase(Locale.ROOT); }
        catch (MalformedURLException e) { return url == null ? "" : url.toLowerCase(Locale.ROOT); }
    }
    static void noteReaderStatus(String url, int status) {
        if ((status == 401 || status == 403) && !readerHost(url).isEmpty()) rejectedReaderHosts.add(readerHost(url));
    }
    /** Optional explicit body relay; the app still validates its own upstream URLs and TLS. */
    public static void setBodyRelay(String base) { bodyRelay = base == null ? "" : base.trim(); }
    public static boolean bodyRelayConfigured() { return !bodyRelay.trim().isEmpty(); }
    public static String bodyRelayBase() { return bodyRelay.trim(); }
    static String relayUrl(String base, String target) {
        String encoded = enc(target);
        if (base.contains("{url}")) return base.replace("{url}", encoded);
        if (base.endsWith("=")) return base + encoded;
        return base + (base.contains("?") ? "&url=" : "?url=") + encoded;
    }

    static String join(String delimiter, Iterable<String> values) {
        StringBuilder result = new StringBuilder();
        boolean first = true;
        for (String value : values) {
            if (!first) result.append(delimiter);
            result.append(value);
            first = false;
        }
        return result.toString();
    }
    public static final int MAX_BYTES = 4 * 1024 * 1024;
    public static final class Result {
        public String title, magnet, page, note;
        public boolean privateTorrent=false;
        public String torrentUri;
        /** Publisher-provided direct .torrent URL, when the source supplies one. */
        public String torrentUrl;
        /** All names used for type inference, including the title fallback. */
        public final LinkedHashSet<String> fileNames = new LinkedHashSet<>();
        /** Only names actually published by a source or read from an imported .torrent. */
        public final LinkedHashSet<String> sourceFileNames = new LinkedHashSet<>();
        /** Optional exact per-file byte sizes extracted from .torrent metadata (capped at 2,000 entries). */
        public final LinkedHashMap<String, Long> sourceFileSizes = new LinkedHashMap<>();
        public final LinkedHashSet<String> fileTypes = new LinkedHashSet<>();
        /** Structured metadata for sorting. -1 means the field is unknown. */
        public long sizeBytes=-1;
        public int seeders=-1;
        public long dateMs=-1;
        public final String key;
        public final Set<String> sources = new LinkedHashSet<>();
        public final long observedAt = System.currentTimeMillis();
        /** Optional user-defined favorite group tag (e.g. 待下, 影视, 软件, 学习). */
        public volatile String favTag = "";
        /** Lazily folded keyword fields; source text / size is retained so later merges invalidate the cache in O(1). */
        volatile String foldedTitleSource, foldedTitle, foldedFiles;
        volatile int foldedFilesCount = -1;
        volatile int filesRev = 0;
        /** Lazily normalized title for SearchRanking so repeated UI sorts avoid ICU Normalizer jank. */
        volatile String rankTitleSource, rankTitle;
        /** Lazily computed episode tag & grouping keys for EpisodeGrouper so repeated UI renders do O(1) lookups. */
        volatile String episodeTagSource;
        volatile EpisodeGrouper.EpisodeTag episodeTagCache;
        volatile boolean episodeTagComputed;
        volatile String seriesBucketSource, seriesBucketCache;
        volatile String exactTitleSource, exactTitleCache;
        /** Cached UI card badges/spam flags so scrolling ListView avoids regexes on UI thread. */
        volatile String spamCheckTitle;
        volatile long spamCheckSize = -2L;
        volatile int spamCheckFiles = -1;
        volatile byte spamCheckVal;
        volatile String mediaTagsSource;
        volatile int mediaTagsFilesRev = -1;
        volatile List<String> mediaTagsCache;
        volatile String metaLineCache;
        volatile long metaCacheSize = -2L;
        volatile int metaCacheSeeds = -2;
        volatile long metaCacheDate = -2L;
        volatile int metaCacheFilesCount = -1;
        volatile int metaCacheMagLen = -1;
        public Result(String title, String magnet, String page, String source, String note) {
            this.magnet = normalizeMagnet(magnet);
            this.key = identity(this.magnet);
            this.title = title == null || title.trim().isEmpty() ? key : title.trim();
            this.page = page == null ? "" : page;
            this.note = note == null ? "" : note;
            sources.add(source == null || source.trim().isEmpty() ? "未知来源" : source);
            int mLen = this.magnet.length();
            int mPos = 8;
            while (mPos <= mLen) {
                int amp = this.magnet.indexOf('&', mPos);
                int end = amp < 0 ? mLen : amp;
                if (end - mPos > 3 && this.magnet.regionMatches(mPos, "dn=", 0, 3)) {
                    addInferredFileName(decodeRange(this.magnet, mPos + 3, end));
                } else if (this.sizeBytes < 0 && end - mPos > 3 && this.magnet.regionMatches(mPos, "xl=", 0, 3)) {
                    try {
                        long xl = Long.parseLong(decodeRange(this.magnet, mPos + 3, end).trim());
                        if (xl > 0L) this.sizeBytes = xl;
                    } catch (RuntimeException ignored) { }
                }
                if (amp < 0) break;
                mPos = amp + 1;
            }
            // Title fallback keeps file-type filtering useful, but it is not a published file list.
            addInferredFileName(this.title);
        }
        private Result(Result src) {
            this.key = src.key;
            this.title = src.title;
            this.magnet = src.magnet;
            this.page = src.page;
            this.note = src.note;
            this.privateTorrent = src.privateTorrent;
            this.torrentUri = src.torrentUri;
            this.torrentUrl = src.torrentUrl;
            this.sizeBytes = src.sizeBytes;
            this.seeders = src.seeders;
            this.dateMs = src.dateMs;
            this.favTag = src.favTag;
            this.fileNames.addAll(src.fileNames);
            this.sourceFileNames.addAll(src.sourceFileNames);
            this.sourceFileSizes.putAll(src.sourceFileSizes);
            this.fileTypes.addAll(src.fileTypes);
            this.sources.addAll(src.sources);
            this.filesRev = src.filesRev;
            this.foldedTitleSource = src.foldedTitleSource;
            this.foldedTitle = src.foldedTitle;
            this.foldedFilesCount = src.foldedFilesCount;
            this.foldedFilesRev = src.foldedFilesRev;
            this.foldedFiles = src.foldedFiles;
            this.rankTitleSource = src.rankTitleSource;
            this.rankTitle = src.rankTitle;
            this.episodeTagSource = src.episodeTagSource;
            this.episodeTagCache = src.episodeTagCache;
            this.episodeTagComputed = src.episodeTagComputed;
            this.seriesBucketSource = src.seriesBucketSource;
            this.seriesBucketCache = src.seriesBucketCache;
            this.exactTitleSource = src.exactTitleSource;
            this.exactTitleCache = src.exactTitleCache;
            this.spamCheckTitle = src.spamCheckTitle;
            this.spamCheckSize = src.spamCheckSize;
            this.spamCheckFiles = src.spamCheckFiles;
            this.spamCheckVal = src.spamCheckVal;
            this.mediaTagsSource = src.mediaTagsSource;
            this.mediaTagsFilesRev = src.mediaTagsFilesRev;
            this.mediaTagsCache = src.mediaTagsCache;
            this.metaLineCache = src.metaLineCache;
            this.metaCacheSize = src.metaCacheSize;
            this.metaCacheSeeds = src.metaCacheSeeds;
            this.metaCacheDate = src.metaCacheDate;
            this.metaCacheFilesCount = src.metaCacheFilesCount;
            this.metaCacheMagLen = src.metaCacheMagLen;
        }
        int foldedFilesRev = -1;
        /** Deep snapshot copy isolated from subsequent pagination/source merges. */
        public Result copySnapshot() {
            return new Result(this);
        }
        /** Pre-warm ICU normalization, Chinese folding, ranking, spam/tag badges, and episode grouping keys on worker threads. */
        public void prewarmSearchCaches() {
            cachedFoldedTitle();
            if (!sourceFileNames.isEmpty()) cachedFoldedFiles();
            SearchRanking.cachedNormalized(this);
            EpisodeGrouper.seriesBucketKey(this);
            EpisodeGrouper.exactTitleKey(this);
            MagnetToolkit.isLikelySpam(this);
            MagnetToolkit.extractMediaTags(this);
        }
        String cachedFoldedTitle() {
            String titleSource = title == null ? "" : title;
            if (!titleSource.equals(foldedTitleSource) || foldedTitle == null) {
                foldedTitleSource = titleSource;
                foldedTitle = foldedText(titleSource);
            }
            return foldedTitle;
        }
        String cachedFoldedFiles() {
            int count = sourceFileNames.size();
            if (count == 0) return "";
            if (count != foldedFilesCount || filesRev != foldedFilesRev || foldedFiles == null) {
                foldedFilesCount = count;
                foldedFilesRev = filesRev;
                foldedFiles = foldedText(join(" ", sourceFileNames));
            }
            return foldedFiles;
        }
        /** Add a file name and derive the filter categories it implies. */
        /** Add a real published/imported file name; also usable for type inference. */
        public void addFileName(String raw) {
            if (addInferredFileName(raw)) sourceFileNames.add(raw.trim());
        }
        /** Add a real published/imported file name along with its exact byte size when known. */
        public void addFileName(String raw, long byteLength) {
            if (addInferredFileName(raw)) {
                String trimmed = raw.trim();
                sourceFileNames.add(trimmed);
                if (byteLength >= 0L && sourceFileSizes.size() < 2000) {
                    sourceFileSizes.put(trimmed, byteLength);
                }
            }
        }
        private boolean addInferredFileName(String raw) {
            if (raw == null) return false;
            String name = raw.trim();
            if (name.isEmpty()) return false;
            if (fileNames.add(name)) {
                filesRev++;
                Set<String> byExt = SearchCore.fileTypesFromName(name);
                if (!byExt.isEmpty()) fileTypes.addAll(byExt);
                else fileTypes.addAll(SearchCore.inferTypesFromTitle(name));
            }
            return true;
        }

        private static final int MAX_MERGED_TRACKERS = 40;
        private static final int MAX_MERGED_MAGNET_LEN = 28000;

        public void merge(Result other) {
            if (!key.equals(other.key)) throw new IllegalArgumentException("不能合并不同信息哈希");
            mergeUnchecked(other);
        }

        /** Merge when two entries represent the same torrent across v1/v2 hybrid or BEP-52 truncated identities. */
        public void mergeCompatible(Result other) {
            if (!sameTorrent(this, other)) throw new IllegalArgumentException("不能合并不同信息哈希");
            mergeUnchecked(other);
        }

        private void mergeUnchecked(Result other) {
            privateTorrent |= other.privateTorrent;
            if (torrentUri == null) torrentUri = other.torrentUri;
            if (torrentUrl == null) torrentUrl = other.torrentUrl;
            if (!isHttpUrl(page) && isHttpUrl(other.page)) page = other.page;
            if ((note == null || note.isEmpty()) && other.note != null && !other.note.isEmpty()) note = other.note;
            else if (note != null && !note.contains("站点报告") && other.note != null && other.note.contains("站点报告")) {
                note = note.isEmpty() ? other.note : note + " · " + other.note;
            }
            int prevFiles = fileNames.size();
            fileNames.addAll(other.fileNames);
            if (fileNames.size() != prevFiles) filesRev++;
            sourceFileNames.addAll(other.sourceFileNames);
            if (!other.sourceFileSizes.isEmpty() && sourceFileSizes.size() < 2000) {
                for (Map.Entry<String, Long> fe : other.sourceFileSizes.entrySet()) {
                    if (sourceFileSizes.size() >= 2000) break;
                    sourceFileSizes.putIfAbsent(fe.getKey(), fe.getValue());
                }
            }
            fileTypes.addAll(other.fileTypes);
            if (sizeBytes <= 0 && other.sizeBytes > 0) sizeBytes = other.sizeBytes;
            if (other.seeders > seeders) seeders = other.seeders;
            if (dateMs < 0 && other.dateMs >= 0) dateMs = other.dateMs;
            if ((favTag == null || favTag.isEmpty()) && other.favTag != null && !other.favTag.isEmpty()) favTag = other.favTag;
            sources.addAll(other.sources);
            String selfBtmh = extractBtmh(magnet);
            String otherBtmh = extractBtmh(other.magnet);
            String effBtmh = selfBtmh != null ? selfBtmh : otherBtmh;
            String truncBtih = effBtmh != null ? truncatedV2Btih(effBtmh) : null;
            boolean selfIsPureV2Key = key.startsWith("urn:btmh:");
            boolean selfIsTruncV2Key = truncBtih != null && truncBtih.equals(key);
            LinkedHashSet<String> params = new LinkedHashSet<>();
            Set<String> seenTrackers = new HashSet<>();
            boolean hasBtih = false, hasBtmh = false, hasDn = false;
            int trCount = 0;
            int totalLen = 8;
            int mLen = magnet.length(), mPos = 8;
            while (mPos <= mLen) {
                int amp = magnet.indexOf('&', mPos);
                int end = amp < 0 ? mLen : amp;
                String p = magnet.substring(mPos, end);
                if (!p.isEmpty()) {
                    if (p.startsWith("xt=urn:btih:")) { hasBtih = true; params.add(p); totalLen += p.length() + 1; }
                    else if (p.startsWith("xt=urn:btmh:")) { hasBtmh = true; params.add(p); totalLen += p.length() + 1; }
                    else if (p.startsWith("dn=")) { hasDn = true; if (totalLen + p.length() + 1 <= MAX_MERGED_MAGNET_LEN && params.add(p)) totalLen += p.length() + 1; }
                    else if (p.startsWith("tr=")) {
                        String normTr = normalizedTrackerKey(p.substring(3));
                        if (trCount < MAX_MERGED_TRACKERS && totalLen + p.length() + 1 <= MAX_MERGED_MAGNET_LEN && seenTrackers.add(normTr)) {
                            params.add(p); trCount++; totalLen += p.length() + 1;
                        }
                    } else if (totalLen + p.length() + 1 <= MAX_MERGED_MAGNET_LEN) {
                        if (params.add(p)) totalLen += p.length() + 1;
                    }
                }
                if (amp < 0) break;
                mPos = amp + 1;
            }
            int oLen = other.magnet.length(), oPos = 8;
            while (oPos <= oLen) {
                int amp = other.magnet.indexOf('&', oPos);
                int end = amp < 0 ? oLen : amp;
                if (end > oPos) {
                    if (other.magnet.regionMatches(oPos, "tr=", 0, 3)) {
                        String p = other.magnet.substring(oPos, end);
                        String normTr = normalizedTrackerKey(p.substring(3));
                        if (trCount < MAX_MERGED_TRACKERS && totalLen + p.length() + 1 <= MAX_MERGED_MAGNET_LEN && seenTrackers.add(normTr)) {
                            params.add(p); trCount++; totalLen += p.length() + 1;
                        }
                    } else if (!hasDn && other.magnet.regionMatches(oPos, "dn=", 0, 3)) {
                        String p = other.magnet.substring(oPos, end);
                        if (totalLen + p.length() + 1 <= MAX_MERGED_MAGNET_LEN && params.add(p)) {
                            hasDn = true;
                            totalLen += p.length() + 1;
                        }
                    } else if (other.magnet.regionMatches(oPos, "ws=", 0, 3)) {
                        String p = other.magnet.substring(oPos, end);
                        if (totalLen + p.length() + 1 <= MAX_MERGED_MAGNET_LEN && params.add(p)) totalLen += p.length() + 1;
                    } else if (!hasBtmh && !selfIsTruncV2Key && other.magnet.regionMatches(oPos, "xt=urn:btmh:", 0, 12)) {
                        String p = other.magnet.substring(oPos, end);
                        params.add(p); hasBtmh = true; totalLen += p.length() + 1;
                    } else if (!hasBtih && !selfIsPureV2Key && other.magnet.regionMatches(oPos, "xt=urn:btih:", 0, 12)) {
                        String p = other.magnet.substring(oPos, end);
                        String btihUrn = p.substring(3);
                        if (truncBtih == null || !truncBtih.equals(btihUrn)) {
                            params.add(p); hasBtih = true; totalLen += p.length() + 1;
                        }
                    }
                }
                if (amp < 0) break;
                oPos = amp + 1;
            }
            magnet = "magnet:?" + SearchCore.join("&", params);
        }
    }
    /** Favorite persistence keeps the publisher .torrent URL and structured metadata for full restore. */
    public static JSONObject savedJson(Result result) {
        try {
            JSONObject v = new JSONObject();
            v.put("title", result.title);
            v.put("magnet", result.magnet);
            v.put("page", result.page);
            String cleanNote = result.note == null ? "" : result.note;
            if (cleanNote.startsWith("本地收藏（未刷新） · ")) cleanNote = cleanNote.substring("本地收藏（未刷新） · ".length());
            else if (cleanNote.equals("本地收藏（未刷新）")) cleanNote = "";
            v.put("note", cleanNote);
            v.put("privateTorrent", result.privateTorrent);
            if (result.torrentUri != null) v.put("torrentUri", result.torrentUri);
            if (result.torrentUrl != null) v.put("torrentUrl", result.torrentUrl);
            if (result.sizeBytes >= 0) v.put("sizeBytes", result.sizeBytes);
            if (result.seeders >= 0) v.put("seeders", result.seeders);
            if (result.dateMs >= 0) v.put("dateMs", result.dateMs);
            if (result.favTag != null && !result.favTag.trim().isEmpty()) v.put("favTag", result.favTag.trim());
            if (!result.sourceFileNames.isEmpty()) {
                org.json.JSONArray files = new org.json.JSONArray();
                JSONObject fileSizes = new JSONObject();
                int cap = 0;
                for (String name : result.sourceFileNames) {
                    files.put(name);
                    Long sz = result.sourceFileSizes.get(name);
                    if (sz != null && sz >= 0L) fileSizes.put(name, sz.longValue());
                    if (++cap >= 500) break;
                }
                v.put("files", files);
                if (fileSizes.length() > 0) v.put("fileSizes", fileSizes);
            }
            org.json.JSONArray srcArr = new org.json.JSONArray();
            for (String s : result.sources) if (s != null && !s.trim().isEmpty()) srcArr.put(s.trim());
            v.put("sources", srcArr);
            v.put("source", join(", ", result.sources));
            v.put("savedAt", System.currentTimeMillis());
            return v;
        } catch (org.json.JSONException failure) {
            throw new IllegalArgumentException("收藏数据无法序列化", failure);
        }
    }

    /** Rebuild a favorite with its direct link and metadata, so sorting and dedup behave as in live search. */
    public static Result fromSavedJson(JSONObject v) throws Exception {
        String note = v.optString("note", "").trim();
        if (!note.startsWith("本地收藏（未刷新）")) {
            note = note.isEmpty() ? "本地收藏（未刷新）" : ("本地收藏（未刷新） · " + note);
        }
        List<String> srcParts = new ArrayList<>();
        org.json.JSONArray srcArr = v.optJSONArray("sources");
        if (srcArr != null && srcArr.length() > 0) {
            for (int i = 0; i < srcArr.length(); i++) {
                String item = srcArr.optString(i, "").trim();
                if (!item.isEmpty()) srcParts.add(item);
            }
        } else {
            String rawSrc = v.optString("source", "收藏");
            for (String part : rawSrc.split(", ")) {
                String trimmedSrc = part.trim();
                if (!trimmedSrc.isEmpty()) srcParts.add(trimmedSrc);
            }
        }
        String firstSrc = srcParts.isEmpty() ? "收藏" : srcParts.get(0);
        Result r = new Result(v.getString("title"), v.getString("magnet"), v.optString("page"),
            firstSrc, note);
        for (int i = 1; i < srcParts.size(); i++) r.sources.add(srcParts.get(i));
        r.privateTorrent = v.optBoolean("privateTorrent", false);
        String uri = v.optString("torrentUri", "");
        if (uri.startsWith("content://")) r.torrentUri = uri;
        String direct = v.optString("torrentUrl", "");
        if (direct.startsWith("https://") && canFetchUrl(direct)) r.torrentUrl = direct;
        if (v.has("sizeBytes")) r.sizeBytes = v.optLong("sizeBytes", -1);
        if (v.has("seeders")) r.seeders = v.optInt("seeders", -1);
        if (v.has("dateMs")) r.dateMs = v.optLong("dateMs", -1);
        String favTag = v.optString("favTag", "").trim();
        if (!favTag.isEmpty()) r.favTag = favTag;
        org.json.JSONArray files = v.optJSONArray("files");
        JSONObject fileSizes = v.optJSONObject("fileSizes");
        if (files != null) {
            for (int i = 0; i < files.length(); i++) {
                String name = files.optString(i, "");
                if (!name.isEmpty()) {
                    long fsz = (fileSizes != null && fileSizes.has(name)) ? fileSizes.optLong(name, -1L) : -1L;
                    r.addFileName(name, fsz);
                }
            }
        }
        return r;
    }

    /** True only for a publisher-provided public HTTPS .torrent download that the app can offer as a direct link. */
    public static boolean hasDirectTorrent(Result result) {
        return result != null && result.torrentUrl != null
            && result.torrentUrl.startsWith("https://") && canFetchUrl(result.torrentUrl);
    }
    /** Outcome of merging two rows that share one normalized magnet identity. */
    public static final class MergeOutcome {
        /** The row that stays in the result map; direct-link rows win. */
        public final Result keep;
        /** True when fields shown on the card changed and the UI must repaint. */
        public final boolean visibleChanged;
        MergeOutcome(Result keep, boolean visibleChanged) {
            this.keep = keep;
            this.visibleChanged = visibleChanged;
        }
    }
    /** Normalize tracker URI for duplicate suppression (lowercase scheme/host, strip trailing slash). */
    private static String normalizedTrackerKey(String encodedTracker) {
        String raw;
        try { raw = decodeRange(encodedTracker, 0, encodedTracker.length()).trim(); }
        catch (IllegalArgumentException e) { raw = encodedTracker.trim(); }
        int schemeEnd = raw.indexOf("://");
        if (schemeEnd > 0) {
            int pathStart = raw.indexOf('/', schemeEnd + 3);
            if (pathStart < 0) {
                raw = raw.toLowerCase(Locale.ROOT);
            } else {
                String head = raw.substring(0, pathStart).toLowerCase(Locale.ROOT);
                String path = raw.substring(pathStart);
                while (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
                raw = head + path;
            }
        }
        return raw;
    }

    /** True when two Result rows represent the same torrent (exact key, shared v2 BTMH, or BEP-52 truncated v2 BTIH). */
    public static boolean sameTorrent(Result a, Result b) {
        if (a == null || b == null) return false;
        if (a.key.equals(b.key)) return true;
        String btmhA = extractBtmh(a.magnet), btmhB = extractBtmh(b.magnet);
        if (btmhA != null && btmhA.equals(btmhB)) return true;
        if (btmhA != null) {
            String truncA = truncatedV2Btih(btmhA);
            if (truncA != null && truncA.equals(b.key)) return true;
        }
        if (btmhB != null) {
            String truncB = truncatedV2Btih(btmhB);
            if (truncB != null && truncB.equals(a.key)) return true;
        }
        return false;
    }

    /** Extract the urn:btmh:1220... identity from a normalized magnet if present, else null. */
    public static String extractBtmh(String normalized) {
        if (normalized == null || normalized.length() < 20) return null;
        int len = normalized.length(), pos = 8;
        while (pos <= len) {
            int amp = normalized.indexOf('&', pos);
            int end = amp < 0 ? len : amp;
            if (end - pos == 80 && normalized.regionMatches(pos, "xt=urn:btmh:1220", 0, 16)) {
                return normalized.substring(pos + 3, end);
            }
            if (amp < 0) break;
            pos = amp + 1;
        }
        return null;
    }

    /** BEP-52 truncated v2 infohash (first 20 bytes / 40 hex chars of SHA-256) as urn:btih:<hex40>. */
    public static String truncatedV2Btih(String btmhUrn) {
        if (btmhUrn == null || btmhUrn.length() != 77 || !btmhUrn.startsWith("urn:btmh:1220")) return null;
        return "urn:btih:" + btmhUrn.substring(13, 53);
    }

    /** All dedup lookup keys (primary + secondary v2 BTMH + BEP-52 truncated BTIH) for one Result. */
    public static List<String> allIdentityKeys(Result r) {
        if (r == null) return Collections.emptyList();
        List<String> keys = new ArrayList<>(3);
        keys.add(r.key);
        String btmh = extractBtmh(r.magnet);
        if (btmh != null) {
            if (!btmh.equals(r.key)) keys.add(btmh);
            String trunc = truncatedV2Btih(btmh);
            if (trunc != null && !trunc.equals(r.key)) keys.add(trunc);
        }
        return keys;
    }

    private static boolean isPlaceholderTitle(Result r) {
        if (r == null || r.title == null) return true;
        String t = r.title.trim();
        return t.isEmpty() || t.equals(r.key) || isHex40(t) || "导入的磁力".equals(t) || "剪贴板磁链".equals(t);
    }

    /**
     * Deduplicate by identity. A publisher-provided .torrent link always wins over a
     * magnet-only row, so the resource with a direct link is the one users see.
     */
    public static MergeOutcome mergePreferred(Result previous, Result incoming, Comparator<Result> preference) {
        if (!sameTorrent(previous, incoming)) throw new IllegalArgumentException("不能合并不同信息哈希");
        boolean incomingDirect = hasDirectTorrent(incoming);
        boolean previousDirect = hasDirectTorrent(previous);
        String btmhPrev = extractBtmh(previous.magnet);
        String btmhInc = extractBtmh(incoming.magnet);
        String effBtmh = btmhPrev != null ? btmhPrev : btmhInc;
        String truncBtih = effBtmh != null ? truncatedV2Btih(effBtmh) : null;
        boolean prevIsTruncOnly = truncBtih != null && btmhPrev == null && previous.key.equals(truncBtih);
        boolean incIsTruncOnly = truncBtih != null && btmhInc == null && incoming.key.equals(truncBtih);
        Result keep;
        if (prevIsTruncOnly && btmhInc != null) {
            keep = incoming;
        } else if (incIsTruncOnly && btmhPrev != null) {
            keep = previous;
        } else if (incomingDirect && !previousDirect) keep = incoming;
        else if (previousDirect && !incomingDirect) keep = previous;
        else if (previous.key.startsWith("urn:btmh:") && incoming.key.startsWith("urn:btih:")) {
            // If incoming only holds BEP-52's 20-byte truncated SHA-256, prefer the full 256-bit v2 magnet.
            keep = incoming.key.equals(truncBtih) ? previous : incoming;
        } else if (incoming.key.startsWith("urn:btmh:") && previous.key.startsWith("urn:btih:")) {
            keep = previous.key.equals(truncBtih) ? incoming : previous;
        } else keep = preference.compare(incoming, previous) < 0 ? incoming : previous;
        Result other = keep == incoming ? previous : incoming;
        long beforePrevious = visibleSignature(previous);
        if (isPlaceholderTitle(keep) && !isPlaceholderTitle(other)) {
            keep.title = other.title;
        }
        keep.mergeCompatible(other);
        return new MergeOutcome(keep, visibleSignature(keep) != beforePrevious);
    }
    public static final int KEYWORD_SCOPE_BOTH = 0;
    public static final int KEYWORD_SCOPE_TITLE = 1;
    public static final int KEYWORD_SCOPE_FILES = 2;

    private static final Pattern NON_ALNUM = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern HEX40 = Pattern.compile("(?i)[a-f0-9]{40}");
    private static final Pattern BASE32_32 = Pattern.compile("(?i)[a-z2-7]{32}");
    private static final Pattern HASH_ANY = Pattern.compile("(?i)[a-f0-9]{40}|[a-z2-7]{32}");
    private static final Pattern BTMH_URN = Pattern.compile("(?i)urn:btmh:1220[a-f0-9]{64}");
    private static final Pattern UNSIGNED_INT = Pattern.compile("([0-9]+)");
    private static final Pattern DATE_SLASH_PATTERN = Pattern.compile("\\d{1,2}/\\d{1,2}/\\d{4}");
    private static final Pattern DATE_ISO_PATTERN = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern XCCL_HASH_PATTERN = Pattern.compile("/hash/([a-fA-F0-9]{40})\\.html");
    private static final Pattern XCCL_EMPTY_PATTERN = Pattern.compile("找到\\s*0\\s*条结果");
    private static final Pattern BITSEARCH_EMPTY_PATTERN = Pattern.compile("Found\\s+0\\s+results", Pattern.CASE_INSENSITIVE);
    private static final Pattern CANONICAL_INT = Pattern.compile("0|-?[1-9][0-9]*");

    private static final int CJK_BASE = 0x4E00;
    private static final int CJK_END = 0x9FFF;
    /** Paired [Traditional, Simplified] CJK mappings for common media/anime/movie/software titles. */
    static final String TRAD_SIMP_PAIRS =
        "並并亂乱亞亚俠侠倉仓個个們们倫伦偉伟偵侦偽伪傑杰傘伞備备傢家傳传傷伤僅仅僑侨僕仆價价儀仪億亿優优"
        + "儲储兌兑兒儿內内兩两冊册凍冻凜凛凱凯別别刪删則则剛刚剝剥剮剐創创劃划劇剧劉刘劍剑劑剂動动務务勳勋"
        + "勵励勸劝勻匀匯汇匱匮區区協协卻却厭厌厲厉參参叢丛吳吴吶呐呂吕員员問问啞哑啟启喚唤喪丧喬乔單单喲哟"
        + "嗆呛嗇啬嗎吗嗚呜嘆叹嘔呕嘗尝嘩哗嘯啸嘰叽噓嘘噸吨嚇吓嚴严嚶婴囀转囁嗫囂嚣囉啰囑嘱國国圍围園园圓圆"
        + "圖图團团執执堅坚堯尧報报場场塗涂塵尘墾垦壇坛壓压壘垒壞坏壟垄壩坝壯壮壺壶壽寿夠够夢梦夥伙夾夹奧奥"
        + "奪夺奮奋妝妆婁娄婦妇媽妈嫻娴嬌娇嬤嬷嬪嫔嬰婴孫孙學学孿孪實实寧宁審审寫写寬宽寵宠寶宝將将專专尋寻"
        + "對对導导尷尴屆届屍尸屜屉屢屡層层屬属岡冈島岛峽峡崗岗嵐岚嶄崭嶇岖嶢峣嶸嵘嶺岭嶼屿嶽岳巒峦巔巅帥帅"
        + "師师帳帐帶带幀帧幘帻幟帜幣币幫帮幹干幾几庫库廁厕廂厢廈厦廚厨廟庙廠厂廢废廣广廩廪廬庐廳厅張张強强"
        + "彈弹彌弥彎弯彞彝彥彦徑径從从復复徵征徹彻悵怅悶闷惡恶惱恼惲恽惻恻愛爱愜惬愨悫愴怆愷恺愾忾慄栗態态"
        + "慍愠慘惨慚惭慟恸慣惯慪怄慫怂慮虑慶庆憂忧憊惫憐怜憑凭憒愦憚惮憤愤憫悯憮怃憲宪憶忆懇恳應应懍懔懟怼"
        + "懣懑懲惩懶懒懷怀懸悬懺忏懼惧懾慑戀恋戇戆戰战戲戏戶户拋抛挾挟掃扫掄抡掙挣掛挂揀拣揚扬換换揮挥損损"
        + "搗捣搶抢摯挚摳抠摶搏撈捞撓挠撝挥撟挢撥拨撫抚撲扑撻挞撾挝撿捡擁拥擄掳擇择擊击擋挡擔担據据擠挤擬拟"
        + "擯摈擰拧擱搁擲掷擴扩擷撷擺摆擻擞擼撸擾扰擿摘攄摅攆撵攏拢攔拦攖撄攙搀攛蹿攜携攝摄攢攒攣挛攤摊攪搅"
        + "攬揽敗败敘叙敵敌數数斂敛斃毙斕斓斬斩斷断於于時时暘旸曇昙曉晓曖暧曠旷書书會会朧胧東东柵栅梟枭棄弃"
        + "棟栋棧栈棲栖楓枫業业極极構构槍枪槳桨樁桩樂乐樓楼標标樣样樹树樺桦橋桥機机檔档檜桧檢检檣樯檯台檳槟"
        + "檸柠檻槛櫃柜櫚榈櫛栉櫝椟櫞橼櫟栎櫥橱櫧槠櫨栌櫪枥櫫橥櫬衬櫱蘖櫻樱欄栏權权欒栾欖榄欽钦歐欧歟欤歡欢"
        + "歲岁歷历歸归歿殁殘残殞陨殤殇殫殚殭僵殮殓殯殡殲歼殺杀殼壳毀毁毆殴毿毵氈毡氣气氫氢氬氩汙污決决沒没"
        + "沖冲況况洶汹涼凉淒凄淚泪淨净淪沦淵渊淶莱淺浅渙涣減减渦涡測测渾浑湊凑湧涌湯汤溈沩準准溝沟溫温滄沧"
        + "滅灭滌涤滬沪滯滞滲渗滸浒滾滚滿满漁渔漢汉漣涟漲涨漸渐漿浆潔洁潤润潯浔潰溃澀涩澆浇澇涝澗涧澠渑澤泽"
        + "澱淀濁浊濃浓濕湿濘泞濟济濤涛濫滥濱滨濺溅濾滤瀏浏瀕濒瀘滤瀝沥瀟潇瀠潆瀦潴瀧泷瀨濑瀰弥瀲潋瀾澜灃沣"
        + "灄滠灑洒灕漓灘滩灠榄灣湾灤滦灧滟灩滟災灾為为烏乌烴烃無无煉炼煒炜煙烟煥焕煩烦煬炀熾炽燁烨燈灯燉炖"
        + "燒烧燙烫燜焖營营燦灿燭烛燴烩燻熏燼烬燾焘爍烁爐炉爛烂爭争爺爷爾尔牆墙牘牍牽牵犢犊犧牺狀状狹狭狽狈"
        + "猙狰猶犹獎奖獫猃獵猎獷犷獸兽獺獭獻献獼猕玀猓玨珏現现琺珐琿珲瑋玮瑒玚瑣琐瑤瑶瑩莹瑪玛瑯琅璉琏環环"
        + "璵玙璽玺瓊琼瓏珑瓔璎瓚瓒甌瓯甕瓮產产畝亩畢毕畫画異异當当疇畴疊叠痙痉瘋疯瘍疡瘓痪瘞瘗瘡疮瘧疟瘺瘘"
        + "療疗癆痨癇痫癉瘅癒愈癘疠癟瘪癡痴癢痒癤疖癥症癧疬癩癞癬癣癭瘿癮瘾癰痈癱瘫癲癫發发皚皑皰疱皺皱盜盗"
        + "盞盏盡尽監监盤盘盧卢盪荡眾众睜睁睞睐瞇眯瞘眍瞞瞒瞭了瞶瞆瞼睑矇蒙矓眬矚瞩矯矫碼码磚砖磣碜磧碛磯矶"
        + "磽硗礄桥礎础礙碍礦矿礪砺礫砾礬矾礱砻祿禄禍祸禦御禪禅禮礼禱祷禿秃稅税稈秆稟禀種种稱称穀谷穌稣積积"
        + "穎颖穡穑穢秽穩稳穫获窩窝窪洼窮穷窯窑窵窎窶窭窺窥竄窜竅窍竇窦竈灶竊窃競竞筆笔筍笋筧笕箋笺箏筝節节"
        + "範范築筑篋箧篤笃篩筛篳筚簀箦簍篓簑蓑簞箪簡简簣篑簫箫簷檐簽签簾帘籃篮籌筹籜箨籟籁籠笼籤签籩笾籪簖"
        + "籬篱籮箩籲吁粵粤糝糁糞粪糧粮糰团糲粝糴籴糶粜糾纠紀纪紂纣約约紅红紆纡紇纥紈纨紉纫紋纹納纳紐纽紓抒"
        + "純纯紕纰紗纱紘纮紙纸級级紛纷紜纭紡纺紮扎細细紱绂紲绁紳绅紵纻紹绍紺绀紼绋紿绐絀绌終终組组絆绊絎绗"
        + "結结絕绝絛绦絝绔絞绞絡络絢绚給给絨绒絰绖統统絲丝絳绛絹绢綁绑綃绡綆绠綈绨綉绣綌绤綏绥經经綜综綞缍"
        + "綠绿綢绸綣绻綫线綬绶維维綯绹綰绾綱纲網网綳绷綴缀綵彩綸纶綹绺綺绮綻绽綽绰綾绫綿绵緄绲緇缁緊紧緋绯"
        + "緑绿緒绪緔绱緗缃緘缄緙缂線线緝缉緞缎締缔緡缗緣缘緦缌編编緩缓緬缅緯纬緱缑緲缈練练緶缏緹缇緻致縈萦"
        + "縉缙縊缢縋缒縐皱縑缣縕缊縗缞縛缚縝缜縞缟縟缛縣县縫缝縭离縮缩縱纵縲累縳缚縴纤縵慢縶絷縷缕縹缥總总"
        + "績绩繃绷繅缫繆缪繒缯織织繕善繚缭繞绕繡绣繢绘繩绳繪绘繫系繭茧繮缰繯缳繰缲繳缴繹译繼继繽缤繾缱纈缬"
        + "纊纩續续纍累纏缠纓缨纔才纖纤纘缵纜缆罈坛罌罂罰罚罵骂罷罢羅罗羆罴羈羁羋芈羥羟羨羡義义習习翹翘翽翙"
        + "聖圣聞闻聯联聰聪聲声聳耸聵聩聶聂職职聽听聾聋肅肃脅胁脈脉脛胫脫脱脹胀腎肾腖胨腡脶腦脑腫肿腳脚腸肠"
        + "膃腽膚肤膠胶膩腻膽胆膾脍膿脓臉脸臍脐臏膑臘腊臚胪臟脏臠脔臥卧臨临臺台與与興兴舉举舊旧艙舱艦舰艱艰"
        + "芻刍苧苎茲兹荊荆莊庄莖茎莢荚莧苋華华菸烟萇苌萊莱萬万萵莴葉叶葒荭葤荮葦苇葷荤蒓莼蒔时蒞莅蒼苍蓀荪"
        + "蓋盖蓧莜蓮莲蓯苁蓴莼蓽荜蔔卜蔞蒌蔣蒋蔥葱蔦茑蔭荫蕁荨蕆蒇蕎荞蕒荬蕓芸蕕莸蕘荛蕢蒉蕩荡蕪芜蕭萧蕷蓣"
        + "薈荟薊蓟薌芗薑姜薔蔷薘荙薦荐薩萨薰熏薹苔薺荠藍蓝藎荩藝艺藥药藶苈藹蔼蘄蕲蘆芦蘇苏蘊蕴蘋苹蘚藓蘞蔹"
        + "蘢茏蘭兰蘺蓠蘿萝處处虛虚虜虏號号虧亏虯虬蛺蛱蛻蜕蜆蚬蝕蚀蝟猬蝦虾蝨虱蝸蜗螄蛳螞马螢萤螻蝼螿螀蟈蝈"
        + "蟣虮蟬蝉蟯蛲蟲虫蟶蛏蟻蚁蠅蝇蠆虿蠍蝎蠐蛴蠑蝾蠔蚝蠟蜡蠣蛎蠱蛊蠶蚕蠼蠷衆众術术衛卫衝冲補补裝装裡里"
        + "製制複复褲裤褳裢褸褛褻亵襉裥襖袄襝裣襠裆襤褴襪袜襯衬襲袭見见規规覓觅視视覘觇覡觋覥觍覦觎親亲覬觊"
        + "覯觏覲觐覷觑覺觉覽览覿觌觀观觴觞觸触訂订訃讣計计訊讯訌讧討讨訐讦訓训訕讪訖讫記记訛讹訝讶訟讼訣诀"
        + "訥讷訪访設设許许訴诉診诊詆诋詎距詐诈詒诒詔诏評评詘诎詛诅詞词詠咏詢询詣诣試试詩诗詫诧詬诟詭诡詮诠"
        + "詰诘話话該该詳详詵诜詼诙詿诖誄诔誅诛誆诓誇夸誌志認认誑诳誕诞誘诱誚诮語语誠诚誡诫誣诬誤误誥诰誦诵"
        + "誨诲說说誰谁課课誶谇誹诽誼谊調调諂谄諄谆談谈諉诿請请諍诤諏诹諑诼諒谅論论諗谂諛谀諜谍諝谞諞谝諡谥"
        + "諢诨諤谔諦谛諧谐諫谏諭谕諮咨諱讳諳谙諶谌諷讽諸诸諺谚諼谖諾诺謀谋謁谒謂谓謄誊謅诌謊谎謎谜謐谧謔谑"
        + "謖谡謗谤謙谦講讲謝谢謠谣謡谣謨摸謫谪謬谬謳讴謹谨謾谩證证譎谲譏讥譖谮識识譙谯譚谭譜谱譫谵譯译議议"
        + "譴谴護护譽誉讀读變变讎仇讒谗讓让讕谰讖谶讚赞讜谠讞谳豈岂豎竖豐丰豔艳豬猪貓猫貝贝貞贞負负財财貢贡"
        + "貧贫貨货販贩貪贪貫贯責责貯贮貰贳貲赀貳贰貴贵貶贬買买貸贷貺贶費费貼贴貽贻貿贸賀贺賁贲賂赂賃赁賄贿"
        + "賅赅資资賈贾賊贼賑赈賒赊賓宾賕赇賙赒賚赉賜赐賞赏賠赔賡赓賢贤賣卖賤贱賦赋賧赕質质賬账賭赌賴赖賺赚"
        + "賻赙購购賽赛賾赜贄挚贅赘贈赠贊赞贍赡贏赢贐赆贓赃贖赎贗赝贛赣趕赶趙赵趨趋跡迹踐践踴踊蹌跄蹕跸蹟迹"
        + "蹠跖蹣蹒蹤踪蹺跷躂哒躉趸躊筹躋跻躍跃躑踯躒跞躓踬躕蹰躚跹躡蹑躥蹿躦躜躪躏軀躯車车軋轧軌轨軍军軒轩"
        + "軔轫軛轭軟软軫轸軸轴軹轵軺轺軻轲軼轶軾轼較较輅辂輇辁載载輊轾輒辄輓挽輔辅輕轻輛辆輜辎輝辉輞辋輟辍"
        + "輥辊輦辇輩辈輪轮輯辑輳凑輸输輻辐輾碾輿舆轀辒轂毂轄辖轅辕轆辘轉转轍辙轎轿轔辚轟轰轡辔轢轹轤轳辦办"
        + "辭辞辮辫辯辩農农迴回逕径這这連连週周進进遊游運运過过達达違违遙遥遜逊遞递遠远適适遲迟遷迁選选遺遗"
        + "遼辽邁迈還还邇迩邊边邏逻郵邮鄉乡鄒邹鄖郧鄧邓鄭郑鄰邻鄲郸鄺邝醜丑醞酝醫医醬酱釀酿釁衅釋释釐厘釘钉"
        + "針针釣钓釧钏釩钒釵钗釷钍釹钕鈀钯鈁钫鈈钚鈉钠鈍钝鈐钤鈑板鈔钞鈕钮鈞钧鈣钙鈥钬鈦钛鈧钪鈮铌鈰铈鈳钶"
        + "鈴铃鈷钴鈸钹鈹铍鈺钰鈽钸鈾铀鉀钾鉈铊鉉铉鉋刨鉍铋鉑铂鉕钷鉗钳鉚铆鉛铅鉞钺鉢钵鉤钩鉦钲鉬钼鉭钽鉸铰"
        + "鉺铒鉻铬鉿铪銀银銃铳銅铜銑铣銓铨銖铢銘铭銚铫銜衔銠铑銣铷銥铱銦铟銨铵銩铥銪铕銫铯銬铐銱吊銳锐銷销"
        + "銹锈銻锑銼锉鋁铝鋃锒鋅锌鋇钡鋌铤鋏铗鋒锋鋝锊鋟锓鋣铘鋤锄鋥锃鋦锔鋨锇鋩芒鋪铺鋭锐鋱铽鋸锯鋼钢錄录"
        + "錆锖錇锫錈卷錐锥錒锕錕锟錘锤錙锱錚铮錛锛錟锬錠锭錡锜錢钱錦锦錨锚錫锡錮锢錯错錳锰錶表錸铼鍀锝鍁锨"
        + "鍃锪鍆钔鍇锴鍈锳鍊炼鍋锅鍍镀鍔锷鍘铡鍛锻鍠锽鍤锸鍥锲鍬锹鍰锾鍵键鍶锶鍺锗鍾钟鎂镁鎊镑鎔熔鎖锁鎘镉"
        + "鎚锤鎛镈鎡兹鎢钨鎦镏鎧铠鎩铩鎪锼鎬镐鎮镇鎰镒鎳镍鎵镓鎸镌鎿镎鏃族鏇旋鏈链鏌镆鏍螺鏐镠鏑镝鏗铿鏘锵"
        + "鏜镗鏝镘鏞镛鏟铲鏡镜鏢镖鏤镂鏨錾鏵铧鏷镤鏹镪鏽锈鐃铙鐋铴鐐镣鐒铹鐓镦鐔镡鐘钟鐙镫鐝镢鐠镨鐥钐鐦锎"
        + "鐧锏鐨镄鐫镌鐮镰鐲镯鐳镭鐵铁鐶环鐸铎鐺铛鐿镱鑄铸鑊镬鑌镔鑑鉴鑒鉴鑔镲鑕锧鑛矿鑞镴鑠烁鑣镳鑥镥鑭镧"
        + "鑰钥鑱镵鑲镶鑷镊鑹镩鑼锣鑽钻鑾銮鑿凿長长門门閂闩閃闪閆闫閉闭開开閌闶閎宏閏闰閑闲閒闲間间閔闵閘闸"
        + "閡阂閣阁閤合閥阀閨闺閩闽閫阃閬阆閭闾閱阅閲阅閶阊閹阉閻阎閼阏閽阍閾阈閿雯闃阒闆板闇暗闈违闊阔闋阕"
        + "闌阑闍阇闐填闒阘闓闿闔阖闕阙闖闯關关闞瞰闡阐闢辟闤阛闥闼陰阴陳陈陸陆陽阳隊队階阶隕陨際际隨随險险"
        + "隱隐隴陇隸隶隻只雋隽雙双雛雏雜杂雞鸡離离難难雲云電电霧雾霽霁靂雳靄霭靈灵靚靓靜静靨靥鞏巩鞦秋鞽鞒"
        + "韉鞯韋韦韌韧韓韩韙韪韜韬韻韵頁页頂顶頃顷項项順顺須须頊顼頌颂頎颀頏颃預预頑顽頒颁頓顿頗颇領领頜颌"
        + "頡颉頤颐頦颏頭头頰颊頲挺頷颔頸颈頹颓頻频頽颓顆颗題题額额顎颚顏颜顒喁顓颛顔颜願愿顙颡顛颠類类顢颟"
        + "顥颢顧顾顫颤顯显顰频顱颅顳颞顴颧風风颭飐颮飑颯飒颳刮颶飓颸飔颺扬颻摇颼飕飀飗飄飘飆飙飛飞飩饨飪饪"
        + "飫饫飭饬飯饭飲饮飴饴飼饲飽饱飾饰餃饺餅饼餉饷養养餌饵餑饽餒馁餓饿餘余餚肴餛馄餞饯餡馅館馆餳饧餵喂"
        + "餶馉餷馇餼饩餾馏餿馊饁馌饃馍饅馒饈馐饉馑饋馈饌馔饑饥饒饶饗飨饜餍饞馋馬马馭驭馮冯馱驮馳驰馴驯駁驳"
        + "駐驻駑驽駒驹駔驵駕驾駘骀駙驸駛驶駝驼駟驷駢骈駭骇駰骃駱骆駸骎駿骏騁骋騂骍騅骓騌鬃騍骒騎骑騏骐騖骛"
        + "騙骗騤暌騫骞騭骘騮骝騰腾騵原騶驺騷骚騸骟騾骡驀蓦驁骜驂骖驃骠驄骢驅驱驊骅驌骕驍骁驏骣驕骄驗验驚惊"
        + "驛驿驟骤驢驴驤骧驥骥驦骦驪骊骯肮體体髕髌髖髋髮发鬆松鬍胡鬚须鬢鬓鬥斗鬧闹鬨哄鬩阋鬱郁魘魇魚鱼魯鲁"
        + "魴鲂魷鱿鮁鲅鮃鲆鮎鲇鮐鲐鮑鲍鮚鲒鮞鲕鮦鲖鮪鲔鮫鲛鮭鲑鮮鲜鮳鲓鮵鲝鮶鲪鮺鲊鯀鲧鯁鲠鯇鲩鯉鲤鯊鲨鯔鲻"
        + "鯕鲯鯖鲭鯗鲞鯛鲷鯝鲴鯡鲱鯢鲵鯤鲲鯧倡鯨鲸鯪鲮鯫鲰鯰鲇鯽鲫鯿鳊鰉鳇鰍鳅鰐鳄鰒鳆鰓鳃鰕虾鰛鳁鰜鳒鰟鳑"
        + "鰠鳋鰣鲥鰥鳏鰨鳎鰩鳐鰭鳍鰱鲢鰳鳓鰵鳘鰷鲦鰹鲣鰻鳗鰾鳔鱂鳉鱅鳙鱈鳕鱒鳟鱔鳝鱖鳜鱗鳞鱘鲟鱝鲼鱟鲎鱠脍"
        + "鱣鳣鱤鳡鱧鳢鱨鲿鱭鲚鱯鳠鱷鳄鱸鲈鱺鲡鳥鸟鳧凫鳩鸠鳳凤鳴鸣鳶鸢鴆鸩鴇鸨鴉鸦鴕鸵鴛鸳鴝鸲鴞鸮鴨鸭"
        + "鴯鸸鴰鸹鴻鸿鴿鸽鵂鸺鵃鸼鵑鹃鵒鹆鵓鹁鵜鹈鵝鹅鵠鹄鵡武鵪鹌鵬鹏鵮鹐鵯鹎鵲鹊鶊鹒鶓鹋鶖鹙鶡鹖鶥鹛鶩鹜"
        + "鶪鹢鶬鸧鶯莺鶴鹤鶸鹀鶹鹠鶺鹡鶻鹘鶼鹣鶿鹚鷁鹢鷂鹞鷊鹝鷏鹀鷔鹙鷗鸥鷙鸷鷚鹨鷟鸑鷣鹢鷨鹨鷫鹔鷭鹲鷲鹫"
        + "鷳鹇鷴鹇鷷蹲鷹鹰鷺鹭鸇鹯鸌鹱鸏鹲鸕鸬鸘鹴鸚鹦鸛鹳鸞鸾鹵卤鹹咸鹺鹾鹼碱鹽盐麗丽麥麦麩麸麴曲麵面麼么"
        + "黃黄點点黨党黲惨黴霉黶靥黷渎黽黾黿鼋鼂朝鼉鼍鼕冬鼴鼹齊齐齋斋齎赍齏齑齒齿齔龀齕龁齗龂齙龅齜龇齟龃"
        + "齠龆齡龄齣出齦龈齧啮齪龊齬龉齲龋齶腭齷龌龍龙龐庞龔龚龕龛龜龟";
    private static final char[] TRAD_TO_SIMP = buildTradToSimp();
    private static char[] buildTradToSimp() {
        char[] table = new char[CJK_END - CJK_BASE + 1];
        for (int i = 0; i + 1 < TRAD_SIMP_PAIRS.length(); i += 2) {
            char trad = TRAD_SIMP_PAIRS.charAt(i);
            char simp = TRAD_SIMP_PAIRS.charAt(i + 1);
            if (trad >= CJK_BASE && trad <= CJK_END && trad != simp) {
                table[trad - CJK_BASE] = simp;
            }
        }
        return table;
    }
    static String foldTradChinese(String s) {
        char[] buf = null;
        for (int i = 0, n = s.length(); i < n; i++) {
            char c = s.charAt(i);
            if (c >= CJK_BASE && c <= CJK_END) {
                char mapped = TRAD_TO_SIMP[c - CJK_BASE];
                if (mapped != 0) {
                    if (buf == null) buf = s.toCharArray();
                    buf[i] = mapped;
                }
            }
        }
        return buf == null ? s : new String(buf);
    }
    private static final Set<String> NON_SPLIT_CODEC_2 = new HashSet<>(Arrays.asList(
        "mp3", "mp4", "av1", "vp8", "vp9", "ac3", "cr2", "fb2", "bz2", "lz4", "cb7", "m4a", "m4b", "m4v", "r00", "r01", "x86", "x64"
    ));
    static boolean isCjkCodePoint(int cp) {
        return (cp >= CJK_BASE && cp <= CJK_END)
            || (cp >= 0x3400 && cp <= 0x4DBF)
            || (cp >= 0x3040 && cp <= 0x30FF)
            || (cp >= 0x31F0 && cp <= 0x31FF)
            || (cp >= 0xAC00 && cp <= 0xD7AF)
            || (cp >= 0xF900 && cp <= 0xFAFF)
            || (cp >= 0x20000 && cp <= 0x323AF);
    }
    private static void appendSplitToken(List<String> out, String token) {
        if (token.isEmpty()) return;
        int start = 0;
        int firstCp = token.codePointAt(0);
        boolean prevCjk = isCjkCodePoint(firstCp);
        for (int i = Character.charCount(firstCp), n = token.length(); i < n; ) {
            int cp = token.codePointAt(i);
            boolean curCjk = isCjkCodePoint(cp);
            if (curCjk != prevCjk) {
                appendLatinDigitSplit(out, token.substring(start, i), prevCjk);
                start = i;
                prevCjk = curCjk;
            }
            i += Character.charCount(cp);
        }
        appendLatinDigitSplit(out, token.substring(start), prevCjk);
    }
    /** Split glued ASCII word+number queries (e.g. gta5 -> gta + 5, cs2 -> cs + 2) without breaking x264/4k/1080p/mp4/s01e02. */
    private static void appendLatinDigitSplit(List<String> out, String seg, boolean cjk) {
        if (seg.isEmpty()) return;
        if (!cjk && seg.length() >= 3 && !NON_SPLIT_CODEC_2.contains(seg)) {
            int split = 0;
            int len = seg.length();
            while (split < len && seg.charAt(split) >= 'a' && seg.charAt(split) <= 'z') split++;
            if ((split >= 3 || (split == 2 && len - split <= 2)) && split < len) {
                boolean tailDigits = true;
                for (int i = split; i < len; i++) {
                    char d = seg.charAt(i);
                    if (d < '0' || d > '9') { tailDigits = false; break; }
                }
                if (tailDigits) {
                    out.add(seg.substring(0, split));
                    out.add(seg.substring(split));
                    return;
                }
            }
        }
        out.add(seg);
    }

    private static final Map<String, List<String>> KEYWORD_LRU = Collections.synchronizedMap(
        new LinkedHashMap<String, List<String>>(24, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, List<String>> eldest) {
                return size() > 16;
            }
        });
    /** Fold full-width/Traditional CJK/punctuation variants and split CJK-digit boundaries for reliable matching. */
    public static List<String> keywordTokens(String query) {
        if (query == null || query.trim().isEmpty()) return Collections.emptyList();
        List<String> cached = KEYWORD_LRU.get(query);
        if (cached != null) return cached;
        List<String> tokens = new ArrayList<>();
        String folded = foldedText(query);
        for (String token : NON_ALNUM.split(folded)) {
            if (!token.isEmpty()) appendSplitToken(tokens, token);
        }
        List<String> immutable = Collections.unmodifiableList(tokens);
        KEYWORD_LRU.put(query, immutable);
        return immutable;
    }
    static String foldedText(String text) {
        String value = text == null ? "" : text;
        // NFKC is identity for ASCII; skipping ICU on Latin-only titles avoids seconds of UI jank on API 24.
        boolean ascii = true;
        boolean hasLatinSupplement = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c > 127) {
                ascii = false;
                if ((c >= 0x00C0 && c <= 0x024F) || (c >= 0x0300 && c <= 0x036F) || (c >= 0x1E00 && c <= 0x1EFF)) {
                    hasLatinSupplement = true;
                }
            }
        }
        if (ascii) return value.toLowerCase(Locale.ROOT);
        String norm = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        if (hasLatinSupplement) {
            // Strip Latin combining accents (e.g. Pokémon -> pokemon) without touching Kana dakuten.
            String nfd = Normalizer.normalize(norm, Normalizer.Form.NFD);
            StringBuilder sb = new StringBuilder(nfd.length());
            boolean lastWasLatin = false;
            for (int i = 0; i < nfd.length(); i++) {
                char c = nfd.charAt(i);
                if (lastWasLatin && c >= 0x0300 && c <= 0x036F) continue;
                lastWasLatin = (c >= 'a' && c <= 'z');
                sb.append(c);
            }
            norm = Normalizer.normalize(sb.toString(), Normalizer.Form.NFC);
        }
        return foldTradChinese(norm);
    }
    private static String compactHyphenApostrophe(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = null;
        for (int i = 0, n = s.length(); i < n; i++) {
            char c = s.charAt(i);
            if (c == '-' || c == '\'' || c == '\u2019' || c == '_') {
                if (sb == null) {
                    sb = new StringBuilder(n);
                    sb.append(s, 0, i);
                }
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb == null ? s : sb.toString();
    }
    private static boolean containsTokenOrCompact(String haystack, String compactHaystack, String token) {
        if (haystack.contains(token)) return true;
        return compactHaystack != haystack && compactHaystack.contains(token);
    }
    private static boolean containsAll(String haystack, List<String> tokens) {
        String compact = null;
        for (int i = 0, n = tokens.size(); i < n; i++) {
            String tok = tokens.get(i);
            if (!haystack.contains(tok)) {
                if (compact == null) compact = compactHyphenApostrophe(haystack);
                if (!containsTokenOrCompact(haystack, compact, tok)) return false;
            }
        }
        return true;
    }
    private static boolean containsAllEither(String title, String files, List<String> tokens) {
        String compactTitle = null, compactFiles = null;
        for (int i = 0, n = tokens.size(); i < n; i++) {
            String token = tokens.get(i);
            if (title.contains(token) || (!files.isEmpty() && files.contains(token))) continue;
            if (compactTitle == null) compactTitle = compactHyphenApostrophe(title);
            if (containsTokenOrCompact(title, compactTitle, token)) continue;
            if (!files.isEmpty()) {
                if (compactFiles == null) compactFiles = compactHyphenApostrophe(files);
                if (containsTokenOrCompact(files, compactFiles, token)) continue;
            }
            return false;
        }
        return true;
    }
    /** Filter results by where the query appears: title, published file names, or both fields. */
    public static boolean matchesKeywordScope(Result result, String query, int scope) {
        if (result == null) return false;
        String raw = query == null ? "" : query.trim();
        // Magnet/hash/synthetic operator queries are identity lookups, not keyword-in-text queries.
        // Do NOT bypass arbitrary colons so normal titles like "Dune: Part Two" or "Re:Zero" still filter properly.
        if (raw.isEmpty() || raw.regionMatches(true, 0, "magnet:", 0, 7)
                || raw.regionMatches(true, 0, "urn:", 0, 4)
                || raw.equalsIgnoreCase("eztv:latest")
                || isHex40(raw) || isBase32_32(raw) || isBtmhHex68(raw)) return true;
        List<String> tokens = keywordTokens(raw);
        if (tokens.isEmpty()) return true;
        if (scope == KEYWORD_SCOPE_TITLE) {
            return containsAll(result.cachedFoldedTitle(), tokens);
        }
        if (scope == KEYWORD_SCOPE_FILES) {
            String files = result.cachedFoldedFiles();
            return !files.isEmpty() && containsAll(files, tokens);
        }
        String title = result.cachedFoldedTitle();
        if (containsAll(title, tokens)) return true;
        if (result.sourceFileNames.isEmpty()) return false;
        return containsAllEither(title, result.cachedFoldedFiles(), tokens);
    }

    /** O(1) fingerprint of the fields rendered on a result card, used to detect silent upgrades without hashing 2,000 filenames. */
    public static long visibleSignature(Result result) {
        long signature = 1;
        signature = signature * 31 + (result.key == null ? 0 : result.key.hashCode());
        signature = signature * 31 + (result.title == null ? 0 : result.title.hashCode());
        signature = signature * 31 + (hasDirectTorrent(result) ? 1 : 0);
        signature = signature * 31 + (result.privateTorrent ? 1 : 0);
        signature = signature * 31 + (result.torrentUrl == null ? 0 : result.torrentUrl.hashCode());
        signature = signature * 31 + (result.page == null ? 0 : result.page.hashCode());
        signature = signature * 31 + (result.note == null ? 0 : result.note.hashCode());
        signature = signature * 31 + result.fileTypes.hashCode();
        signature = signature * 31 + result.filesRev;
        signature = signature * 31 + result.sourceFileNames.size();
        signature = signature * 31 + result.sourceFileSizes.size();
        signature = signature * 31 + (result.magnet == null ? 0 : result.magnet.length());
        signature = signature * 31 + (result.favTag == null ? 0 : result.favTag.hashCode());
        signature = signature * 31 + result.sources.hashCode();
        signature = signature * 31 + result.sizeBytes;
        signature = signature * 31 + result.seeders;
        signature = signature * 31 + result.dateMs;
        return signature;
    }

    private static final Map<String, String> EXT_TO_TYPE = buildExtMap();
    private static Map<String, String> buildExtMap() {
        Map<String, String> m = new HashMap<>(160);
        for (String e : new String[]{"mp4","mkv","avi","mov","wmv","flv","webm","m4v","ts","rmvb","mpeg","mpg","vob","m2ts","m2t","mts","rm","3gp","ogv","divx","f4v","asf","bdmv","ifo","tp","trp","m4p"}) m.put(e, "视频");
        for (String e : new String[]{"mp3","flac","wav","aac","ogg","m4a","m4b","opus","wma","ape","alac","aiff","dsf","dff","wv","tta","mka","ac3","dts","eac3","mid","midi","amr","caf"}) m.put(e, "音频");
        for (String e : new String[]{"pdf","epub","mobi","azw3","azw","txt","doc","docx","xls","xlsx","ppt","pptx","md","rtf","djvu","cbz","cbr","cb7","cbt","chm","fb2","lit","lrf","odt","ods","odp","csv","tex","prc","srt","ass","ssa","vtt","sub","idx"}) m.put(e, "文档");
        for (String e : new String[]{"jpg","jpeg","png","gif","bmp","webp","tif","tiff","svg","heic","avif","ico","psd","raw","cr2","nef","arw","dng","jxl","jfif","tga","eps","ai"}) m.put(e, "图片");
        for (String e : new String[]{"zip","rar","7z","tar","gz","bz2","xz","tgz","tbz2","zst","cab","lzma","lz4","lzh","lha","arj","ace","r00","r01","001"}) m.put(e, "压缩包");
        for (String e : new String[]{"iso","img","nrg","cue","bin","dmg","mdf","vmdk","vhd","vhdx","qcow2","ova","ovf","vdi","ccd","mds","mdx","uif","daa","xci","nsp","nsz","cia","wbfs","rvz","chd","gcz","cso"}) m.put(e, "镜像");
        return Collections.unmodifiableMap(m);
    }

    private static boolean isWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
    }

    private static boolean hasReleaseToken(String lower, String token) {
        int idx = 0, tLen = token.length(), len = lower.length();
        while ((idx = lower.indexOf(token, idx)) >= 0) {
            boolean leftOk = idx == 0 || !isWordChar(lower.charAt(idx - 1));
            int end = idx + tLen;
            boolean rightOk = end == len || !isWordChar(lower.charAt(end));
            if (leftOk && rightOk) return true;
            idx++;
        }
        return false;
    }

    private static boolean hasSeasonEpisode(String lower) {
        int len = lower.length();
        for (int i = 0; i + 4 < len; i++) {
            if (lower.charAt(i) != 's') continue;
            if (i > 0 && isWordChar(lower.charAt(i - 1))) continue;
            int p = i + 1;
            int sd = 0;
            while (p < len && lower.charAt(p) >= '0' && lower.charAt(p) <= '9' && sd < 2) { p++; sd++; }
            if (sd == 0 || p >= len || lower.charAt(p) != 'e') continue;
            p++;
            int ed = 0;
            while (p < len && lower.charAt(p) >= '0' && lower.charAt(p) <= '9' && ed < 3) { p++; ed++; }
            if (ed > 0 && (p == len || !isWordChar(lower.charAt(p)))) return true;
        }
        return false;
    }

    private static String matchExtSegment(String name, int start, int end) {
        if (end <= start) return null;
        int dot = -1;
        for (int i = end - 1; i > start; i--) {
            if (name.charAt(i) == '.') { dot = i; break; }
        }
        if (dot <= start || dot >= end - 1) return null;
        int extLen = end - dot - 1;
        if (extLen > 5) return null;
        String ext = name.substring(dot + 1, end).toLowerCase(Locale.ROOT);
        String mapped = EXT_TO_TYPE.get(ext);
        if (mapped != null) return mapped;
        // Multi-part archive fallback like "Archive.7z.002" or "File.rar.part1"
        boolean allDigits = true;
        for (int i = 0; i < ext.length(); i++) {
            if (ext.charAt(i) < '0' || ext.charAt(i) > '9') { allDigits = false; break; }
        }
        if (allDigits && dot > start + 2) {
            return matchExtSegment(name, start, dot);
        }
        return null;
    }

    /** Categories are derived from a real file name in O(1) without regex compilation; also handles trailing tags like "movie.mp4 [中字]". */
    public static Set<String> fileTypesFromName(String name) {
        if (name == null || name.isEmpty()) return Collections.emptySet();
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        int start = slash + 1;
        int end = name.length();
        while (end > start && Character.isWhitespace(name.charAt(end - 1))) end--;
        String mapped = matchExtSegment(name, start, end);
        if (mapped == null) {
            // Scan embedded file extensions followed by space/brackets/parens, e.g. "Movie.2024.1080p.mp4 [中字]"
            for (int i = start + 1; i < end - 1; i++) {
                if (name.charAt(i) != '.') continue;
                int j = i + 1;
                while (j < end && j - i - 1 <= 5 && isAsciiLetterOrDigit(name.charAt(j))) j++;
                int extLen = j - i - 1;
                if (extLen >= 2 && extLen <= 5 && (j == end || isExtBoundary(name.charAt(j)))) {
                    String candidate = EXT_TO_TYPE.get(name.substring(i + 1, j).toLowerCase(Locale.ROOT));
                    if (candidate != null) { mapped = candidate; break; }
                }
            }
        }
        if (mapped == null) return Collections.emptySet();
        LinkedHashSet<String> types = new LinkedHashSet<>(2);
        types.add(mapped);
        return types;
    }

    private static boolean isAsciiLetterOrDigit(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    private static boolean isExtBoundary(char c) {
        return c == ' ' || c == '\t' || c == '[' || c == ']' || c == '(' || c == ')' || c == '【' || c == '】'
            || c == '（' || c == '）' || c == ',' || c == ';' || c == '|' || c == '/';
    }

    /**
     * Conservative release-convention classifier for directory-style torrent titles lacking file extensions
     * (e.g. "Oppenheimer.2023.2160p.BluRay.x265" -> 视频, "Album [FLAC]" -> 音频, "Book PDF+EPUB" -> 文档).
     * Never fires on ambiguous plain words like "README", "manual", or "ubuntu".
     */
    public static Set<String> inferTypesFromTitle(String title) {
        if (title == null || title.length() < 3) return Collections.emptySet();
        String lower = title.toLowerCase(Locale.ROOT);
        LinkedHashSet<String> types = new LinkedHashSet<>(2);
        if (hasReleaseToken(lower, "2160p") || hasReleaseToken(lower, "1080p") || hasReleaseToken(lower, "1080i")
                || hasReleaseToken(lower, "720p") || hasReleaseToken(lower, "480p")
                || hasReleaseToken(lower, "bluray") || hasReleaseToken(lower, "blu-ray") || hasReleaseToken(lower, "bdrip")
                || hasReleaseToken(lower, "brrip") || hasReleaseToken(lower, "remux") || hasReleaseToken(lower, "webrip")
                || hasReleaseToken(lower, "web-dl") || hasReleaseToken(lower, "webdl") || hasReleaseToken(lower, "hdtv")
                || hasReleaseToken(lower, "dvdrip") || hasReleaseToken(lower, "hdrip") || hasReleaseToken(lower, "x264")
                || hasReleaseToken(lower, "x265") || hasReleaseToken(lower, "h264") || hasReleaseToken(lower, "h265")
                || hasReleaseToken(lower, "hevc") || hasReleaseToken(lower, "xvid") || hasReleaseToken(lower, "divx")
                || hasReleaseToken(lower, "uhd") || hasSeasonEpisode(lower)
                || title.contains("中文字幕") || title.contains("双语字幕") || title.contains("国粤双语")
                || title.contains("蓝光原盘") || title.contains("剧场版") || title.contains("高清版")) {
            types.add("视频");
        }
        if (hasReleaseToken(lower, "flac") || hasReleaseToken(lower, "alac") || hasReleaseToken(lower, "dsd")
                || hasReleaseToken(lower, "dsf") || hasReleaseToken(lower, "dff") || hasReleaseToken(lower, "320kbps")
                || hasReleaseToken(lower, "24bit") || hasReleaseToken(lower, "lossless") || hasReleaseToken(lower, "audiobook")
                || hasReleaseToken(lower, "discography") || hasReleaseToken(lower, "mp3") || hasReleaseToken(lower, "m4b")
                || title.contains("无损") || title.contains("有声书") || title.contains("原声带") || title.contains("专辑")) {
            types.add("音频");
        }
        if (hasReleaseToken(lower, "epub") || hasReleaseToken(lower, "mobi") || hasReleaseToken(lower, "azw3")
                || hasReleaseToken(lower, "pdf") || hasReleaseToken(lower, "djvu") || hasReleaseToken(lower, "cbz")
                || hasReleaseToken(lower, "cbr") || hasReleaseToken(lower, "ebook")
                || title.contains("电子书") || title.contains("轻小说")) {
            types.add("文档");
        }
        if (hasReleaseToken(lower, "wallpaper") || hasReleaseToken(lower, "photobook")
                || title.contains("写真") || title.contains("图包") || title.contains("套图") || title.contains("壁纸")) {
            types.add("图片");
        }
        if (hasReleaseToken(lower, "iso") || hasReleaseToken(lower, "amd64") || hasReleaseToken(lower, "arm64")
                || hasReleaseToken(lower, "x86_64") || hasReleaseToken(lower, "live-server") || hasReleaseToken(lower, "live-desktop")
                || hasReleaseToken(lower, "netinst") || hasReleaseToken(lower, "bdmv") || hasReleaseToken(lower, "vmdk")
                || hasReleaseToken(lower, "vhdx") || hasReleaseToken(lower, "qcow2") || hasReleaseToken(lower, "nsp")
                || hasReleaseToken(lower, "xci")) {
            types.add("镜像");
        }
        if (hasReleaseToken(lower, "7z") || hasReleaseToken(lower, "rar") || hasReleaseToken(lower, "zip")
                || title.contains("分卷压缩")) {
            types.add("压缩包");
        }
        return types;
    }

    /** Primary category for icon/color badges without allocating a Set. */
    public static String primaryFileType(String name) {
        if (name == null || name.isEmpty()) return "其他";
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        int end = name.length();
        while (end > slash + 1 && Character.isWhitespace(name.charAt(end - 1))) end--;
        String mapped = matchExtSegment(name, slash + 1, end);
        return mapped == null ? "其他" : mapped;
    }

    /** Distinct icon glyph and badge color for each published file category. */
    public static String fileTypeGlyph(String name) {
        String type = primaryFileType(name);
        if(type.equals("视频"))return "🎬";
        if(type.equals("音频"))return "🎵";
        if(type.equals("文档"))return "📄";
        if(type.equals("图片"))return "🖼";
        if(type.equals("压缩包"))return "📦";
        if(type.equals("镜像"))return "💿";
        return "📎";
    }
    public static int fileTypeColor(String name) {
        String type = primaryFileType(name);
        if(type.equals("视频"))return 0xFF1565C0;
        if(type.equals("音频"))return 0xFF8E24AA;
        if(type.equals("文档"))return 0xFF0277BD;
        if(type.equals("图片"))return 0xFF00897B;
        if(type.equals("压缩包"))return 0xFFE65100;
        if(type.equals("镜像"))return 0xFF4338CA;
        return 0xFF6E7882;
    }

    public interface Source {
        String id(); String label();
        List<Result> search(String query, int page) throws Exception;
        /** Optional incremental variant: sinks results as soon as each item resolves. */
        default void search(String query, int page, List<Result> sink) throws Exception {
            List<Result> rows=search(query,page);
            if(sink!=null&&rows!=null)sink.addAll(rows);
        }
        /** Live variant: {@code live} is called from the worker as each item finishes. */
        default void search(String query, int page, List<Result> sink, java.util.function.Consumer<Result> live) throws Exception {
            java.util.function.Consumer<Result> previous = ParallelFetch.live();
            if (live != null) ParallelFetch.setLive(live);
            try { search(query,page,sink); }
            finally { ParallelFetch.setLive(previous); }
        }
        default boolean supportsPagination() { return true; }
        default int timeoutMs() { return 120000; }
        default boolean enabledByDefault() { return true; }
        /** False for catalog-only or unverified entries that must not be dispatched during search. */
        default boolean isRunnable() { return true; }
    }
    /** Direct sources keep a snappy 12-second display budget; active online bridge sources get cold-solve headroom. */
    public static final int SOURCE_DISPLAY_BUDGET_MS = 12000;
    public static final int BRIDGE_SOLVE_BUDGET_MS = 40000;
    // 0.1.900: measured cold solves on 2026-12-09 took 33.6 s (heimacili.search),
    // 34.7 s (wuqianso.org) and 58.3 s (wuqiandb.cc). At a 40 s cap those rounds
    // were cut off mid-solve and reported "当前链路不可达" — a transport error for
    // what is really a slow-but-honest upstream. 65 s lets the slowest mirror
    // finish and answer "0 条" truthfully instead of faking a link failure.
    public static final int SLOW_BRIDGE_BUDGET_MS = 65000;
    // Camoufox must stay serial: two concurrent challenge solves from one egress
    // are re-walled (measured: 2/2 failed in parallel, 4/4 passed serially). The
    // two torrentkitty CSV sources therefore queue behind each other (~32 s each),
    // so bridged CSV sources get their own, larger cap.
    public static final int CSV_BRIDGE_BUDGET_MS = 190000;
    // 0.1.911: CSV rows specify their own search+detail contract (looptorrent detail:wpdetail
    // limit=3, xxxclub detail:xxxclub, pornotorrent limit=8 …). Measured search legs answer in
    // 0.6-4.2 s, but the detail pass pushes them past the global 12 s display budget, which
    // surfaced as "2 条（部分超时已截断）" instead of a failure. Give direct CSV rows a
    // separate, slightly larger cap.
    public static final int CSV_DIRECT_BUDGET_MS = 26000;
    // 0.1.912: these direct sources are not slow at the HTTP level (0.6-4.2 s measured),
    // they just walk several pages per query. Under the 12 s display budget their real
    // rows were reported as "22 条（部分超时已截断）" — results present, row still counted
    // as a failure. Give them the same wider cap as bridged CSV rows.
    public static boolean isSlowDirectSource(String id) {
        return "zeromagnet".equals(id) || "zeromagnetv2".equals(id) || "ocili".equals(id) || "clm50".equals(id) || "pandacd".equals(id)
            || "showrss".equals(id) || "sokitty".equals(id) || "torrent911".equals(id)
            || "shizaproject".equals(id) || "missbt".equals(id)
            || "jacred".equals(id) || "kiteyuan".equals(id) || "mole".equals(id)
            || "magnetq".equals(id) || "findmagnet".equals(id)
            || "cilixiazai".equals(id) || "fanhaolou".equals(id) || "xccl".equals(id);
    }
    public static boolean isSlowBridgeSource(String id) { return "heimacili".equals(id) || "heimamo".equals(id) || "laowangzo".equals(id) || "xiongmaozz".equals(id) || "xiongmaogb".equals(id) || "xiongmaoun".equals(id) || "xiongmaoso_top".equals(id) || "skrbt".equals(id) || "skrbtcc".equals(id) || "lemon".equals(id) || "wuqian".equals(id) || "wuqiandb".equals(id) || "lemonsoso".equals(id) || "lemonuo".equals(id) || "laowangso".equals(id) || "laowangbt".equals(id) || "laowangso_top".equals(id) || "laowangun".equals(id) || "skrbtun".equals(id) || "openbt".equals(id) || "openbtao".equals(id) || "maxlv".equals(id) || "zhongziso".equals(id) || "zhongzidi".equals(id) || "m888".equals(id) || "m888net".equals(id) || "magnetdog_clg38".equals(id) || "magnetdog_clg34".equals(id) || "cilixiazai".equals(id) || "magnetdog_relay".equals(id) || "audiobookbay".equals(id) || "bitcq".equals(id) || "langzhu".equals(id) || "torrentela".equals(id) || "vsthouse".equals(id) || "clmclm".equals(id) || "bt52_zsky".equals(id) || "zsky_yhg007".equals(id)
            || "zsky_cn".equals(id) || "btcltt_zsky".equals(id) || "1337x".equals(id) || "btbot".equals(id) || "torrentparadise".equals(id) || "peerzone".equals(id); }
    public static int watchdogBudgetMs(String solverBridge, boolean bridgeSource, int sourceTimeout) {
        boolean bridgeOnline = bridgeSource && solverBridge != null && !solverBridge.trim().isEmpty()
            && !SolverBridge.isBridgeOffline(solverBridge);
        if (bridgeOnline) {
            return Math.max(1000, Math.min(BRIDGE_SOLVE_BUDGET_MS, Math.max(sourceTimeout, BRIDGE_SOLVE_BUDGET_MS)));
        }
        return Math.max(1000, Math.min(SOURCE_DISPLAY_BUDGET_MS, sourceTimeout));
    }
    public static int watchdogBudgetMs(String solverBridge, boolean bridgeSource, int sourceTimeout, String sourceId) {
        boolean bridged = bridgeSource && solverBridge != null && !solverBridge.trim().isEmpty();
        if (!bridged && sourceId != null
                && (sourceId.startsWith("csv_") || isSlowDirectSource(sourceId))) {
            return Math.max(SOURCE_DISPLAY_BUDGET_MS, CSV_DIRECT_BUDGET_MS);
        }
        // 0.1.916: bridged CSV rows (ebb.la & friends) still fell through to the generic
        // 40 s bridge budget and were reported as "4 条（部分超时已截断）· 40.004s" —
        // the detail pass needed ~22 s but the row was cut at 40 s mid-flight.
        if (bridged && sourceId != null && sourceId.startsWith("csv_")) {
            return Math.max(BRIDGE_SOLVE_BUDGET_MS, CSV_BRIDGE_BUDGET_MS);
        }
        if (isSlowBridgeSource(sourceId) && bridged
                && !SolverBridge.isBridgeOffline(solverBridge)) {
            int cap = (sourceId != null && sourceId.startsWith("csv_")) ? CSV_BRIDGE_BUDGET_MS : SLOW_BRIDGE_BUDGET_MS;
            return Math.max(1000, Math.min(cap, Math.max(sourceTimeout, cap)));
        }
        return watchdogBudgetMs(solverBridge, bridgeSource, sourceTimeout);
    }
    private static final char[] UPPER_HEX = "0123456789ABCDEF".toCharArray();
    private static final long[] POW10 = {
        1L, 1000L, 1_000_000L, 1_000_000_000L,
        1_000_000_000_000L, 1_000_000_000_000_000L, 1_000_000_000_000_000_000L
    };
    private static final long[] POW1024 = {
        1L, 1024L, 1L << 20, 1L << 30, 1L << 40, 1L << 50, 1L << 60
    };
    private static final long[] DEC_SCALE = {
        1L, 10L, 100L, 1_000L, 10_000L, 100_000L,
        1_000_000L, 10_000_000L, 100_000_000L, 1_000_000_000L
    };

    private static boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }
    private static int hexVal(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }
    static boolean isHex40(String s) {
        if (s == null || s.length() != 40) return false;
        for (int i = 0; i < 40; i++) if (!isHexDigit(s.charAt(i))) return false;
        return true;
    }
    static boolean isBase32_32(String s) {
        if (s == null || s.length() != 32) return false;
        for (int i = 0; i < 32; i++) {
            char c = s.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '2' && c <= '7'))) return false;
        }
        return true;
    }
    static boolean isBtmhHex68(String s) {
        if (s == null || s.length() != 68 || !s.startsWith("1220")) return false;
        for (int i = 4; i < 68; i++) if (!isHexDigit(s.charAt(i))) return false;
        return true;
    }
    private static boolean isBtmhUrn(String s) {
        if (s == null || s.length() != 77 || !s.regionMatches(true, 0, "urn:btmh:1220", 0, 13)) return false;
        for (int i = 13; i < 77; i++) if (!isHexDigit(s.charAt(i))) return false;
        return true;
    }
    public static String enc(String text) {
        if (text == null) throw new IllegalArgumentException("null");
        int len = text.length();
        boolean plain = true;
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == '*')) { plain = false; break; }
        }
        if (plain) return text;
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder(bytes.length + 16);
        for (int i = 0; i < bytes.length; i++) {
            int b = bytes[i] & 0xFF;
            if ((b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9')
                    || b == '-' || b == '_' || b == '.' || b == '*') {
                out.append((char) b);
            } else if (b == ' ') {
                out.append("%20");
            } else {
                out.append('%').append(UPPER_HEX[b >>> 4]).append(UPPER_HEX[b & 0x0F]);
            }
        }
        return out.toString();
    }
    /** Percent-encode a query for insertion inside a URL path segment, replacing '/' so web servers never return 400/404. */
    public static String encPathSegment(String text) {
        if (text == null) throw new IllegalArgumentException("null");
        String cleaned = text.indexOf('/') >= 0 ? text.replace('/', ' ').trim() : text.trim();
        if (cleaned.isEmpty()) return "%2F";
        if (".".equals(cleaned)) return "%2E";
        if ("..".equals(cleaned)) return "%2E%2E";
        return enc(cleaned);
    }
    public static String decode(String text) {
        if (text == null) throw new IllegalArgumentException("无效的 URL 编码");
        return decodeRange(text, 0, text.length());
    }
    private static String decodeRange(String text, int start, int end) {
        boolean encoded = false;
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (c == '%' || c == '+') { encoded = true; break; }
        }
        if (!encoded) return text.substring(start, end);
        ByteArrayOutputStream buf = new ByteArrayOutputStream(end - start);
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (c == '+') {
                buf.write(' ');
            } else if (c == '%') {
                if (i + 2 >= end) throw new IllegalArgumentException("无效的 URL 编码");
                int h = hexVal(text.charAt(i + 1)), l = hexVal(text.charAt(i + 2));
                if (h < 0 || l < 0) throw new IllegalArgumentException("无效的 URL 编码");
                buf.write((h << 4) | l);
                i += 2;
            } else if (c < 0x80) {
                buf.write(c);
            } else if (Character.isHighSurrogate(c) && i + 1 < end && Character.isLowSurrogate(text.charAt(i + 1))) {
                byte[] utf8 = text.substring(i, i + 2).getBytes(StandardCharsets.UTF_8);
                buf.write(utf8, 0, utf8.length);
                i++;
            } else {
                byte[] utf8 = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                buf.write(utf8, 0, utf8.length);
            }
        }
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }
    static String hash(String text) {
        if (isHex40(text)) return text.toLowerCase(Locale.ROOT);
        if (isBase32_32(text)) {
            byte[] out = new byte[20];
            int outPos = 0, n = 0, bits = 0;
            for (int i = 0; i < 32; i++) {
                char c = text.charAt(i);
                int v = (c >= 'a' && c <= 'z') ? (c - 'a') : (c >= 'A' && c <= 'Z') ? (c - 'A') : (c - '2' + 26);
                n = (n << 5) | v; bits += 5;
                if (bits >= 8) { bits -= 8; out[outPos++] = (byte) ((n >> bits) & 255); }
            }
            return hex(out);
        }
        throw new IllegalArgumentException("BTIH 必须为 40 位十六进制或 32 位 Base32");
    }
    private static final Set<String> ALLOWED_MAGNET_PARAMS = new HashSet<>(Arrays.asList("dn","tr","ws","xs","as","xl","so","x.pe"));
    private static boolean isAllowedUnreserved(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
            || c == '-' || c == '_' || c == '.' || c == '*';
    }
    /** Single-pass ASCII decode+reencode for magnet param values; returns null when non-ASCII UTF-8 bytes are present. */
    private static String reencodeAsciiParamOrNull(String name, String raw, int start, int end) {
        StringBuilder sb = new StringBuilder((end - start) + name.length() + 8);
        sb.append(name).append('=');
        for (int i = start; i < end; i++) {
            char c = raw.charAt(i);
            if (c >= 0x80) return null;
            int b;
            if (c == '+') {
                b = ' ';
            } else if (c == '%') {
                if (i + 2 >= end) throw new IllegalArgumentException("无效的 URL 编码");
                int hi = hexVal(raw.charAt(i + 1)), lo = hexVal(raw.charAt(i + 2));
                if (hi < 0 || lo < 0) throw new IllegalArgumentException("无效的 URL 编码");
                b = (hi << 4) | lo;
                if (b >= 0x80) return null;
                i += 2;
            } else {
                b = c;
            }
            if (isAllowedUnreserved((char) b)) sb.append((char) b);
            else if (b == ' ') sb.append("%20");
            else sb.append('%').append(UPPER_HEX[b >>> 4]).append(UPPER_HEX[b & 0x0F]);
        }
        return sb.toString();
    }
    private static String tryFastCanonicalBtihMagnet(String raw) {
        int len = raw.length();
        if (len < 60 || len > 4096 || !raw.startsWith("magnet:?xt=urn:btih:")) return null;
        for (int i = 20; i < 60; i++) {
            char c = raw.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return null;
        }
        if (len == 60) return raw;
        if (len <= 64 || !raw.startsWith("&dn=", 60)) return null;
        for (int i = 64; i < len; i++) {
            char c = raw.charAt(i);
            if (isAllowedUnreserved(c)) continue;
            if (c == '%' && i + 2 < len) {
                char c1 = raw.charAt(i + 1), c2 = raw.charAt(i + 2);
                if (c1 == '2' && c2 == '0') { i += 2; continue; }
            }
            return null;
        }
        return raw;
    }
    static boolean isAllSameHex(String h) {
        if (h == null || h.length() != 40) return false;
        char first = Character.toLowerCase(h.charAt(0));
        for (int i = 1; i < 40; i++) {
            if (Character.toLowerCase(h.charAt(i)) != first) return false;
        }
        return true;
    }
    public static String normalizeMagnet(String raw) {
        if (raw == null) throw new IllegalArgumentException("缺少磁力链接");
        raw = raw.trim();
        String fast = tryFastCanonicalBtihMagnet(raw);
        if (fast != null) return fast;
        if (raw.contains("&#")) {
            raw = raw.replace("&#038;", "&").replace("&#0038;", "&").replace("&#38;", "&")
                .replace("&#x0026;", "&").replace("&#X0026;", "&").replace("&#x26;", "&").replace("&#X26;", "&");
        }
        for (int guard = 0; guard < 3 && raw.contains("&amp;"); guard++) {
            raw = raw.replace("&amp;", "&");
        }
        int fragIdx = raw.indexOf('#');
        if (fragIdx >= 0) raw = raw.substring(0, fragIdx).trim();
        if (isHex40(raw)) return "magnet:?xt=urn:btih:" + raw.toLowerCase(Locale.ROOT);
        if (isBase32_32(raw)) return "magnet:?xt=urn:btih:" + hash(raw);
        if (isBtmhHex68(raw)) return "magnet:?xt=urn:btmh:" + raw.toLowerCase(Locale.ROOT);
        if (isBtmhUrn(raw)) return "magnet:?xt=" + raw.toLowerCase(Locale.ROOT);
        int len = raw.length();
        if (len < 8 || len > 32768 || !raw.regionMatches(true, 0, "magnet:?", 0, 8))
            throw new IllegalArgumentException("无效的磁力链接");
        // Fast low-allocation path for up to 4 non-xt parameters; xt= is always emitted first for client compatibility.
        String p0 = null, p1 = null, p2 = null, p3 = null;
        int pCount = 0;
        LinkedHashSet<String> parts = null;
        boolean valid = false;
        String btih = null, btmh = null;
        int pos = 8;
        while (pos <= len) {
            int amp = raw.indexOf('&', pos);
            int end = amp < 0 ? len : amp;
            int eq = -1;
            boolean nameEncoded = false;
            for (int i = pos; i < end; i++) {
                char c = raw.charAt(i);
                if (c == '=') { eq = i; break; }
                if (c == '%' || c == '+') nameEncoded = true;
            }
            if (eq > pos) {
                String name = (nameEncoded ? decodeRange(raw, pos, eq) : raw.substring(pos, eq)).toLowerCase(Locale.ROOT);
                boolean isXt = name.equals("xt") || (name.startsWith("xt.") && name.length() > 3);
                String formatted = null;
                if (isXt) {
                    String value = decodeRange(raw, eq + 1, end);
                    if (value.regionMatches(true, 0, "urn:btih:", 0, 9)) {
                        value = "urn:btih:" + hash(value.substring(9));
                        if (btih != null && !btih.equals(value)) throw new IllegalArgumentException("磁链包含冲突的 BTIH");
                        btih = value; valid = true;
                    } else if (isBtmhUrn(value)) {
                        value = value.toLowerCase(Locale.ROOT);
                        if (btmh != null && !btmh.equals(value)) throw new IllegalArgumentException("磁链包含冲突的 BTMH");
                        btmh = value; valid = true;
                    }
                } else if (ALLOWED_MAGNET_PARAMS.contains(name)) {
                    formatted = reencodeAsciiParamOrNull(name, raw, eq + 1, end);
                    if (formatted == null) {
                        formatted = name + "=" + enc(decodeRange(raw, eq + 1, end));
                    }
                }
                if (formatted != null) {
                    if (parts != null) {
                        parts.add(formatted);
                    } else if (!formatted.equals(p0) && !formatted.equals(p1) && !formatted.equals(p2) && !formatted.equals(p3)) {
                        switch (pCount) {
                            case 0: p0 = formatted; pCount = 1; break;
                            case 1: p1 = formatted; pCount = 2; break;
                            case 2: p2 = formatted; pCount = 3; break;
                            case 3: p3 = formatted; pCount = 4; break;
                            default:
                                parts = new LinkedHashSet<>(16);
                                parts.add(p0); parts.add(p1); parts.add(p2); parts.add(p3);
                                parts.add(formatted);
                                break;
                        }
                    }
                }
            }
            if (amp < 0) break;
            pos = amp + 1;
        }
        if (!valid) throw new IllegalArgumentException("缺少受支持的 BTIH / BTMH 哈希");
        StringBuilder out = new StringBuilder(128);
        out.append("magnet:?");
        boolean hasFirst = false;
        if (btih != null) {
            out.append("xt=").append(btih);
            hasFirst = true;
        }
        if (btmh != null) {
            if (hasFirst) out.append('&');
            out.append("xt=").append(btmh);
            hasFirst = true;
        }
        if (parts != null) {
            for (String part : parts) {
                if (hasFirst) out.append('&');
                out.append(part);
                hasFirst = true;
            }
        } else {
            if (pCount > 0) { if (hasFirst) out.append('&'); out.append(p0); hasFirst = true; }
            if (pCount > 1) out.append('&').append(p1);
            if (pCount > 2) out.append('&').append(p2);
            if (pCount > 3) out.append('&').append(p3);
        }
        return out.toString();
    }
    public static String identity(String normalized) {
        String fallback = null;
        int len = normalized.length();
        int pos = 8;
        while (pos <= len) {
            int amp = normalized.indexOf('&', pos);
            int end = amp < 0 ? len : amp;
            if (end - pos >= 12 && normalized.regionMatches(pos, "xt=urn:btih:", 0, 12)) {
                return normalized.substring(pos + 3, end);
            }
            if (end - pos >= 12 && normalized.regionMatches(pos, "xt=urn:btmh:", 0, 12)) {
                fallback = normalized.substring(pos + 3, end);
            }
            if (amp < 0) break;
            pos = amp + 1;
        }
        if (fallback == null) throw new IllegalArgumentException("无信息哈希");
        return fallback;
    }
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();
    public static String hex(byte[] data) {
        char[] out = new char[data.length * 2];
        for (int i = 0; i < data.length; i++) {
            int v = data[i] & 0xFF;
            out[i * 2] = HEX_DIGITS[v >>> 4];
            out[i * 2 + 1] = HEX_DIGITS[v & 0x0F];
        }
        return new String(out);
    }
    private static boolean isSizeSpace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\u000b' || c == '\u00a0' || c == '\u202f';
    }
    private static int sizeUnitPower(char c) {
        switch (c) {
            case 'K': case 'k': return 1;
            case 'M': case 'm': return 2;
            case 'G': case 'g': return 3;
            case 'T': case 't': return 4;
            case 'P': case 'p': return 5;
            case 'E': case 'e': return 6;
            default: return -1;
        }
    }

    /** Zero-allocation pure-Java size parser (decimal & IEC); matches BigDecimal truncation bit-for-bit. */
    public static long parseSize(String text) {
        if (text == null || text.isEmpty()) return -1;
        int len = text.length();
        int mIntStart = -1, mIntEnd = -1, mFracStart = -1, mFracEnd = -1;
        int mPower = -1;
        boolean mIec = false;
        int i = 0;
        while (i < len) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') { i++; continue; }
            if (i > 0) {
                int prevCp = Character.codePointBefore(text, i);
                boolean prevCjk = isCjkCodePoint(prevCp);
                if ((!prevCjk && Character.isLetterOrDigit(prevCp)) || prevCp == '.' || prevCp == ',' || prevCp == '+' || prevCp == '-') {
                    while (i < len && text.charAt(i) >= '0' && text.charAt(i) <= '9') i++;
                    continue;
                }
            }
            int ns = i;
            while (i < len && text.charAt(i) >= '0' && text.charAt(i) <= '9') i++;
            int intEnd = i;
            // Support thousands-grouped numbers like "1,234.56 MB", "1,234,567 B", "1,024B", "1,024 KiB"
            // while preserving European decimal comma formats such as "1,50 GiB" and "0,500 GB".
            boolean thousandsGrouped = false;
            if (intEnd - ns <= 3 && text.charAt(ns) != '0') {
                int scan = i;
                int groups = 0;
                while (scan + 3 < len && text.charAt(scan) == ','
                        && text.charAt(scan + 1) >= '0' && text.charAt(scan + 1) <= '9'
                        && text.charAt(scan + 2) >= '0' && text.charAt(scan + 2) <= '9'
                        && text.charAt(scan + 3) >= '0' && text.charAt(scan + 3) <= '9'
                        && (scan + 4 >= len || text.charAt(scan + 4) < '0' || text.charAt(scan + 4) > '9')) {
                    groups++;
                    scan += 4;
                }
                if (groups >= 2
                        || (groups == 1 && scan + 1 < len && text.charAt(scan) == '.'
                            && text.charAt(scan + 1) >= '0' && text.charAt(scan + 1) <= '9')
                        || (groups == 1 && scan < len && (isSizeSpace(text.charAt(scan))
                            || sizeUnitPower(text.charAt(scan)) >= 0
                            || text.charAt(scan) == 'b' || text.charAt(scan) == 'B'))) {
                    thousandsGrouped = true;
                    i = scan;
                    intEnd = scan;
                }
            }
            int fracStart = i, fracEnd = i;
            if (i + 1 < len && (text.charAt(i) == '.' || (!thousandsGrouped && text.charAt(i) == ','))
                    && text.charAt(i + 1) >= '0' && text.charAt(i + 1) <= '9') {
                fracStart = i + 1;
                i = fracStart;
                while (i < len && text.charAt(i) >= '0' && text.charAt(i) <= '9') i++;
                fracEnd = i;
            }
            int j = i;
            while (j < len && isSizeSpace(text.charAt(j))) j++;
            if (j >= len) continue;
            char u0 = text.charAt(j);
            int power = -1;
            boolean iec = false;
            int ue = -1;
            int p0 = sizeUnitPower(u0);
            if (p0 > 0 && j + 2 < len && (text.charAt(j + 1) == 'i' || text.charAt(j + 1) == 'I')
                    && (text.charAt(j + 2) == 'b' || text.charAt(j + 2) == 'B')) {
                power = p0; iec = true; ue = j + 3;
            } else if (p0 > 0 && j + 1 < len && (text.charAt(j + 1) == 'b' || text.charAt(j + 1) == 'B')) {
                power = p0; iec = false; ue = j + 2;
            } else if (u0 == 'b' || u0 == 'B') {
                power = 0; iec = false; ue = j + 1;
            } else {
                continue;
            }
            if (ue < len && Character.isLetterOrDigit(Character.codePointAt(text, ue))) continue;
            if (mPower >= 0) return -1; // ambiguous: more than one size token
            mIntStart = ns; mIntEnd = intEnd; mFracStart = fracStart; mFracEnd = fracEnd;
            mPower = power; mIec = iec;
            i = ue;
        }
        if (mPower < 0) return -1;
        long mult = mIec ? POW1024[mPower] : POW10[mPower];
        int is = mIntStart;
        while (is < mIntEnd - 1 && (text.charAt(is) == '0' || text.charAt(is) == ',')) is++;
        int fe = mFracEnd;
        while (fe > mFracStart && text.charAt(fe - 1) == '0') fe--;
        int fracLen = fe - mFracStart;
        int intDigits = 0;
        for (int k = is; k < mIntEnd; k++) if (text.charAt(k) != ',') intDigits++;
        if (intDigits <= 18 && fracLen <= 9) {
            long intVal = 0;
            for (int k = is; k < mIntEnd; k++) {
                char ch = text.charAt(k);
                if (ch == ',') continue;
                intVal = intVal * 10L + (ch - '0');
            }
            if (intVal > Long.MAX_VALUE / mult) return -1;
            long total = intVal * mult;
            if (fracLen > 0) {
                long fracVal = 0;
                for (int k = mFracStart; k < fe; k++) fracVal = fracVal * 10L + (text.charAt(k) - '0');
                long scale = DEC_SCALE[fracLen];
                if (fracVal <= Long.MAX_VALUE / mult) {
                    long add = (fracVal * mult) / scale;
                    if (total > Long.MAX_VALUE - add) return -1;
                    return total + add;
                }
            } else {
                return total;
            }
        }
        // Fallback to BigDecimal only for extreme precision (>9 fractional digits or overflow edge).
        String intPart = text.substring(mIntStart, mIntEnd).replace(",", "");
        String qty = mFracEnd > mFracStart ? (intPart + "." + text.substring(mFracStart, mFracEnd)) : intPart;
        try {
            return new BigDecimal(qty).multiply(BigDecimal.valueOf(mIec ? 1024 : 1000).pow(mPower))
                .setScale(0, java.math.RoundingMode.DOWN).longValueExact();
        } catch (ArithmeticException | NumberFormatException e) { return -1; }
    }
    /** Extract the first non-negative integer from a text field (seeders, leechers, downloads), supporting thousands commas like "1,234". */
    public static int parseInt(String text) {
        if (text == null || text.isEmpty()) return -1;
        int len = text.length(), i = 0;
        while (i < len) {
            char c = text.charAt(i);
            if (c >= '0' && c <= '9') {
                if (i > 0 && text.charAt(i - 1) == '-'
                        && (i == 1 || !Character.isLetterOrDigit(text.charAt(i - 2)))) {
                    while (i < len && ((text.charAt(i) >= '0' && text.charAt(i) <= '9') || text.charAt(i) == ',')) i++;
                    continue;
                }
                long val = 0;
                while (i < len) {
                    char d = text.charAt(i);
                    if (d >= '0' && d <= '9') {
                        val = val * 10L + (d - '0');
                        if (val > Integer.MAX_VALUE) return -1;
                        i++;
                    } else if (d == ',' && i + 3 < len
                            && text.charAt(i + 1) >= '0' && text.charAt(i + 1) <= '9'
                            && text.charAt(i + 2) >= '0' && text.charAt(i + 2) <= '9'
                            && text.charAt(i + 3) >= '0' && text.charAt(i + 3) <= '9'
                            && (i + 4 >= len || text.charAt(i + 4) < '0' || text.charAt(i + 4) > '9')) {
                        i++;
                    } else {
                        break;
                    }
                }
                return (int) val;
            }
            i++;
        }
        return -1;
    }
    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");
    private static final ThreadLocal<Map<String, java.text.SimpleDateFormat>> DATE_FORMATS =
        ThreadLocal.withInitial(HashMap::new);
    /** Parse an RFC 822 / 1123 date such as "Tue, 03 Nov 2009 07:03:00 -0000" or "... GMT" to epoch ms. */
    public static long parseDateRFC822(String text) {
        if (text == null) return -1;
        String trimmed = text.trim();
        if (trimmed.endsWith(" GMT") || trimmed.endsWith(" UTC")) {
            trimmed = trimmed.substring(0, trimmed.length() - 4) + " +0000";
        } else if (trimmed.endsWith(" UT")) {
            trimmed = trimmed.substring(0, trimmed.length() - 3) + " +0000";
        }
        return parseDate(trimmed, "EEE, dd MMM yyyy HH:mm:ss Z");
    }
    /** Parse a US-style M/d/yyyy date to epoch ms (UTC, midnight). */
    public static long parseDateSlash(String text) {
        if (text == null) return -1;
        if (!DATE_SLASH_PATTERN.matcher(text.trim()).matches()) return -1;
        return parseDate(text, "M/d/yyyy");
    }
    static long parseDateIso(String text) {
        if (text == null || !DATE_ISO_PATTERN.matcher(text.trim()).matches()) return -1;
        return parseDate(text, "yyyy-MM-dd");
    }
    /** Android API 24-safe ISO-8601 timestamp parser with fractional milliseconds and Z / ±HH[:MM] offset support. */
    static long parseDateIsoTimestamp(String text) {
        if (text == null) return -1;
        String s = text.trim();
        if (s.length() < 10) return -1;
        if (s.length() == 10) return parseDateIso(s);
        if (s.length() >= 19 && (s.charAt(10) == 'T' || s.charAt(10) == ' ' || s.charAt(10) == 't')) {
            String base = s.substring(0, 10) + "T" + s.substring(11, 19);
            long ts = parseDate(base, "yyyy-MM-dd'T'HH:mm:ss");
            if (ts >= 0) {
                int pos = 19;
                int millis = 0;
                if (pos < s.length() && (s.charAt(pos) == '.' || s.charAt(pos) == ',')) {
                    pos++;
                    int digits = 0;
                    while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                        if (digits < 3) {
                            millis = millis * 10 + (s.charAt(pos) - '0');
                            digits++;
                        }
                        pos++;
                    }
                    while (digits > 0 && digits < 3) { millis *= 10; digits++; }
                }
                long offsetMs = 0L;
                if (pos < s.length()) {
                    char tz = s.charAt(pos);
                    if (tz == 'Z' || tz == 'z') {
                        pos++;
                    } else if (tz == '+' || tz == '-') {
                        int sign = tz == '+' ? 1 : -1;
                        pos++;
                        if (pos + 2 <= s.length() && Character.isDigit(s.charAt(pos)) && Character.isDigit(s.charAt(pos + 1))) {
                            int hh = (s.charAt(pos) - '0') * 10 + (s.charAt(pos + 1) - '0');
                            pos += 2;
                            int mm = 0;
                            if (pos < s.length() && s.charAt(pos) == ':') pos++;
                            if (pos + 2 <= s.length() && Character.isDigit(s.charAt(pos)) && Character.isDigit(s.charAt(pos + 1))) {
                                mm = (s.charAt(pos) - '0') * 10 + (s.charAt(pos + 1) - '0');
                                pos += 2;
                            }
                            if (hh <= 23 && mm <= 59) {
                                offsetMs = sign * ((hh * 60L + mm) * 60_000L);
                            }
                        }
                    }
                }
                return ts + millis - offsetMs;
            }
        }
        return parseDateIso(s.substring(0, 10));
    }
    private static long parseDate(String text, String format) {
        String value = text.trim();
        Map<String, java.text.SimpleDateFormat> cache = DATE_FORMATS.get();
        java.text.SimpleDateFormat parser = cache.get(format);
        if (parser == null) {
            parser = new java.text.SimpleDateFormat(format, Locale.US);
            parser.setLenient(false);
            parser.setTimeZone(UTC);
            cache.put(format, parser);
        }
        java.text.ParsePosition position = new java.text.ParsePosition(0);
        Date date = parser.parse(value, position);
        return date == null || position.getIndex() != value.length() ? -1 : date.getTime();
    }
    static final class HttpStatusFailure extends IOException {
        final int status;

        HttpStatusFailure(int status) {
            super("HTTP " + status);
            this.status = status;
        }

        boolean accessRestricted() {
            return status == 401 || status == 403 || status == 429;
        }
    }

    static String describeFailure(Exception error) {
        if (error instanceof HttpStatusFailure) {
            int status = ((HttpStatusFailure) error).status;
            if (status == 429) return "请求频率受限（HTTP 429）";
            if (status == 401 || status == 403) return "站点拒绝访问（HTTP " + status + "）";
        }
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof CertificateException || cause instanceof CertPathValidatorException) {
                return "TLS 证书验证失败";
            }
            if (cause instanceof UnknownHostException) return "域名解析失败";
            if (cause instanceof SocketTimeoutException) return "连接或读取超时";
            if (cause instanceof ConnectException) return "无法建立连接";
        }
        if (error instanceof SSLException) return "TLS 连接失败";
        String detail = error.getMessage();
        return detail == null || detail.isEmpty() ? error.getClass().getSimpleName() : detail;
    }

    public static byte[] get(String url) throws IOException {
        return get(url, null);
    }

    /** Fetch with explicit request headers, for public reader endpoints that expose selectors. */
    public static byte[] getWithHeaders(String url, Map<String, String> headers) throws IOException {
        return get(url, headers, 6000);
    }
    /** Reader endpoints do document extraction before responding; allow them longer than origin HTML. */
    public static byte[] readerGet(String url, Map<String, String> headers) throws IOException {
        String host = readerHost(url);
        String origin = readerOrigin(url);
        if (rejectedReaderHosts.contains(host)) {
            IOException rejected = new IOException("Reader " + host + " 已拒绝本机匿名访问，尝试下一个 Reader 入口");
            return originFallback(origin, headers, rejected);
        }
        try {
            return getDirect(url, headers, 9000);
        } catch (HttpStatusFailure failure) {
            noteReaderStatus(url, failure.status);
            if (failure.accessRestricted()) return originFallback(origin, headers, failure);
            throw failure;
        } catch (IOException failure) {
            return originFallback(origin, headers, failure);
        }
    }
    /** Percent-decode %XX UTF-8 sequences without turning '+' into space (unlike x-www-form-urlencoded). */
    private static String percentDecodeKeepPlus(String s) {
        if (s == null || s.indexOf('%') < 0) return s;
        int n = s.length();
        ByteArrayOutputStream buf = new ByteArrayOutputStream(n);
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < n) {
                int hi = hexVal(s.charAt(i + 1)), lo = hexVal(s.charAt(i + 2));
                if (hi >= 0 && lo >= 0) {
                    buf.write((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            byte[] utf = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
            buf.write(utf, 0, utf.length);
        }
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    /** Recover the public origin URL carried by a Reader wrapper; null when the URL is not a Reader URL. */
    static String readerOrigin(String url) {
        if (url == null) return null;
        try {
            URI parsed = new URI(url);
            String host = parsed.getHost();
            if (host == null) return null;
            String low = host.toLowerCase(Locale.ROOT);
            if (!low.equals("r.jina.ai") && !low.equals("r.jinaai.cn")) return null;
            String rawPath = parsed.getRawPath();
            if (rawPath == null || !rawPath.startsWith("/")) return null;
            String origin = rawPath.substring(1);
            if (origin.regionMatches(true, 0, "https%3A%2F%2F", 0, 14)
                    || (origin.indexOf('?') < 0 && (origin.contains("%3F") || origin.contains("%3f")))) {
                origin = percentDecodeKeepPlus(origin);
            }
            String query = parsed.getRawQuery();
            if (query != null && !query.isEmpty()) origin += (origin.contains("?") ? "&" : "?") + query;
            return (origin.startsWith("https://") && canFetchUrl(origin)) ? origin : null;
        } catch (Exception failure) { return null; }
    }
    /** A rejected Reader is a transport failure: fetch the original public page directly or via body relay. */
    private static byte[] originFallback(String origin, Map<String, String> headers, IOException readerFailure) throws IOException {
        if (origin == null) throw readerFailure;
        Map<String, String> cleanHeaders = null;
        if (headers != null && !headers.isEmpty()) {
            cleanHeaders = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : headers.entrySet()) {
                String k = e.getKey();
                if (k != null && (k.regionMatches(true, 0, "X-Respond-With", 0, 14)
                        || k.regionMatches(true, 0, "X-Timeout", 0, 9)
                        || k.regionMatches(true, 0, "X-Target-Selector", 0, 17)
                        || k.regionMatches(true, 0, "X-Wait-For-Selector", 0, 19)
                        || k.regionMatches(true, 0, "X-Remove-Selector", 0, 17))) {
                    continue;
                }
                cleanHeaders.put(k, e.getValue());
            }
        }
        try {
            return getDirect(origin, cleanHeaders, 6000);
        } catch (IOException directFailure) {
            if (isCancellation(directFailure)) throw new InterruptedIOException("已取消");
            if (directFailure instanceof HttpStatusFailure
                && (((HttpStatusFailure) directFailure).accessRestricted()
                    || ((HttpStatusFailure) directFailure).status == 404)) throw directFailure;
            byte[] relayed = relayOnly(origin);
            if (relayed != null) return relayed;
            readerFailure.addSuppressed(directFailure);
            throw readerFailure;
        }
    }

    private static final ThreadLocal<Integer> REQ_GROUP = new ThreadLocal<>();
    private static final ThreadLocal<String> REQ_TASK = new ThreadLocal<>();
    private static final ConcurrentHashMap<Integer, Set<HttpURLConnection>> GROUP_CONNS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Set<HttpURLConnection>> TASK_CONNS = new ConcurrentHashMap<>();
    private static final Set<Integer> CANCELLED_GROUPS = Collections.synchronizedSet(
        Collections.newSetFromMap(new LinkedHashMap<Integer, Boolean>(128, 0.75f, false) {
            @Override protected boolean removeEldestEntry(Map.Entry<Integer, Boolean> eldest) { return size() > 128; }
        }));
    private static final Set<String> CANCELLED_TASKS = Collections.synchronizedSet(
        Collections.newSetFromMap(new LinkedHashMap<String, Boolean>(512, 0.75f, false) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) { return size() > 512; }
        }));
    private static final Pattern META_CHARSET = Pattern.compile("(?i)charset\\s*=\\s*['\"]?([a-z0-9._-]+)");

    static int currentRequestGroup() {
        Integer g = REQ_GROUP.get();
        return g == null ? 0 : g;
    }

    static String currentTaskTag() { return REQ_TASK.get(); }

    static boolean isScopeCancelled() {
        Integer g = REQ_GROUP.get();
        if (g != null && g > 0 && CANCELLED_GROUPS.contains(g)) return true;
        String t = REQ_TASK.get();
        return t != null && !t.isEmpty() && CANCELLED_TASKS.contains(t);
    }

    static void setRequestScope(int group, String taskTag) {
        if (group <= 0) REQ_GROUP.remove(); else REQ_GROUP.set(group);
        if (taskTag == null || taskTag.isEmpty()) REQ_TASK.remove(); else REQ_TASK.set(taskTag);
    }

    static void trackConn(HttpURLConnection c) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted() || isScopeCancelled()) {
            try { c.disconnect(); } catch (Exception ignored) { }
            throw new InterruptedIOException("已取消");
        }
        Integer g = REQ_GROUP.get();
        boolean[] cancelled = {false};
        if (g != null && g > 0) {
            GROUP_CONNS.compute(g, (k, set) -> {
                if (CANCELLED_GROUPS.contains(k)) {
                    cancelled[0] = true;
                    return null;
                }
                Set<HttpURLConnection> target = set != null ? set : ConcurrentHashMap.newKeySet();
                target.add(c);
                return target;
            });
            if (cancelled[0]) {
                try { c.disconnect(); } catch (Exception ignored) { }
                throw new InterruptedIOException("已取消");
            }
        }
        String t = REQ_TASK.get();
        if (t != null && !t.isEmpty()) {
            TASK_CONNS.compute(t, (k, set) -> {
                if (CANCELLED_TASKS.contains(k)) {
                    cancelled[0] = true;
                    return null;
                }
                Set<HttpURLConnection> target = set != null ? set : ConcurrentHashMap.newKeySet();
                target.add(c);
                return target;
            });
            if (cancelled[0]) {
                if (g != null && g > 0) {
                    GROUP_CONNS.computeIfPresent(g, (k, set) -> {
                        set.remove(c);
                        return set.isEmpty() ? null : set;
                    });
                }
                try { c.disconnect(); } catch (Exception ignored) { }
                throw new InterruptedIOException("已取消");
            }
        }
    }

    static void untrackConn(HttpURLConnection c) {
        Integer g = REQ_GROUP.get();
        if (g != null && g > 0) {
            GROUP_CONNS.computeIfPresent(g, (k, set) -> {
                set.remove(c);
                return set.isEmpty() ? null : set;
            });
        }
        String t = REQ_TASK.get();
        if (t != null && !t.isEmpty()) {
            TASK_CONNS.computeIfPresent(t, (k, set) -> {
                set.remove(c);
                return set.isEmpty() ? null : set;
            });
        }
    }

    /** Clean up group tracking bucket once a search generation finishes all tasks normally. */
    static void clearGroup(int group) {
        if (group > 0) GROUP_CONNS.remove(group);
    }

    /** Force-disconnect all in-flight sockets for a cancelled search generation so pooled worker threads unblock immediately. */
    static void cancelGroup(int group) {
        if (group <= 0) return;
        CANCELLED_GROUPS.add(group);
        Set<HttpURLConnection> set = GROUP_CONNS.remove(group);
        if (set != null) {
            for (HttpURLConnection c : set) {
                try { c.disconnect(); } catch (Exception ignored) { }
            }
        }
    }

    /** Force-disconnect all in-flight sockets for one timed-out source task so its worker slot returns immediately. */
    static void cancelTask(String taskTag) {
        if (taskTag == null || taskTag.isEmpty()) return;
        CANCELLED_TASKS.add(taskTag);
        Set<HttpURLConnection> set = TASK_CONNS.remove(taskTag);
        if (set != null) {
            for (HttpURLConnection c : set) {
                try { c.disconnect(); } catch (Exception ignored) { }
            }
        }
    }

    /** Clean up empty tracking bucket once a source finishes normally. */
    static void clearTask(String taskTag) {
        if (taskTag != null && !taskTag.isEmpty()) TASK_CONNS.remove(taskTag);
    }

    /** Percent-encode spaces and non-ASCII UTF-8 bytes in HTTP Location redirects (e.g. CJK/Cyrillic search redirects). */
    static String resolveRedirectUrl(URL base, String rawLocation) throws MalformedURLException {
        String raw = rawLocation == null ? "" : rawLocation.trim();
        StringBuilder sb = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            int cc = Character.charCount(cp);
            if (cp == ' ') {
                sb.append("%20");
            } else if (cp > 0x7F || cp < 0x20) {
                byte[] utf8 = raw.substring(i, i + cc).getBytes(StandardCharsets.UTF_8);
                for (byte b : utf8) {
                    int u = b & 0xFF;
                    sb.append('%').append(UPPER_HEX[u >>> 4]).append(UPPER_HEX[u & 0x0F]);
                }
            } else {
                sb.append((char) cp);
            }
            i += cc;
        }
        return new URL(base, sb.toString()).toString();
    }

    /** Decode HTML bytes honoring declared <meta charset=...> (e.g. windows-1251, gbk) with UTF-8 fallback. */
    public static String decodeHtml(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        int headLen = Math.min(bytes.length, 2048);
        String head = new String(bytes, 0, headLen, StandardCharsets.ISO_8859_1);
        Matcher m = META_CHARSET.matcher(head);
        if (m.find()) {
            String name = m.group(1).trim().toLowerCase(Locale.ROOT);
            if (!name.equals("utf-8") && !name.equals("utf8")) {
                if (name.equals("gb2312") || name.equals("gbk")) name = "GB18030";
                else if (name.equals("cp1251") || name.equals("win-1251")) name = "windows-1251";
                try {
                    if (java.nio.charset.Charset.isSupported(name)) {
                        return new String(bytes, java.nio.charset.Charset.forName(name));
                    }
                } catch (Exception ignored) { }
            }
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    static boolean sameOrigin(URL a, URL b) {
        if (a == null || b == null) return false;
        String pa = a.getProtocol() == null ? "" : a.getProtocol().toLowerCase(Locale.ROOT);
        String pb = b.getProtocol() == null ? "" : b.getProtocol().toLowerCase(Locale.ROOT);
        if (!pa.equals(pb)) return false;
        String ha = a.getHost() == null ? "" : a.getHost().toLowerCase(Locale.ROOT);
        String hb = b.getHost() == null ? "" : b.getHost().toLowerCase(Locale.ROOT);
        if (ha.isEmpty() || !ha.equals(hb)) return false;
        int portA = a.getPort() < 0 ? a.getDefaultPort() : a.getPort();
        int portB = b.getPort() < 0 ? b.getDefaultPort() : b.getPort();
        return portA == portB;
    }

    private static boolean isSensitiveHeader(String key) {
        return key.equalsIgnoreCase("Cookie")
            || key.equalsIgnoreCase("Authorization")
            || key.equalsIgnoreCase("Proxy-Authorization")
            || key.equalsIgnoreCase("Origin")
            || key.equalsIgnoreCase("X-Requested-With")
            || key.equalsIgnoreCase("Referer");
    }

    /** DNS-resolved IPv4 blocklist for public domain names: blocks all private/loopback/link-local/CGNAT/reserved ranges while allowing 198.18.0.0/15 Fake-IP TUN resolvers (Clash/Mihomo/Sing-box). */
    static boolean isPrivateDnsIpv4(long ip) {
        int a = (int) ((ip >>> 24) & 0xFF);
        if (a == 198) {
            int b = (int) ((ip >>> 16) & 0xFF);
            if (b == 18 || b == 19) return false;
        }
        return isPrivateIpv4(ip);
    }
    /** DNS-resolved IPv6 blocklist for public domain names: allows fc00::/18 Fake-IP TUN range while blocking fc40::..fdff:: LAN ULA and all loopback/link-local/mapped ranges. */
    static boolean isPrivateDnsIpv6(byte[] b) {
        if (b == null || b.length != 16) return true;
        int b0 = b[0] & 0xFF, b1 = b[1] & 0xFF;
        if (b0 == 0xFC && (b1 & 0xC0) == 0x00) return false;
        return isBlockedIpv6(b);
    }
    private static final long DNS_CACHE_TTL_NS = 60L * 1_000_000_000L;
    private static final ConcurrentHashMap<String, Long> VALIDATED_DNS_CACHE = new ConcurrentHashMap<>(512);
    private static final ConcurrentHashMap<String, java.util.concurrent.CompletableFuture<InetAddress[]>> INFLIGHT_DNS = new ConcurrentHashMap<>();
    private static final ThreadPoolExecutor DNS_POOL = createDnsPool();
    private static ThreadPoolExecutor createDnsPool() {
        java.util.concurrent.atomic.AtomicInteger seq = new java.util.concurrent.atomic.AtomicInteger(1);
        // 0.1.971: this was 48 threads, and every caller waited only 3 s (see DNS_TIMEOUT_MS).
        // A 187-source sweep issues its first page for all of them at once, so the pool queued
        // three extra batches behind a 3 s wait — sources in batch 2..4 always threw
        // "DNS 解析超时". Measured on Round 209: 85 of 86 timeouts were exactly that message,
        // i.e. 85 sources were failing on local thread-pool starvation, not on the network.
        // Widen the pool past the sweep size so a first-page burst never queues.
        ThreadPoolExecutor p = new ThreadPoolExecutor(192, 192, 20L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
            Thread t = new Thread(r, "ms-dns-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
        p.allowCoreThreadTimeOut(true);
        return p;
    }
    /** 0.1.971: raised from 3000 ms — a real resolver round trip behind a proxy can exceed it. */
    private static final long DNS_TIMEOUT_MS = 8000L;
    private static InetAddress[] resolveHostBounded(final String ascii, long timeoutMs) throws IOException {
        if (Thread.currentThread().isInterrupted() || isScopeCancelled()) throw new InterruptedIOException("已取消");
        java.util.concurrent.CompletableFuture<InetAddress[]> shared = INFLIGHT_DNS.get(ascii);
        if (shared == null) {
            final java.util.concurrent.CompletableFuture<InetAddress[]> created = new java.util.concurrent.CompletableFuture<>();
            java.util.concurrent.CompletableFuture<InetAddress[]> existing = INFLIGHT_DNS.putIfAbsent(ascii, created);
            if (existing == null) {
                shared = created;
                DNS_POOL.execute(() -> {
                    try {
                        created.complete(InetAddress.getAllByName(ascii));
                    } catch (Throwable err) {
                        created.completeExceptionally(err);
                    } finally {
                        INFLIGHT_DNS.remove(ascii, created);
                    }
                });
            } else {
                shared = existing;
            }
        }
        try {
            return shared.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("已取消");
        } catch (TimeoutException te) {
            throw new SocketTimeoutException("DNS 解析超时: " + ascii);
        } catch (ExecutionException ee) {
            Throwable cause = ee.getCause();
            if (cause instanceof IOException) throw (IOException) cause;
            throw new IOException("DNS 解析失败: " + ascii, cause);
        }
    }
    /** Resolve DNS before opening sockets (with bounded timeout & 60s cache) so wildcard DNS or DNS rebinding cannot hit private/loopback IPs. */
    static void verifyResolvedPublicAddresses(String host) throws IOException {
        if (isBlockedHost(host)) throw new IOException("拒绝访问受限本机或内网地址");
        String ascii = canonicalAsciiHost(host);
        if (ascii.isEmpty()) throw new IOException("无效的目标主机名");
        if (ascii.startsWith("[") || parseIpv4Literal(ascii) >= 0) return;
        Long validUntil = VALIDATED_DNS_CACHE.get(ascii);
        long nowNs = System.nanoTime();
        if (validUntil != null && nowNs - validUntil < 0L) return;
        InetAddress[] addrs = resolveHostBounded(ascii, DNS_TIMEOUT_MS);
        if (addrs == null || addrs.length == 0) throw new UnknownHostException(ascii);
        for (InetAddress addr : addrs) {
            byte[] raw = addr.getAddress();
            if (raw == null) throw new IOException("拒绝访问受限本机或内网地址");
            if (raw.length == 4) {
                if (isPrivateDnsIpv4(ipv4FromBytes(raw, 0))) throw new IOException("域名解析指向受限内网地址");
            } else if (raw.length == 16) {
                if (isPrivateDnsIpv6(raw)) throw new IOException("域名解析指向受限内网 IPv6 地址");
            } else {
                throw new IOException("未知的 IP 地址长度");
            }
        }
        if (VALIDATED_DNS_CACHE.size() >= 1024) {
            long sweepNow = System.nanoTime();
            VALIDATED_DNS_CACHE.entrySet().removeIf(e -> e.getValue() == null || sweepNow - e.getValue() >= 0L);
            if (VALIDATED_DNS_CACHE.size() >= 1024) VALIDATED_DNS_CACHE.clear();
        }
        VALIDATED_DNS_CACHE.put(ascii, System.nanoTime() + DNS_CACHE_TTL_NS);
    }

    /** Fail-closed variant for WebView subresource interception: true when DNS fails or resolves to any private/loopback IP. */
    static boolean resolvesToBlockedAddress(String host) {
        if (isBlockedHost(host)) return true;
        String ascii = canonicalAsciiHost(host);
        if (ascii.isEmpty()) return true;
        if (ascii.startsWith("[") || parseIpv4Literal(ascii) >= 0) return false;
        Long validUntil = VALIDATED_DNS_CACHE.get(ascii);
        long nowNs = System.nanoTime();
        if (validUntil != null && nowNs - validUntil < 0L) return false;
        try {
            InetAddress[] addrs = resolveHostBounded(ascii, DNS_TIMEOUT_MS);
            if (addrs == null || addrs.length == 0) return true;
            for (InetAddress addr : addrs) {
                byte[] raw = addr.getAddress();
                if (raw == null) return true;
                if (raw.length == 4 && isPrivateDnsIpv4(ipv4FromBytes(raw, 0))) return true;
                if (raw.length == 16 && isPrivateDnsIpv6(raw)) return true;
            }
            VALIDATED_DNS_CACHE.put(ascii, nowNs + DNS_CACHE_TTL_NS);
            return false;
        } catch (IOException dnsFailed) {
            return true;
        }
    }

    private static void verifyPublicTarget(URL target, boolean sawHttps, boolean allowWhitelistedHttp) throws IOException {
        if (target == null || target.getUserInfo() != null) {
            throw new IOException("仅支持公开无凭据地址");
        }
        if (!isHttpUrl(target.toString())) {
            throw new IOException("目标地址格式不合法");
        }
        String scheme = target.getProtocol() == null ? "" : target.getProtocol().toLowerCase(Locale.ROOT);
        String host = target.getHost();
        if (sawHttps && "http".equals(scheme)) {
            // 0.1.977: dhtshare9.xyz publishes its search index only over cleartext and answers
            // an HTTPS request with a 302 to http://. Hosts that are already on the cleartext
            // allowlist (with the matching network-security exception) may take that downgrade;
            // every other host is still refused here, which is the common case.
            if (!(allowWhitelistedHttp && cleartextAllowed(host))) {
                throw new IOException("拒绝从 HTTPS 降级重定向至明文 HTTP");
            }
        }
        boolean transportOk = "https".equals(scheme)
            || (allowWhitelistedHttp && !sawHttps && "http".equals(scheme) && cleartextAllowed(host));
        if (!transportOk) {
            throw new IOException(allowWhitelistedHttp ? "仅支持 HTTPS 地址或已白名单的明文主机" : "仅支持 HTTPS 地址");
        }
        verifyResolvedPublicAddresses(host);
    }

    /** Return the Location header without following it, for endpoints that redirect to magnet URIs. */
    public static String location(String url, Map<String, String> headers) throws IOException {
        URL target = new URL(url);
        verifyPublicTarget(target, false, true);
        HttpURLConnection c = (HttpURLConnection) target.openConnection();
        c.setConnectTimeout(3000);
        c.setReadTimeout(6000);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("User-Agent", USER_AGENT);
        if (headers != null) {
            for (Map.Entry<String, String> header : headers.entrySet())
                if (header.getKey() != null && header.getValue() != null)
                    c.setRequestProperty(header.getKey(), header.getValue());
        }
        trackConn(c);
        try {
            c.getResponseCode();
            return c.getHeaderField("Location");
        } finally { untrackConn(c); c.disconnect(); }
    }

    private static byte[] get(String url, Map<String, String> headers) throws IOException { return get(url, headers, 6000); }
    private static byte[] get(String url, Map<String, String> headers, int readMs) throws IOException {
        IOException directFailure;
        try { return getDirect(url, headers, readMs); }
        catch (IOException failure) {
            if (isCancellation(failure)) throw new InterruptedIOException("已取消");
            directFailure = failure;
        }
        // A definitive HTTP refusal is not a transport failure; a relay would only add latency.
        if (directFailure instanceof HttpStatusFailure
            && (((HttpStatusFailure) directFailure).accessRestricted()
                || ((HttpStatusFailure) directFailure).status == 404)) throw directFailure;
        if (directFailure instanceof SocketTimeoutException
                || directFailure instanceof java.io.EOFException
                || (directFailure instanceof java.net.SocketException
                    && !(directFailure instanceof java.net.ConnectException)
                    && !(directFailure instanceof java.net.NoRouteToHostException))) {
            try { return getDirect(url, headers, Math.min(readMs, 4500)); }
            catch (IOException retryFailure) {
                if (isCancellation(retryFailure)) throw new InterruptedIOException("已取消");
                directFailure = retryFailure;
            }
        }
        String relay = bodyRelay.trim();
        if (!relay.isEmpty()) {
            try { return getRelay(relay, url); }
            catch (IOException ignored) { if (isCancellation(ignored)) throw new InterruptedIOException("已取消"); }
        }
        throw directFailure;
    }

    /** Relay-only fetch after a direct attempt already failed; null when no relay is configured. */
    static byte[] relayOnly(String target) throws IOException {
        String relay = bodyRelay.trim();
        return relay.isEmpty() ? null : getRelay(relay, target);
    }

    private static byte[] readBounded(InputStream rawIn, long contentLength, String encoding) throws IOException {
        if (contentLength > MAX_BYTES) throw new IOException("响应超过 4 MiB");
        try (InputStream in = rawIn; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384]; int n;
            while ((n = in.read(buf)) >= 0) {
                if (Thread.currentThread().isInterrupted() || isScopeCancelled()) throw new InterruptedIOException("已取消");
                if (out.size() + n > MAX_BYTES) throw new IOException("响应超过 4 MiB");
                out.write(buf, 0, n);
            }
            return decompress(out.toByteArray(), encoding, MAX_BYTES);
        }
    }

    private static byte[] getRelay(String base, String target) throws IOException {
        if (!canFetchUrl(target)) throw new IOException("正文代理上游地址无效或受限");
        verifyResolvedPublicAddresses(new URL(target.trim()).getHost());
        String relay = relayUrl(base, target);
        URL endpoint = new URL(relay);
        String scheme = endpoint.getProtocol() == null ? "" : endpoint.getProtocol().toLowerCase(Locale.ROOT);
        String rHost = endpoint.getHost();
        boolean loopback = isLoopbackRelayHost(rHost);
        boolean validRelayHost = loopback || ("https".equals(scheme) && !isBlockedHost(rHost));
        if ((!scheme.equals("http") && !scheme.equals("https")) || endpoint.getUserInfo() != null || !validRelayHost) {
            throw new IOException("正文代理地址无效");
        }
        if (!loopback) verifyResolvedPublicAddresses(rHost);
        HttpURLConnection c = (HttpURLConnection) endpoint.openConnection();
        c.setConnectTimeout(3000); c.setReadTimeout(7000); c.setInstanceFollowRedirects(false);
        c.setRequestProperty("User-Agent", USER_AGENT);
        c.setRequestProperty("Accept-Encoding", "gzip, deflate");
        trackConn(c);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("正文代理 HTTP " + code);
            return readBounded(c.getInputStream(), c.getContentLengthLong(), c.getHeaderField("Content-Encoding"));
        } finally { untrackConn(c); c.disconnect(); }
    }

    private static byte[] getDirect(String url, Map<String, String> headers) throws IOException { return getDirect(url, headers, 6000); }
    /** Decompress gzip/deflate payloads with strict MAX_BYTES zip-bomb protection. */
    public static byte[] decompress(byte[] raw, String encoding) throws IOException {
        return decompress(raw, encoding, MAX_BYTES);
    }
    public static byte[] decompress(byte[] raw, String encoding, int maxOutBytes) throws IOException {
        if (raw == null || raw.length == 0 || encoding == null || encoding.trim().isEmpty()) return raw;
        String e = encoding.trim().toLowerCase(Locale.ROOT);
        int limit = maxOutBytes > 0 ? maxOutBytes : MAX_BYTES;
        if (e.equals("gzip") || e.equals("x-gzip")) {
            try (java.util.zip.GZIPInputStream in = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(raw));
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384]; int n;
                while ((n = in.read(buf)) >= 0) {
                    if (Thread.currentThread().isInterrupted() || isScopeCancelled()) throw new InterruptedIOException("已取消");
                    if (out.size() + n > limit) {
                        String limStr = limit >= 1024 * 1024 ? ((limit / (1024 * 1024)) + " MiB") : (limit + " B");
                        throw new IOException("解压后响应超过 " + limStr);
                    }
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        }
        if (e.equals("deflate")) {
            try {
                return inflateBounded(raw, false, limit);
            } catch (java.util.zip.ZipException | java.io.EOFException rawFallback) {
                return inflateBounded(raw, true, limit);
            }
        }
        if (e.equals("identity") || e.equals("none")) return raw;
        if (e.equals("zstd")) throw new IOException("zstd 响应需显式解压通道");
        throw new IOException("不支持的响应压缩格式: " + e);
    }

    private static byte[] inflateBounded(byte[] raw, boolean nowrap, int limit) throws IOException {
        java.util.zip.Inflater inflater = new java.util.zip.Inflater(nowrap);
        // JDK-4795136: raw deflate (nowrap=true) requires one dummy trailing byte so Inflater finishes without EOFException.
        InputStream source = nowrap
            ? new SequenceInputStream(new ByteArrayInputStream(raw), new ByteArrayInputStream(new byte[]{0}))
            : new ByteArrayInputStream(raw);
        try (java.util.zip.InflaterInputStream in = new java.util.zip.InflaterInputStream(source, inflater);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384]; int n;
            while ((n = in.read(buf)) >= 0) {
                if (Thread.currentThread().isInterrupted() || isScopeCancelled()) throw new InterruptedIOException("已取消");
                if (out.size() + n > limit) throw new IOException("解压后响应超过大小上限");
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            inflater.end();
        }
    }

    static boolean isRedirectStatus(int code) {
        return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
    }

    private static final class CookieVal {
        final String value;
        final boolean secure;
        CookieVal(String value, boolean secure) { this.value = value; this.secure = secure; }
    }

    private static byte[] getDirect(String url, Map<String, String> headers, int readMs) throws IOException {
        Map<String,Map<String,CookieVal>> cookiesByHost=new HashMap<>();
        URL initialTarget=null;
        boolean sawHttps=false;
        for(int redirects=0;redirects<5;redirects++) {
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("已取消");
            URL target=new URL(url);
            verifyPublicTarget(target, sawHttps, true);
            boolean isHttps="https".equalsIgnoreCase(target.getProtocol());
            if(isHttps) sawHttps=true;
            if(initialTarget==null) initialTarget=target;
            boolean sameOrig=sameOrigin(initialTarget, target);
            String hostKey=target.getHost().toLowerCase(Locale.ROOT);
            HttpURLConnection c=(HttpURLConnection)target.openConnection();
            c.setConnectTimeout(3000); c.setReadTimeout(Math.max(1000, Math.min(readMs, 10000))); c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", USER_AGENT);
            c.setRequestProperty("Accept","text/html,application/rss+xml,application/json,*/*;q=0.5");
            c.setRequestProperty("Accept-Encoding","gzip, deflate");
            String jarCookies=cookieHeader(cookiesByHost.get(hostKey), isHttps);
            String callerCookie=null;
            if (headers != null) {
                for (Map.Entry<String, String> header : headers.entrySet()) {
                    String hk = header.getKey(), hv = header.getValue();
                    if (hk == null || hv == null) continue;
                    if (!sameOrig && isSensitiveHeader(hk)) continue;
                    if (hk.equalsIgnoreCase("Cookie")) callerCookie = hv;
                    else c.setRequestProperty(hk, hv);
                }
            }
            if (callerCookie != null && !callerCookie.isEmpty()) {
                c.setRequestProperty("Cookie", jarCookies.isEmpty() ? callerCookie : (callerCookie + "; " + jarCookies));
            } else if (!jarCookies.isEmpty()) {
                c.setRequestProperty("Cookie", jarCookies);
            }
            trackConn(c);
            try {
                rememberCookies(cookiesByHost,hostKey,c);
                int code=c.getResponseCode();
                if(isRedirectStatus(code)) {
                    String location=c.getHeaderField("Location"); if(location==null)throw new IOException("重定向缺少地址");
                    url=resolveRedirectUrl(target,location);continue;
                }
                boolean rangeRequested = sameOrig && headers != null && headers.containsKey("Range");
                if(code!=200 && !(code==206 && rangeRequested))throw new HttpStatusFailure(code);
                return readBounded(c.getInputStream(), c.getContentLengthLong(), c.getHeaderField("Content-Encoding"));
            } finally { untrackConn(c); c.disconnect(); }
        } throw new IOException("重定向次数过多");
    }
    /** Keep only host-scoped cookies from this redirect chain; never persist across calls. */
    private static void rememberCookies(Map<String,Map<String,CookieVal>> jar,String hostKey,HttpURLConnection connection){
        for(Map.Entry<String,List<String>> header:connection.getHeaderFields().entrySet()){
            if(header.getKey()==null||!header.getKey().equalsIgnoreCase("Set-Cookie")||header.getValue()==null)continue;
            for(String value:header.getValue()){
                if(value==null)continue;
                String[] parts=value.split(";");
                String pair=parts[0].trim();int split=pair.indexOf('=');
                if(split<=0)continue;
                boolean sec=false;
                for(int i=1;i<parts.length;i++){
                    if("secure".equalsIgnoreCase(parts[i].trim())){sec=true;break;}
                }
                Map<String,CookieVal> hostJar=jar.get(hostKey);
                if(hostJar==null){hostJar=new LinkedHashMap<>();jar.put(hostKey,hostJar);}
                String ckName = pair.substring(0, split).trim();
                String ckVal = pair.substring(split + 1).trim();
                if (ckVal.isEmpty()) hostJar.remove(ckName);
                else if (hostJar.size() < 32 || hostJar.containsKey(ckName)) hostJar.put(ckName, new CookieVal(ckVal, sec));
            }
        }
    }
    private static String cookieHeader(Map<String,CookieVal> hostJar, boolean isHttps){
        if(hostJar==null||hostJar.isEmpty())return "";
        StringBuilder value=new StringBuilder();
        for(Map.Entry<String,CookieVal> item:hostJar.entrySet()){
            if(item.getValue().secure && !isHttps)continue;
            if(value.length()>0)value.append("; ");
            value.append(item.getKey()).append('=').append(item.getValue().value);
        }
        return value.toString();
    }

    public static Document html(String url) throws IOException {
        return Jsoup.parse(decodeHtml(get(url)),url);
    }
    public static byte[] post(String url, String formBody) throws IOException {
        Map<String,Map<String,CookieVal>> cookiesByHost=new HashMap<>();
        URL initialTarget=null;
        boolean sawHttps=false;
        boolean sendPost=true;
        for(int redirects=0;redirects<5;redirects++) {
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("已取消");
            URL target=new URL(url);
            verifyPublicTarget(target, sawHttps, true);
            boolean isHttps="https".equalsIgnoreCase(target.getProtocol());
            if(isHttps) sawHttps=true;
            if(initialTarget==null) initialTarget=target;
            if(sendPost && !sameOrigin(initialTarget, target)) throw new IOException("拒绝跨源重定向转发 POST 请求体");
            String hostKey=target.getHost().toLowerCase(Locale.ROOT);
            HttpURLConnection c=(HttpURLConnection)target.openConnection();
            c.setConnectTimeout(3000); c.setReadTimeout(6000); c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", USER_AGENT);
            c.setRequestProperty("Accept","application/json,text/html,*/*;q=0.5");
            c.setRequestProperty("Accept-Encoding","gzip, deflate");
            String cookieHeader=cookieHeader(cookiesByHost.get(hostKey), isHttps);
            if(!cookieHeader.isEmpty())c.setRequestProperty("Cookie",cookieHeader);
            if(sendPost) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type","application/x-www-form-urlencoded; charset=UTF-8");
            }
            trackConn(c);
            try {
                if(sendPost) {
                    try(OutputStream out=c.getOutputStream()){
                        out.write(formBody.getBytes(StandardCharsets.UTF_8));
                    }
                }
                rememberCookies(cookiesByHost,hostKey,c);
                int code=c.getResponseCode();
                if(isRedirectStatus(code)) {
                    String location=c.getHeaderField("Location"); if(location==null)throw new IOException("重定向缺少地址");
                    if(code==301 || code==302 || code==303) sendPost=false;
                    url=resolveRedirectUrl(target,location);continue;
                }
                if(code!=200)throw new HttpStatusFailure(code);
                return readBounded(c.getInputStream(), c.getContentLengthLong(), c.getHeaderField("Content-Encoding"));
            } finally { untrackConn(c); c.disconnect(); }
        } throw new IOException("重定向次数过多");
    }
    public static byte[] postJson(String url, String jsonBody) throws IOException {
        return postJson(url, jsonBody, java.util.Collections.<String,String>emptyMap());
    }

    /** JSON POST with explicit request headers for endpoints that require a browser origin. */
    public static byte[] postJson(String url, String jsonBody, Map<String,String> headers) throws IOException {
        Map<String,Map<String,CookieVal>> cookiesByHost=new HashMap<>();
        URL initialTarget=null;
        boolean sendPost=true;
        for(int redirects=0;redirects<5;redirects++) {
            if(Thread.currentThread().isInterrupted() || isScopeCancelled())throw new InterruptedIOException("已取消");
            URL target=new URL(url);
            verifyPublicTarget(target, true, false);
            if(initialTarget==null) initialTarget=target;
            boolean sameOrig=sameOrigin(initialTarget, target);
            if(sendPost && !sameOrig) throw new IOException("拒绝跨源重定向转发 POST 请求体");
            String hostKey=target.getHost().toLowerCase(Locale.ROOT);
            HttpURLConnection c=(HttpURLConnection)target.openConnection();
            c.setConnectTimeout(3000); c.setReadTimeout(6000); c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", USER_AGENT);
            c.setRequestProperty("Accept","application/json, */*;q=0.5");
            c.setRequestProperty("Accept-Encoding","gzip, deflate");
            String jarCookies=cookieHeader(cookiesByHost.get(hostKey), true);
            String callerCookie=null;
            if(sendPost) {
                c.setRequestMethod("POST"); c.setDoOutput(true);
                c.setRequestProperty("Content-Type","application/json; charset=UTF-8");
            }
            if (headers != null) for (Map.Entry<String,String> header : headers.entrySet()) {
                String hk = header.getKey(), hv = header.getValue();
                if (hk == null || hv == null) continue;
                if (!sameOrig && isSensitiveHeader(hk)) continue;
                if (hk.equalsIgnoreCase("Cookie")) callerCookie = hv;
                else c.setRequestProperty(hk, hv);
            }
            if (callerCookie != null && !callerCookie.isEmpty()) {
                c.setRequestProperty("Cookie", jarCookies.isEmpty() ? callerCookie : (callerCookie + "; " + jarCookies));
            } else if (!jarCookies.isEmpty()) {
                c.setRequestProperty("Cookie", jarCookies);
            }
            trackConn(c);
            try {
                if(sendPost) {
                    try(OutputStream out=c.getOutputStream()){ out.write(jsonBody.getBytes(StandardCharsets.UTF_8)); }
                }
                rememberCookies(cookiesByHost,hostKey,c);
                int code=c.getResponseCode();
                if(isRedirectStatus(code)) {
                    String location=c.getHeaderField("Location"); if(location==null)throw new IOException("重定向缺少地址");
                    if(code==301 || code==302 || code==303) sendPost=false;
                    url=resolveRedirectUrl(target,location);continue;
                }
                if(code!=200)throw new HttpStatusFailure(code);
                return readBounded(c.getInputStream(), c.getContentLengthLong(), c.getHeaderField("Content-Encoding"));
            } finally { untrackConn(c); c.disconnect(); }
        } throw new IOException("重定向次数过多");
    }    public static List<Result> parseXccl(String body, String origin) throws IOException {
        Document doc=Jsoup.parse(body,origin);
        LinkedHashMap<String,Result> rows=new LinkedHashMap<>();
        for(Element a:doc.select(".search-item .item-title a[href]")) {
            Matcher m=XCCL_HASH_PATTERN.matcher(a.attr("href")); if(!m.matches())continue;
            String title=a.hasAttr("title")?a.attr("title"):a.text();
            Result r=new Result(title,"magnet:?xt=urn:btih:"+m.group(1)+"&dn="+enc(title),a.absUrl("href"),"小草 / Bthub","索引哈希 · 未测做种状态");
            Result prev = rows.putIfAbsent(r.key, r);
            if (prev != null) prev.merge(r);
        }
        boolean empty=XCCL_EMPTY_PATTERN.matcher(doc.select(".search-statu").text()).find();
        if(rows.isEmpty() && !empty)
            throw new IOException("页面无可识别结果；可能是验证页或站点格式变更");
        return new ArrayList<>(rows.values());
    }
    public static final class Xccl implements Source {
        public interface Fetcher { byte[] get(String url) throws IOException; }
        private final List<String> origins;
        private final Fetcher fetcher;
        public Xccl(List<String> origins){this(null,origins);}
        public Xccl(Fetcher fetcher,List<String> origins){this.fetcher=fetcher;this.origins=new ArrayList<>(origins);}
        public String id(){return "xccl";} public String label(){return "小草 / Bthub";}
        public boolean enabledByDefault(){return false;}
        public List<Result> search(String query,int page)throws Exception {
            requirePage(page);
            List<String> errors=new ArrayList<>();
            for(String origin:origins) {
                try {String url=origin+"/search/kw-"+enc(query)+"-"+page+".html";
                    return parseXccl(decodeHtml(fetcher==null?get(url):fetcher.get(url)),origin);
                } catch(IOException e){
                    if(Thread.currentThread().isInterrupted())throw e;
                    errors.add(URI.create(origin).getHost()+": "+describeFailure(e));
                }
            }throw new IOException(SearchCore.join("; ",errors));
        }
    }
    public static final class MagnetPage implements Source {
        private final String key,name,template;
        public MagnetPage(String key,String name,String template) {
            if(template==null||!template.startsWith("https://")||!template.contains("{q}"))
                throw new IllegalArgumentException("地址须以 https:// 开头并包含 {q}");
            int schemeEnd = 8;
            int slash = template.indexOf('/', schemeEnd);
            int qm = template.indexOf('?', schemeEnd);
            int authEnd = (slash >= 0 && qm >= 0) ? Math.min(slash, qm)
                : (slash >= 0 ? slash : (qm >= 0 ? qm : template.length()));
            String rawAuthority = template.substring(schemeEnd, authEnd);
            if (rawAuthority.isEmpty() || rawAuthority.contains("{q}") || rawAuthority.contains("{page}") || rawAuthority.indexOf('@') >= 0) {
                throw new IllegalArgumentException("自定义源域名无效或不允许包含占位符");
            }
            String probe = template.replace("{q}", "test").replace("{page}", "1");
            if (!canFetchUrl(probe)) {
                throw new IllegalArgumentException("自定义源地址无效或指向受限内网主机");
            }
            this.key=key;this.name=name;this.template=template;
        }
        public String id(){return key;}public String label(){return name;}
        public boolean supportsPagination(){return template.contains("{page}");}
        public List<Result> search(String query,int page)throws Exception {
            requirePage(page);
            if(page>1&&!template.contains("{page}"))return Collections.emptyList();
            String url=template.replace("{q}",enc(query)).replace("{page}",Integer.toString(page));
            return parseMagnetPage(decodeHtml(get(url)),url,name,key.equals("bitsearch"));
        }
    }
    public static List<Result> parseMagnetPage(String body,String url,String name,boolean bitsearch)throws IOException {
            Document doc=Jsoup.parse(body,url);LinkedHashMap<String,Result> out=new LinkedHashMap<>();
            for(Element a:doc.select("a[href]")) {
              String href = a.attr("href").trim();
              if (href.length() < 12 || !href.regionMatches(true, 0, "magnet:?", 0, 8)) continue;
              try {
                String title=a.text();Element parent=a.parent();
                for(int i=0;i<3 && parent!=null;i++,parent=parent.parent()) {
                    Element named=parent.selectFirst(".torrent_name, .name, .title, h3, h4, a[title]");
                    if(named!=null){title=named.hasAttr("title")?named.attr("title"):named.text();break;}
                }
                for(String part:href.substring(8).split("&")) {
                    if(part.regionMatches(true, 0, "dn=", 0, 3)) {
                        String dn = decode(part.substring(3)).replace("[Bitsearch.to] ","").trim();
                        if(!dn.isEmpty()) title = dn;
                    }
                }
                Result r=new Result(title,href,url,name,"页面磁链 · 未测做种状态");
                if(bitsearch){
                    Element card=a.closest(".torrent-result-card");
                    if(card!=null){
                        Element size = card.selectFirst(".torrent-result-meta i.fa-download + span");
                        Element date = card.selectFirst(".torrent-result-meta i.fa-calendar + span");
                        r.sizeBytes = parseSize(size == null ? null : size.text());
                        r.dateMs = parseDateSlash(date == null ? null : date.text());
                        for(Element span:card.select("span")){
                            if(span.text().trim().equals("seeders")){
                                Element prev=span.previousElementSibling();
                                if(prev!=null){int sd=parseInt(prev.text());if(sd>=0)r.seeders=sd;}
                                break;
                            }
                        }
                    }
                }
                Result previous=out.get(r.key);if(previous==null)out.put(r.key,r);else previous.merge(r);
              }catch(IllegalArgumentException ignored){}
            }
            boolean empty = bitsearch
                ? (!doc.select(".torrent-results").isEmpty() && BITSEARCH_EMPTY_PATTERN.matcher(doc.text()).find())
                : isLikelyValidEmptyMagnetHtml(body, doc);
            if(out.isEmpty()&&!empty)throw new IOException("未取得可识别磁链；验证页、格式变更或未知空页");
            return new ArrayList<>(out.values());
    }
    private static final Pattern GENERIC_EMPTY_MARKERS = Pattern.compile(
        "(?iu)(no\\s+(?:torrents?|results?|items?|matches)\\s+found|0\\s+results?|nothing\\s+found"
        + "|未找到|没有找到|暂无结果|没有相关|搜尋不到|検索結果.*0\\s*件|검색\\s*결과가\\s*없습니다"
        + "|ничего\\s+не\\s+найдено|aucun\\s+r[ée]sultat|sin\\s+resultados|nenhum\\s+resultado)");
    private static boolean isLikelyValidEmptyMagnetHtml(String html, Document doc) {
        if (html == null || html.length() < 120 || SolverBridge.isChallenge(html)) return false;
        String text = doc.text();
        String low = text.toLowerCase(Locale.ROOT);
        if (low.contains("please verify") || low.contains("captcha") || low.contains("access denied")
                || low.contains("403 forbidden") || low.contains("502 bad gateway")
                || text.contains("没有权限") || text.contains("请验证") || text.contains("安全验证")) {
            return false;
        }
        if (GENERIC_EMPTY_MARKERS.matcher(text).find()) return true;
        return !doc.select("form input[name], input[type=search]").isEmpty()
            && !doc.select("table, .search-results, .results, #results, .torrent-list, main").isEmpty();
    }
    public static final class Nyaa implements Source {
        interface Fetcher { byte[] get(String url) throws java.io.IOException; }
        private final Fetcher fetcher;
        public Nyaa(){this(SearchCore::get);}
        public Nyaa(Fetcher fetcher){this.fetcher=fetcher;}
        public String id(){return "nyaa";}public String label(){return "Nyaa RSS";}
        public boolean supportsPagination(){return false;}
        public List<Result> search(String query,int page)throws Exception {
            requirePage(page);
            if(page>1)return Collections.emptyList(); // RSS exposes a current window, not numbered pages.
            String url="https://nyaa.si/?page=rss&q="+enc(query);
            return parseNyaa(new String(fetcher.get(url),StandardCharsets.UTF_8));
        }
    }
    public static List<Result> parseNyaa(String body)throws IOException { return parseNyaa(body,"Nyaa RSS"); }
    public static List<Result> parseNyaa(String body,String label)throws IOException {
        Document doc=Jsoup.parse(body,"",org.jsoup.parser.Parser.xmlParser());
        if(doc.getElementsByTag("rss").isEmpty()||doc.getElementsByTag("channel").isEmpty())throw new IOException("RSS 格式不可识别");
        List<Result> rows=new ArrayList<>();
        for(Element item:doc.getElementsByTag("item")) {
            String h=item.getElementsByTag("nyaa:infoHash").text(), title=item.getElementsByTag("title").text();
            try{
                Result r=new Result(title,"magnet:?xt=urn:btih:"+h+"&dn="+enc(title),item.getElementsByTag("guid").text(),label,
                    item.getElementsByTag("nyaa:size").text()+" · 站点报告做种 "+item.getElementsByTag("nyaa:seeders").text()+"（非本机实测）");
                r.sizeBytes=parseSize(item.getElementsByTag("nyaa:size").text());
                r.seeders=parseInt(item.getElementsByTag("nyaa:seeders").text());
                r.dateMs=parseDateRFC822(item.getElementsByTag("pubDate").text());
                rows.add(r);
            }catch(IllegalArgumentException ignored){}
        }
        if(rows.isEmpty()&&!doc.getElementsByTag("item").isEmpty())throw new IOException("RSS 条目缺少受支持的 infoHash");
        return rows;
    }
    static void requirePage(int page){if(page<1)throw new IllegalArgumentException("页码必须大于零");}
    /** Strict bounded bencode reader; hash exactly the original encoded info dictionary. */
    public static Result torrent(byte[] bytes,String source)throws Exception {
        Bencode parser=new Bencode(bytes);Object root=parser.read(0);if(parser.pos!=bytes.length||!(root instanceof Map))throw new IOException("种子格式无效");
        Map<?,?> rootMap=(Map<?,?>)root;Object infoObj=rootMap.get("info");
        if(!(infoObj instanceof Map)||parser.infoStart<0)throw new IOException("缺少 info 字典");
        Map<?,?> info=(Map<?,?>)infoObj;
        if(!(info.get("name") instanceof byte[])||!(info.get("piece length") instanceof Long)||(Long)info.get("piece length")<=0)
            throw new IOException("种子缺少有效的 name / piece length");
        boolean v1=info.get("pieces") instanceof byte[],v2=Long.valueOf(2).equals(info.get("meta version"));
        long torrentSize=-1;
        if(v1) {
            if(((byte[])info.get("pieces")).length%20!=0)throw new IOException("pieces 长度无效");
            if(info.get("length") instanceof Long) {
                if((Long)info.get("length")<0)throw new IOException("文件长度无效");
                torrentSize=(Long)info.get("length");
            } else {
                if(!(info.get("files") instanceof List)||((List<?>)info.get("files")).isEmpty())
                    throw new IOException("种子缺少文件长度或文件列表");
                long total=0;
                for(Object value:(List<?>)info.get("files")) {
                    if(!(value instanceof Map)||!(((Map<?,?>)value).get("length") instanceof Long))
                        throw new IOException("种子文件长度无效");
                    Map<?,?> fm=(Map<?,?>)value;
                    long length=(Long)fm.get("length");
                    if(length<0||total>Long.MAX_VALUE-length)throw new IOException("种子总长度无效");
                    String fp=extractTorrentPath(fm);
                    if(!isTorrentPaddingFile(fm, fp)) total+=length;
                }
                torrentSize=total;
            }
        }
        if(v2&&!(info.get("file tree") instanceof Map))throw new IOException("v2 种子缺少 file tree");
        byte[] encoded=Arrays.copyOfRange(bytes,parser.infoStart,parser.infoEnd);
        String title=string(info.containsKey("name.utf-8")?info.get("name.utf-8"):info.get("name"));
        StringBuilder magnet=new StringBuilder("magnet:?");
        if(v1)magnet.append("xt=urn:btih:").append(hex(MessageDigest.getInstance("SHA-1").digest(encoded))).append('&');
        if(v2)magnet.append("xt=urn:btmh:1220").append(hex(MessageDigest.getInstance("SHA-256").digest(encoded))).append('&');
        if(magnet.length()==8)throw new IOException("缺少 v1 pieces / v2 meta version");
        magnet.append("dn=").append(enc(title));
        Set<String> seenTorrentTrackers=new HashSet<>();
        Object announce=rootMap.get("announce");
        if(announce instanceof byte[]) appendTorrentTracker(magnet, seenTorrentTrackers, string(announce));
        Object tiers=rootMap.get("announce-list");
        if(tiers instanceof List)for(Object tier:(List<?>)tiers)if(tier instanceof List)for(Object tr:(List<?>)tier)if(tr instanceof byte[])
            appendTorrentTracker(magnet, seenTorrentTrackers, string(tr));
        Object urlList = rootMap.get("url-list");
        int wsCount = 0;
        if (urlList instanceof byte[]) {
            String ws = string(urlList).trim();
            if (ws.startsWith("https://") && canFetchUrl(ws) && magnet.length() + ws.length() + 16 <= 28000) {
                magnet.append("&ws=").append(enc(ws));
            }
        } else if (urlList instanceof List) {
            for (Object item : (List<?>) urlList) {
                if (!(item instanceof byte[]) || wsCount >= 8) continue;
                String ws = string(item).trim();
                if (ws.startsWith("https://") && canFetchUrl(ws) && magnet.length() + ws.length() + 16 <= 28000) {
                    magnet.append("&ws=").append(enc(ws));
                    wsCount++;
                }
            }
        }
        Result result=new Result(title,magnet.toString(),"",source,"种子元数据已读取 · 不代表文件可下载");
        result.sizeBytes=torrentSize;
        Object created=rootMap.get("creation date");
        if (created instanceof Long) {
            long sec = (Long) created;
            if (sec > 0L && sec <= Long.MAX_VALUE / 1000L) result.dateMs = sec * 1000L;
        }
        boolean addedFiles = false;
        if (info.get("files") instanceof List) {
            for (Object value : (List<?>) info.get("files")) {
                if (value instanceof Map) {
                    Map<?, ?> fm = (Map<?, ?>) value;
                    String path = extractTorrentPath(fm);
                    if (path != null && !path.isEmpty() && !isTorrentPaddingFile(fm, path)) {
                        addedFiles = true;
                        long fl = fm.get("length") instanceof Long ? (Long) fm.get("length") : -1L;
                        if (result.sourceFileNames.size() < 2000) result.addFileName(path, fl);
                    }
                }
            }
        }
        if (v2 && info.get("file tree") instanceof Map) {
            long[] v2Size = {0L};
            collectV2FileTree((Map<?, ?>) info.get("file tree"), "", result, v2Size, 0);
            if (!result.sourceFileNames.isEmpty()) addedFiles = true;
            if (result.sizeBytes < 0 && v2Size[0] > 0) result.sizeBytes = v2Size[0];
        }
        if (!addedFiles) result.addFileName(title, torrentSize);
        if(Long.valueOf(1).equals(info.get("private"))){result.privateTorrent=true;result.note="私有种子：请用原 .torrent 文件；磁链可能无法加入";}
        return result;
    }
    private static boolean isTorrentPaddingFile(Map<?, ?> entry, String path) {
        if (entry != null) {
            Object attr = entry.get("attr");
            if (attr instanceof byte[]) {
                String a = new String((byte[]) attr, StandardCharsets.US_ASCII);
                if (a.indexOf('p') >= 0 || a.indexOf('P') >= 0) return true;
            }
        }
        if (path == null || path.isEmpty()) return false;
        return path.equals(".pad") || path.startsWith(".pad/") || path.contains("/.pad/") || path.startsWith("_____padding_file_");
    }
    private static void appendTorrentTracker(StringBuilder magnet, Set<String> seen, String rawTracker) {
        if (rawTracker == null || seen.size() >= 64) return;
        String tr = rawTracker.trim();
        if (tr.isEmpty()) return;
        String encoded = "&tr=" + enc(tr);
        if (magnet.length() + encoded.length() > 28000) return;
        if (seen.add(normalizedTrackerKey(tr))) {
            magnet.append(encoded);
        }
    }
    /** BEP-3 stores multi-file paths as a bencoded list of path segments; also tolerate a single byte[]. */
    private static String extractTorrentPath(Map<?, ?> entry) {
        Object raw = entry.get("path.utf-8");
        if (raw == null) raw = entry.get("path");
        if (raw instanceof byte[]) {
            String full = string(raw).replace('\\', '/');
            StringBuilder clean = new StringBuilder();
            for (String s : full.split("/")) {
                String seg = s.trim();
                if (seg.isEmpty() || seg.equals(".") || seg.equals("..")) continue;
                if (clean.length() > 0) clean.append('/');
                clean.append(seg);
            }
            return clean.toString();
        }
        if (raw instanceof List) {
            StringBuilder path = new StringBuilder();
            for (Object part : (List<?>) raw) {
                if (!(part instanceof byte[])) continue;
                String seg = new String((byte[]) part, StandardCharsets.UTF_8).replace('/', '_').replace('\\', '_').trim();
                if (seg.isEmpty() || seg.equals(".") || seg.equals("..")) continue;
                if (path.length() > 0) path.append('/');
                path.append(seg);
            }
            return path.toString();
        }
        return null;
    }
    /** BEP-52 v2 file tree: nested maps ending at key "" with {"length": Long}. */
    private static void collectV2FileTree(Map<?, ?> tree, String prefix, Result result, long[] totalSize, int depth) {
        if (depth > 32) return;
        for (Map.Entry<?, ?> entry : tree.entrySet()) {
            String rawKey = entry.getKey() instanceof String ? (String) entry.getKey() : String.valueOf(entry.getKey());
            Object val = entry.getValue();
            if (!(val instanceof Map)) continue;
            Map<?, ?> sub = (Map<?, ?>) val;
            if (rawKey.isEmpty()) {
                if (isTorrentPaddingFile(sub, prefix)) continue;
                Object len = sub.get("length");
                long fl = -1L;
                if (len instanceof Long && (Long) len >= 0) {
                    fl = (Long) len;
                    totalSize[0] = (totalSize[0] > Long.MAX_VALUE - fl) ? Long.MAX_VALUE : (totalSize[0] + fl);
                }
                if (!prefix.isEmpty() && result.sourceFileNames.size() < 2000) result.addFileName(prefix, fl);
            } else {
                String seg = new String(rawKey.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8)
                    .replace('/', '_').replace('\\', '_').trim();
                if (seg.isEmpty() || seg.equals(".") || seg.equals("..")) continue;
                String next = prefix.isEmpty() ? seg : prefix + "/" + seg;
                collectV2FileTree(sub, next, result, totalSize, depth + 1);
            }
        }
    }
    private static String string(Object o){return o instanceof byte[]?new String((byte[])o,StandardCharsets.UTF_8):"未命名种子";}
    static final class Bencode {
        final byte[] data;int pos,infoStart=-1,infoEnd=-1,items=0;
        Bencode(byte[] data)throws IOException {if(data==null||data.length==0)throw new IOException("种子内容为空");if(data.length>MAX_BYTES)throw new IOException("种子超过 4 MiB");this.data=data;}
        Object read(int depth)throws IOException {
            if(depth>48||pos>=data.length||++items>80000)throw new IOException("无效或过于复杂的 bencode");
            int type=data[pos];
            if(type=='i') {
                int start=++pos;while(pos<data.length&&data[pos]!='e')pos++;
                if(pos==data.length)throw new IOException("整数被截断");
                String n=new String(data,start,pos++-start,StandardCharsets.US_ASCII);
                if(!CANONICAL_INT.matcher(n).matches())throw new IOException("非规范整数");
                try{return Long.valueOf(n);}catch(NumberFormatException e){throw new IOException("整数溢出");}
            }
            if(type=='l') {
                pos++;List<Object> list=new ArrayList<>();
                while(pos<data.length&&data[pos]!='e') list.add(read(depth+1));
                if(pos>=data.length)throw new IOException("列表或字典被截断");pos++;return list;
            }
            if(type=='d') {
                pos++;Map<String,Object> map=new LinkedHashMap<>();
                while(pos<data.length&&data[pos]!='e') {
                    Object key=read(depth+1);if(!(key instanceof byte[]))throw new IOException("字典 key 非字符串");
                    String name=new String((byte[])key,StandardCharsets.ISO_8859_1);
                    if(map.containsKey(name))throw new IOException("字典存在重复 key");
                    int begin=pos;Object value=read(depth+1);map.put(name,value);
                    if(depth==0&&name.equals("info")){infoStart=begin;infoEnd=pos;}
                }
                if(pos>=data.length)throw new IOException("列表或字典被截断");pos++;return map;
            }
            int begin=pos;while(pos<data.length&&data[pos]>='0'&&data[pos]<='9')pos++;
            if(pos==begin||pos>=data.length||data[pos]!=':'||pos-begin>8)throw new IOException("无效字符串长度");
            String digits=new String(data,begin,pos-begin,StandardCharsets.US_ASCII);
            if(digits.length()>1&&digits.startsWith("0"))throw new IOException("非规范字符串长度");
            int size=Integer.parseInt(digits);pos++;
            if(size>data.length-pos)throw new IOException("字符串被截断");byte[] out=Arrays.copyOfRange(data,pos,pos+size);pos+=size;return out;
        }
    }
}





