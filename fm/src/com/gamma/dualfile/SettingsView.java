package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/**
 * 设置面板覆盖层（下屏，v1.15 像素卡片式改版）：
 * 底部「设置」、R2 直达或 L2 操作面板打开。按「快捷跳转 / 浏览显示 / 帮助与退出」三组排列（v1.49 新增最近访问），
 * 每个条目是一张独立墨框卡片（左侧彩色像素图标块 + 标题 + 右侧状态标签 / 开关），
 * 选中卡片变浅蓝底 + 左侧蓝条 + 蓝色硬投影。上下选、A / 点击执行、B 返回；退出项需点两次确认。
 */
final class SettingsView extends View {

    interface Listener {
        void onItem(String id);
        void onClose();
    }

    static final String[] IDS = {
            "fav_add", "fav_path", "fav_manage", "fav_recent", "hidden", "sort", "btnedit", "help", "quit", "about"
    };
    private static final String[] GROUPS = {L.t("快捷跳转"), L.t("浏览显示"), L.t("帮助与退出")};
    private static final int[] GROUP_START = {0, 4, 7};
    private static final int[] TILE_COLORS = {
            0xFFF08C00, 0xFF3B6FE0, 0xFF7B3FB8, 0xFF00897B, 0xFF00897B,
            0xFF0E4DA4, 0xFFD98E00, 0xFF4A5568, 0xFFE5484D, 0xFF00897B
    };
    private static final String[] ICONS = {"★", "▸", "☰", L.t("近"), "◐", "↕", "▦", "▤", "×", "i"};

    private Listener listener;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private String[] labels = {
            L.t("收藏当前目录"), L.t("选择文件夹收藏"), L.t("管理快捷跳转"), L.t("最近访问"),
            L.t("显示隐藏文件"), L.t("排序方式"), L.t("自定义按钮"),
            L.t("按键与操作说明"), L.t("退出软件"), L.t("版本信息")
    };
    private String[] values = new String[IDS.length];
    private int sel = 0;
    private boolean quitArmed;
    private String notice = "";
    private float d;
    private String title = L.t("设置");

    // 布局缓存（measure 时算，touch 时用）
    private float gTopH, gFootH, gSecH, gPadX, gBW, gBH, gX0, gY0;
    private final float[] gSecY = new float[GROUPS.length];
    private final float[] gItemY = new float[IDS.length];
    private final float[] gItemH = new float[IDS.length];

    SettingsView(Context c) {
        super(c);
        d = Ui.dens(getContext());
        for (int i = 0; i < values.length; i++) values[i] = "";
        setFocusable(true);
    }

    void setListener(Listener l) { listener = l; }
    void setTitle(String t) { title = t == null ? L.t("设置") : t; }

    void setData(String[] labels, String[] values) {
        if (labels != null && labels.length == IDS.length) {
            for (int i = 0; i < labels.length; i++) this.labels[i] = stripIcon(labels[i]);
        }
        if (values != null && values.length == IDS.length) this.values = values;
        invalidate();
    }

    /** 调用方文案带「★  」这类前置图标，卡片式界面用自绘图标块，这里把前置符号去掉。 */
    private static String stripIcon(String s) {
        if (s == null) return "";
        int i = 0;
        while (i < s.length() && s.charAt(i) < 0x4E00) i++;
        return i >= s.length() ? s.trim() : s.substring(i).trim();
    }

    void setQuitArmed(boolean armed) {
        quitArmed = armed;
        invalidate();
    }

    boolean isQuitArmed() { return quitArmed; }

    void reset() { sel = 0; quitArmed = false; notice = ""; invalidate(); }

    void selectIndex(int i) {
        sel = Math.max(0, Math.min(IDS.length - 1, i));
        if (!"quit".equals(IDS[sel])) quitArmed = false;
        invalidate();
    }

    void setNotice(String s) { notice = s == null ? "" : s; invalidate(); }

    void move(int delta) {
        int n = IDS.length;
        sel = ((sel + delta) % n + n) % n;
        if (!"quit".equals(IDS[sel])) quitArmed = false;
        invalidate();
    }

    void confirm() {
        if (listener == null) return;
        listener.onItem(IDS[sel]);
    }

    void close() { if (listener != null) listener.onClose(); }

    private void layoutBox(int w, int h) {
        d = Ui.densPx(w, h);   // 按 View 真实像素自适应
        gTopH = 44 * d;
        gFootH = 27 * d;
        gSecH = 15 * d;
        gPadX = 14 * d;
        float padV = 6 * d;
        float gap = 4 * d;
        float extra = 2.5f * d;
        float cardH = 31 * d;
        float total = 0;
        for (int attempt = 0; attempt < 4; attempt++) {
            float y = gTopH + padV;
            for (int g = 0; g < GROUPS.length; g++) {
                if (g > 0) y += extra;
                gSecY[g] = y;
                y += gSecH;
                int end = g + 1 < GROUPS.length ? GROUP_START[g + 1] : IDS.length;
                for (int i = GROUP_START[g]; i < end; i++) {
                    gItemY[i] = y;
                    float hh = cardH;
                    // 退出项二次确认时卡内要放两行字，单独加高，避免两行文字堆叠
                    if ("quit".equals(IDS[i]) && quitArmed) hh = cardH * 1.55f;
                    gItemH[i] = hh;
                    y += hh;
                    if (i < IDS.length - 1) y += gap;
                }
            }
            total = y + padV + gFootH;
            if (total <= h - 10 * d || cardH <= 22 * d) break;
            cardH -= (total - (h - 10 * d)) / IDS.length + 1;
        }
        gBH = total;
        gBW = Math.round(w * 0.84f);
        gX0 = (w - gBW) / 2f;
        gY0 = Math.max(4 * d, (h - gBH) / 2f);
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

    /** 彩色像素图标块：方块 + 右下 2.5px 硬投影 + 2.5px 墨框 + 白色字符。 */
    private void tile(Canvas c, float l, float t, float size, int bg, int fg, String glyph) {
        float sh = 2.5f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.INK);
        c.drawRect(l + sh, t + sh, l + size + sh, t + size + sh, p);
        fillBox(c, l, t, l + size, t + size, bg, Ui.INK, 2.5f);
        text(c, glyph, l + size / 2f, t + size / 2f, size * 0.56f, fg, Paint.Align.CENTER);
    }

    /** 右侧状态标签：小墨框药丸块。超过 maxW 自动截断。 */
    private void tag(Canvas c, String s, float right, float cy, float maxW, int bg, int fg) {
        float size = 11.5f * d;
        p.setTypeface(Ui.F);
        p.setTextSize(size);
        String str = Ui.fit(p, s, maxW - 14 * d);
        float tw = p.measureText(str);
        float w = tw + 16 * d, h = 18 * d;
        float l = right - w, t = cy - h / 2f;
        fillBox(c, l, t, right, cy + h / 2f, bg, Ui.INK, 2.5f);
        text(c, str, l + w / 2f, cy, size, fg, Paint.Align.CENTER);
    }

    /** 像素开关：绿底轨道 + 白方块滑块，左侧写 开 / 关。 */
    private void toggle(Canvas c, boolean on, float right, float cy) {
        float tw = 34 * d, th = 17 * d;
        float l = right - tw, t = cy - th / 2f;
        fillBox(c, l, t, l + tw, t + th, on ? Ui.OK : 0xFFD8CEB4, Ui.INK, 2.5f);
        float ks = th - 4 * d;
        float kx = on ? l + tw - ks - 2 * d : l + 2 * d;
        float ky = t + 2 * d;
        fillBox(c, kx, ky, kx + ks, ky + ks, 0xFFFFFFFF, Ui.INK, 2f);
        text(c, on ? L.t("开") : L.t("关"), l - 8 * d, cy, 11.5f * d, on ? Ui.OK : Ui.TXT_FAINT, Paint.Align.RIGHT);
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        layoutBox(w, h);
        c.drawColor(0x99000000);
        float bw = gBW, bh = gBH, x0 = gX0, y0 = gY0;

        // 整块面板：右下硬投影 + 墨框
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.SHADOW);
        c.drawRect(x0 + 7, y0 + 7, x0 + bw + 7, y0 + bh + 7, p);
        fillBox(c, x0, y0, x0 + bw, y0 + bh, Ui.BG, Ui.INK, 4f);

        // 标题栏：主蓝底 + 右侧像素点阵装饰
        p.setColor(Ui.ACCENT);
        c.drawRect(x0 + 4, y0 + 4, x0 + bw - 4, y0 + gTopH, p);
        if (notice.isEmpty()) {
            float step = 8 * d;
            p.setColor(0x2AFFFFFF);
            for (int r = 0; r < 3; r++) {
                for (int k = 0; k < 9; k++) {
                    float sx = x0 + bw - 22 * d - k * step - (r == 1 ? step / 2f : 0);
                    float sy = y0 + 9 * d + r * (step + 1 * d);
                    if (k * 1.6f + r < 8) c.drawRect(sx, sy, sx + step - 2 * d, sy + step, p);
                }
            }
        }
        float tt = 21 * d;
        tile(c, x0 + 16 * d, y0 + (gTopH - tt) / 2f, tt, 0xFFFFFFFF, Ui.ACCENT, "☰");
        text(c, title, x0 + 16 * d + tt + 10 * d, y0 + gTopH * 0.5f, 18 * d, Ui.ON_ACCENT, Paint.Align.LEFT);

        if (!notice.isEmpty()) {
            float size = 11.5f * d;
            p.setTypeface(Ui.F);
            p.setTextSize(size);
            String str = Ui.fit(p, notice, bw * 0.5f);
            float nw = p.measureText(str) + 18 * d, nh = 19 * d;
            float nl = x0 + bw - 14 * d - nw, nt = y0 + (gTopH - nh) / 2f;
            fillBox(c, nl, nt, nl + nw, nt + nh, 0xFFFFFFFF, Ui.INK, 2.5f);
            text(c, str, nl + nw / 2f, nt + nh / 2f, size, Ui.ACCENT, Paint.Align.CENTER);
        }
        // 标题栏底墨线
        p.setColor(Ui.INK);
        c.drawRect(x0 + 4, y0 + gTopH - 2 * d, x0 + bw - 4, y0 + gTopH, p);

        // 分组 + 条目卡片
        float cx0 = x0 + gPadX, cx1 = x0 + bw - gPadX;
        for (int g = 0; g < GROUPS.length; g++) {
            float sy = y0 + gSecY[g];
            float cyMid = sy + gSecH * 0.5f;
            p.setColor(Ui.ACCENT);
            c.drawRect(cx0, cyMid - 3.5f * d, cx0 + 7 * d, cyMid + 3.5f * d, p);
            text(c, GROUPS[g], cx0 + 13 * d, cyMid, 11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
            p.setTypeface(Ui.F);
            p.setTextSize(11.5f * d);
            float gx = cx0 + 13 * d + p.measureText(GROUPS[g]) + 10 * d;
            p.setColor(Ui.DIVIDER);
            c.drawRect(gx, cyMid - 1.5f, cx1, cyMid + 1.5f, p);

            int end = g + 1 < GROUPS.length ? GROUP_START[g + 1] : IDS.length;
            for (int i = GROUP_START[g]; i < end; i++) {
                drawCard(c, i, cx0, cx1, y0 + gItemY[i], gItemH[i]);
            }
        }

        // 底栏
        float fy = y0 + bh - gFootH;
        fillBox(c, x0, fy, x0 + bw, y0 + bh, Ui.BAR, 0, 0);
        p.setColor(Ui.INK);
        c.drawRect(x0 + 4, fy, x0 + bw - 4, fy + 3.5f, p);
        text(c, L.t("↑↓ 选择    A / 点击：执行    B：返回"), x0 + 16 * d, fy + (gFootH + 2 * d) * 0.5f,
                11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
        text(c, L.t("共 ") + IDS.length + L.t(" 项"), x0 + bw - 16 * d, fy + (gFootH + 2 * d) * 0.5f,
                11.5f * d, Ui.TXT_FAINT, Paint.Align.RIGHT);
    }

    private void drawCard(Canvas c, int i, float l, float r, float t, float h) {
        boolean selected = i == sel;
        boolean quitRow = "quit".equals(IDS[i]);
        boolean armed = quitRow && quitArmed;
        float cy = t + h * 0.5f;

        // v1.34：硬投影统一用浅棕；选中不改底色，只套亮黄选中框（与下屏右栏焦点同款）
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.SHADOW);
        c.drawRect(l + 5, t + 5, r + 5, t + h + 5, p);

        int bg = armed ? Ui.BTN_DANGER : Ui.CARD;
        fillBox(c, l, t, r, t + h, bg, Ui.INK, 3f);
        if (selected) Ui.focusInside(c, p, l, t, r, t + h, d);

        // 图标块
        float ts = Math.min(21 * d, h - 9 * d);
        tile(c, l + 10 * d, cy - ts / 2f, ts, armed ? 0xFFFFFFFF : TILE_COLORS[i], armed ? Ui.BTN_DANGER : 0xFFFFFFFF, ICONS[i]);

        // 标题
        float tx = l + 10 * d + ts + 11 * d;
        int titleColor;
        if (armed) titleColor = Ui.ON_ACCENT;
        else if (quitRow) titleColor = Ui.BTN_DANGER;
        else titleColor = Ui.TXT;
        String lab = armed ? L.t("再按一次：确认退出软件") : labels[i];
        float titleSize = 14.5f * d;
        p.setTypeface(Ui.F);
        p.setTextSize(titleSize);
        float reserve = 150 * d;
        if (armed) {
            // 两行分行：标题偏上、副标偏下，中心距拉开到 ~16*d，配合加高的卡片不再重叠
            text(c, Ui.fit(p, lab, r - tx - reserve), tx, cy - 8 * d, titleSize, titleColor, Paint.Align.LEFT);
            text(c, L.t("未保存的进度将丢失"), tx, cy + 9 * d, 10.5f * d, 0xFFFFFFFF, Paint.Align.LEFT);
        } else {
            text(c, Ui.fit(p, lab, r - tx - reserve), tx, cy, titleSize, titleColor, Paint.Align.LEFT);
        }

        // 右侧：开关 / 状态标签
        float rx = r - 12 * d;
        if (quitRow) {
            if (!armed) {
                text(c, L.t("按两次"), rx, cy, 11.5f * d, Ui.TXT_FAINT, Paint.Align.RIGHT);
            }
        } else if ("hidden".equals(IDS[i])) {
            String v = values[i] == null ? "" : values[i];
            toggle(c, L.t("开").equals(v), rx, cy);
        } else {
            String v = values[i];
            if (v != null && !v.isEmpty()) {
                tag(c, v, rx, cy, Math.min(r - tx - 150 * d, 300 * d),
                        Ui.CARD_DIM, selected ? Ui.ACCENT : Ui.TXT_SUB);
            }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_UP) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return true;
            layoutBox(w, h);
            float x = e.getX(), y = e.getY();
            if (x < gX0 || x > gX0 + gBW || y < gY0 || y > gY0 + gBH) {
                close();
                return true;
            }
            float cx0 = gX0 + gPadX, cx1 = gX0 + gBW - gPadX;
            for (int i = 0; i < IDS.length; i++) {
                float ty = gY0 + gItemY[i];
                if (x >= cx0 && x <= cx1 && y >= ty && y <= ty + gItemH[i]) {
                    sel = i;
                    confirm();
                    return true;
                }
            }
            // 点空白处（分组标题等）不响应；点标题栏 / 底栏外侧关闭由上方边界判断处理
            if (y < gY0 + gTopH || y > gY0 + gBH - gFootH) return true;
        }
        return true;
    }
}
