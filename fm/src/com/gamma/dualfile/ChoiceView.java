package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/**
 * 通用单选覆盖层（下屏，v1.47）：标题 + 若干卡片选项，当前项右侧标「当前」。
 * 首个用途：找大文件前先选扫描范围（内部存储 / TF卡 / 全部存储）。
 * ↑↓ 选择、A 确认、B 取消；可直接点。
 */
final class ChoiceView extends View {

    interface Listener {
        void onPick(int index);
        void onCancel();
    }

    private static final String[] ICONS = {"▦", "▤", "◎", "★", "◐", "↕"};
    private static final int[] COLORS = {0xFF3B6FE0, 0xFF00897B, 0xFF7B3FB8, 0xFFF08C00, 0xFF0E4DA4, 0xFF4A5568};

    private Listener listener;
    private final Pix px = new Pix();
    private String title = L.t("请选择");
    private String[] labels = new String[0];
    private String[] subs = new String[0];
    private int current = -1;
    private int sel = 0;

    private float gTopH, gFootH, gPadX, gPadV, gGap, gCardH, gBW, gBH, gX0, gY0;

    ChoiceView(Context c) { super(c); setFocusable(true); }

    void setListener(Listener l) { listener = l; }

    void setup(String title, String[] labels, String[] subs, int current) {
        this.title = title == null ? L.t("请选择") : title;
        this.labels = labels == null ? new String[0] : labels;
        this.subs = subs == null ? new String[0] : subs;
        this.current = current;
        this.sel = current >= 0 && current < this.labels.length ? current : 0;
        invalidate();
    }

    void move(int delta) {
        int n = labels.length;
        if (n <= 0) return;
        sel = ((sel + delta) % n + n) % n;
        invalidate();
    }

    void confirm() {
        if (listener != null && sel >= 0 && sel < labels.length) listener.onPick(sel);
    }

    void cancel() { if (listener != null) listener.onCancel(); }

    private void layoutBox(int w, int h) {
        px.d = Ui.densPx(w, h);
        float d = px.d;
        gTopH = 44 * d;
        gFootH = 28 * d;
        gPadX = 14 * d;
        gPadV = 8 * d;
        gGap = 5 * d;
        gCardH = 46 * d;
        int n = Math.max(1, labels.length);
        float maxH = h - 12 * d;
        for (int attempt = 0; attempt < 6; attempt++) {
            float total = gTopH + gPadV + n * gCardH + (n - 1) * gGap + gPadV + gFootH;
            if (total <= maxH || gCardH <= 28 * d) break;
            gCardH = Math.max(28 * d, gCardH - (total - maxH) / n);
        }
        gBH = gTopH + gPadV + n * gCardH + (n - 1) * gGap + gPadV + gFootH;
        gBW = Math.min(Math.round(w * 0.80f), 460 * d);
        gX0 = (w - gBW) / 2f;
        gY0 = Math.max(6 * d, (h - gBH) / 2f);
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
        px.panel(c, gX0, gY0, gBW, gBH);
        px.header(c, gX0, gY0, gBW, gTopH, 0xFFFFFFFF, Ui.ACCENT, "▤", title);

        float cx0 = gX0 + gPadX, cx1 = gX0 + gBW - gPadX;
        float ty = cardsTop();
        for (int i = 0; i < labels.length; i++) {
            drawCard(c, i, cx0, cx1, ty, gCardH);
            ty += gCardH + gGap;
        }
        px.footer(c, gX0, gY0, gBW, gBH, gFootH, L.t("↑↓ 选择    A / 点击：确定    B：取消"), L.t("共 ") + labels.length + L.t(" 项"));
    }

    private void drawCard(Canvas c, int i, float l, float r, float t, float h) {
        float d = px.d;
        boolean selected = i == sel;
        float cy = t + h * 0.5f;
        px.card(c, l, t, r, t + h, Ui.CARD, selected, false, 0);

        float ts = Math.min(24 * d, h - 12 * d);
        px.tile(c, l + 10 * d, cy - ts / 2f, ts, COLORS[i % COLORS.length], 0xFFFFFFFF, ICONS[i % ICONS.length]);

        float tx = l + 10 * d + ts + 11 * d;
        float rx = r - 12 * d;
        String mark = i == current ? L.t("当前") : "›";
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(i == current ? 11.5f * d : 17 * d);
        float markW = px.p.measureText(mark) + 10 * d;
        float maxW = Math.max(40 * d, rx - markW - tx);

        String name = labels[i] == null ? "" : labels[i];
        String sub = i < subs.length && subs[i] != null ? subs[i] : "";
        if (!sub.isEmpty() && h >= 36 * d) {
            px.p.setTypeface(Ui.FB);
            px.p.setTextSize(14.5f * d);
            px.text(c, Ui.fit(px.p, name, maxW), tx, cy - 9.5f * d, 14.5f * d, Ui.TXT, Paint.Align.LEFT);
            px.p.setTypeface(Ui.F);
            px.p.setTextSize(10.5f * d);
            px.text(c, Ui.fit(px.p, sub, maxW), tx, cy + 9.5f * d, 10.5f * d,
                    selected ? Ui.TXT_SUB : Ui.TXT_FAINT, Paint.Align.LEFT);
        } else {
            px.p.setTypeface(Ui.FB);
            px.p.setTextSize(14.5f * d);
            px.text(c, Ui.fit(px.p, name, maxW), tx, cy, 14.5f * d, Ui.TXT, Paint.Align.LEFT);
        }
        px.p.setTypeface(i == current ? Ui.FB : Ui.F);
        px.p.setTextSize(i == current ? 11.5f * d : 17 * d);
        px.text(c, mark, rx, cy, i == current ? 11.5f * d : 17 * d,
                (selected || i == current) ? Ui.ACCENT : Ui.TXT_FAINT, Paint.Align.RIGHT);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_UP) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return true;
            layoutBox(w, h);
            float x = e.getX(), y = e.getY();
            if (x < gX0 || x > gX0 + gBW || y < gY0 || y > gY0 + gBH) {
                cancel();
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
