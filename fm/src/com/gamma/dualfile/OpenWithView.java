package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Canvas;
import android.view.MotionEvent;
import android.view.View;

/**
 * 「打开方式」选择覆盖层（下屏，v1.28 像素卡片式改版）。
 * 选中视频 / 音频等文件按「播放 / 打开」时，本机有多个应用都能打开就弹这里挑一个。
 * 整块暖纸面板 + 主蓝标题栏，每个候选应用一张墨框卡片（彩色图标块 + 应用名 + 包名），
 * 选中卡片浅蓝底 + 左侧主蓝竖条 + 主蓝硬投影。↑↓ 选择、A 确认、B 取消；也可直接点。
 */
final class OpenWithView extends View {

    interface Listener {
        void onPick(int index);
        void onClose();
    }

    private static final String[] ICONS = {"▶", "♪", "▤", "◈", "↗"};
    private static final int[] COLORS = {
            0xFF00897B, 0xFFAD1457, 0xFF3B6FE0, 0xFF7B3FB8, 0xFFF08C00, 0xFF4A5568
    };

    private Listener listener;
    private final Pix px = new Pix();
    private String title = L.t("打开方式");
    private String[] labels = new String[0];
    private String[] subs = new String[0];
    private int sel = 0;

    // 布局缓存（draw 时算，touch 用）
    private float gTopH, gFootH, gPadX, gPadV, gGap, gCardH, gBW, gBH, gX0, gY0;

    public OpenWithView(Context c) { super(c); setFocusable(true); }
    public OpenWithView(Context c, android.util.AttributeSet a) { super(c, a); setFocusable(true); }
    public OpenWithView(Context c, android.util.AttributeSet a, int s) { super(c, a, s); setFocusable(true); }

    void setListener(Listener l) { listener = l; }

    void setItems(String title, String[] labels, String[] subs) {
        this.title = title == null ? L.t("打开方式") : title;
        this.labels = labels == null ? new String[0] : labels;
        this.subs = subs == null ? new String[0] : subs;
        sel = 0;
        invalidate();
    }

    void move(int delta) {
        int n = labels.length;
        if (n <= 0) return;
        sel = ((sel + delta) % n + n) % n;
        invalidate();
    }

    void confirm() {
        if (listener == null) return;
        if (sel >= 0 && sel < labels.length) listener.onPick(sel);
    }

    private void layoutBox(int w, int h) {
        px.d = Ui.densPx(w, h);
        float d = px.d;
        gTopH = 44 * d;
        gFootH = 27 * d;
        gPadX = 14 * d;
        gPadV = 6 * d;
        gGap = 4 * d;
        gCardH = 34 * d;
        int n = Math.max(1, labels.length);
        float maxH = h - 10 * d;
        for (int attempt = 0; attempt < 6; attempt++) {
            float total = gTopH + gPadV + n * gCardH + (n - 1) * gGap + gPadV + gFootH;
            if (total <= maxH || gCardH <= 22 * d) break;
            gCardH = Math.max(22 * d, gCardH - (total - maxH) / n);
        }
        gBH = gTopH + gPadV + n * gCardH + (n - 1) * gGap + gPadV + gFootH;
        gBW = Math.round(w * 0.84f);
        gX0 = (w - gBW) / 2f;
        gY0 = Math.max(4 * d, (h - gBH) / 2f);
    }

    private float cardsTop() { return gY0 + gTopH + gPadV; }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        layoutBox(w, h);
        float d = px.d;
        c.drawColor(0x99000000);
        float bw = gBW, bh = gBH, x0 = gX0, y0 = gY0;

        px.panel(c, x0, y0, bw, bh);
        px.header(c, x0, y0, bw, gTopH, 0xFFFFFFFF, Ui.ACCENT, "↗", title);

        float cx0 = x0 + gPadX, cx1 = x0 + bw - gPadX;
        float ty = cardsTop();
        if (labels.length == 0) {
            px.card(c, cx0, ty, cx1, ty + gCardH, Ui.CARD, false, false, 0);
            px.text(c, L.t("没有可用的应用"), (cx0 + cx1) / 2f, ty + gCardH / 2f, 13.5f * d, Ui.TXT_SUB, android.graphics.Paint.Align.CENTER);
        } else {
            for (int i = 0; i < labels.length; i++) {
                drawCard(c, i, cx0, cx1, ty, gCardH);
                ty += gCardH + gGap;
            }
        }

        px.footer(c, x0, y0, bw, bh, gFootH,
                L.t("↑↓ 选择    A / 点击：用这个应用打开    B：取消"),
                L.t("共 ") + labels.length + L.t(" 项"));
    }

    private void drawCard(Canvas c, int i, float l, float r, float t, float h) {
        float d = px.d;
        boolean selected = i == sel;
        float cy = t + h * 0.5f;
        px.card(c, l, t, r, t + h, Ui.CARD, selected, false, 0);

        float ts = Math.min(20 * d, h - 10 * d);
        px.tile(c, l + 10 * d, cy - ts / 2f, ts, COLORS[i % COLORS.length], 0xFFFFFFFF, ICONS[i % ICONS.length]);

        float tx = l + 10 * d + ts + 11 * d;
        float rx = r - 12 * d;
        float arrowW = 16 * d;
        float maxW = Math.max(40 * d, rx - arrowW - 8 * d - tx);

        String name = labels[i] == null ? "" : labels[i];
        String sub = i < subs.length && subs[i] != null ? subs[i] : "";
        if (!sub.isEmpty() && h >= 28 * d) {
            px.p.setTypeface(Ui.F);
            px.p.setTextSize(14.5f * d);
            px.text(c, Ui.fit(px.p, name, maxW), tx, cy - 6.5f * d, 14.5f * d, Ui.TXT, android.graphics.Paint.Align.LEFT);
            px.p.setTypeface(Ui.F);
            px.p.setTextSize(10.5f * d);
            px.text(c, Ui.fit(px.p, sub, maxW), tx, cy + 8.5f * d, 10.5f * d,
                    selected ? Ui.TXT_SUB : Ui.TXT_FAINT, android.graphics.Paint.Align.LEFT);
        } else {
            px.p.setTypeface(Ui.F);
            px.p.setTextSize(14.5f * d);
            px.text(c, Ui.fit(px.p, name, maxW), tx, cy, 14.5f * d, Ui.TXT, android.graphics.Paint.Align.LEFT);
        }
        px.text(c, "›", rx, cy, 17 * d, selected ? Ui.ACCENT : Ui.TXT_FAINT, android.graphics.Paint.Align.RIGHT);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_UP) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return true;
            layoutBox(w, h);
            float x = e.getX(), y = e.getY();
            if (x < gX0 || x > gX0 + gBW || y < gY0 || y > gY0 + gBH) {
                if (listener != null) listener.onClose();
                return true;
            }
            float cx0 = gX0 + gPadX, cx1 = gX0 + gBW - gPadX;
            float ty = cardsTop();
            for (int i = 0; i < labels.length; i++) {
                if (x >= cx0 && x <= cx1 && y >= ty && y <= ty + gCardH) {
                    sel = i;
                    confirm();
                    return true;
                }
                ty += gCardH + gGap;
            }
        }
        return true;
    }
}
