package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 上屏（display 0）· 文本编辑画布（v1.7）。
 * 白底黑字、与预览一致的「行号 + 等宽正文 + 软换行」，但增加了：
 * 当前行高亮、闪烁光标、修改行橙色标记、选区高亮 + 选区操作胶囊（剪切/复制/粘贴/全选/取消）、
 * 点按定位光标 / 拖动选字；顶栏与底栏实时显示行列、行数、字节数变化和保存状态。
 */
final class EditTopView extends View {

    interface Listener {
        /** textChanged = 文本内容/选区变了（下屏需同步刷新键盘状态）；false = 只是光标移动。 */
        void onChanged(boolean textChanged);
        void onNotice(String msg, boolean error);
    }

    private static final int PAGE = 0xFFF3F6FA;
    private static final int LINE = 0xFFE2E7EE;
    private static final int GUT = 0xFFEEF2F7;
    private static final int CUR_LINE = 0xFFEAF2FF;
    private static final int SEL_BG = 0xFFCFE0FF;
    private static final int ORANGE_BG = 0xFFFFF3E0;
    private static final int SOFT = 0xFFF1F4F8;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float d;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextEditor ed;
    private Listener listener;

    // ---- 布局（px） ----
    private int layW, layH;
    private float barH, footH, cardL, cardT, cardR, cardB, gutL, gutR, textX, textTop, textW;
    private float ts, lh, cellW, baseOff, baseOffNum;
    private int cpr = 80;
    private int rowsVisible = 10;

    // ---- 软换行缓存 ----
    private int[] lineRowStart;
    private int totalRows = 1;
    private int topRow;

    // ---- 光标闪烁 ----
    private boolean caretOn = true, attached;

    // ---- 触摸 / 选区 ----
    private float downX, downY;
    private int anchorPos = -1;
    private boolean dragging;
    private final List<float[]> pillHits = new ArrayList<>();
    private final List<String> pillIds = new ArrayList<>();

    private final int[] tmp = new int[3];
    private final Runnable blink = new Runnable() {
        public void run() {
            if (!attached || ed == null) return;
            if (ed.hasSelection()) { caretOn = true; invalidate(); return; }
            caretOn = !caretOn;
            invalidate();
            ui.postDelayed(this, 520);
        }
    };

    EditTopView(Context c) {
        super(c);
        d = Ui.dens(getContext());
        setFocusable(false);
    }

    void setListener(Listener l) { listener = l; }

    void setModel(TextEditor e) {
        ed = e;
        topRow = 0;
        caretOn = true;
        if (getWidth() > 0 && getHeight() > 0) {
            computeLayout(getWidth(), getHeight());
            rebuildWrap();
            ensureCaretVisible();
        }
        kickCaret();
        invalidate();
    }

    /** 光标复位到「亮」并重新开始闪。 */
    void kickCaret() {
        caretOn = true;
        ui.removeCallbacks(blink);
        if (ed != null && !ed.hasSelection()) ui.postDelayed(blink, 560);
    }

    /** 外部（键盘输入 / 撤销 / 保存）改动模型后调用：重排软换行、滚到光标、刷新。 */
    void onExternalChange() {
        if (ed == null || getWidth() <= 0) return;
        rebuildWrap();
        ensureCaretVisible();
        kickCaret();
        invalidate();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        if (ed != null && !ed.hasSelection()) {
            ui.removeCallbacks(blink);
            ui.postDelayed(blink, 560);
        }
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        attached = false;
        ui.removeCallbacks(blink);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w > 0 && h > 0) {
            d = Ui.densPx(w, h);   // 按 View 真实像素自适应
            computeLayout(w, h);
            if (ed != null) {
                rebuildWrap();
                ensureCaretVisible();
            }
        }
    }

    private void computeLayout(int w, int h) {
        if (w == layW && h == layH) return;
        layW = w;
        layH = h;
        barH = 52 * d;
        footH = 24 * d;
        cardL = 14 * d;
        cardR = w - 14 * d;
        cardT = barH + 10 * d;
        cardB = h - footH - 8 * d;
        gutL = cardL + 10 * d;
        gutR = gutL + 46 * d;
        textX = gutR + 10 * d;
        textW = cardR - 14 * d - textX;
        ts = 13.5f * d;
        lh = 22.5f * d;
        p.setTypeface(Ui.FM);
        p.setTextSize(ts);
        cellW = p.measureText("M");
        if (cellW <= 1f) cellW = ts * 0.6f;
        cpr = Math.max(8, (int) (textW / cellW));
        textTop = cardT + 10 * d;
        rowsVisible = Math.max(1, (int) ((cardB - 10 * d - textTop) / lh));
        Paint.FontMetrics fm = p.getFontMetrics();
        baseOff = (lh - (fm.descent - fm.ascent)) / 2f - fm.ascent;
        baseOffNum = (lh - (fm.descent - fm.ascent)) / 2f - fm.ascent;
    }

    /* ---------- 软换行（按等宽格子折行，CJK 记 2 格，Tab 记 4 格） ---------- */

    private static int cellOf(char ch) {
        if (ch == '\t') return 4;
        if ((ch >= 0x1100 && ch <= 0x115F) || (ch >= 0x2E80 && ch <= 0xA4CF)
                || (ch >= 0xAC00 && ch <= 0xD7A3) || (ch >= 0xF900 && ch <= 0xFAFF)
                || (ch >= 0xFE30 && ch <= 0xFE4F) || (ch >= 0xFF00 && ch <= 0xFF60)
                || (ch >= 0xFFE0 && ch <= 0xFFE6)) return 2;
        return 1;
    }

    private int lineCells(int line) {
        int s = ed.lineStart(line), e = ed.lineEnd(line), n = 0;
        for (int i = s; i < e; i++) n += cellOf(ed.charAt(i));
        return n;
    }

    private int rowsOfLine(int line) {
        int c = lineCells(line);
        return Math.max(1, (c + cpr - 1) / cpr);
    }

    private void rebuildWrap() {
        if (ed == null) return;
        int lc = ed.lineCount();
        if (lineRowStart == null || lineRowStart.length < lc + 1) lineRowStart = new int[lc + 1];
        lineRowStart[0] = 0;
        for (int i = 0; i < lc; i++) lineRowStart[i + 1] = lineRowStart[i] + rowsOfLine(i);
        totalRows = lineRowStart[lc];
        if (topRow > totalRows - 1) topRow = Math.max(0, totalRows - 1);
        if (topRow < 0) topRow = 0;
    }

    private int cellsBeforeInLine(int line, int off) {
        int s = ed.lineStart(line), n = 0;
        int e = Math.min(off, ed.lineEnd(line));
        for (int i = s; i < e; i++) n += cellOf(ed.charAt(i));
        return n;
    }

    private int caretRow() {
        int line = ed.lineOf(ed.caret);
        int cells = cellsBeforeInLine(line, ed.caret);
        int rows = Math.max(1, rowsOfLine(line));
        int rin = Math.min(cells / cpr, rows - 1);
        return lineRowStart[line] + rin;
    }

    private int caretCellInRow() {
        int line = ed.lineOf(ed.caret);
        int cells = cellsBeforeInLine(line, ed.caret);
        int rows = Math.max(1, rowsOfLine(line));
        int rin = Math.min(cells / cpr, rows - 1);
        return cells - rin * cpr;
    }

    private void ensureCaretVisible() {
        if (ed == null) return;
        int vr = caretRow();
        if (vr < topRow) topRow = vr;
        if (vr >= topRow + rowsVisible) topRow = vr - rowsVisible + 1;
        if (topRow > Math.max(0, totalRows - 1)) topRow = Math.max(0, totalRows - 1);
        if (topRow < 0) topRow = 0;
    }

    /** vr → 该行是第几逻辑行、从哪个字符开始、起始格子在本行的偏移。 */
    private void rowInfo(int vr, int[] out) {
        int lc = ed.lineCount();
        int lo = 0, hi = lc - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (lineRowStart[mid] <= vr) lo = mid; else hi = mid - 1;
        }
        int line = lo;
        int rin = vr - lineRowStart[line];
        int startCell = rin * cpr;
        int s = ed.lineStart(line), e = ed.lineEnd(line);
        int cells = 0, ci = s;
        while (ci < e && cells < startCell) { cells += cellOf(ed.charAt(ci)); ci++; }
        out[0] = line;
        out[1] = ci;
        out[2] = cells;
    }

    /* ---------- 绘制 ---------- */

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0 || ed == null) return;
        computeLayout(w, h);
        if (lineRowStart == null) rebuildWrap();
        pillHits.clear();
        pillIds.clear();
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.F);

        c.drawColor(PAGE);
        drawBar(c, w);
        drawCard(c);
        drawFoot(c);
    }

    private void drawBar(Canvas c, int w) {
        p.setColor(Ui.BAR);
        c.drawRect(0, 0, w, barH, p);
        p.setColor(Ui.DIVIDER);
        c.drawRect(0, barH - 2, w, barH, p);

        float bx = 16 * d, by = (barH - 34 * d) / 2f, bs = 34 * d;
        p.setColor(Ui.MARK);
        Ui.rr(c, new RectF(bx, by, bx + bs, by + bs), 9 * d, 9 * d, p);
        p.setColor(Ui.ON_ACCENT);
        p.setTypeface(Ui.FB);
        p.setTextSize(18 * d);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText("▸", bx + bs / 2f, by + bs * 0.72f, p);
        p.setTextAlign(Paint.Align.LEFT);

        float x = bx + bs + 10 * d;
        String title = L.t("编辑中");
        p.setColor(Ui.TXT);
        p.setTypeface(Ui.FB);
        p.setTextSize(17 * d);
        c.drawText(title, x, barH * 0.62f, p);
        x += p.measureText(title) + 10 * d;
        // v1.47：编码标签（GBK / UTF-8 / UTF-16）
        if (ed.encName != null && !ed.encName.isEmpty()) {
            p.setTypeface(Ui.FB);
            p.setTextSize(10.5f * d);
            float ew = p.measureText(ed.encName) + 14 * d, eh = 18 * d;
            float ey = barH * 0.62f - 11 * d;
            p.setColor(0xFFE8EEF6);
            Ui.rr(c, new RectF(x, ey, x + ew, ey + eh), eh / 2f, eh / 2f, p);
            p.setColor(Ui.ACCENT);
            c.drawText(ed.encName, x + 7 * d, ey + eh * 0.72f, p);
            x += ew + 10 * d;
            p.setTypeface(Ui.FB);
            p.setTextSize(17 * d);
            p.setColor(Ui.TXT);
        }

        // 右侧：状态胶囊 + 行列
        String chip;
        int cbg, cfg;
        if (ed.isReadOnly()) {
            chip = L.t("只读 · 不可保存");
            cbg = Ui.BTN;
            cfg = Ui.TXT_SUB;
        } else if (ed.isDirty()) {
            chip = L.t("● 未保存 · 已改 ") + ed.dirtyLines() + L.t(" 行");
            cbg = ORANGE_BG;
            cfg = Ui.MARK;
        } else {
            chip = L.t("已保存");
            cbg = Ui.OK_BG;
            cfg = Ui.OK;
        }
        p.setTypeface(Ui.FB);
        p.setTextSize(12.5f * d);
        float cw = p.measureText(chip) + 22 * d;
        float ch = 26 * d, cx = w - 16 * d - cw, cy = (barH - ch) / 2f;
        p.setColor(cbg);
        Ui.rr(c, new RectF(cx, cy, cx + cw, cy + ch), ch / 2f, ch / 2f, p);
        p.setColor(cfg);
        c.drawText(chip, cx + 11 * d, cy + ch * 0.68f, p);

        int line = ed.lineOf(ed.caret) + 1;
        int col = ed.caret - ed.lineStart(ed.lineOf(ed.caret)) + 1;
        String pos = L.t("行 ") + line + L.t(" · 列 ") + col;
        p.setTextSize(13 * d);
        p.setColor(Ui.ACCENT);
        float pw = p.measureText(pos);
        float px = cx - 14 * d - pw;
        c.drawText(pos, px, barH * 0.62f, p);

        // 文件名 + 路径（占位在标题与行列之间）
        float rightLimit = px - 18 * d;
        String name = ed.file.getName();
        p.setColor(Ui.TXT);
        p.setTypeface(Ui.FB);
        p.setTextSize(14.5f * d);
        float nameW = Math.min(rightLimit - x, p.measureText(name) + 12 * d);
        if (nameW > 30 * d) {
            c.drawText(Ui.fit(p, name, nameW - 10 * d), x, barH * 0.62f, p);
            x += nameW + 8 * d;
        }
        String path = ed.file.getParent();
        if (path != null && rightLimit - x > 60 * d) {
            p.setTypeface(Ui.F);
            p.setTextSize(11 * d);
            p.setColor(Ui.TXT_FAINT);
            c.drawText(Ui.fit(p, path, rightLimit - x), x, barH * 0.62f, p);
        }
    }

    private void drawCard(Canvas c) {
        // 卡片
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        Ui.rr(c, new RectF(cardL, cardT, cardR, cardB), 14 * d, 14 * d, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.2f * d);
        p.setColor(LINE);
        Ui.rr(c, new RectF(cardL, cardT, cardR, cardB), 14 * d, 14 * d, p);
        p.setStyle(Paint.Style.FILL);

        float gutTop = cardT + 10 * d, gutBot = cardB - footH - 2 * d;
        p.setColor(GUT);
        Ui.rr(c, new RectF(gutL, gutTop, gutR, Math.max(gutTop + 10, gutBot)), 8 * d, 8 * d, p);

        if (ed.length() == 0) {
            p.setTypeface(Ui.F);
            p.setTextSize(12.5f * d);
            p.setColor(Ui.TXT_FAINT);
            c.drawText(L.t("（空文件）直接点键盘开始输入"), textX, textTop + lh * 0.7f, p);
        }

        int selS = ed.hasSelection() ? ed.selStart() : -1;
        int selE = ed.hasSelection() ? ed.selEnd() : -1;
        int caretLine = ed.lineOf(ed.caret);

        int endRow = Math.min(totalRows, topRow + rowsVisible);
        c.save();
        c.clipRect(cardL + 4 * d, cardT + 4 * d, cardR - 4 * d, cardB - footH);
        for (int vr = topRow; vr < endRow; vr++) {
            rowInfo(vr, tmp);
            int line = tmp[0], ci = tmp[1], startCell = tmp[2];
            boolean firstRow = vr == lineRowStart[line];
            float rowTop = textTop + (vr - topRow) * lh;
            float rowBot = rowTop + lh;
            int le = ed.lineEnd(line);

            // 当前行高亮
            if (line == caretLine) {
                p.setColor(CUR_LINE);
                Ui.rr(c, new RectF(gutR + 3 * d, rowTop + 1 * d, cardR - 14 * d, rowBot - 1 * d), 6 * d, 6 * d, p);
            }

            // 本例可见字符范围 + 格子数
            int ce = ci, used = 0;
            int cellAtStart = startCell;
            while (ce < le && used < cpr) {
                int wc = cellOf(ed.charAt(ce));
                used += wc;
                ce++;
            }
            int cellAtEnd = startCell + used;

            // 选区高亮（按格子映射到屏幕）
            if (selS >= 0 && selE > ci && selS < ce) {
                int a = Math.max(selS, ci), b = Math.min(selE, ce);
                int cellA = cellsBeforeInLine(line, a) - startCell;
                int cellB = cellsBeforeInLine(line, b) - startCell;
                if (cellA < 0) cellA = 0;
                if (cellB > used) cellB = used;
                if (cellB > cellA) {
                    p.setColor(SEL_BG);
                    c.drawRect(textX + cellA * cellW, rowTop + 2 * d,
                            textX + cellB * cellW, rowBot - 2 * d, p);
                }
            }

            // 行号槽
            if (firstRow) {
                if (ed.isLineDirty(line)) {
                    p.setColor(Ui.MARK);
                    Ui.rr(c, new RectF(gutL + 4 * d, rowTop + 5 * d, gutL + 7.5f * d, rowBot - 5 * d),
                            2 * d, 2 * d, p);
                }
                p.setTypeface(line == caretLine ? Ui.FB : Ui.F);
                p.setTextSize(10.5f * d);
                p.setColor(line == caretLine ? Ui.ACCENT : Ui.TXT_FAINT);
                p.setTextAlign(Paint.Align.RIGHT);
                c.drawText(String.valueOf(line + 1), gutR - 9 * d, rowTop + baseOffNum, p);
                p.setTextAlign(Paint.Align.LEFT);
            } else {
                p.setTypeface(Ui.F);
                p.setTextSize(10 * d);
                p.setColor(0xFFB6C0CC);
                p.setTextAlign(Paint.Align.RIGHT);
                c.drawText("↳", gutR - 10 * d, rowTop + baseOffNum, p);
                p.setTextAlign(Paint.Align.LEFT);
            }

            // 正文
            if (ce > ci) {
                String slice = ed.lineText(line).substring(ci - ed.lineStart(line), ce - ed.lineStart(line));
                if (slice.indexOf('\t') >= 0) slice = slice.replace("\t", "    ");
                p.setTypeface(Ui.FM);
                p.setTextSize(ts);
                p.setColor(Ui.TXT);
                c.drawText(slice, textX, rowTop + baseOff, p);
            }
        }

        // 光标
        if (ed != null) {
            int cr = caretRow();
            if (cr >= topRow && cr < topRow + rowsVisible) {
                boolean show = ed.hasSelection() ? false : caretOn;
                if (show) {
                    float cx = textX + caretCellInRow() * cellW;
                    float ry = textTop + (cr - topRow) * lh;
                    p.setColor(Ui.ACCENT);
                    c.drawRect(cx, ry + 3 * d, cx + 2.4f * d, ry + lh - 3 * d, p);
                }
            }
        }
        c.restore();

        // 选区操作胶囊
        if (ed.hasSelection()) drawPill(c);
    }

    private void drawPill(Canvas c) {
        String[] ids = {"cut", "copy", "paste", "all", "cancel"};
        String[] labels = {L.t("剪切"), L.t("复制"), L.t("粘贴"), L.t("全选"), L.t("取消")};
        boolean ro = ed.isReadOnly();
        boolean pasteOk = !ro && TextEditor.clipboard != null && !TextEditor.clipboard.isEmpty();
        p.setTypeface(Ui.FB);
        p.setTextSize(12.5f * d);
        float padX = 14 * d, gap = 4 * d, bh = 34 * d;
        float[] ws = new float[ids.length];
        float total = 0;
        for (int i = 0; i < ids.length; i++) {
            ws[i] = p.measureText(labels[i]) + padX * 2;
            total += ws[i] + (i > 0 ? gap : 0);
        }
        float x = (cardL + cardR) / 2f - total / 2f;
        float y = cardB - footH - bh - 8 * d;
        // 背板
        p.setColor(0xFFFFFFFF);
        Ui.rr(c, new RectF(x - 6 * d, y - 5 * d, x + total + 6 * d, y + bh + 5 * d), (bh + 10 * d) / 2f, (bh + 10 * d) / 2f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.4f * d);
        p.setColor(LINE);
        Ui.rr(c, new RectF(x - 6 * d, y - 5 * d, x + total + 6 * d, y + bh + 5 * d), (bh + 10 * d) / 2f, (bh + 10 * d) / 2f, p);
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < ids.length; i++) {
            boolean enabled = !("cut".equals(ids[i]) && ro) && !("paste".equals(ids[i]) && !pasteOk);
            p.setColor(enabled ? Ui.ACCENT : 0xFFB6C0CC);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(labels[i], x + ws[i] / 2f, y + bh * 0.66f, p);
            p.setTextAlign(Paint.Align.LEFT);
            pillHits.add(new float[]{x, y, x + ws[i], y + bh});
            pillIds.add(ids[i]);
            x += ws[i] + gap;
        }
    }

    private void drawFoot(Canvas c) {
        float y = cardB - 8 * d;
        p.setTypeface(Ui.F);
        p.setTextSize(10.5f * d);
        p.setColor(Ui.TXT_FAINT);
        String left = (ed.encName == null ? "UTF-8" : ed.encName) + (ed.bom ? " BOM" : "") + " · " + ("\r\n".equals(ed.eol) ? "CRLF" : "LF") + L.t(" · 软换行开");
        c.drawText(left, cardL + 14 * d, y, p);

        String right;
        int rc = Ui.TXT_SUB;
        if (ed.isReadOnly()) {
            right = ed.readOnlyReason + L.t(" · 选中可复制");
            rc = Ui.MARK;
        } else if (ed.isDirty()) {
            right = L.t("已改 ") + ed.dirtyLines() + L.t(" 行 · 保存后覆盖原文件");
            rc = Ui.MARK;
        } else {
            right = L.t("按 Y 或点下屏「保存」写入原文件");
            rc = Ui.TXT_FAINT;
        }
        p.setTextAlign(Paint.Align.RIGHT);
        p.setColor(rc);
        c.drawText(right, cardR - 14 * d, y, p);

        String mid = L.t("第 ") + (ed.lineOf(ed.caret) + 1) + L.t(" 行 · 第 ") + (ed.caret - ed.lineStart(ed.lineOf(ed.caret)) + 1)
                + L.t(" 列 · 共 ") + ed.lineCount() + L.t(" 行 · ") + FileOps.sizeText(ed.origBytes())
                + " → " + FileOps.sizeText(ed.bytesNow());
        p.setColor(Ui.TXT_SUB);
        float midW = p.measureText(mid);
        float rw = p.measureText(right);
        float lw = p.measureText(left);
        float mx = (cardL + cardR) / 2f - midW / 2f;
        if (mx > cardL + 14 * d + lw + 14 * d && mx + midW < cardR - 14 * d - rw - 14 * d) {
            p.setTextAlign(Paint.Align.LEFT);
            c.drawText(mid, mx, y, p);
        }
        p.setTextAlign(Paint.Align.LEFT);
    }

    /* ---------- 触摸：点按定位 / 拖动选字 / 胶囊按钮 ---------- */

    private int offsetAt(float x, float y) {
        int vr = topRow + (int) ((y - textTop) / lh);
        if (vr < 0) vr = 0;
        if (vr > totalRows - 1) vr = totalRows - 1;
        rowInfo(vr, tmp);
        int line = tmp[0], ci = tmp[1], startCell = tmp[2];
        int col = Math.round((x - textX) / cellW);
        if (col < 0) col = 0;
        int le = ed.lineEnd(line);
        String lt = ed.lineText(line);
        int ls = ed.lineStart(line);
        int cur = ci, rel = ci - ls, cells = 0;
        while (cur < le && cells < col) {
            cells += cellOf(lt.charAt(rel));
            cur++;
            rel++;
        }
        return cur;
    }

    private void doPill(String id) {
        if (ed == null) return;
        if ("cut".equals(id)) {
            if (ed.isReadOnly()) { notice(L.t("只读文件，不能剪切"), true); return; }
            if (ed.cut()) notice(L.t("已剪切 ") + TextEditor.clipboard.length() + L.t(" 字符，可粘贴或撤销"), false);
        } else if ("copy".equals(id)) {
            String s = ed.copy();
            if (!s.isEmpty()) notice(L.t("已复制 ") + s.length() + L.t(" 字符"), false);
        } else if ("paste".equals(id)) {
            if (ed.isReadOnly()) { notice(L.t("只读文件，不能粘贴"), true); return; }
            if (TextEditor.clipboard == null || TextEditor.clipboard.isEmpty()) { notice(L.t("剪贴板为空"), true); return; }
            ed.paste();
        } else if ("all".equals(id)) {
            ed.selectAll();
        } else if ("cancel".equals(id)) {
            ed.clearSelection();
        }
        kickCaret();
        invalidate();
        if (listener != null) listener.onChanged(true);
    }

    private void notice(String s, boolean err) {
        if (listener != null) listener.onNotice(s, err);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (ed == null) return true;
        int action = e.getActionMasked();
        float x = e.getX(), y = e.getY();
        if (action == MotionEvent.ACTION_DOWN) {
            for (int i = pillIds.size() - 1; i >= 0; i--) {
                float[] r = pillHits.get(i);
                if (x >= r[0] && x <= r[2] && y >= r[1] && y <= r[3]) {
                    doPill(pillIds.get(i));
                    return true;
                }
            }
            if (y >= textTop - 4 * d && y <= cardB - footH && x >= cardL && x <= cardR) {
                int off = offsetAt(x, y);
                anchorPos = off;
                ed.setCaret(off);
                dragging = false;
                downX = x;
                downY = y;
                kickCaret();
                invalidate();
                if (listener != null) listener.onChanged(false);
            }
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (anchorPos >= 0) {
                if (!dragging && (Math.abs(x - downX) > 6 * d || Math.abs(y - downY) > 6 * d)) dragging = true;
                if (dragging) {
                    int off = offsetAt(x, y);
                    ed.select(anchorPos, off);
                    caretOn = true;
                    invalidate();
                    if (listener != null) listener.onChanged(false);
                }
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            anchorPos = -1;
            dragging = false;
            invalidate();
            return true;
        }
        return true;
    }

    String debugState() {
        return String.format(Locale.ROOT, "rows=%d top=%d caret=%d", totalRows, topRow, ed == null ? -1 : ed.caret);
    }
}
