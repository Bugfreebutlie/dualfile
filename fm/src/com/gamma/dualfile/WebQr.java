package com.gamma.dualfile;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * 二维码：字节模式、纠错等级 L、版本 1～5（最多 106 字节），自动挑掩码。
 *
 * 手机上没有二维码库也不想带依赖，就自己算矩阵：主机端把地址画成 PNG 给网页用，
 * 也直接画到 App 首页上，另一台设备扫一下就能打开，不用手输 IP。
 * 纯 Java（不 import android），桌面上可以和 Python 的 qrcode 逐模块比对。
 */
final class WebQr {

    private WebQr() {
    }

    private static final Charset UTF8 = Charset.forName("UTF-8");

    /** 版本 1～5、L 级：这几版都是一个块，总码字 / 数据码字 / 纠错码字。 */
    private static final int[] TOTAL = {0, 26, 44, 70, 100, 134};
    private static final int[] DATA = {0, 19, 34, 55, 80, 108};
    private static final int[] ECC = {0, 7, 10, 15, 20, 26};

    private static final int[] EXP = new int[512];
    private static final int[] LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            EXP[i] = x;
            LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) {
                x ^= 0x11D;
            }
        }
        for (int i = 255; i < 512; i++) {
            EXP[i] = EXP[i - 255];
        }
    }

    /** 深色为 true，matrix[y][x]；调用方自己加白边。 */
    static boolean[][] matrix(String text) {
        return matrix(text, -1);
    }

    /** mask 给 0～7 就强制用那个掩码（测试用来和别的实现对齐），-1 = 自己挑最省罚分的。 */
    static boolean[][] matrix(String text, int forceMask) {
        if (text == null) {
            text = "";
        }
        byte[] src = text.getBytes(UTF8);
        int ver = 0;
        for (int v = 1; v <= 5; v++) {
            if (src.length * 8 + 12 <= DATA[v] * 8) {
                ver = v;
                break;
            }
        }
        if (ver == 0) {
            throw new IllegalArgumentException("QR: " + src.length + " bytes, max 106");
        }

        int dataCw = DATA[ver];
        int[] cw = new int[dataCw];
        boolean[] bits = new boolean[dataCw * 8];
        int n = 0;
        n = put(bits, n, 0x4, 4);                 // 0100 = 字节模式
        n = put(bits, n, src.length, 8);          // 版本 1～9 的长度是 8 位
        for (byte b : src) {
            n = put(bits, n, b & 0xFF, 8);
        }
        n += Math.min(4, bits.length - n);        // 结束符
        for (int i = 0; i < dataCw; i++) {
            int v = 0;
            for (int j = 0; j < 8; j++) {
                v = (v << 1) | (bits[i * 8 + j] ? 1 : 0);
            }
            cw[i] = v;
        }
        int filled = (n + 7) / 8;
        for (int i = filled, k = 0; i < dataCw; i++, k++) {
            cw[i] = (k % 2 == 0) ? 0xEC : 0x11;
        }

        int[] all = new int[TOTAL[ver]];
        System.arraycopy(cw, 0, all, 0, dataCw);
        System.arraycopy(rs(cw, ECC[ver]), 0, all, dataCw, ECC[ver]);

        Sym base = new Sym(17 + 4 * ver);
        base.drawFunctionPatterns();
        base.drawCodewords(all);

        boolean[][] best = null;
        int bestScore = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            Sym s = base.copy();
            s.applyMask(mask);
            s.drawFormat(mask);
            int score = s.penalty();
            if (forceMask >= 0) {
                if (mask == forceMask) {
                    return s.dark;
                }
                continue;
            }
            if (score < bestScore) {
                bestScore = score;
                best = s.dark;
            }
        }
        return best;
    }

    /** 深色方块画成 PNG（8 位灰度），scale 是每个模块几个像素，quiet 是白边模块数。 */
    static byte[] png(String text, int scale, int quiet) {
        boolean[][] m = matrix(text);
        return png(m, scale, quiet);
    }

    static byte[] png(boolean[][] m, int scale, int quiet) {
        int size = m.length;
        int s = Math.max(1, scale);
        int q = Math.max(0, quiet);
        int dim = (size + q * 2) * s;
        int stride = dim + 1;
        byte[] raw = new byte[stride * dim];
        for (int y = 0; y < dim; y++) {
            raw[y * stride] = 0;                  // 每行 filter = None
            int my = y / s - q;
            for (int x = 0; x < dim; x++) {
                int mx = x / s - q;
                boolean dark = my >= 0 && my < size && mx >= 0 && mx < size && m[my][mx];
                raw[y * stride + 1 + x] = (byte) (dark ? 0 : 255);
            }
        }
        return png8(dim, dim, raw);
    }

    // ---------- 位与纠错 ----------

    private static int put(boolean[] bits, int at, int value, int len) {
        for (int i = len - 1; i >= 0; i--) {
            bits[at++] = ((value >>> i) & 1) != 0;
        }
        return at;
    }

    private static int mul(int a, int b) {
        return (a == 0 || b == 0) ? 0 : EXP[LOG[a] + LOG[b]];
    }

    /** 生成多项式，最高次在 [0]，共 n+1 项，首项 1。 */
    private static int[] generator(int n) {
        int[] g = new int[n + 1];
        g[0] = 1;
        int p = 1;
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j > 0; j--) {
                g[j] ^= mul(g[j - 1], p);
            }
            p = mul(p, 2);
        }
        return g;
    }

    private static int[] rs(int[] data, int n) {
        int[] g = generator(n);
        int[] rem = new int[n];
        for (int b : data) {
            int factor = b ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, n - 1);
            rem[n - 1] = 0;
            for (int i = 0; i < n; i++) {
                rem[i] ^= mul(g[i + 1], factor);
            }
        }
        return rem;
    }

    // ---------- 矩阵 ----------

    private static final class Sym {
        final int size;
        final boolean[][] dark;
        final boolean[][] fn;

        Sym(int size) {
            this.size = size;
            dark = new boolean[size][size];
            fn = new boolean[size][size];
        }

        Sym copy() {
            Sym s = new Sym(size);
            for (int y = 0; y < size; y++) {
                System.arraycopy(dark[y], 0, s.dark[y], 0, size);
                System.arraycopy(fn[y], 0, s.fn[y], 0, size);
            }
            return s;
        }

        void set(int x, int y, boolean d) {
            dark[y][x] = d;
            fn[y][x] = true;
        }

        void drawFunctionPatterns() {
            for (int i = 0; i < size; i++) {
                set(6, i, i % 2 == 0);
                set(i, 6, i % 2 == 0);
            }
            finder(3, 3);
            finder(size - 4, 3);
            finder(3, size - 4);

            if (size >= 25) {                       // 版本 2 起有一个对齐图形
                int[] pos = {6, size - 7};
                for (int i = 0; i < 2; i++) {
                    for (int j = 0; j < 2; j++) {
                        boolean corner = (i == 0 && j == 0) || (i == 0 && j == 1) || (i == 1 && j == 0);
                        if (corner) {
                            continue;               // 三个角上被定位图形占了
                        }
                        align(pos[i], pos[j]);
                    }
                }
            }
            drawFormat(0);                          // 先把格式信息的位置占住
        }

        private void finder(int cx, int cy) {
            for (int dy = -4; dy <= 4; dy++) {
                for (int dx = -4; dx <= 4; dx++) {
                    int dist = Math.max(Math.abs(dx), Math.abs(dy));
                    int x = cx + dx;
                    int y = cy + dy;
                    if (x >= 0 && x < size && y >= 0 && y < size) {
                        set(x, y, dist != 2 && dist != 4);
                    }
                }
            }
        }

        private void align(int cx, int cy) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dx = -2; dx <= 2; dx++) {
                    int dist = Math.max(Math.abs(dx), Math.abs(dy));
                    set(cx + dx, cy + dy, dist != 1);
                }
            }
        }

        void drawFormat(int mask) {
            int data = (1 << 3) | mask;             // 纠错等级 L = 01
            int rem = data;
            for (int i = 0; i < 10; i++) {
                rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
            }
            int bits = ((data << 10) | rem) ^ 0x5412;

            for (int i = 0; i <= 5; i++) {
                set(8, i, bit(bits, i));
            }
            set(8, 7, bit(bits, 6));
            set(8, 8, bit(bits, 7));
            set(7, 8, bit(bits, 8));
            for (int i = 9; i < 15; i++) {
                set(14 - i, 8, bit(bits, i));
            }
            for (int i = 0; i < 8; i++) {
                set(size - 1 - i, 8, bit(bits, i));
            }
            for (int i = 8; i < 15; i++) {
                set(8, size - 15 + i, bit(bits, i));
            }
            set(8, size - 8, true);                 // 恒定深色模块
        }

        private static boolean bit(int v, int i) {
            return ((v >>> i) & 1) != 0;
        }

        void drawCodewords(int[] data) {
            int i = 0;
            for (int right = size - 1; right >= 1; right -= 2) {
                if (right == 6) {
                    right = 5;
                }
                for (int vert = 0; vert < size; vert++) {
                    for (int j = 0; j < 2; j++) {
                        int x = right - j;
                        boolean upward = ((right + 1) & 2) == 0;
                        int y = upward ? size - 1 - vert : vert;
                        if (!fn[y][x] && i < data.length * 8) {
                            dark[y][x] = bit(data[i >>> 3], 7 - (i & 7));
                            i++;
                        }
                    }
                }
            }
        }

        void applyMask(int mask) {
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    boolean inv;
                    switch (mask) {
                        case 0: inv = (x + y) % 2 == 0; break;
                        case 1: inv = y % 2 == 0; break;
                        case 2: inv = x % 3 == 0; break;
                        case 3: inv = (x + y) % 3 == 0; break;
                        case 4: inv = (x / 3 + y / 2) % 2 == 0; break;
                        case 5: inv = x * y % 2 + x * y % 3 == 0; break;
                        case 6: inv = (x * y % 2 + x * y % 3) % 2 == 0; break;
                        default: inv = ((x + y) % 2 + x * y % 3) % 2 == 0; break;
                    }
                    if (inv && !fn[y][x]) {
                        dark[y][x] = !dark[y][x];
                    }
                }
            }
        }

        /** 标准的四条罚分（和 ISO/IEC 18004 一致）。 */
        int penalty() {
            int score = 0;
            for (int y = 0; y < size; y++) {
                score += runs(dark[y]);
            }
            boolean[] col = new boolean[size];
            for (int x = 0; x < size; x++) {
                for (int y = 0; y < size; y++) {
                    col[y] = dark[y][x];
                }
                score += runs(col);
            }
            for (int y = 0; y < size - 1; y++) {
                for (int x = 0; x < size - 1; x++) {
                    boolean c = dark[y][x];
                    if (c == dark[y][x + 1] && c == dark[y + 1][x] && c == dark[y + 1][x + 1]) {
                        score += 3;
                    }
                }
            }
            int darkCount = 0;
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    if (dark[y][x]) {
                        darkCount++;
                    }
                }
            }
            int percent = darkCount * 100 / (size * size);
            score += Math.abs(percent - 50) / 5 * 10;
            return score;
        }

        private static int runs(boolean[] line) {
            int score = 0;
            int len = 1;
            for (int i = 1; i <= line.length; i++) {
                if (i < line.length && line[i] == line[i - 1]) {
                    len++;
                    continue;
                }
                if (len >= 5) {
                    score += len - 2;
                }
                len = 1;
            }
            int n = line.length;
            for (int i = 0; i + 11 <= n; i++) {
                if (isFinderLike(line, i)) {
                    score += 40;
                }
            }
            return score;
        }

        /** 10111010000 或 00001011101：定位图形那种 1:1:3:1:1 加四格空白。 */
        private static boolean isFinderLike(boolean[] l, int i) {
            boolean p1 = l[i] && !l[i + 1] && l[i + 2] && l[i + 3] && l[i + 4]
                    && !l[i + 5] && l[i + 6] && !l[i + 7] && !l[i + 8] && !l[i + 9] && !l[i + 10];
            boolean p2 = !l[i] && !l[i + 1] && !l[i + 2] && !l[i + 3] && l[i + 4]
                    && !l[i + 5] && l[i + 6] && l[i + 7] && l[i + 8] && !l[i + 9] && l[i + 10];
            return p1 || p2;
        }
    }

    // ---------- PNG ----------

    private static byte[] png8(int w, int h, byte[] raw) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        write(body, new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        ByteArrayOutputStream ihdr = new ByteArrayOutputStream();
        chunkInt(ihdr, w);
        chunkInt(ihdr, h);
        ihdr.write(8);                              // 位深
        ihdr.write(0);                              // 灰度
        ihdr.write(0);
        ihdr.write(0);
        ihdr.write(0);
        chunk(body, "IHDR", ihdr.toByteArray());

        Deflater d = new Deflater(Deflater.BEST_COMPRESSION);
        d.setInput(raw);
        d.finish();
        ByteArrayOutputStream z = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        while (!d.finished()) {
            int n = d.deflate(buf);
            z.write(buf, 0, n);
        }
        d.end();
        // Deflater 默认就带 zlib 头（78 9C …），正好是 IDAT 要的格式
        chunk(body, "IDAT", z.toByteArray());
        chunk(body, "IEND", new byte[0]);
        return body.toByteArray();
    }

    private static void chunkInt(ByteArrayOutputStream out, int v) {
        out.write(v >>> 24);
        out.write(v >>> 16);
        out.write(v >>> 8);
        out.write(v);
    }

    private static void chunk(ByteArrayOutputStream out, String type, byte[] data) {
        chunkInt(out, data.length);
        byte[] t = type.getBytes(Charset.forName("ISO-8859-1"));
        out.write(t, 0, t.length);
        out.write(data, 0, data.length);
        CRC32 crc = new CRC32();
        crc.update(t);
        crc.update(data);
        chunkInt(out, (int) crc.getValue());
    }

    private static void write(ByteArrayOutputStream out, byte[] b) {
        out.write(b, 0, b.length);
    }
}
