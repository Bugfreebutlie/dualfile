package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/**
 * 自绘文本输入面板（重命名 / 新建文件夹 / 搜索 / 压缩包名；下屏，v1.28 像素卡片式改版）。
 *
 * 为什么不用系统 AlertDialog + EditText + 软键盘：
 * 这台双屏机上只要系统 IME 弹出，SurfaceFlinger 的 buffer 就卡住
 * （RenderThread 卡在 dequeueBuffer），整个 App 直接冻死、BACK 都没反应。
 * 所以输入法也自己画：方向键移动、A 输入、B 取消，完全不走系统 IME。
 *
 * v1.41：开放光标编辑（触摸 + 方向键两套等价操作）
 *  - 文本框成为方向键可达的一行：字母区按 ↑ 逐行上移（数字行再按 ↑ 到文本框）；有初始文本
 *    （重命名 / 压缩包名）打开时默认落在文本框，←→ 直接移动光标，A 切回字母区续输。
 *  - 触摸文本框可点按 / 拖动，把光标吸到最近字缝；长名字自动横向滚动，光标始终可见。
 *  - 支持光标处插入、退格删光标前一位（X 或「←删」），新增「大写」切换与「清空」键。
 *
 * 布局：暖纸面板 + 主蓝标题栏 + 白色文本框卡片 + 字符键盘（4 行字符 + 1 行功能键，都是墨框像素键）
 * + 底栏提示。选中键浅蓝底 + 左侧主蓝竖条 + 主蓝硬投影；「确定」键主蓝底白字。
 */
final class TextInputView extends View {

    interface Listener {
        void onConfirm(String text);
        void onCancel();
    }

    private static final String[] CHAR_ROWS = {
            "1234567890",
            "qwertyuiop",
            "asdfghjkl-",
            "zxcvbnm._/"
    };
    private static final String[] SPECIAL = {L.t("大写"), L.t("清空"), L.t("空格"), L.t("←删"), L.t("取消"), L.t("确定")};
    private static final float[] SPECIAL_W = {0.9f, 0.9f, 1.25f, 1.0f, 1.05f, 1.15f};
    private static final int ROW_FIELD = -1;

    private final Pix px = new Pix();
    private Listener listener;
    private String title = L.t("输入");
    private String hint = "";
    private final StringBuilder buf = new StringBuilder();

    private int row = 1, col = 0;          // row=-1 文本框(光标)，0..3 字符行，4 功能行
    private int caret = 0;                 // 光标在 buf 中的位置（0..len）
    private boolean upper = false;         // 大写开关

    // 布局缓存（computeLayout 里算，draw / touch 共用）
    private float gTopH, gFootH, gPadX, gPadV, gTextH, gTextTop, gGridTop, gRowH, gRowGap, gColGap;
    private float gBW, gBH, gX0, gY0, gKeyW;
    // 文本框最近一次绘制状态（触摸定位光标用）
    private float gTextFs = 24f;

    TextInputView(Context c) {
        super(c);
        setFocusable(true);
    }

    void setListener(Listener l) { listener = l; }
    void setTitle(String t) { title = t == null ? L.t("输入") : t; }
    void setHint(String h) { hint = h == null ? "" : h; }

    void setText(String t) {
        buf.setLength(0);
        if (t != null) buf.append(t);
        caret = buf.length();
        invalidate();
    }

    /** 打开面板时复位：有初始内容落到文本框（直接可移光标），空白则落字母区 q。 */
    void resetCursor() {
        caret = buf.length();
        row = buf.length() > 0 ? ROW_FIELD : 1;
        col = 0;
        upper = false;
        invalidate();
    }

    int rowLen(int r) {
        if (r < CHAR_ROWS.length) return CHAR_ROWS[r].length();
        return SPECIAL.length;
    }

    private char keyChar(int r, int c) {
        char ch = CHAR_ROWS[r].charAt(c);
        if (upper && ch >= 'a' && ch <= 'z') ch = (char) (ch - 'a' + 'A');
        return ch;
    }

    private void clampCaret() {
        if (caret < 0) caret = 0;
        if (caret > buf.length()) caret = buf.length();
    }

    void move(int dx, int dy) {
        if (row == ROW_FIELD) {
            // 文本框内：←→ 移光标；↓ 回数字行；↑ 不动（已在最上）
            if (dx < 0) { if (caret > 0) caret--; }
            else if (dx > 0) { if (caret < buf.length()) caret++; }
            if (dy > 0) {
                row = 0;
                if (col >= rowLen(0)) col = rowLen(0) - 1;
            }
            invalidate();
            return;
        }
        if (dy != 0) {
            int nr = Math.max(ROW_FIELD, Math.min(CHAR_ROWS.length, row + dy));
            row = nr;
            if (row >= 0) {
                int len = rowLen(row);
                if (col >= len) col = len - 1;
            }
        }
        if (dx != 0 && row >= 0) {
            int len = rowLen(row);
            col = (col + dx + len) % len;
        }
        invalidate();
    }

    private void insertAtCaret(char ch) {
        clampCaret();
        buf.insert(caret, ch);
        caret++;
        invalidate();
    }

    void confirm() {
        if (row == ROW_FIELD) {
            // 文本框上按 A：切回字母区开始续输（↓ 也可回键盘）
            row = 1;
            col = 0;
            invalidate();
            return;
        }
        if (row < CHAR_ROWS.length) {
            insertAtCaret(keyChar(row, col));
            // 输入后按键光标自动右移一位（到行尾回到行首），连按 A 才能顺出 "qwe" 而不是 "qqq"
            int len = CHAR_ROWS[row].length();
            col = (col + 1) % len;
            invalidate();
            return;
        }
        switch (col) {
            case 0: upper = !upper; invalidate(); break;
            case 1: clearText(); break;
            case 2: insertAtCaret(' '); break;
            case 3: deleteChar(); break;
            case 4: cancel(); break;
            case 5: submit(); break;
        }
    }

    /** 退格：删除光标前一位（X 键 / 点「←删」/ 方向键移到「←删」再按 A）。 */
    void deleteChar() {
        clampCaret();
        if (caret > 0) {
            buf.deleteCharAt(caret - 1);
            caret--;
            invalidate();
        }
    }

    /** 清空当前输入（「清空」键）。 */
    void clearText() {
        if (buf.length() == 0) return;
        buf.setLength(0);
        caret = 0;
        invalidate();
    }

    /** 手柄快捷：Y 直接确定（v1.35 起取消 R1 直达，避免误触） */
    void submit() {
        if (listener != null) listener.onConfirm(buf.toString().trim());
    }

    void cancel() { if (listener != null) listener.onCancel(); }

    private void computeLayout(int w, int h) {
        px.d = Ui.densPx(w, h);
        float d = px.d;
        gBW = Math.round(w * 0.86f);
        gPadX = 12 * d;
        gPadV = 6 * d;
        gTopH = 44 * d;
        gFootH = 27 * d;
        gTextH = 36 * d;
        gColGap = 3 * d;
        gRowGap = 4 * d;
        float chrome = gTopH + gPadV + gTextH + 8 * d + 4 * gRowGap + gPadV + gFootH;
        float avail = h - 12 * d - chrome;
        gRowH = Math.max(24 * d, Math.min(46 * d, avail / 5f));
        gBH = chrome + 5 * gRowH;
        if (gBH > h - 8 * d) gBH = h - 8 * d;
        gX0 = (w - gBW) / 2f;
        gY0 = Math.max(4 * d, (h - gBH) / 2f);
        gTextTop = gY0 + gTopH + gPadV;
        gGridTop = gTextTop + gTextH + 8 * d;
        gKeyW = (gBW - 2 * gPadX - 9 * gColGap) / 10f;
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        computeLayout(w, h);
        float d = px.d;
        c.drawColor(0x99000000);

        px.panel(c, gX0, gY0, gBW, gBH);
        px.header(c, gX0, gY0, gBW, gTopH, 0xFFFFFFFF, Ui.ACCENT, "A", title);

        // 文本框卡片（焦点落在文本框时套统一亮黄选中框）
        float tl = gX0 + gPadX, tr = gX0 + gBW - gPadX;
        boolean fieldSel = (row == ROW_FIELD);
        px.card(c, tl, gTextTop, tr, gTextTop + gTextH, 0xFFFFFFFF, false, false, 3f);
        if (fieldSel) Ui.focusInside(c, px.p, tl, gTextTop, tr, gTextTop + gTextH, d);

        float tcy = gTextTop + gTextH * 0.5f;
        float fs = 16 * d;
        gTextFs = fs;
        float padTxt = 14 * d;
        float maxW = Math.max(20 * d, (tr - tl) - padTxt - 12 * d);
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(fs);
        px.p.setStyle(Paint.Style.FILL);
        clampCaret();
        String full = buf.toString();
        float caretPx = px.p.measureText(full, 0, caret);
        float scroll = Math.max(0f, caretPx - maxW);   // 长文本横向滚动，保证光标可见
        float textX = tl + padTxt;
        Paint.FontMetrics fm = px.p.getFontMetrics();
        float baseY = tcy - (fm.ascent + fm.descent) / 2f;
        c.save();
        c.clipRect(tl + 4 * d, gTextTop + 2 * d, tr - 4 * d, gTextTop + gTextH - 2 * d);
        px.p.setTextAlign(Paint.Align.LEFT);
        if (buf.length() == 0) {
            px.p.setColor(Ui.TXT_FAINT);
            c.drawText(Ui.fit(px.p, hint, maxW), textX + (fieldSel ? 10 * d : 0), baseY, px.p);
        } else {
            px.p.setColor(Ui.TXT);
            c.drawText(full, textX - scroll, baseY, px.p);
        }
        if (buf.length() > 0 || fieldSel) {
            float cx = textX + caretPx - scroll;
            px.fillBox(c, cx, gTextTop + 9 * d, cx + 2.6f * d, gTextTop + gTextH - 9 * d, Ui.ACCENT, 0, 0);
        }
        c.restore();

        // 字符键盘
        float charFs = Math.min(17 * d, gRowH * 0.46f);
        for (int r = 0; r < CHAR_ROWS.length; r++) {
            float y = gGridTop + r * (gRowH + gRowGap);
            for (int i = 0; i < 10; i++) {
                float x = gX0 + gPadX + i * (gKeyW + gColGap);
                boolean sel = (r == row && i == col);
                drawKey(c, x, y, x + gKeyW, y + gRowH,
                        String.valueOf(keyChar(r, i)), sel, 0, charFs);
            }
        }
        // 功能行：大写 / 清空 / 空格 / ←删 / 取消 / 确定
        float y = gGridTop + 4 * (gRowH + gRowGap);
        float avail = gBW - 2 * gPadX - (SPECIAL.length - 1) * gColGap;
        float sum = 0;
        for (float wt : SPECIAL_W) sum += wt;
        float x = gX0 + gPadX;
        float specFs = Math.min(14 * d, gRowH * 0.36f);
        for (int i = 0; i < SPECIAL.length; i++) {
            float kw = avail * SPECIAL_W[i] / sum;
            boolean sel = (row == 4 && col == i);
            int kind;
            if (i == 0) kind = upper ? 4 : 1;       // 大写：开启时蓝底白字
            else if (i <= 3) kind = 1;               // 清空 / 空格 / ←删：普通键
            else if (i == 4) kind = 2;               // 取消：浅红
            else kind = 3;                           // 确定：主蓝
            drawKey(c, x, y, x + kw, y + gRowH, SPECIAL[i], sel, kind, specFs);
            x += kw + gColGap;
        }

        String hintLine = fieldSel
                ? L.t("←→ 移光标 · A 切键盘 · X 删一位 · Y 确定 · B 取消")
                : L.t("方向键选键 · ↑ 到文本框 · A 输入 · X 删一位 · Y 确定 · B 取消");
        px.footer(c, gX0, gY0, gBW, gBH, gFootH, hintLine, L.t("已输入 ") + buf.length() + L.t(" 字"));
    }

    private void drawKey(Canvas c, float l, float t, float r, float b,
                         String label, boolean sel, int kind, float fs) {
        float d = px.d;
        int fill, fg;
        switch (kind) {
            case 1: fill = Ui.BTN; fg = Ui.TXT; break;
            case 2: fill = Ui.SOFT_RED; fg = Ui.BTN_DANGER; break;
            case 3: fill = Ui.BTN_PRIMARY; fg = Ui.ON_ACCENT; break;
            case 4: fill = Ui.BTN_PRIMARY; fg = Ui.ON_ACCENT; break;
            default: fill = Ui.CARD; fg = Ui.TXT; break;
        }
        // v1.34：选中不改底色（功能键保持原色），只套亮黄选中框（与下屏右栏焦点同款）
        px.shadow(c, l, t, r, b, Ui.SHADOW, sel ? 4f : 2.5f);
        px.fillBox(c, l, t, r, b, fill, Ui.INK, sel ? 3.5f : 2.5f);
        if (sel) Ui.focusInside(c, px.p, l, t, r, b, d);
        px.p.setTypeface(sel || kind >= 1 ? Ui.FB : Ui.F);
        px.p.setTextSize(fs);
        String show = Ui.fit(px.p, label, (r - l) - 10 * d);
        px.text(c, show, (l + r) / 2f, (t + b) / 2f, fs, fg, Paint.Align.CENTER, sel || kind >= 1);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return true;
        computeLayout(w, h);
        int action = e.getActionMasked();
        float x = e.getX(), y = e.getY();
        float d = px.d;
        // v1.41：文本框支持点按 / 拖动定位光标
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            float tl = gX0 + gPadX, tr = gX0 + gBW - gPadX;
            if (y >= gTextTop - 6 * d && y <= gTextTop + gTextH + 6 * d
                    && x >= tl - 6 * d && x <= tr + 6 * d) {
                row = ROW_FIELD;
                caretByTouch(x);
                invalidate();
                return true;
            }
        }
        if (action != MotionEvent.ACTION_UP) return true;
        if (x < gX0 || x > gX0 + gBW || y < gGridTop) return true;
        float step = gRowH + gRowGap;
        int r = (int) ((y - gGridTop) / step);
        if (r < 0 || r > CHAR_ROWS.length) return true;
        float inRow = y - gGridTop - r * step;
        if (inRow > gRowH) return true;
        if (r < CHAR_ROWS.length) {
            int ci = (int) ((x - gX0 - gPadX) / (gKeyW + gColGap));
            float inKey = x - gX0 - gPadX - ci * (gKeyW + gColGap);
            if (ci >= 0 && ci < 10 && inKey <= gKeyW) {
                row = r; col = ci;
                confirm();
            }
        } else {
            float avail = gBW - 2 * gPadX - (SPECIAL.length - 1) * gColGap;
            float sum = 0;
            for (float wt : SPECIAL_W) sum += wt;
            float sx = gX0 + gPadX;
            for (int i = 0; i < SPECIAL.length; i++) {
                float kw = avail * SPECIAL_W[i] / sum;
                if (x >= sx && x <= sx + kw) {
                    row = 4; col = i;
                    confirm();
                    return true;
                }
                sx += kw + gColGap;
            }
        }
        return true;
    }

    /** 触摸文本框：把光标吸到离手指最近的字缝（按当前滚动偏移换算）。 */
    private void caretByTouch(float x) {
        float d = px.d;
        float tl = gX0 + gPadX, tr = gX0 + gBW - gPadX;
        float padTxt = 14 * d;
        float maxW = Math.max(20 * d, (tr - tl) - padTxt - 12 * d);
        String full = buf.toString();
        clampCaret();
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(gTextFs);
        float curCaretPx = px.p.measureText(full, 0, caret);
        float scroll = Math.max(0f, curCaretPx - maxW);
        float textX = tl + padTxt;
        int best = 0;
        float bestDist = Float.MAX_VALUE;
        for (int i = 0; i <= full.length(); i++) {
            float cx = textX + px.p.measureText(full, 0, i) - scroll;
            float dist = Math.abs(cx - x);
            if (dist < bestDist) { bestDist = dist; best = i; }
        }
        caret = best;
    }
}
