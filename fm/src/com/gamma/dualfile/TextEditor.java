package com.gamma.dualfile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 纯文本编辑模型（v1.7）：上屏 EditTopView / 下屏 EditorView 共用。
 *  - 内部统一用 '\n'，保存时按原文件行尾（LF / CRLF）与编码（UTF-8 / GBK / UTF-16）写回，保留 BOM；
 *  - 撤销 / 重做快照栈（连续打字 / 连续退格合并为一步，上限 50 步且总字符 ≤ 400 万）；
 *  - 保存先写同目录临时文件再 rename 覆盖，失败不动原文件；
 *  - 只读文件允许打开查看与复制，但不允许修改与保存。
 */
final class TextEditor {

    static final long MAX_BYTES = 512 * 1024;
    /** 应用内剪贴板（不走系统剪贴板，避免这台机器上系统弹窗 / IME 相关卡顿）。 */
    static String clipboard = "";

    final File file;
    final StringBuilder text = new StringBuilder();

    String eol = "\n";
    boolean bom;
    /** v1.47：原文件编码——UTF-8 / GBK(GB18030) / UTF-16LE / UTF-16BE，保存按原编码写回。 */
    String encName = "UTF-8";
    Charset enc = StandardCharsets.UTF_8;
    boolean readOnly;
    String readOnlyReason = "";

    /** 光标（字符下标，0..len）；anchor >= 0 且 != caret 时为选区。 */
    int caret = 0;
    int anchor = -1;

    private String original = "";
    private String[] origLines = new String[0];

    private int[] starts = new int[1];
    private int lineCount = 1;
    private boolean linesValid;
    private boolean dirty;
    private int dirtyLines;
    private int diffFrom, diffTo;
    private int bytesCache;
    private long savedAt;

    private static final class Snap {
        final String s;
        final int caret, anchor;
        Snap(String s, int c, int a) { this.s = s; this.caret = c; this.anchor = a; }
    }
    private static final int MAX_UNDO = 50;
    private static final long MAX_UNDO_CHARS = 4000000L;
    private final List<Snap> undo = new ArrayList<>();
    private final List<Snap> redo = new ArrayList<>();
    private long undoChars;
    private int lastGroup;           // 1=连续打字 2=连续退格 0=其它
    private long lastEditAt;

    TextEditor(File f) {
        this.file = f;
    }

    /* ---------- 载入 ---------- */

    /** 读取并校验；成功返回 null，失败返回给用户看的原因。 */
    String load() {
        if (file == null || !file.isFile()) return L.t("文件不存在");
        long len = file.length();
        if (len > MAX_BYTES) return L.t("文件过大（") + FileOps.sizeText(len) + L.t(" > 512KB），仅支持预览");
        byte[] data = new byte[(int) len];
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            int off = 0;
            while (off < data.length) {
                int r = in.read(data, off, data.length - off);
                if (r <= 0) break;
                off += r;
            }
            if (off < data.length) {
                byte[] cut = new byte[off];
                System.arraycopy(data, 0, cut, 0, off);
                data = cut;
            }
        } catch (IOException e) {
            return L.t("读取失败：") + e.getMessage();
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
        }
        int bad = 0;
        for (int i = 0; i < data.length; i++) {
            int ch = data[i] & 0xFF;
            if (ch == 0) return L.t("不是文本文件，无法编辑");
            if (ch < 9 || (ch > 13 && ch < 32)) bad++;
        }
        if (data.length > 0 && bad > data.length / 20) return L.t("不是文本文件，无法编辑");
        // v1.47：自动识别 UTF-8 / GBK / UTF-16，按原编码写回
        Enc.Dec dc = Enc.detect(data, 0, data.length);
        if (dc == null) return L.t("无法识别文本编码（支持 UTF-8 / GBK / UTF-16）");
        String raw = dc.text;
        encName = dc.name;
        enc = Enc.charsetOf(encName);
        bom = dc.bom > 0;
        boolean crlf = raw.indexOf("\r\n") >= 0;
        String norm = raw.replace("\r\n", "\n").replace('\r', '\n');
        eol = crlf ? "\r\n" : "\n";
        text.setLength(0);
        text.append(norm);
        original = norm;
        origLines = norm.split("\n", -1);
        caret = 0;
        anchor = -1;
        linesValid = false;
        ensureLines();
        dirty = false;
        dirtyLines = 0;
        diffFrom = lineCount;
        diffTo = lineCount;
        bytesCache = (int) len;
        undo.clear();
        redo.clear();
        undoChars = 0;
        lastGroup = 0;
        readOnly = !file.canWrite();
        readOnlyReason = readOnly ? L.t("文件只读，无法保存") : "";
        savedAt = file.lastModified();
        return null;
    }

    /* ---------- 行表 ---------- */

    void ensureLines() {
        if (linesValid) return;
        int n = text.length(), nl = 0;
        for (int i = 0; i < n; i++) if (text.charAt(i) == '\n') nl++;
        int lc = nl + 1;
        if (starts.length < lc) starts = new int[lc];
        starts[0] = 0;
        int idx = 1;
        for (int i = 0; i < n; i++) if (text.charAt(i) == '\n') starts[idx++] = i + 1;
        lineCount = lc;
        linesValid = true;
    }

    int length() { return text.length(); }

    int lineCount() { ensureLines(); return lineCount; }

    int lineStart(int i) { ensureLines(); return starts[Math.max(0, Math.min(lineCount - 1, i))]; }

    /** 行尾（不含换行符）。 */
    int lineEnd(int i) {
        ensureLines();
        int k = Math.max(0, Math.min(lineCount - 1, i));
        return (k + 1 < lineCount) ? starts[k + 1] - 1 : text.length();
    }

    int lineLen(int i) { return lineEnd(i) - lineStart(i); }

    String lineText(int i) { ensureLines(); return text.substring(lineStart(i), lineEnd(i)); }

    char charAt(int i) { return text.charAt(i); }

    int lineOf(int off) {
        ensureLines();
        int o = Math.max(0, Math.min(text.length(), off));
        int lo = 0, hi = lineCount - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (starts[mid] <= o) lo = mid; else hi = mid - 1;
        }
        return lo;
    }

    int colOf(int off) { return off - lineStart(lineOf(off)); }

    int offsetOf(int line, int col) {
        ensureLines();
        int l = Math.max(0, Math.min(lineCount - 1, line));
        int s = starts[l];
        return s + Math.max(0, Math.min(col, lineEnd(l) - s));
    }

    boolean isLineDirty(int i) {
        ensureLines();
        return i >= diffFrom && i < diffTo;
    }

    boolean isDirty() { return dirty; }

    boolean isReadOnly() { return readOnly; }

    String readOnlyReason() { return readOnlyReason; }

    int dirtyLines() { return dirtyLines; }

    int bytesNow() { return bytesCache; }

    long savedAt() { return savedAt; }

    /** 原始字节数（用于上屏底栏 453 B → 470 B 的左边那个数）。 */
    long origBytes() {
        long n = original.getBytes(StandardCharsets.UTF_8).length + (bom ? 3 : 0);
        if ("\r\n".equals(eol)) for (int i = 0; i < original.length(); i++) if (original.charAt(i) == '\n') n++;
        return n;
    }

    private void recompute() {
        linesValid = false;
        ensureLines();
        String cur = text.toString();
        dirty = !cur.equals(original);
        // 行级差异对齐：先去掉首尾相同的行，中间不同的行标为「已改」。
        // 这样在开头插一行 / 删一行时，后面整段不会全部被标成修改。
        int lc = lineCount, lo = origLines.length;
        int p = 0;
        while (p < lc && p < lo && lineText(p).equals(origLines[p])) p++;
        int s = 0;
        while (s < lc - p && s < lo - p && lineText(lc - 1 - s).equals(origLines[lo - 1 - s])) s++;
        diffFrom = p;
        diffTo = Math.max(p, lc - s);
        dirtyLines = diffTo - diffFrom;
        int bytes = cur.getBytes(StandardCharsets.UTF_8).length + (bom ? 3 : 0);
        if ("\r\n".equals(eol)) {
            for (int i = 0; i < cur.length(); i++) if (cur.charAt(i) == '\n') bytes++;
        }
        bytesCache = bytes;
    }

    private void afterChange() { recompute(); }

    /* ---------- 撤销 / 重做 ---------- */

    private void snapshot(int group) {
        long now = System.currentTimeMillis();
        boolean merge = group != 0 && group == lastGroup && now - lastEditAt < 1200;
        if (!merge) {
            undo.add(new Snap(text.toString(), caret, anchor));
            undoChars += text.length();
            while (undo.size() > MAX_UNDO || (undoChars > MAX_UNDO_CHARS && undo.size() > 1)) {
                Snap rm = undo.remove(0);
                undoChars -= rm.s.length();
            }
            redo.clear();
        }
        lastGroup = group;
        lastEditAt = now;
    }

    boolean canUndo() { return !undo.isEmpty(); }

    boolean canRedo() { return !redo.isEmpty(); }

    void undo() {
        if (undo.isEmpty()) return;
        redo.add(new Snap(text.toString(), caret, anchor));
        Snap s = undo.remove(undo.size() - 1);
        undoChars -= s.s.length();
        text.setLength(0);
        text.append(s.s);
        caret = Math.max(0, Math.min(s.caret, text.length()));
        anchor = s.anchor >= 0 ? Math.max(0, Math.min(s.anchor, text.length())) : -1;
        if (anchor == caret) anchor = -1;
        lastGroup = 0;
        afterChange();
    }

    void redo() {
        if (redo.isEmpty()) return;
        undo.add(new Snap(text.toString(), caret, anchor));
        undoChars += text.length();
        Snap s = redo.remove(redo.size() - 1);
        text.setLength(0);
        text.append(s.s);
        caret = Math.max(0, Math.min(s.caret, text.length()));
        anchor = s.anchor >= 0 ? Math.max(0, Math.min(s.anchor, text.length())) : -1;
        if (anchor == caret) anchor = -1;
        lastGroup = 0;
        afterChange();
    }

    /* ---------- 选区 ---------- */

    boolean hasSelection() { return anchor >= 0 && anchor != caret; }

    int selStart() { return Math.min(anchor, caret); }

    int selEnd() { return Math.max(anchor, caret); }

    String selectedText() {
        if (!hasSelection()) return "";
        return text.substring(selStart(), selEnd());
    }

    void clearSelection() { anchor = -1; }

    void setCaret(int off) {
        caret = Math.max(0, Math.min(text.length(), off));
        anchor = -1;
    }

    void selectTo(int off) {
        caret = Math.max(0, Math.min(text.length(), off));
    }

    void select(int a, int b) {
        anchor = Math.max(0, Math.min(text.length(), a));
        caret = Math.max(0, Math.min(text.length(), b));
        if (anchor == caret) anchor = -1;
    }

    void selectAll() {
        if (text.length() == 0) { anchor = -1; caret = 0; return; }
        anchor = 0;
        caret = text.length();
    }

    /* ---------- 编辑 ---------- */

    void insert(String s, boolean typed) {
        if (s == null || s.isEmpty() || readOnly) return;
        s = s.replace("\r\n", "\n").replace('\r', '\n');
        boolean single = typed && s.length() == 1 && s.charAt(0) != '\n' && s.charAt(0) != '\t';
        snapshot(single ? 1 : 0);
        int a = hasSelection() ? selStart() : caret;
        int b = hasSelection() ? selEnd() : caret;
        text.replace(a, b, s);
        caret = a + s.length();
        anchor = -1;
        afterChange();
    }

    void backspace() {
        if (readOnly) return;
        if (hasSelection()) {
            snapshot(0);
            int a = selStart(), b = selEnd();
            text.delete(a, b);
            caret = a;
            anchor = -1;
            afterChange();
            return;
        }
        if (caret <= 0) return;
        snapshot(2);
        text.deleteCharAt(caret - 1);
        caret--;
        anchor = -1;
        afterChange();
    }

    void moveLeft() {
        if (hasSelection()) { caret = selStart(); anchor = -1; return; }
        if (caret > 0) caret--;
    }

    void moveRight() {
        if (hasSelection()) { caret = selEnd(); anchor = -1; return; }
        if (caret < text.length()) caret++;
    }

    void moveVertical(int dir) {
        int line = lineOf(caret);
        int col = caret - lineStart(line);
        int nl = line + dir;
        if (nl < 0 || nl >= lineCount()) { anchor = -1; return; }
        caret = offsetOf(nl, col);
        anchor = -1;
    }

    void moveLineStart() { caret = lineStart(lineOf(caret)); anchor = -1; }

    void moveLineEnd() { caret = lineEnd(lineOf(caret)); anchor = -1; }

    /* ---------- 剪贴板 ---------- */

    String copy() {
        if (!hasSelection()) return "";
        String s = selectedText();
        clipboard = s;
        return s;
    }

    boolean cut() {
        if (readOnly || !hasSelection()) return false;
        String s = selectedText();
        clipboard = s;
        snapshot(0);
        int a = selStart(), b = selEnd();
        text.delete(a, b);
        caret = a;
        anchor = -1;
        afterChange();
        return true;
    }

    boolean paste() {
        if (readOnly || clipboard == null || clipboard.isEmpty()) return false;
        insert(clipboard, false);
        return true;
    }

    /* ---------- 保存 ---------- */

    /** 原子保存：写同目录临时文件 → rename 覆盖原文件。成功返回 null，失败返回原因。 */
    String save() {
        if (readOnly) return readOnlyReason.isEmpty() ? L.t("文件只读，无法保存") : readOnlyReason;
        if (!dirty) return null;
        File dir = file.getParentFile();
        if (dir == null) return L.t("保存失败：找不到所在目录");
        File tmp = new File(dir, "." + file.getName() + ".fm_tmp");
        FileOutputStream fo = null;
        try {
            String body = text.toString();
            if ("\r\n".equals(eol)) body = body.replace("\n", "\r\n");
            byte[] raw = body.getBytes(enc);
            fo = new FileOutputStream(tmp);
            if ("UTF-16LE".equals(encName)) fo.write(new byte[]{(byte) 0xFF, (byte) 0xFE});
            else if ("UTF-16BE".equals(encName)) fo.write(new byte[]{(byte) 0xFE, (byte) 0xFF});
            else if (bom) fo.write(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
            fo.write(raw);
            fo.flush();
            try { fo.getFD().sync(); } catch (Throwable ignored) {}
            fo.close();
            fo = null;
            boolean exec = file.canExecute();
            if (!tmp.renameTo(file)) {
                if (!file.delete() || !tmp.renameTo(file)) {
                    tmp.delete();
                    return L.t("保存失败：无法替换原文件");
                }
            }
            if (exec) file.setExecutable(true, false);
            original = text.toString();
            origLines = original.split("\n", -1);
            dirty = false;
            dirtyLines = 0;
            diffFrom = lineCount;
            diffTo = lineCount;
            savedAt = System.currentTimeMillis();
            file.setLastModified(savedAt);
            return null;
        } catch (Throwable t) {
            if (fo != null) try { fo.close(); } catch (Throwable ignored) {}
            tmp.delete();
            String m = t.getMessage();
            return L.t("保存失败") + (m == null || m.isEmpty() ? "" : "：" + m);
        }
    }
}
