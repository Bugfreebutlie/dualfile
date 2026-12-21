package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/**
 * 同名冲突选择层（下屏，v1.28 像素卡片式改版）：
 * 搬运时目标已有同名文件，给「自动改名 / 跳过 / 覆盖」三个选择。
 * 暖纸面板 + 主蓝标题栏，顶部一张白色信息卡（共几项同名 + 示例文件名），下面三张墨框选项卡，
 * 选中项浅蓝底 + 左侧主蓝竖条 + 主蓝硬投影（覆盖项用红色）。←→ / ↑↓ 选择，A 确认，B 取消；也可直接点。
 */
final class ConflictView extends View {

    interface Listener {
        void onChoose(int policy);
        void onCancel();
    }

    private static final String[] OPTS = {L.t("自动改名（推荐）"), L.t("跳过这一项"), L.t("覆盖目标文件")};
    private static final String[] OPTS_HINT = {L.t("保留两者"), L.t("不拷贝这项"), L.t("原文件被替换")};
    /** v1.36：文案按场景切换（0=搬运 1=解压 2=压缩）。 */
    private static final String[][] MODE_OPTS = {
            OPTS,
            {L.t("自动改名（推荐）"), L.t("跳过同名文件"), L.t("覆盖目标文件")},
            {L.t("自动改名（推荐）"), L.t("取消压缩"), L.t("覆盖目标文件")}
    };
    private static final String[][] MODE_HINTS = {
            OPTS_HINT,
            {L.t("保留两者，新文件加 (2)"), L.t("已有的不动"), L.t("用包内文件替换")},
            {L.t("另存为 名称 (2).zip"), L.t("不生成压缩包"), L.t("替换已有文件")}
    };
    private static final String[] MODE_HEADS = {L.t("目标已有同名文件"), L.t("解压：目标已有同名文件"), L.t("压缩：同名压缩包已存在")};
    private int mode = 0;
    private static final String[] OPTS_ICON = {"＋", "→", "×"};
    private static final int[] OPTS_COLOR = {0xFF3B6FE0, 0xFF00897B, 0xFFE5484D};
    private static final boolean[] OPTS_DANGER = {false, false, true};
    private static final int[] POLICIES = {FileOps.POLICY_RENAME, FileOps.POLICY_SKIP, FileOps.POLICY_OVERWRITE};

    private final Pix px = new Pix();
    private Listener listener;
    private int sel = 0;
    private int count = 1;
    private String sample = "";

    // 布局缓存（draw 时算，touch 用）
    private float gTopH, gFootH, gPadX, gPadV, gGap, gInfoH, gCardH, gBW, gBH, gX0, gY0;

    ConflictView(Context c) {
        super(c);
        setFocusable(true);
    }

    void setListener(Listener l) { listener = l; }

    void setInfo(int c, String s) {
        count = c;
        sample = s == null ? "" : s;
        sel = 0;
        invalidate();
    }

    void setMode(int m) { mode = (m < 0 || m >= MODE_OPTS.length) ? 0 : m; }

    void move(int dx) {
        int n = OPTS.length;
        sel = ((sel + dx) % n + n) % n;
        invalidate();
    }

    void confirm() {
        if (listener != null) listener.onChoose(POLICIES[sel]);
    }

    void cancel() {
        if (listener != null) listener.onCancel();
    }

    private void layoutBox(int w, int h) {
        px.d = Ui.densPx(w, h);
        float d = px.d;
        gTopH = 44 * d;
        gFootH = 27 * d;
        gPadX = 14 * d;
        gPadV = 6 * d;
        gGap = 4 * d;
        gInfoH = 44 * d;
        gCardH = 32 * d;
        float maxH = h - 10 * d;
        for (int attempt = 0; attempt < 6; attempt++) {
            float total = gTopH + gPadV + gInfoH + 6 * d
                    + OPTS.length * gCardH + (OPTS.length - 1) * gGap + gPadV + gFootH;
            if (total <= maxH || gCardH <= 22 * d) break;
            gCardH = Math.max(22 * d, gCardH - (total - maxH) / OPTS.length);
        }
        gBH = gTopH + gPadV + gInfoH + 6 * d
                + OPTS.length * gCardH + (OPTS.length - 1) * gGap + gPadV + gFootH;
        gBW = Math.round(w * 0.84f);
        gX0 = (w - gBW) / 2f;
        gY0 = Math.max(4 * d, (h - gBH) / 2f);
    }

    private float infoTop() { return gY0 + gTopH + gPadV; }

    private float cardsTop() { return infoTop() + gInfoH + 6 * px.d; }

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
        px.header(c, x0, y0, bw, gTopH, 0xFFF08C00, 0xFFFFFFFF, "!", MODE_HEADS[mode]);

        float cx0 = x0 + gPadX, cx1 = x0 + bw - gPadX;

        // 信息卡：共几项同名 + 示例文件名
        float it = infoTop();
        px.card(c, cx0, it, cx1, it + gInfoH, Ui.CARD, false, false, 3f);
        float tx = cx0 + 12 * d;
        px.text(c, L.t("共 ") + count + L.t(" 项同名，例如："), tx, it + 13 * d, 11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(13.5f * d);
        px.text(c, Ui.fit(px.p, sample, cx1 - cx0 - 24 * d), tx, it + 30 * d, 13.5f * d, Ui.TXT, Paint.Align.LEFT);

        float ty = cardsTop();
        for (int i = 0; i < OPTS.length; i++) {
            drawCard(c, i, cx0, cx1, ty, gCardH);
            ty += gCardH + gGap;
        }

        px.footer(c, x0, y0, bw, bh, gFootH,
                L.t("↑↓ / ←→ 选择    A / 点击：确认    B：取消"),
                L.t("共 ") + OPTS.length + L.t(" 项"));
    }

    private void drawCard(Canvas c, int i, float l, float r, float t, float h) {
        float d = px.d;
        boolean selected = i == sel;
        boolean danger = OPTS_DANGER[i];
        float cy = t + h * 0.5f;

        px.card(c, l, t, r, t + h, Ui.CARD, selected, danger, 0);

        float ts = Math.min(20 * d, h - 10 * d);
        px.tile(c, l + 10 * d, cy - ts / 2f, ts, OPTS_COLOR[i], 0xFFFFFFFF, OPTS_ICON[i]);

        float tx = l + 10 * d + ts + 11 * d;
        float rx = r - 12 * d;

        // 右侧提示标签宽度
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(11 * d);
        String hs = Ui.fit(px.p, MODE_HINTS[mode][i], 150 * d);
        float hw = px.p.measureText(hs) + 16 * d;
        px.tagRight(c, hs, rx, cy, rx - tx, Ui.CARD_DIM,
                selected ? (danger ? Ui.BTN_DANGER : Ui.ACCENT) : Ui.TXT_SUB);

        // 标题
        float titleSize = 14.5f * d;
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(titleSize);
        float titleMax = Math.max(40 * d, rx - hw - 12 * d - tx);
        px.text(c, Ui.fit(px.p, MODE_OPTS[mode][i], titleMax), tx, cy, titleSize,
                danger ? Ui.BTN_DANGER : Ui.TXT, Paint.Align.LEFT);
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
            for (int i = 0; i < OPTS.length; i++) {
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
