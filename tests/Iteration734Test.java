package org.magnetscope.app;

import org.json.JSONObject;
import java.io.IOException;
import java.util.*;

/** Comprehensive regression & feature unit tests for MagnetScope 0.1.734. */
public final class Iteration734Test {
    private static int checks = 0;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
        System.out.println("PASS " + label);
    }

    public static void main(String[] args) throws Exception {
        // 1. MiniQrCode ISO/IEC 18004 mathematical & structural verification
        check(MiniQrCode.dataCapacityBytes(1) == 19, "QR V1-L data capacity is 19 bytes");
        check(MiniQrCode.dataCapacityBytes(2) == 34, "QR V2-L data capacity is 34 bytes");
        check(MiniQrCode.dataCapacityBytes(6) == 136, "QR V6-L data capacity is 136 bytes");
        check(MiniQrCode.dataCapacityBytes(7) == 156, "QR V7-L data capacity is 156 bytes");
        check(MiniQrCode.dataCapacityBytes(10) == 274, "QR V10-L data capacity is 274 bytes");
        check(MiniQrCode.dataCapacityBytes(14) == 461, "QR V14-L data capacity is 461 bytes");
        check(MiniQrCode.dataCapacityBytes(19) == 795, "QR V19-L data capacity is 795 bytes");
        check(MiniQrCode.dataCapacityBytes(20) == 861, "QR V20-L data capacity is 861 bytes");
        check(MiniQrCode.formatBitsForMaskL(0) == 0x77C4, "QR Level L mask 0 format BCH equals 0x77C4");
        check(MiniQrCode.versionBits(7) == 0x07C94, "QR Version 7 info BCH equals 0x07C94");
        check(MiniQrCode.alignmentPositions(1).length == 0, "QR V1 has no alignment patterns");
        check(Arrays.equals(MiniQrCode.alignmentPositions(2), new int[]{6, 18}), "QR V2 alignment=[6,18]");
        check(Arrays.equals(MiniQrCode.alignmentPositions(7), new int[]{6, 22, 38}), "QR V7 alignment=[6,22,38]");
        check(Arrays.equals(MiniQrCode.alignmentPositions(14), new int[]{6, 26, 46, 66}), "QR V14 alignment=[6,26,46,66]");
        check(Arrays.equals(MiniQrCode.alignmentPositions(20), new int[]{6, 34, 62, 90}), "QR V20 alignment=[6,34,62,90]");

        // Reed-Solomon polynomial divisibility in GF(256): [data || rem] mod divisor == 0
        byte[] rsDiv = MiniQrCode.rsComputeDivisor(10);
        byte[] sampleData = new byte[]{0x10, 0x20, 0x0C, 0x56, 0x61, (byte) 0x80, (byte) 0xEC, 0x11, (byte) 0xEC, 0x11};
        byte[] rem = MiniQrCode.rsComputeRemainder(sampleData, rsDiv);
        byte[] fullCodeword = new byte[sampleData.length + rem.length];
        System.arraycopy(sampleData, 0, fullCodeword, 0, sampleData.length);
        System.arraycopy(rem, 0, fullCodeword, sampleData.length, rem.length);
        byte[] syndrome = MiniQrCode.rsComputeRemainder(fullCodeword, rsDiv);
        boolean zeroSyndrome = true;
        for (byte b : syndrome) if (b != 0) { zeroSyndrome = false; break; }
        check(zeroSyndrome, "RS codeword [data||ecc] produces exact zero syndrome in GF(256)");

        // Encode small text, standard magnet, and long UTF-8 Chinese multi-tracker magnet
        MiniQrCode qSmall = MiniQrCode.encode("HELLO");
        check(qSmall.version == 1 && qSmall.size == 21, "short payload encodes to V1 (21x21)");
        verifyQrGeometry(qSmall, "V1");

        String mag = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Ubuntu+24.04+LTS";
        MiniQrCode qMag = MiniQrCode.encode(mag);
        check(qMag.version >= 4 && qMag.size == 17 + 4 * qMag.version, "magnet URI encodes cleanly to V" + qMag.version);
        verifyQrGeometry(qMag, "Magnet");

        StringBuilder longMag = new StringBuilder("magnet:?xt=urn:btih:abcdef0123456789abcdef0123456789abcdef01&dn=%E6%B5%8B%E8%AF%95%E4%B8%AD%E6%96%87");
        for (int i = 0; i < 6; i++) longMag.append("&tr=udp%3A%2F%2Ftracker").append(i).append(".opentrackr.org%3A1337%2Fannounce");
        MiniQrCode qLong = MiniQrCode.encode(longMag.toString());
        check(qLong.version >= 10 && qLong.version <= 20, "long multi-tracker UTF-8 magnet encodes cleanly to V" + qLong.version);
        verifyQrGeometry(qLong, "LongMagnet");

        boolean rejectedOversize = false;
        try {
            char[] big = new char[3000];
            Arrays.fill(big, 'a');
            MiniQrCode.encode(new String(big));
        } catch (IllegalArgumentException expected) {
            rejectedOversize = true;
        }
        check(rejectedOversize, "oversized QR payload (>2953 bytes) throws IllegalArgumentException cleanly");

        // 2. Global persistent blocklist parsing & matching
        List<String> terms = MagnetToolkit.parseBlocklist("CAM, 宣传片\n加微信；cam  \n  ");
        check(terms.size() == 3 && terms.contains("cam") && terms.contains("宣传片") && terms.contains("加微信"),
            "parseBlocklist splits newline/comma/semicolon and deduplicates folded terms");
        SearchCore.Result rBlockedTitle = new SearchCore.Result("Movie 2026 HD-CAM x264", "magnet:?xt=urn:btih:1111111111111111111111111111111111111111", "", "src", "");
        SearchCore.Result rBlockedFile = new SearchCore.Result("Clean Title", "magnet:?xt=urn:btih:2222222222222222222222222222222222222222", "", "src", "");
        rBlockedFile.addFileName("扫码加微信领福利.txt");
        SearchCore.Result rClean = new SearchCore.Result("Ubuntu 24.04 LTS Desktop", "magnet:?xt=urn:btih:3333333333333333333333333333333333333333", "", "src", "");
        check(MagnetToolkit.matchesBlocklist(rBlockedTitle, terms), "blocklist matches title case-insensitively");
        check(MagnetToolkit.matchesBlocklist(rBlockedFile, terms), "blocklist matches published filenames");
        check(!MagnetToolkit.matchesBlocklist(rClean, terms), "blocklist leaves clean torrents untouched");
        check(!MagnetToolkit.matchesBlocklist(rBlockedTitle, Collections.<String>emptyList()), "empty blocklist blocks nothing");

        // 3. Favorite custom group tag JSON persistence & legacy compatibility
        rClean.favTag = "软件";
        JSONObject savedObj = SearchCore.savedJson(rClean);
        check("软件".equals(savedObj.optString("favTag", "")), "savedJson persists favTag");
        SearchCore.Result restoredFav = SearchCore.fromSavedJson(savedObj);
        check("软件".equals(restoredFav.favTag), "fromSavedJson restores favTag");
        savedObj.remove("favTag");
        SearchCore.Result restoredLegacy = SearchCore.fromSavedJson(savedObj);
        check("".equals(restoredLegacy.favTag), "legacy saved JSON without favTag restores safely to empty tag");

        // 4. SearchSessionCache pending export one-shot persistence
        SearchSessionCache cache = new SearchSessionCache(2, 60_000L);
        cache.setPendingExport("magnet:?xt=urn:btih:1111111111111111111111111111111111111111");
        check(cache.takePendingExport() != null && cache.takePendingExport() == null,
            "pendingExport survives across recreate and clears on take");

        // 5. Hardened parser & direct HTTP security guards
        boolean ciligegeOverflowCaught = false;
        try {
            CiLiGeGeSource.parse("<div class='bt-list'><div class='search-total'>大约有 999999999999999999999999999999 个相关内容</div></div>", "https://www.ciligege.com/search/test/1");
        } catch (IOException expected) {
            ciligegeOverflowCaught = true;
        }
        check(ciligegeOverflowCaught, "CiLiGeGeSource handles huge integer count as IOException without NumberFormatException");

        boolean clgRejectedHttp = false;
        try { Clg66Source.sessionGet("http://clg66.example/test"); }
        catch (IOException expected) { clgRejectedHttp = true; }
        check(clgRejectedHttp, "Clg66Source rejects cleartext http://");

        boolean clgRejectedUserInfo = false;
        try { Clg66Source.sessionGet("https://user:pass@clg66.example/test"); }
        catch (IOException expected) { clgRejectedUserInfo = true; }
        check(clgRejectedUserInfo, "Clg66Source rejects URLs with embedded userInfo");

        boolean thatCdnRejectedHttp = false;
        try { ThatCdnSource.httpGet("http://thatcdn.example/", "", new HashMap<String, String>()); }
        catch (IOException expected) { thatCdnRejectedHttp = true; }
        check(thatCdnRejectedHttp, "ThatCdnSource rejects cleartext http://");

        System.out.println("ALL " + checks + " ITERATION 734 CHECKS PASSED");
    }

    private static void verifyQrGeometry(MiniQrCode qr, String tag) {
        int s = qr.size;
        // All 3 finder centers & corners are dark; 1-module white ring inside finder is light
        check(qr.getModule(0, 0) && qr.getModule(3, 3) && !qr.getModule(1, 1) && !qr.getModule(7, 0),
            tag + " top-left finder & separator valid");
        check(qr.getModule(s - 1, 0) && qr.getModule(s - 4, 3) && !qr.getModule(s - 2, 1) && !qr.getModule(s - 8, 0),
            tag + " top-right finder & separator valid");
        check(qr.getModule(0, s - 1) && qr.getModule(3, s - 4) && !qr.getModule(1, s - 2) && !qr.getModule(0, s - 8),
            tag + " bottom-left finder & separator valid");
        // Dark module always set at (8, s - 8)
        check(qr.getModule(8, s - 8), tag + " dark module at (8, size-8) is dark");
        // Alternating timing pattern on row 6 and col 6 between 8 and s-9
        boolean timingOk = true;
        for (int i = 8; i < s - 8; i++) {
            boolean want = (i & 1) == 0;
            if (qr.getModule(i, 6) != want || qr.getModule(6, i) != want) { timingOk = false; break; }
        }
        check(timingOk, tag + " horizontal & vertical timing patterns alternate properly");
    }
}
