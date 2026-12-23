package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;

import java.util.Set;

/**
 * v1.66：自定义按钮面板（下屏覆盖层，从「设置 → 自定义按钮」进入）。
 * 两个标签页：右栏 12 项 / L2 操作面板 22 项。
 * 每张卡片对应一个按钮：A / 点击卡片 = 切换显示/隐藏；X / ▲ = 上移；Y / ▼ = 下移；
 * L1 / R1 或点顶部标签切换页；SELECT / 点底栏「恢复默认」= 当前页恢复默认；B = 返回设置。
 * 固定项（L2 面板的「设置」「关闭面板」，以及右栏最后一个可见项）不允许隐藏。
 */
final class BtnEditView extends View {

    interface Listener {
        void onChanged();
        void onClose();
    }

    private static final String[] PANEL_TITLES = {
            L.t("复制"), L.t("移动"), L.t("删除"), L.t("重命名"), L.t("新建文件夹"), L.t("搜索"),
            L.t("排序"), L.t("显示隐藏"), L.t("刷新目录"), L.t("网页共享"), L.t("压缩为 ZIP"), L.t("退出软件")
    };
    private static final String[] PANEL_ICONS = {
            "▸", "↗", "×", "◫", "＋", "⌕", "↕", "◐", "↶", "▤", "▦", "×"
    };
    private static final int[] PANEL_COLORS = {
            0xFF3B6FE0, 0xFF0E4DA4, 0xFFE5484D, 0xFF4A5568, 0xFF3B6FE0, 0xFF3B6FE0,
            0xFFF08C00, 0xFF00897B, 0xFF00897B, 0xFF00897B, 0xFF7B3FB8, 0xFF4A5568
    };

    private Listener listener;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private String scope = BtnPrefs.SCOPE_PANEL;
    private String[] shown = new String[0];
    private Set<String> hidden;
    private int sel = 0;
    private String notice = "";
    private String title = L.t("自定义按钮");
    private float d;

    private float gTopH, gTabH, gFootH, gPadX, gPadV, gGapX, gGapY, gCardH, gBW, gBH, gX0, gY0, gColW;
    private final float[] gResetR = new float[4];
    private final Runnable clearNotice = new Runnable() {
        public void run() {
            notice = "";
            invalidate();
        }
    };

    BtnEditView(Context c) {
        super(c);
        d = Ui.dens(getContext());
        setFocusable(true);
        reload();
    }

    void setListener(Listener l) { listener = l; }

    void setTitle(String t) { title = t == null ? L.t("自定义按钮") : t; }

    void reset() {
        scope = BtnPrefs.SCOPE_PANEL;
        sel = 0;
        notice = "";
        reload();
    }

    private void reload() {
        shown = BtnPrefs.order(getContext(), scope).toArray(new String[0]);
        hidden = BtnPrefs.hidden(getContext(), scope);
        if (shown.length == 0) sel = 0;
        else sel = Math.max(0, Math.min(sel, shown.length - 1));
        invalidate();
    }

    private void flash(String s) {
        notice = s == null ? "" : s;
        ui.removeCallbacks(clearNotice);
        ui.postDelayed(clearNotice, 1800);
        invalidate();
    }

    /** L1/R1 或点击标签切换页。 */
    void switchTab(boolean act) {
        String ns = act ? BtnPrefs.SCOPE_ACT : BtnPrefs.SCOPE_PANEL;
        if (ns.equals(scope)) return;
        scope = ns;
        sel = 0;
        notice = "";
        reload();
    }

    private void toggleAt(int i) {
        if (i < 0 || i >= shown.length) return;
        String id = shown[i];
        int r = BtnPrefs.toggle(getContext(), scope, id);
        if (r == 1) { flash(L.t("固定项不可隐藏")); return; }
        if (r == 2) { flash(L.t("至少保留一个按钮")); return; }
        sel = i;
        reload();
        if (listener != null) listener.onChanged();
    }

    private void moveAt(int i, int dir) {
        if (i < 0 || i >= shown.length) return;
        String id = shown[i];
        if (!BtnPrefs.move(getContext(), scope, id, dir)) return;
        reload();
        int ni = 0;
        for (int k = 0; k < shown.length; k++) if (shown[k].equals(id)) { ni = k; break; }
        sel = ni;
        invalidate();
        if (listener != null) listener.onChanged();
    }

    void resetDefaults() {
        BtnPrefs.reset(getContext(), scope);
        reload();
        sel = 0;
        flash(L.t("已恢复默认按钮"));
        if (listener != null) listener.onChanged();
    }

    void confirm() { toggleAt(sel); }

    void moveY(int dir) {
        int n = shown.length;
        if (n <= 0) return;
        int rows = Math.max(1, (n + 1) / 2);
        int row = ((sel / 2 + dir) % rows + rows) % rows;
        int ni = row * 2 + (sel % 2);
        if (ni >= n) ni = row * 2 + (n - 1) % 2;
        if (ni >= 0 && ni < n) sel = ni;
        invalidate();
    }

    void moveX(int dir) {
        int n = shown.length;
        if (n <= 0) return;
        int row = sel / 2;
        int col = (sel % 2 + dir + 2) % 2;
        int ni = row * 2 + col;
        if (ni >= n) ni = sel;
        if (ni >= 0 && ni < n) sel = ni;
        invalidate();
    }

    void upAction() { moveAt(sel, -1); }

    void downAction() { moveAt(sel, 1); }

    void close() {
        if (listener != null) listener.onClose();
    }

    /* ---------- 元数据 ---------- */

    private String idTitle(String id) {
        if (BtnPrefs.SCOPE_ACT.equals(scope)) return ActionView.titleOf(id);
        for (int i = 0; i < BtnPrefs.PANEL_ALL.length; i++) {
            if (BtnPrefs.PANEL_ALL[i].equals(id)) return PANEL_TITLES[i];
        }
        return id;
    }

    private String idIcon(String id) {
        if (BtnPrefs.SCOPE_ACT.equals(scope)) return ActionView.iconOf(id);
        for (int i = 0; i < BtnPrefs.PANEL_ALL.length; i++) {
            if (BtnPrefs.PANEL_ALL[i].equals(id)) return PANEL_ICONS[i];
        }
        return "▸";
    }

    private int idColor(String id, boolean isHidden) {
        if (isHidden) return 0xFFA8A18E;
        if (BtnPrefs.SCOPE_ACT.equals(scope)) return ActionView.colorOf(id);
        for (int i = 0; i < BtnPrefs.PANEL_ALL.length; i++) {
            if (BtnPrefs.PANEL_ALL[i].equals(id)) return PANEL_COLORS[i];
        }
        return 0xFF3B6FE0;
    }

    /* ---------- 布局 ---------- */

    private void layoutBox(int w, int h) {
        d = Ui.densPx(w, h);
        int n = Math.max(1, shown.length);
        int rows = Math.max(1, (n + 1) / 2);
        gTopH = 40 * d;
        gTabH = 34 * d;
        gFootH = 27 * d;
        gPadX = 12 * d;
        gPadV = 4 * d;
        gGapX = 8 * d;
        gGapY = 5 * d;
        float availH = h - 10 * d;
        gCardH = (availH - gTopH - gTabH - gFootH - 2 * gPadV - (rows - 1) * gGapY) / rows;
        if (gCardH < 36 * d) {
            gGapY = 3 * d;
            gCardH = (availH - gTopH - gTabH - gFootH - 2 * gPadV - (rows - 1) * gGapY) / rows;
        }
        if (gCardH > 46 * d) gCardH = 46 * d;
        if (gCardH < 18 * d) gCardH = 18 * d;
        gBH = gTopH + gTabH + gPadV + rows * gCardH + (rows - 1) * gGapY + gPadV + gFootH;
        gBW = Math.round(w * 0.92f);
        gX0 = (w - gBW) / 2f;
        gY0 = Math.max(4 * d, (h - gBH) / 2f);
        gColW = (gBW - 2 * gPadX - gGapX) / 2f;
    }

    private float cardLeft(int i) {
        return gX0 + gPadX + (i % 2) * (gColW + gGapX);
    }

    private float cardTop(int i) {
        return gY0 + gTopH + gTabH + gPadV + (i / 2) * (gCardH + gGapY);
    }

    private float arrowH() { return Math.min(20 * d, gCardH - 8 * d); }

    private float[] upRect(int i) {
        float ah = arrowH(), aw = 18 * d, gap = 2 * d;
        float rx = cardLeft(i) + gColW - 8 * d;
        float cy = cardTop(i) + gCardH / 2f;
        float downL = rx - aw;
        float upR = downL - gap;
        return new float[]{upR - aw, cy - ah / 2f, upR, cy + ah / 2f};
    }

    private float[] downRect(int i) {
        float ah = arrowH(), aw = 18 * d;
        float rx = cardLeft(i) + gColW - 8 * d;
        float cy = cardTop(i) + gCardH / 2f;
        return new float[]{rx - aw, cy - ah / 2f, rx, cy + ah / 2f};
    }

    /* ---------- 绘制小工具 ---------- */

    private void text(Canvas c, String s, float x, float cy, float size, int color, Paint.Align al) {
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(Ui.F);
        p.setTextSize(size);
        p.setColor(color);
        p.setTextAlign(al);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(s, x, cy - (fm.ascent + fm.descent) / 2f, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    private void frame(Canvas c, float l, float t, float r, float b, int col, float th) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(col);
        c.drawRect(l, t, r, t + th, p);
        c.drawRect(l, b - th, r, b, p);
        c.drawRect(l, t, l + th, b, p);
        c.drawRect(r - th, t, r, b, p);
    }

    private void fillBox(Canvas c, float l, float t, float r, float b, int fill, int edge, float th) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(fill);
        c.drawRect(l, t, r, b, p);
        if (edge != 0 && th > 0) frame(c, l, t, r, b, edge, th);
    }

    private void tile(Canvas c, float l, float t, float size, int bg, int fg, String glyph) {
        float sh = 2.5f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.INK);
        c.drawRect(l + sh, t + sh, l + size + sh, t + size + sh, p);
        fillBox(c, l, t, l + size, t + size, bg, Ui.INK, 2.5f);
        text(c, glyph, l + size / 2f, t + size / 2f, size * 0.56f, fg, Paint.Align.CENTER);
    }

    private void arrowBtn(Canvas c, float[] r, String glyph, boolean on) {
        fillBox(c, r[0], r[1], r[2], r[3], on ? Ui.CARD_SEL : Ui.BTN_SOFT, on ? Ui.ACCENT : Ui.DIVIDER, 2f);
        text(c, glyph, (r[0] + r[2]) / 2f, (r[1] + r[3]) / 2f, 11 * d,
                on ? Ui.ACCENT : Ui.TXT_FAINT, Paint.Align.CENTER);
    }

    private void tag(Canvas c, String s, float right, float cy, int bg, int fg) {
        float size = 10.5f * d;
        p.setTypeface(Ui.F);
        p.setTextSize(size);
        float tw = p.measureText(s);
        float w = tw + 12 * d, h = 17 * d;
        float l = right - w, t = cy - h / 2f;
        fillBox(c, l, t, right, cy + h / 2f, bg, Ui.INK, 2 * d);
        text(c, s, l + w / 2f, cy, size, fg, Paint.Align.CENTER);
    }

    /* ---------- 绘制 ---------- */

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        layoutBox(w, h);
        c.drawColor(0x99000000);
        float bw = gBW, bh = gBH, x0 = gX0, y0 = gY0;

        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.SHADOW);
        c.drawRect(x0 + 7, y0 + 7, x0 + bw + 7, y0 + bh + 7, p);
        fillBox(c, x0, y0, x0 + bw, y0 + bh, Ui.BG, Ui.INK, 4f);

        // 标题栏
        p.setColor(Ui.ACCENT);
        c.drawRect(x0 + 4, y0 + 4, x0 + bw - 4, y0 + gTopH, p);
        float step = 8 * d;
        p.setColor(0x2AFFFFFF);
        for (int r = 0; r < 3; r++) {
            for (int k = 0; k < 9; k++) {
                float sx = x0 + bw - 22 * d - k * step - (r == 1 ? step / 2f : 0);
                float sy = y0 + 8 * d + r * (step + 1 * d);
                if (k * 1.6f + r < 8) c.drawRect(sx, sy, sx + step - 2 * d, sy + step, p);
            }
        }
        float tt = 21 * d;
        tile(c, x0 + 16 * d, y0 + (gTopH - tt) / 2f, tt, 0xFFFFFFFF, Ui.ACCENT, "▦");
        text(c, title, x0 + 16 * d + tt + 10 * d, y0 + gTopH * 0.5f, 18 * d, Ui.ON_ACCENT, Paint.Align.LEFT);
        p.setColor(Ui.INK);
        c.drawRect(x0 + 4, y0 + gTopH - 2 * d, x0 + bw - 4, y0 + gTopH, p);

        // 标签页：右栏 / L2 面板
        float ty = y0 + gTopH + 4 * d;
        float th = gTabH - 8 * d;
        float tw = (bw - 2 * gPadX - 8 * d) / 2f;
        String[] tabLabels = {
                L.t("右栏") + " " + BtnPrefs.PANEL_ALL.length,
                L.t("L2 面板") + " " + BtnPrefs.ACT_ALL.length
        };
        for (int t = 0; t < 2; t++) {
            float tl = x0 + gPadX + t * (tw + 8 * d);
            boolean on = (t == 0) == BtnPrefs.SCOPE_PANEL.equals(scope);
            fillBox(c, tl, ty, tl + tw, ty + th, on ? Ui.ACCENT : Ui.CARD, Ui.INK, 2.5f);
            text(c, tabLabels[t], tl + tw / 2f, ty + th / 2f, 12.5f * d,
                    on ? Ui.ON_ACCENT : Ui.TXT_SUB, Paint.Align.CENTER);
        }
        // 卡片
        for (int i = 0; i < shown.length; i++) {
            drawCard(c, i);
        }

        // 底栏
        float fy = y0 + bh - gFootH;
        fillBox(c, x0, fy, x0 + bw, y0 + bh, Ui.BAR, 0, 0);
        p.setColor(Ui.INK);
        c.drawRect(x0 + 4, fy, x0 + bw - 4, fy + 3.5f, p);
        if (!notice.isEmpty()) {
            text(c, Ui.fit(p, notice, bw * 0.55f), x0 + 16 * d, fy + (gFootH + 2 * d) * 0.5f,
                    11.5f * d, Ui.ACCENT, Paint.Align.LEFT);
        } else {
            text(c, Ui.fit(p, L.t("A 显隐 · X 上移 · Y 下移 · L1/R1 换页 · B 返回"), bw * 0.62f),
                    x0 + 16 * d, fy + (gFootH + 2 * d) * 0.5f, 11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
        }
        // 右侧「恢复默认」按钮
        float rw = 86 * d, rh = 20 * d;
        float rl = x0 + bw - 14 * d - rw, rt = fy + (gFootH - rh) / 2f + 1 * d;
        gResetR[0] = rl; gResetR[1] = rt; gResetR[2] = rl + rw; gResetR[3] = rt + rh;
        fillBox(c, rl, rt, rl + rw, rt + rh, Ui.CARD, Ui.INK, 2.5f);
        text(c, L.t("恢复默认"), rl + rw / 2f, rt + rh / 2f, 11 * d, Ui.ACCENT, Paint.Align.CENTER);
    }

    private void drawCard(Canvas c, int i) {
        String id = shown[i];
        boolean selected = i == sel;
        boolean hid = hidden.contains(id);
        boolean locked = BtnPrefs.isLocked(scope, id);
        float l = cardLeft(i), t = cardTop(i), r = l + gColW, b = t + gCardH;
        float cy = t + gCardH / 2f;

        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.SHADOW);
        c.drawRect(l + 4, t + 4, r + 4, b + 4, p);
        fillBox(c, l, t, r, b, hid ? Ui.CARD_DIM : Ui.CARD, Ui.INK, 3f);
        if (selected) Ui.focusInside(c, p, l, t, r, b, d);

        float ts = Math.min(20 * d, gCardH - 10 * d);
        tile(c, l + 8 * d, cy - ts / 2f, ts, idColor(id, hid), 0xFFFFFFFF, idIcon(id));

        // 状态：固定 / 已隐藏 / 显示中（放在 ▲▼ 左边，与标题同一行）
        String st;
        int stColor;
        if (locked) { st = L.t("固定"); stColor = Ui.TXT_SUB; }
        else if (hid) { st = L.t("已隐藏"); stColor = Ui.TXT_FAINT; }
        else { st = L.t("显示中"); stColor = Ui.ACCENT; }
        float[] ur = upRect(i), dr = downRect(i);
        float stRight = ur[0] - 6 * d;
        p.setTypeface(Ui.F);
        p.setTextSize(10f * d);
        float stW = p.measureText(st);
        text(c, st, stRight, cy, 10f * d, stColor, Paint.Align.RIGHT);

        // 标题（单行，垂直居中）
        float tx = l + 8 * d + ts + 8 * d;
        float titleW = Math.max(20 * d, stRight - stW - 6 * d - tx);
        p.setTypeface(Ui.FB);
        text(c, Ui.fit(p, idTitle(id), titleW), tx, cy, 13f * d,
                hid ? Ui.TXT_FAINT : Ui.TXT, Paint.Align.LEFT);

        // 右侧 ▲ ▼
        arrowBtn(c, ur, "▲", true);
        arrowBtn(c, dr, "▼", true);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_UP) return true;
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return true;
        layoutBox(w, h);
        float x = e.getX(), y = e.getY();
        if (x < gX0 || x > gX0 + gBW || y < gY0 || y > gY0 + gBH) {
            close();
            return true;
        }
        // 标签页
        float ty = gY0 + gTopH + 4 * d;
        float th = gTabH - 8 * d;
        float tw = (gBW - 2 * gPadX - 8 * d) / 2f;
        if (y >= ty && y <= ty + th) {
            for (int t = 0; t < 2; t++) {
                float tl = gX0 + gPadX + t * (tw + 8 * d);
                if (x >= tl && x <= tl + tw) { switchTab(t == 1); return true; }
            }
        }
        // 恢复默认
        if (x >= gResetR[0] && x <= gResetR[2] && y >= gResetR[1] && y <= gResetR[3]) {
            resetDefaults();
            return true;
        }
        // 卡片
        for (int i = 0; i < shown.length; i++) {
            float cl = cardLeft(i), ct = cardTop(i);
            if (x >= cl && x <= cl + gColW && y >= ct && y <= ct + gCardH) {
                sel = i;
                float[] ur = upRect(i), dr = downRect(i);
                if (x >= ur[0] && x <= ur[2] && y >= ur[1] && y <= ur[3]) { upAction(); return true; }
                if (x >= dr[0] && x <= dr[2] && y >= dr[1] && y <= dr[3]) { downAction(); return true; }
                toggleAt(i);
                return true;
            }
        }
        return true;
    }
}
