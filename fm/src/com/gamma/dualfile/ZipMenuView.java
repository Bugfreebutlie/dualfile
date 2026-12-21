package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/**
 * ZIP 二级菜单覆盖层（下屏，v1.38 像素卡片式）。
 * 光标在 .zip 上按 A / 右侧「解压 ZIP…」/ L2「解压 ZIP…」时弹出，选项命名仿 Windows 右键菜单：
 *   解压到当前文件夹 / 解压到「同名文件夹」/ 解压到… / 用其它应用打开…
 * 半透明遮罩 + 居中暖纸面板（主蓝标题栏 + 选项卡片 + 底栏）；↑↓ 选择、A 确认、B 取消；也可直接点。
 */
final class ZipMenuView extends View {

    interface Listener {
        void onPick(int index);
        void onCancel();
    }

    private static final String[] ICONS = {"→", "▣", "▸", "↗"};
    private static final int[] COLORS = {0xFF3B6FE0, 0xFF00897B, 0xFF7B3FB8, 0xFFF08C00};

    private Listener listener;
    private final Pix px = new Pix();
    private String title = L.t("解压 ZIP");
    private String meta = "";
    private String[] labels = new String[0];
    private String[] subs = new String[0];
    private String err;
    private int sel = 0;

    // 布局缓存（draw 时算，touch 用）
    private float gTopH, gFootH, gPadX, gPadV, gGap, gCardH, gBW, gBH, gX0, gY0;

    ZipMenuView(Context c) { super(c); setFocusable(true); }

    void setListener(Listener l) { listener = l; }

    void setItems(String zipName, String meta, String[] labels, String[] subs) {
        this.title = L.t("解压 ") + (zipName == null ? "ZIP" : zipName);
        this.meta = meta == null ? "" : meta;
        this.labels = labels == null ? new String[0] : labels;
        this.subs = subs == null ? new String[0] : subs;
        this.err = null;
        this.sel = 0;
        invalidate();
    }

    void setError(String msg) { this.err = msg; invalidate(); }

    void move(int delta) {
        int n = labels.length;
        if (n <= 0) return;
        sel = ((sel + delta) % n + n) % n;
        err = null;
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
        gCardH = 44 * d;
        int n = Math.max(1, labels.length);
        float maxH = h - 12 * d;
        for (int attempt = 0; attempt < 6; attempt++) {
            float total = gTopH + gPadV + n * gCardH + (n - 1) * gGap + gPadV + gFootH;
            if (total <= maxH || gCardH <= 26 * d) break;
            gCardH = Math.max(26 * d, gCardH - (total - maxH) / n);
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
        float bw = gBW, bh = gBH, x0 = gX0, y0 = gY0;

        px.panel(c, x0, y0, bw, bh);
        px.header(c, x0, y0, bw, gTopH, 0xFFFFFFFF, Ui.ACCENT, "▤", title);

        float cx0 = x0 + gPadX, cx1 = x0 + bw - gPadX;
        float ty = cardsTop();
        for (int i = 0; i < labels.length; i++) {
            drawCard(c, i, cx0, cx1, ty, gCardH);
            ty += gCardH + gGap;
        }

        float fy = y0 + bh - gFootH;
        float cy = fy + (gFootH + 2 * d) * 0.5f;
        if (err != null && !err.isEmpty()) {
            px.footer(c, x0, y0, bw, bh, gFootH, "", meta);
            px.p.setTypeface(Ui.F);
            px.p.setTextSize(11.5f * d);
            float rw = meta.isEmpty() ? 0 : px.p.measureText(meta) + 12 * d;
            px.p.setTypeface(Ui.FB);
            px.text(c, Ui.fit(px.p, err, bw - 32 * d - rw), x0 + 16 * d, cy, 11.5f * d, Ui.BTN_DANGER, Paint.Align.LEFT);
        } else {
            px.footer(c, x0, y0, bw, bh, gFootH,
                    L.t("↑↓ 选择    A / 点击：确定    B：取消"), meta);
        }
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
        float arrowW = 14 * d;
        float maxW = Math.max(40 * d, rx - arrowW - 8 * d - tx);

        String name = labels[i] == null ? "" : labels[i];
        String sub = i < subs.length && subs[i] != null ? subs[i] : "";
        if (!sub.isEmpty() && h >= 34 * d) {
            // v1.39：标题与副标题上下拉开，避免两行字挤在一起/遮挡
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
        px.text(c, "›", rx, cy, 17 * d, selected ? Ui.ACCENT : Ui.TXT_FAINT, Paint.Align.RIGHT);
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
