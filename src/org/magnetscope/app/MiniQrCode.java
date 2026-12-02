package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Self-contained pure-Java ISO/IEC 18004 Byte-mode QR Code encoder (ECC Level L, Versions 1..40).
 * Supports payloads up to 2,953 ASCII bytes or 2,952 UTF-8 ECI bytes with zero external dependencies.
 */
public final class MiniQrCode {
    private static final int MAX_VERSION = 40;
    // ISO/IEC 18004 Table 9, Error Correction Level L (index = version 1..40)
    private static final int[] ECC_PER_BLOCK_L = {
        0,
        7, 10, 15, 20, 26, 18, 20, 24, 30, 18, 20, 24, 26, 30, 22, 24, 28, 30, 28, 28,
        28, 28, 30, 30, 26, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30
    };
    private static final int[] NUM_BLOCKS_L = {
        0,
        1, 1, 1, 1, 1, 2, 2, 2, 2, 4, 4, 4, 4, 4, 6, 6, 6, 6, 7, 8,
        8, 9, 9, 10, 12, 12, 12, 13, 14, 15, 16, 17, 18, 19, 19, 20, 21, 22, 24, 25
    };

    public final int version;
    public final int size;
    public final int mask;
    public final boolean[][] modules;

    private MiniQrCode(int version, int size, int mask, boolean[][] modules) {
        this.version = version;
        this.size = size;
        this.mask = mask;
        this.modules = modules;
    }

    /** Encode UTF-8 text (e.g. a magnet URI) into a standard scannable QR Code matrix (ECC Level L). */
    public static MiniQrCode encode(String text) {
        if (text == null) text = "";
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        int ver = chooseVersion(payload);
        if (ver < 0) throw new IllegalArgumentException("文本过长，超出 QR 码最大容量（ASCII 2953 字节 / UTF-8 2952 字节）");

        int dataCapBytes = dataCapacityBytes(ver);
        byte[] dataCodewords = buildDataCodewords(payload, ver, dataCapBytes);
        byte[] allCodewords = addEccAndInterleave(dataCodewords, ver);

        int dim = 17 + 4 * ver;
        boolean[][] isFunc = new boolean[dim][dim];
        boolean[][] base = new boolean[dim][dim];
        drawFunctionPatterns(ver, dim, base, isFunc);
        drawCodewords(dim, allCodewords, base, isFunc);

        int bestMask = 0;
        int bestPenalty = Integer.MAX_VALUE;
        boolean[][] bestGrid = null;
        for (int m = 0; m < 8; m++) {
            boolean[][] cand = copyGrid(base);
            applyMask(dim, m, cand, isFunc);
            drawFormatBits(dim, m, cand);
            int pen = penaltyScore(dim, cand);
            if (pen < bestPenalty) {
                bestPenalty = pen;
                bestMask = m;
                bestGrid = cand;
            }
        }
        return new MiniQrCode(ver, dim, bestMask, bestGrid);
    }

    public boolean getModule(int x, int y) {
        return x >= 0 && x < size && y >= 0 && y < size && modules[y][x];
    }

    static int rawCodewords(int ver) {
        int dim = 17 + 4 * ver;
        int rawBits = dim * dim - 192 - 2 * (dim - 16) - 31;
        if (ver >= 7) rawBits -= 36;
        if (ver >= 2) {
            int numAlign = ver / 7 + 2;
            rawBits -= (numAlign * numAlign - 3) * 25;
            rawBits += (numAlign - 2) * 10;
        }
        return rawBits / 8;
    }

    static int dataCapacityBytes(int ver) {
        return rawCodewords(ver) - ECC_PER_BLOCK_L[ver] * NUM_BLOCKS_L[ver];
    }

    private static boolean hasNonAscii(byte[] payload) {
        for (byte b : payload) if (b < 0) return true;
        return false;
    }

    private static int chooseVersion(byte[] payload) {
        int byteLen = payload.length;
        int eciBits = hasNonAscii(payload) ? 12 : 0;
        for (int v = 1; v <= MAX_VERSION; v++) {
            int headerBits = eciBits + 4 + (v <= 9 ? 8 : 16);
            int capBits = dataCapacityBytes(v) * 8;
            if (headerBits + byteLen * 8 <= capBits) return v;
        }
        return -1;
    }

    private static byte[] buildDataCodewords(byte[] payload, int ver, int dataCapBytes) {
        int capBits = dataCapBytes * 8;
        byte[] out = new byte[dataCapBytes];
        int[] bitPos = {0};
        if (hasNonAscii(payload)) {
            appendBits(out, bitPos, 0b0111, 4); // ECI mode indicator
            appendBits(out, bitPos, 26, 8);     // UTF-8 ECI assignment number (ISO/IEC 18004)
        }
        appendBits(out, bitPos, 0b0100, 4); // Byte mode indicator
        appendBits(out, bitPos, payload.length, ver <= 9 ? 8 : 16);
        for (byte b : payload) appendBits(out, bitPos, b & 0xFF, 8);
        int term = Math.min(4, capBits - bitPos[0]);
        appendBits(out, bitPos, 0, term);
        int padBits = (8 - (bitPos[0] & 7)) & 7;
        appendBits(out, bitPos, 0, padBits);
        int padByte = 0xEC;
        while (bitPos[0] < capBits) {
            appendBits(out, bitPos, padByte, 8);
            padByte = (padByte == 0xEC) ? 0x11 : 0xEC;
        }
        return out;
    }

    private static void appendBits(byte[] out, int[] bitPos, int value, int len) {
        for (int i = len - 1; i >= 0; i--) {
            int p = bitPos[0]++;
            if (((value >>> i) & 1) != 0) {
                out[p >>> 3] |= (byte) (1 << (7 - (p & 7)));
            }
        }
    }

    private static byte[] addEccAndInterleave(byte[] data, int ver) {
        int numBlocks = NUM_BLOCKS_L[ver];
        int eccLen = ECC_PER_BLOCK_L[ver];
        int rawLen = rawCodewords(ver);
        int numShortBlocks = numBlocks - (rawLen % numBlocks);
        int shortBlockLen = rawLen / numBlocks;
        int shortDataLen = shortBlockLen - eccLen;

        byte[] rsDiv = rsComputeDivisor(eccLen);
        byte[][] blocks = new byte[numBlocks][];
        int offset = 0;
        for (int i = 0; i < numBlocks; i++) {
            int dLen = shortDataLen + (i < numShortBlocks ? 0 : 1);
            byte[] dat = Arrays.copyOfRange(data, offset, offset + dLen);
            offset += dLen;
            byte[] ecc = rsComputeRemainder(dat, rsDiv);
            byte[] block = new byte[dLen + eccLen];
            System.arraycopy(dat, 0, block, 0, dLen);
            System.arraycopy(ecc, 0, block, dLen, eccLen);
            blocks[i] = block;
        }

        byte[] interleaved = new byte[rawLen];
        int idx = 0;
        int maxDataLen = shortDataLen + (numShortBlocks < numBlocks ? 1 : 0);
        for (int col = 0; col < maxDataLen; col++) {
            for (int b = 0; b < numBlocks; b++) {
                int dLen = blocks[b].length - eccLen;
                if (col < dLen) interleaved[idx++] = blocks[b][col];
            }
        }
        for (int col = 0; col < eccLen; col++) {
            for (int b = 0; b < numBlocks; b++) {
                int dLen = blocks[b].length - eccLen;
                interleaved[idx++] = blocks[b][dLen + col];
            }
        }
        return interleaved;
    }

    static byte[] rsComputeDivisor(int degree) {
        byte[] result = new byte[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < result.length; j++) {
                result[j] = (byte) gfMul(result[j] & 0xFF, root);
                if (j + 1 < result.length) result[j] ^= result[j + 1];
            }
            root = gfMul(root, 0x02);
        }
        return result;
    }

    static byte[] rsComputeRemainder(byte[] data, byte[] divisor) {
        byte[] result = new byte[divisor.length];
        for (byte b : data) {
            int factor = (b ^ result[0]) & 0xFF;
            System.arraycopy(result, 1, result, 0, result.length - 1);
            result[result.length - 1] = 0;
            for (int i = 0; i < result.length; i++) {
                result[i] ^= (byte) gfMul(divisor[i] & 0xFF, factor);
            }
        }
        return result;
    }

    private static final int[] GF_EXP = new int[512];
    private static final int[] GF_LOG = new int[256];
    static {
        int v = 1;
        for (int i = 0; i < 255; i++) {
            GF_EXP[i] = v;
            GF_EXP[i + 255] = v;
            GF_LOG[v] = i;
            v <<= 1;
            if ((v & 0x100) != 0) v ^= 0x11D;
        }
    }

    private static int gfMul(int x, int y) {
        return (x == 0 || y == 0) ? 0 : GF_EXP[GF_LOG[x] + GF_LOG[y]];
    }

    static int[] alignmentPositions(int ver) {
        if (ver == 1) return new int[0];
        int numAlign = ver / 7 + 2;
        int step = (ver == 32) ? 26 : ((ver * 4 + numAlign * 2 + 1) / (numAlign * 2 - 2)) * 2;
        int[] pos = new int[numAlign];
        pos[0] = 6;
        for (int i = numAlign - 1, v = 17 + 4 * ver - 7; i >= 1; i--, v -= step) {
            pos[i] = v;
        }
        return pos;
    }

    private static void setFunc(int x, int y, boolean dark, boolean[][] grid, boolean[][] isFunc) {
        grid[y][x] = dark;
        isFunc[y][x] = true;
    }

    private static void drawFunctionPatterns(int ver, int dim, boolean[][] grid, boolean[][] isFunc) {
        // Timing patterns
        for (int i = 0; i < dim; i++) {
            setFunc(6, i, (i & 1) == 0, grid, isFunc);
            setFunc(i, 6, (i & 1) == 0, grid, isFunc);
        }
        // Finder patterns + separators
        drawFinder(3, 3, dim, grid, isFunc);
        drawFinder(dim - 4, 3, dim, grid, isFunc);
        drawFinder(3, dim - 4, dim, grid, isFunc);

        // Alignment patterns
        int[] align = alignmentPositions(ver);
        for (int i = 0; i < align.length; i++) {
            for (int j = 0; j < align.length; j++) {
                if ((i == 0 && j == 0) || (i == 0 && j == align.length - 1) || (i == align.length - 1 && j == 0)) continue;
                drawAlignment(align[i], align[j], grid, isFunc);
            }
        }
        // Reserve format info + dark module
        drawFormatBitsReserve(dim, grid, isFunc);
        // Version info for v >= 7
        if (ver >= 7) drawVersionBits(ver, dim, grid, isFunc);
    }

    private static void drawFinder(int cx, int cy, int dim, boolean[][] grid, boolean[][] isFunc) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int x = cx + dx, y = cy + dy;
                if (x < 0 || x >= dim || y < 0 || y >= dim) continue;
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFunc(x, y, dist != 2 && dist != 4, grid, isFunc);
            }
        }
    }

    private static void drawAlignment(int cx, int cy, boolean[][] grid, boolean[][] isFunc) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFunc(cx + dx, cy + dy, dist != 1, grid, isFunc);
            }
        }
    }

    private static void drawFormatBitsReserve(int dim, boolean[][] grid, boolean[][] isFunc) {
        for (int i = 0; i <= 8; i++) {
            if (i != 6) {
                setFunc(8, i, false, grid, isFunc);
                setFunc(i, 8, false, grid, isFunc);
            }
        }
        for (int i = 0; i < 8; i++) setFunc(dim - 1 - i, 8, false, grid, isFunc);
        for (int i = 0; i < 7; i++) setFunc(8, dim - 1 - i, false, grid, isFunc);
        setFunc(8, dim - 8, true, grid, isFunc); // Dark module
    }

    static int formatBitsForMaskL(int mask) {
        int data = (1 << 3) | mask; // Level L = 01
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        return ((data << 10) | rem) ^ 0x5412;
    }

    private static void drawFormatBits(int dim, int mask, boolean[][] grid) {
        int bits = formatBitsForMaskL(mask);
        for (int i = 0; i <= 5; i++) grid[i][8] = ((bits >>> i) & 1) != 0;
        grid[7][8] = ((bits >>> 6) & 1) != 0;
        grid[8][8] = ((bits >>> 7) & 1) != 0;
        grid[8][7] = ((bits >>> 8) & 1) != 0;
        for (int i = 9; i < 15; i++) grid[8][14 - i] = ((bits >>> i) & 1) != 0;

        for (int i = 0; i < 8; i++) grid[8][dim - 1 - i] = ((bits >>> i) & 1) != 0;
        for (int i = 8; i < 15; i++) grid[dim - 15 + i][8] = ((bits >>> i) & 1) != 0;
        grid[dim - 8][8] = true;
    }

    static int versionBits(int ver) {
        int rem = ver;
        for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
        return (ver << 12) | rem;
    }

    private static void drawVersionBits(int ver, int dim, boolean[][] grid, boolean[][] isFunc) {
        int bits = versionBits(ver);
        for (int i = 0; i < 18; i++) {
            boolean bit = ((bits >>> i) & 1) != 0;
            int a = dim - 11 + (i % 3);
            int b = i / 3;
            setFunc(a, b, bit, grid, isFunc);
            setFunc(b, a, bit, grid, isFunc);
        }
    }

    private static void drawCodewords(int dim, byte[] data, boolean[][] grid, boolean[][] isFunc) {
        int bitIdx = 0;
        int totalBits = data.length * 8;
        for (int right = dim - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < dim; vert++) {
                int y = (((right + 1) & 2) == 0) ? (dim - 1 - vert) : vert;
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    if (!isFunc[y][x]) {
                        boolean dark = false;
                        if (bitIdx < totalBits) {
                            dark = ((data[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1) != 0;
                            bitIdx++;
                        }
                        grid[y][x] = dark;
                    }
                }
            }
        }
    }

    private static void applyMask(int dim, int mask, boolean[][] grid, boolean[][] isFunc) {
        for (int y = 0; y < dim; y++) {
            for (int x = 0; x < dim; x++) {
                if (isFunc[y][x]) continue;
                boolean invert;
                switch (mask) {
                    case 0: invert = ((x + y) & 1) == 0; break;
                    case 1: invert = (y & 1) == 0; break;
                    case 2: invert = (x % 3) == 0; break;
                    case 3: invert = ((x + y) % 3) == 0; break;
                    case 4: invert = ((x / 3 + y / 2) & 1) == 0; break;
                    case 5: invert = ((x * y) % 2 + (x * y) % 3) == 0; break;
                    case 6: invert = ((((x * y) % 2 + (x * y) % 3) & 1) == 0); break;
                    default: invert = ((((x + y) % 2 + (x * y) % 3) & 1) == 0); break;
                }
                if (invert) grid[y][x] = !grid[y][x];
            }
        }
    }

    private static boolean[][] copyGrid(boolean[][] src) {
        boolean[][] copy = new boolean[src.length][];
        for (int i = 0; i < src.length; i++) copy[i] = Arrays.copyOf(src[i], src[i].length);
        return copy;
    }

    private static int penaltyScore(int dim, boolean[][] grid) {
        int score = 0;
        // Rule 1: runs of >= 5 same-color modules in rows & cols
        for (int y = 0; y < dim; y++) {
            int run = 1;
            for (int x = 1; x < dim; x++) {
                if (grid[y][x] == grid[y][x - 1]) {
                    run++;
                    if (run == 5) score += 3;
                    else if (run > 5) score += 1;
                } else run = 1;
            }
        }
        for (int x = 0; x < dim; x++) {
            int run = 1;
            for (int y = 1; y < dim; y++) {
                if (grid[y][x] == grid[y - 1][x]) {
                    run++;
                    if (run == 5) score += 3;
                    else if (run > 5) score += 1;
                } else run = 1;
            }
        }
        // Rule 2: 2x2 blocks of same color
        for (int y = 0; y < dim - 1; y++) {
            for (int x = 0; x < dim - 1; x++) {
                boolean c = grid[y][x];
                if (c == grid[y][x + 1] && c == grid[y + 1][x] && c == grid[y + 1][x + 1]) score += 3;
            }
        }
        // Rule 3: finder-like patterns in rows & cols
        for (int y = 0; y < dim; y++) {
            for (int x = 0; x <= dim - 11; x++) {
                if (matchesFinderLikeRow(grid[y], x)) score += 40;
            }
        }
        for (int x = 0; x < dim; x++) {
            for (int y = 0; y <= dim - 11; y++) {
                if (matchesFinderLikeCol(grid, x, y)) score += 40;
            }
        }
        // Rule 4: dark/light balance
        int dark = 0;
        for (int y = 0; y < dim; y++) for (int x = 0; x < dim; x++) if (grid[y][x]) dark++;
        int total = dim * dim;
        int k = Math.abs(dark * 20 - total * 10) / total;
        score += k * 10;
        return score;
    }

    private static boolean matchesFinderLikeRow(boolean[] row, int x) {
        boolean a = row[x] && !row[x + 1] && row[x + 2] && row[x + 3] && row[x + 4] && !row[x + 5] && row[x + 6]
            && !row[x + 7] && !row[x + 8] && !row[x + 9] && !row[x + 10];
        boolean b = !row[x] && !row[x + 1] && !row[x + 2] && !row[x + 3] && row[x + 4] && !row[x + 5] && row[x + 6]
            && row[x + 7] && row[x + 8] && !row[x + 9] && row[x + 10];
        return a || b;
    }

    private static boolean matchesFinderLikeCol(boolean[][] grid, int x, int y) {
        boolean a = grid[y][x] && !grid[y + 1][x] && grid[y + 2][x] && grid[y + 3][x] && grid[y + 4][x] && !grid[y + 5][x] && grid[y + 6][x]
            && !grid[y + 7][x] && !grid[y + 8][x] && !grid[y + 9][x] && !grid[y + 10][x];
        boolean b = !grid[y][x] && !grid[y + 1][x] && !grid[y + 2][x] && !grid[y + 3][x] && grid[y + 4][x] && !grid[y + 5][x] && grid[y + 6][x]
            && grid[y + 7][x] && grid[y + 8][x] && !grid[y + 9][x] && grid[y + 10][x];
        return a || b;
    }
}
