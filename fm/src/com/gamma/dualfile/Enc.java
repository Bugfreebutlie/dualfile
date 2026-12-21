package com.gamma.dualfile;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * v1.47：文本编码探测与解码（上屏预览、文本编辑器共用）。
 * 顺序：UTF-8 BOM / UTF-16 BOM → 严格 UTF-8 → 回退 GB18030（兼容 GBK / GB2312）。
 * 预览分块读取时允许末尾半个字符留在缓冲区不计入（used 为已解码字节数），下一块从 used 继续。
 */
final class Enc {
    static final Charset GB18030 = Charset.forName("GB18030");
    static final Charset UTF16LE = Charset.forName("UTF-16LE");
    static final Charset UTF16BE = Charset.forName("UTF-16BE");

    private Enc() {
    }

    static final class Dec {
        String text = "";
        String name = "UTF-8";   // 显示名：UTF-8 / GBK / UTF-16LE / UTF-16BE
        int bom = 0;             // 已跳过的 BOM 字节数
        int used = 0;            // 已解码消耗的字节数（从传入的 off 起算，不含 BOM）
        boolean ok;
    }

    static Charset charsetOf(String name) {
        if (name == null) return StandardCharsets.UTF_8;
        if (name.startsWith("GB")) return GB18030;
        if ("UTF-16LE".equals(name)) return UTF16LE;
        if ("UTF-16BE".equals(name)) return UTF16BE;
        return StandardCharsets.UTF_8;
    }

    /** 严格探测整段字节应使用的编码；无法识别时返回 null。 */
    static Dec detect(byte[] b, int off, int len) {
        if (len >= 3 && (b[off] & 0xFF) == 0xEF && (b[off + 1] & 0xFF) == 0xBB && (b[off + 2] & 0xFF) == 0xBF) {
            Dec d = decodeChunk(b, off + 3, len - 3, StandardCharsets.UTF_8);
            if (d.ok) { d.name = "UTF-8"; d.bom = 3; return d; }
        }
        if (len >= 2 && (b[off] & 0xFF) == 0xFF && (b[off + 1] & 0xFF) == 0xFE) {
            Dec d = decodeChunk(b, off + 2, len - 2, UTF16LE);
            if (d.ok) { d.name = "UTF-16LE"; d.bom = 2; return d; }
        }
        if (len >= 2 && (b[off] & 0xFF) == 0xFE && (b[off + 1] & 0xFF) == 0xFF) {
            Dec d = decodeChunk(b, off + 2, len - 2, UTF16BE);
            if (d.ok) { d.name = "UTF-16BE"; d.bom = 2; return d; }
        }
        Dec u = decodeChunk(b, off, len, StandardCharsets.UTF_8);
        if (u.ok) { u.name = "UTF-8"; return u; }
        Dec g = decodeChunk(b, off, len, GB18030);
        if (g.ok) { g.name = "GBK"; return g; }
        return null;
    }

    /** 按指定编码解码一块；允许末尾不完整的多字节序列留在未消耗字节里（chunk 场景）。 */
    static Dec decodeChunk(byte[] b, int off, int len, Charset cs) {
        Dec r = new Dec();
        if (len <= 0) { r.ok = true; return r; }
        CharsetDecoderX:
        try {
            java.nio.charset.CharsetDecoder dec = cs.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            ByteBuffer bb = ByteBuffer.wrap(b, off, len);
            CharBuffer cb = CharBuffer.allocate(len + 16);
            CoderResult cr = dec.decode(bb, cb, false);
            if (cr.isError()) return r;
            // 注意：未喂完输入（endOfInput=false）时不能调用 flush()，否则抛 IllegalStateException；
            // UTF-8 / GB18030 / UTF-16 也没有需要 flush 的残留输出。
            cb.flip();
            r.text = cb.toString();
            r.used = len - bb.remaining();
            r.ok = true;
            return r;
        } catch (Throwable t) {
            return r;
        }
    }

    /** 整文件严格解码（不完整多字节序列视为非法）。 */
    static Dec decodeWhole(byte[] b, int off, int len, Charset cs) {
        Dec r = decodeChunk(b, off, len, cs);
        if (r.ok && r.used != len) r.ok = false;
        return r;
    }
}
