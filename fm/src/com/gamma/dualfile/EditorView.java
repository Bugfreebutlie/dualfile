package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 下屏（display 1）· 文本编辑操作台（v1.8）：标题栏 + 工具条 + 常用符号条 + 光标移动条 + 自绘键盘 + 底栏提示。
 * 触摸为主：点键即输入；⇧ 单击临时大写、双击锁大写；?123 切符号层；点住 ⌫ 连删；光标条点一下移 1 字/1 行、按住连移。
 * 「有未保存修改」时整屏切成三选确认：保存并退出 / 放弃修改 / 继续编辑。
 * 自绘键盘，不走系统 IME（这台机器上系统 IME 会卡死 SurfaceFlinger）。
 */
final class EditorView extends View {

    interface Listener {
        void onType(String s);
        void onBackspace();
        void onSave();
        void onUndo();
        void onRedo();
        void onPaste();
        void onExit();
        void onConfirm(int which);
        /** 光标条：0 左移一字 · 1 右移一字 · 2 上一行 · 3 下一行 · 4 行首 · 5 行尾。 */
        void onMove(int kind);
    }

    private static final String[] ROW_LOWER = {
            "1234567890", "qwertyuiop", "asdfghjkl-", "zxcvbnm._/"
    };
    private static final String[] ROW_SYM = {
            "1234567890", "!@#$%^&*()", "[]{}<>+=_-", "\"';:,./?\\|"
    };
    private static final String[] QUICK = {"=", "\"", "'", "[", "]", "{", "}", "#"};
    /** 光标条：标签 + kind（0 左 1 右 2 上 3 下 4 行首 5 行尾）。 */
    private static final String[] CARET_LABELS = {L.t("← 字"), L.t("字 →"), L.t("↑ 行"), L.t("↓ 行"), L.t("行首"), L.t("行尾")};
    private static final int[] CARET_KINDS = {0, 1, 2, 3, 4, 5};

    private static final class Key {
        float l, t, r, b;
        String label, cmd, arg;
        int style;          // 0 字符键 1 功能键 2 工具普通 3 工具主色 4 工具禁用 5 工具次色 6/7/8 确认项 9 符号条
        boolean enabled = true;
        boolean active;
        boolean focused;
    }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Pix px = new Pix();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Key> keys = new ArrayList<>();
    private float d;

    private TextEditor ed;
    private Listener listener;

    private int layer;        // 0 字母数字层，1 符号层
    private int shift;        // 0 关，1 单击临时，2 锁定
    private long lastShiftAt;

    private boolean confirmMode;
    private int confirmIdx;

    private String notice;
    private boolean noticeErr;
    private long noticeUntil;
    private String holdCmd;

    private float headerH, toolTop, toolH, quickTop, quickH, caretTop, caretH, kbTop, kbBot, rowH, rowGap, colGap, pad, footH;

    private final Runnable holdRun = new Runnable() {
        public void run() {
            if (holdCmd == null) return;
            if (holdCmd.startsWith("move:")) {
                int kind;
                try { kind = Integer.parseInt(holdCmd.substring(5)); } catch (Exception e) { stopHold(); return; }
                if (listener != null) listener.onMove(kind);
                ui.postDelayed(this, 70);
                return;
            }
            if (!"backspace".equals(holdCmd)) return;
            if (listener != null) listener.onBackspace();
            ui.postDelayed(this, 85);
        }
    };
    private final Runnable noticeClear = new Runnable() {
        public void run() {
            notice = null;
            invalidate();
        }
    };

    EditorView(Context c) {
        super(c);
        d = Ui.dens(getContext());
        setFocusable(false);
    }

    void setListener(Listener l) { listener = l; }

    void setModel(TextEditor e) {
        ed = e;
        layer = 0;
        shift = 0;
        confirmMode = false;
        confirmIdx = 0;
        notice = null;
        stopHold();
        ui.removeCallbacks(noticeClear);
        invalidate();
    }

    /* ---------- 确认态（供 FileMainActivity 调用） ---------- */

    boolean isConfirm() { return confirmMode; }

    void setConfirm(boolean on) {
        confirmMode = on;
        confirmIdx = 0;
        stopHold();
        invalidate();
    }

    int confirmIndex() { return confirmIdx; }

    void confirmMove(int dir) {
        confirmIdx = ((confirmIdx + dir) % 3 + 3) % 3;
        invalidate();
    }

    void setNotice(String s, boolean err) {
        notice = s;
        noticeErr = err;
        noticeUntil = SystemClock.uptimeMillis() + 3200;
        ui.removeCallbacks(noticeClear);
        ui.postDelayed(noticeClear, 3300);
        invalidate();
    }

    void clearNotice() {
        notice = null;
        ui.removeCallbacks(noticeClear);
        invalidate();
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        stopHold();
        ui.removeCallbacks(noticeClear);
    }

    private void stopHold() {
        holdCmd = null;
        ui.removeCallbacks(holdRun);
    }

    private void startHold(String cmd) {
        holdCmd = cmd;
        ui.removeCallbacks(holdRun);
        ui.postDelayed(holdRun, 420);
    }

    /* ---------- 布局 ---------- */

    private void layout(int w, int h) {
        d = Ui.densPx(w, h);   // 按 View 真实像素自适应
        px.d = d;
        pad = w * 0.013f;
        colGap = w * 0.007f;
        headerH = h * 0.060f;
        toolTop = headerH + h * 0.008f;
        toolH = h * 0.090f;
        quickTop = toolTop + toolH + h * 0.010f;
        quickH = h * 0.056f;
        caretTop = quickTop + quickH + h * 0.009f;
        caretH = h * 0.068f;
        kbTop = caretTop + caretH + h * 0.011f;
        footH = h * 0.050f;
        kbBot = h - footH - h * 0.012f;
        rowGap = h * 0.008f;
        rowH = (kbBot - kbTop - 4 * rowGap) / 5f;
    }

    /* ---------- 绘制 ---------- */

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0 || ed == null) return;
        layout(w, h);
        keys.clear();
        if (notice != null && SystemClock.uptimeMillis() > noticeUntil) notice = null;

        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.F);
        c.drawColor(Ui.BG);

        drawHeader(c, w, h);
        if (confirmMode) {
            drawConfirm(c, w, h);
            return;
        }
        drawToolbar(c, w, h);
        drawQuick(c, w, h);
        drawCaretBar(c, w, h);
        drawKeyboard(c, w, h);
        drawFooter(c, w, h);
    }

    private void drawHeader(Canvas c, int w, int h) {
        px.p.setStyle(Paint.Style.FILL);
        px.p.setColor(Ui.BAR);
        c.drawRect(0, 0, w, headerH, px.p);
        px.p.setColor(Ui.INK);
        c.drawRect(0, headerH - 3.5f, w, headerH, px.p);

        float ts = Math.min(18 * d, headerH - 10 * d);
        float hx = pad + 2 * d;
        px.tile(c, hx, (headerH - ts) / 2f, ts, Ui.ACCENT, 0xFFFFFFFF, "▸");
        float x = hx + ts + 10 * d;

        String chip;
        int cbg, cfg;
        if (ed.isReadOnly()) {
            chip = L.t("只读");
            cbg = Ui.BTN;
            cfg = Ui.TXT_SUB;
        } else if (ed.isDirty()) {
            chip = L.t("● 未保存");
            cbg = 0xFFFFE8C4;
            cfg = 0xFFB45309;
        } else {
            chip = L.t("● 已保存");
            cbg = Ui.OK_BG;
            cfg = Ui.OK;
        }
        float chipFs = h * 0.0195f;
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(chipFs);
        float chipW = px.p.measureText(chip) + 16 * d;
        float chipRight = w - pad - 2 * d;
        float chipCy = headerH * 0.5f;
        px.tagRight(c, chip, chipRight, chipCy, 160 * d, cbg, cfg);

        // 行 / 列号：贴在状态标签左侧
        int lineNo = ed.lineOf(ed.caret);
        String pos = L.t("行 ") + (lineNo + 1) + L.t(" · 列 ") + (ed.caret - ed.lineStart(lineNo) + 1);
        float posFs = h * 0.0205f;
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(posFs);
        float posW = px.p.measureText(pos);
        float posRight = chipRight - chipW - 12 * d;
        px.text(c, pos, posRight, chipCy, posFs, Ui.ACCENT, Paint.Align.RIGHT);

        float fs = h * 0.0235f;
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(fs);
        float maxW = Math.max(40 * d, Math.min(w * 0.42f, posRight - posW - 14 * d - x));
        px.text(c, Ui.fit(px.p, L.t("编辑 · ") + ed.file.getName(), maxW), x, chipCy, fs, Ui.TXT,
                Paint.Align.LEFT, true);
    }

    private void drawToolbar(Canvas c, int w, int h) {
        boolean ro = ed.isReadOnly();
        boolean pasteOk = !ro && TextEditor.clipboard != null && !TextEditor.clipboard.isEmpty();
        String[] labels = {L.t("保存 Y"), L.t("撤销 L1"), L.t("重做 R1"), L.t("粘贴 L3"), L.t("退出 B")};
        String[] cmds = {"save", "undo", "redo", "paste", "exit"};
        boolean[] en = {
                !ro && ed.isDirty(),
                ed.canUndo(),
                ed.canRedo(),
                pasteOk,
                true
        };
        float gap = colGap;
        float bw = (w - 2 * pad - 4 * gap) / 5f;
        float fs = h * 0.0255f;
        for (int i = 0; i < 5; i++) {
            float x = pad + i * (bw + gap);
            int style;
            if (!en[i]) style = 4;
            else if (i == 0) style = 3;
            else style = 2;
            Key k = new Key();
            k.l = x; k.t = toolTop; k.r = x + bw; k.b = toolTop + toolH;
            k.label = labels[i]; k.cmd = cmds[i]; k.style = style; k.enabled = en[i];
            keys.add(k);
            drawKey(c, k, fs);
        }
    }

    private void drawQuick(Canvas c, int w, int h) {
        float gap = colGap;
        float kw = (w - 2 * pad - (QUICK.length - 1) * gap) / QUICK.length;
        float fs = h * 0.027f;
        for (int i = 0; i < QUICK.length; i++) {
            float x = pad + i * (kw + gap);
            Key k = new Key();
            k.l = x; k.t = quickTop; k.r = x + kw; k.b = quickTop + quickH;
            k.label = QUICK[i]; k.cmd = "char"; k.arg = QUICK[i]; k.style = 9;
            keys.add(k);
            drawKey(c, k, fs);
        }
    }

    /** 光标条：点一下移 1 字/1 行，按住连续移动（70ms 一步）。 */
    private void drawCaretBar(Canvas c, int w, int h) {
        float gap = colGap;
        int n = CARET_LABELS.length;
        float kw = (w - 2 * pad - (n - 1) * gap) / n;
        float fs = h * 0.026f;
        for (int i = 0; i < n; i++) {
            float x = pad + i * (kw + gap);
            Key k = new Key();
            k.l = x; k.t = caretTop; k.r = x + kw; k.b = caretTop + caretH;
            k.label = CARET_LABELS[i]; k.cmd = "move"; k.arg = String.valueOf(CARET_KINDS[i]);
            k.style = 10;
            keys.add(k);
            drawKey(c, k, fs);
        }
    }

    private void drawKeyboard(Canvas c, int w, int h) {
        String[] rows = layer == 1 ? ROW_SYM : ROW_LOWER;
        float kw = (w - 2 * pad - 9 * colGap) / 10f;
        float fs = h * 0.0295f;
        for (int r = 0; r < 4; r++) {
            float y = kbTop + r * (rowH + rowGap);
            String src = rows[r];
            for (int col = 0; col < 10; col++) {
                String lab = String.valueOf(src.charAt(col));
                boolean letter = Character.isLetter(lab.charAt(0));
                if (layer == 0 && shift > 0 && r >= 1 && letter) lab = lab.toUpperCase(Locale.ROOT);
                float x = pad + col * (kw + colGap);
                Key k = new Key();
                k.l = x; k.t = y; k.r = x + kw; k.b = y + rowH;
                k.label = lab; k.cmd = "char"; k.arg = lab; k.style = 0;
                keys.add(k);
                drawKey(c, k, letter ? fs * 1.08f : fs);
            }
        }
        // 功能行：?123 / ⇧ / 空格 / Tab / ⌫ / ↵
        float[] weights = {1.02f, 0.98f, 1.36f, 1.0f, 1.14f, 1.32f};
        float avail = w - 2 * pad - 5 * colGap;
        float sum = 0;
        for (float wt : weights) sum += wt;
        float y = kbTop + 4 * (rowH + rowGap);
        String[] cmds = {"layer", "shift", "space", "tab", "backspace", "newline"};
        String[] labs = {
                layer == 1 ? "ABC" : "?123",
                shift == 2 ? L.t("⇪ 锁定") : "⇧",
                L.t("空格"), "Tab", L.t("← 删"), L.t("↵ 换行")
        };
        float ffs = h * 0.024f;
        float x = pad;
        for (int i = 0; i < 6; i++) {
            float bw = avail * weights[i] / sum;
            Key k = new Key();
            k.l = x; k.t = y; k.r = x + bw; k.b = y + rowH;
            k.label = labs[i]; k.cmd = cmds[i]; k.style = 1;
            if (i == 0) k.active = layer == 1;
            if (i == 1) { k.active = shift > 0; if (layer == 1) k.enabled = false; }
            keys.add(k);
            drawKey(c, k, ffs);
            x += bw + colGap;
        }
    }

    private void drawFooter(Canvas c, int w, int h) {
        float fy = h - footH;
        p.setColor(Ui.BAR);
        c.drawRect(0, fy, w, h, p);
        p.setColor(Ui.INK);
        c.drawRect(0, fy, w, fy + 3.5f, p);
        float fs = h * 0.0205f;
        p.setTextSize(fs);
        p.setTypeface(Ui.F);
        float base = fy + footH * 0.66f + 2 * d;
        if (notice != null) {
            p.setTypeface(Ui.FB);
            p.setColor(noticeErr ? Ui.BTN_DANGER : Ui.OK);
            c.drawText(Ui.fit(p, notice, w - 2 * pad), pad + 2 * d, base, p);
            return;
        }
        String hint = ed.isReadOnly()
                ? L.t("只读：点按定位 / 拖选后复制 · 光标条 / 方向键移光标 · B 退出")
                : L.t("点键输入 · 光标条 / 方向键移光标(可按住) · A 换行 · X 退格 · L1/R1 撤销重做 · Y 保存 · B 退出");
        p.setColor(Ui.TXT_SUB);
        c.drawText(Ui.fit(p, hint, w - 2 * pad), pad + 2 * d, base, p);
    }

    private void drawConfirm(Canvas c, int w, int h) {
        float cx = w / 2f;
        px.text(c, L.t("有未保存的修改"), cx, headerH + h * 0.145f, h * 0.048f, Ui.TXT, Paint.Align.CENTER, true);
        px.autoText(c, L.t("保存并退出 = 写回原文件　·　放弃修改 = 丢失本次编辑"), cx, headerH + h * 0.215f,
                w * 0.86f, h * 0.0235f, h * 0.016f, Ui.TXT_SUB, Paint.Align.CENTER);

        String[] labels = {L.t("保存并退出"), L.t("放弃修改（不保存）"), L.t("继续编辑")};
        String[] subs = {L.t("写回原文件"), L.t("丢失本次修改"), L.t("回到文本继续写")};
        String[] badges = {"Y", "", "B"};
        String[] icons = {"Y", "×", "▸"};
        int[] tileCol = {0xFF2FBF71, 0xFFE5484D, 0xFF3B6FE0};
        boolean[] danger = {false, true, false};

        float bw = w * 0.64f, bh = h * 0.108f, gap = h * 0.024f;
        float x = cx - bw / 2f, y = headerH + h * 0.255f;
        float fs = h * 0.030f;
        for (int i = 0; i < 3; i++) {
            Key k = new Key();
            k.l = x; k.t = y; k.r = x + bw; k.b = y + bh;
            k.label = labels[i]; k.cmd = "confirm"; k.arg = String.valueOf(i);
            k.style = 6 + i; k.focused = confirmIdx == i;
            keys.add(k);
            drawConfirmCard(c, k, labels[i], subs[i], badges[i], icons[i], tileCol[i], danger[i], fs);
            y += bh + gap;
        }

        float fy = h - footH;
        p.setColor(Ui.BAR);
        c.drawRect(0, fy, w, h, p);
        p.setColor(Ui.INK);
        c.drawRect(0, fy, w, fy + 3.5f, p);
        px.autoText(c, L.t("↑↓ / ←→ 选择　·　A 确认　·　B 继续编辑（上屏文本仍在）"), cx,
                fy + footH * 0.5f, w - 2 * pad, h * 0.0205f, h * 0.015f, Ui.TXT_SUB, Paint.Align.CENTER);
    }

    private void drawConfirmCard(Canvas c, Key k, String label, String sub, String badge,
                                 String icon, int tileColor, boolean danger, float fs) {
        boolean sel = k.focused;
        float cy = (k.t + k.b) / 2f;
        float hgt = k.b - k.t;
        px.card(c, k.l, k.t, k.r, k.b, Ui.CARD, sel, danger, 4f);
        float ts = Math.min(22 * d, hgt - 14 * d);
        px.tile(c, k.l + 12 * d, cy - ts / 2f, ts, tileColor, 0xFFFFFFFF, icon);
        float tx = k.l + 12 * d + ts + 12 * d;
        float rx = k.r - 14 * d;

        // 右侧：按键徽标（有的话）+ 说明标签
        if (badge != null && !badge.isEmpty()) {
            float ks = 22 * d;
            float bx = rx - ks, by = cy - ks / 2f;
            px.shadow(c, bx, by, bx + ks, by + ks, Ui.SHADOW, 2.5f);
            px.fillBox(c, bx, by, bx + ks, by + ks, Ui.CARD_DIM, Ui.INK, 2.5f);
            px.text(c, badge, bx + ks / 2f, cy, 11.5f * d, sel ? (danger ? Ui.BTN_DANGER : Ui.ACCENT) : Ui.TXT_SUB,
                    Paint.Align.CENTER, true);
            rx = bx - 10 * d;
        }
        float hw = px.tagRight(c, sub, rx, cy, 150 * d, Ui.CARD_DIM,
                sel ? (danger ? Ui.BTN_DANGER : Ui.ACCENT) : Ui.TXT_SUB);
        float maxW = Math.max(40 * d, rx - hw - 12 * d - tx);
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(fs);
        px.text(c, Ui.fit(px.p, label, maxW), tx, cy, fs, danger ? Ui.BTN_DANGER : Ui.TXT, Paint.Align.LEFT, true);
    }

    private void drawKey(Canvas c, Key k, float fs) {
        int fill, fg, shadowCol;
        boolean bold = false;
        switch (k.style) {
            case 0: fill = Ui.CARD; fg = Ui.TXT; shadowCol = Ui.SHADOW; break;
            case 1: fill = Ui.BTN; fg = Ui.TXT; bold = true; shadowCol = Ui.SHADOW; break;
            case 2: fill = Ui.BTN; fg = Ui.TXT; bold = true; shadowCol = Ui.SHADOW; break;
            case 3: fill = Ui.BTN_PRIMARY; fg = Ui.ON_ACCENT; bold = true; shadowCol = Ui.ACCENT; break;
            case 4: fill = Ui.BTN_SOFT; fg = 0xFFA9B3BF; bold = true; shadowCol = Ui.SHADOW; break;
            case 5: fill = Ui.BTN_SOFT; fg = Ui.TXT_SUB; bold = true; shadowCol = Ui.SHADOW; break;
            case 9: fill = Ui.CARD_DIM; fg = Ui.ACCENT; bold = true; shadowCol = Ui.SHADOW; break;
            case 10: fill = Ui.CARD_SEL; fg = Ui.ACCENT; bold = true; shadowCol = Ui.SHADOW; break;
            default: fill = Ui.CARD; fg = Ui.ACCENT; bold = true; shadowCol = Ui.SHADOW; break;
        }
        if (k.active && k.style <= 2) { fill = Ui.ACCENT; fg = Ui.ON_ACCENT; shadowCol = Ui.ACCENT; }
        if (k.style == 1 && !k.enabled) { fill = Ui.BTN_SOFT; fg = 0xFFA9B3BF; shadowCol = Ui.SHADOW; }
        px.shadow(c, k.l, k.t, k.r, k.b, shadowCol, 3f);
        px.fillBox(c, k.l, k.t, k.r, k.b, fill, Ui.INK, 2.5f);
        px.p.setTypeface(bold ? Ui.FB : Ui.F);
        px.p.setTextSize(fs);
        String show = Ui.fit(px.p, k.label, (k.r - k.l) - 10 * d);
        px.text(c, show, (k.l + k.r) / 2f, (k.t + k.b) / 2f, fs, fg, Paint.Align.CENTER, bold);
    }

    /* ---------- 触摸 ---------- */

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            float x = e.getX(), y = e.getY();
            for (int i = keys.size() - 1; i >= 0; i--) {
                Key k = keys.get(i);
                if (x >= k.l && x <= k.r && y >= k.t && y <= k.b) {
                    if (k.enabled) press(k);
                    return true;
                }
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            stopHold();
            return true;
        }
        return true;
    }

    private void press(Key k) {
        if (listener == null) return;
        String cmd = k.cmd;
        if ("char".equals(cmd)) {
            if (layer == 0 && shift == 1) {
                String c = k.arg;
                if (!c.isEmpty() && Character.isLetter(c.charAt(0))) {
                    shift = 0;
                    invalidate();
                }
            }
            listener.onType(k.arg);
            return;
        }
        if ("layer".equals(cmd)) {
            layer = 1 - layer;
            invalidate();
            return;
        }
        if ("shift".equals(cmd)) {
            long now = SystemClock.uptimeMillis();
            if (shift == 1) shift = (now - lastShiftAt < 380) ? 2 : 0;
            else if (shift == 2) shift = 0;
            else shift = 1;
            lastShiftAt = now;
            invalidate();
            return;
        }
        if ("space".equals(cmd)) { listener.onType(" "); return; }
        if ("tab".equals(cmd)) { listener.onType("\t"); return; }
        if ("newline".equals(cmd)) { listener.onType("\n"); return; }
        if ("backspace".equals(cmd)) { listener.onBackspace(); startHold("backspace"); return; }
        if ("save".equals(cmd)) { listener.onSave(); return; }
        if ("undo".equals(cmd)) { listener.onUndo(); return; }
        if ("redo".equals(cmd)) { listener.onRedo(); return; }
        if ("paste".equals(cmd)) { listener.onPaste(); return; }
        if ("exit".equals(cmd)) { listener.onExit(); return; }
        if ("move".equals(cmd)) {
            int kind;
            try { kind = Integer.parseInt(k.arg); } catch (Exception e) { return; }
            listener.onMove(kind);
            startHold("move:" + kind);
            return;
        }
        if ("confirm".equals(cmd)) {
            try { listener.onConfirm(Integer.parseInt(k.arg)); } catch (Exception ignored) {}
        }
    }
}
