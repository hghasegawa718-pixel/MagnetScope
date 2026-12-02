package org.magnetscope.app;

/** Base64 codec that works on Android 7.0, where java.util.Base64 is unavailable. */
public final class B64 {
    private static final char[] STD = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
    private static final char[] URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();
    private B64() {}

    public static String encode(byte[] data, boolean urlSafe, boolean pad) {
        char[] alphabet = urlSafe ? URL : STD;
        StringBuilder out = new StringBuilder(((data.length + 2) / 3) * 4);
        for (int i = 0; i < data.length; i += 3) {
            int chunk = (data[i] & 0xff) << 16;
            if (i + 1 < data.length) chunk |= (data[i + 1] & 0xff) << 8;
            if (i + 2 < data.length) chunk |= data[i + 2] & 0xff;
            out.append(alphabet[(chunk >>> 18) & 63]);
            out.append(alphabet[(chunk >>> 12) & 63]);
            if (pad) out.append(i + 1 < data.length ? alphabet[(chunk >>> 6) & 63] : '=');
            else if (i + 1 < data.length) out.append(alphabet[(chunk >>> 6) & 63]);
            if (pad) out.append(i + 2 < data.length ? alphabet[chunk & 63] : '=');
            else if (i + 2 < data.length) out.append(alphabet[chunk & 63]);
        }
        return out.toString();
    }

    public static String urlEncodeNoPad(byte[] data) { return encode(data, true, false); }
    public static String standardEncode(byte[] data) { return encode(data, false, true); }

    private static final int[] DECODE_TABLE = buildDecodeTable();
    private static int[] buildDecodeTable() {
        int[] t = new int[128];
        java.util.Arrays.fill(t, -1);
        for (int i = 0; i < STD.length; i++) {
            t[STD[i]] = i;
            t[URL[i]] = i;
        }
        return t;
    }

    public static byte[] decode(String text) {
        if (text == null) throw new IllegalArgumentException("Base64 input is null");
        int bits = 0, count = 0, dataChars = 0, padCount = 0;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(Math.max(16, (text.length() * 3) / 4));
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r' || c == ' ' || c == '\t') continue;
            if (c == '=') {
                padCount++;
                if (padCount > 2) throw new IllegalArgumentException("Too much Base64 padding");
                continue;
            }
            if (padCount > 0) throw new IllegalArgumentException("Unexpected Base64 data after padding");
            int value = c < 128 ? DECODE_TABLE[c] : -1;
            if (value < 0) throw new IllegalArgumentException("Invalid Base64 character: " + c);
            dataChars++;
            bits = (bits << 6) | value;
            count += 6;
            if (count >= 8) {
                count -= 8;
                out.write((bits >>> count) & 0xff);
            }
        }
        if ((dataChars & 3) == 1) throw new IllegalArgumentException("Truncated Base64 quantum");
        return out.toByteArray();
    }
}
