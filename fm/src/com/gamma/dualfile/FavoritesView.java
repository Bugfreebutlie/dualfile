package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/**
 * 下屏覆盖层（v1.49 收藏管理增强）：管理底部「快捷跳转」收藏 + 最近访问目录。
 * 暖纸面板 + 主蓝标题栏（右侧计数 / 临时提示 / 二次确认提醒），标题下是「★ 收藏 | 近 最近访问」两个标签，
 * 每个条目一张墨框卡片（序号图标块 + 名字 + 路径，失效目录红字 + 红色标签）。
 *
 * 收藏标签：↑↓ 选择 · L1/R1 上移/下移 · A / 点击 = 移除 · X = 改名 · Y = 收藏当前目录 ·
 *           SELECT（按两次）= 恢复默认 · ←→ 切到最近访问 · B = 返回
 * 最近访问：↑↓ 选择 · A / 点击 = 跳转到该目录 · X = 收藏所选 · Y（按两次）= 清空 ·
 *           ←→ 切回收藏 · B = 返回
 */
final class FavoritesView extends View {

    interface Listener {
        void onRemove(int index);
        void onRename(int index);
        void onMove(int index, int delta);
        void onAddCurrent();
        void onResetDefaults();
        void onJumpRecent(int index);
        void onFavRecent(int index);
        void onClearRecent();
        void onClose();
    }

    private static final int[] COLORS = {
            0xFF3B6FE0, 0xFF00897B, 0xFF7B3FB8, 0xFFF08C00, 0xFFAD1457, 0xFF0E4DA4
    };

    private Listener listener;
    private final Pix px = new Pix();

    // 收藏（tab 0）
    private String[] names = new String[0];
    private String[] paths = new String[0];
    private boolean[] exists = new boolean[0];
    // 最近访问（tab 1）
    private String[] recNames = new String[0];
    private String[] recPaths = new String[0];
    private boolean[] recExists = new boolean[0];
    private boolean[] recFav = new boolean[0];

    private int tab = 0;
    private int selFav = 0, selRec = 0;
    private boolean resetArmed, clearArmed;
    private String notice = "";
    private final Runnable noticeTick = new Runnable() {
        public void run() { notice = ""; invalidate(); }
    };
    private String title = L.t("快捷跳转收藏");

    // 布局缓存（draw 时算，touch 用）
    private float gTopH, gTabH, gFootH, gPadX, gPadV, gGap, gCardH, gBW, gBH, gX0, gY0;
    private float gTabX0, gTabX1, gTabMid, gTabCy;

    FavoritesView(Context c) {
        super(c);
        setFocusable(true);
    }

    void setListener(Listener l) { listener = l; }
    void setTitle(String t) { title = t == null ? L.t("快捷跳转收藏") : t; }

    void setData(String[] names, String[] paths, boolean[] exists,
                 String[] recNames, String[] recPaths, boolean[] recExists, boolean[] recFav) {
        this.names = names == null ? new String[0] : names;
        this.paths = paths == null ? new String[0] : paths;
        this.exists = exists == null ? new boolean[0] : exists;
        this.recNames = recNames == null ? new String[0] : recNames;
        this.recPaths = recPaths == null ? new String[0] : recPaths;
        this.recExists = recExists == null ? new boolean[0] : recExists;
        this.recFav = recFav == null ? new boolean[0] : recFav;
        if (selFav >= this.names.length) selFav = Math.max(0, this.names.length - 1);
        if (selRec >= this.recNames.length) selRec = Math.max(0, this.recNames.length - 1);
        if (selFav < 0) selFav = 0;
        if (selRec < 0) selRec = 0;
        invalidate();
    }

    int tab() { return tab; }

    void setTab(int t) {
        tab = t == 1 ? 1 : 0;
        disarm();
        invalidate();
    }

    private int curCount() { return tab == 0 ? names.length : recNames.length; }

    /** 标题栏右侧临时提示（2 秒后自动消失）。 */
    void setNotice(String s) {
        removeCallbacks(noticeTick);
        notice = s == null ? "" : s;
        if (!notice.isEmpty()) postDelayed(noticeTick, 2000);
        invalidate();
    }

    private void disarm() {
        if (resetArmed || clearArmed) {
            resetArmed = false;
            clearArmed = false;
            invalidate();
        }
    }

    /** ↑↓ 移动：到顶 / 到底自动回绕。 */
    void move(int delta) {
        if (delta == 0) return;
        disarm();
        if (tab == 0) {
            if (names.length == 0) return;
            selFav = ((selFav + delta) % names.length + names.length) % names.length;
        } else {
            if (recNames.length == 0) return;
            selRec = ((selRec + delta) % recNames.length + recNames.length) % recNames.length;
        }
        invalidate();
    }

    /** L1/R1：收藏标签里把选中项上移 / 下移一位（最近访问里不动作）。 */
    void moveItem(int delta) {
        if (tab != 0 || delta == 0) return;
        disarm();
        if (listener == null || names.length == 0) return;
        int old = selFav;
        int ni = old + delta;
        if (ni < 0 || ni >= names.length) {
            listener.onMove(old, delta);   // 越界：交给上层提示「已在最前 / 最后」
            return;
        }
        selFav = ni;
        listener.onMove(old, delta);
        invalidate();
    }

    void confirm() {
        disarm();
        if (listener == null) return;
        if (tab == 0) {
            if (names.length == 0) return;
            listener.onRemove(selFav);
        } else {
            if (recNames.length == 0) return;
            listener.onJumpRecent(selRec);
        }
    }

    /** X：收藏标签 = 改名；最近访问 = 收藏所选。 */
    void xAction() {
        disarm();
        if (listener == null) return;
        if (tab == 0) {
            if (names.length > 0) listener.onRename(selFav);
        } else {
            if (recNames.length > 0) listener.onFavRecent(selRec);
        }
    }

    /** Y：收藏标签 = 收藏当前目录；最近访问 = 清空（需按两次确认）。 */
    void yAction() {
        if (tab == 0) {
            disarm();
            if (listener != null) listener.onAddCurrent();
            return;
        }
        if (recNames.length == 0) {
            setNotice(L.t("最近访问本来就是空的"));
            return;
        }
        if (clearArmed) {
            clearArmed = false;
            if (listener != null) listener.onClearRecent();
        } else {
            clearArmed = true;
            resetArmed = false;
            invalidate();
        }
    }

    /** SELECT：收藏标签 = 恢复默认（需按两次确认）。 */
    void resetDefaults() {
        if (tab != 0) return;
        if (resetArmed) {
            resetArmed = false;
            if (listener != null) listener.onResetDefaults();
        } else {
            resetArmed = true;
            clearArmed = false;
            invalidate();
        }
    }

    void close() {
        if (listener != null) listener.onClose();
    }

    private void layoutBox(int w, int h) {
        px.d = Ui.densPx(w, h);
        float d = px.d;
        gTopH = 44 * d;
        gTabH = 26 * d;
        gFootH = 27 * d;
        gPadX = 14 * d;
        gPadV = 5 * d;
        gGap = 4 * d;
        gCardH = 36 * d;
        int n = Math.max(1, curCount());
        float maxH = h - 10 * d;
        float tabZone = 5 * d + gTabH + 6 * d;
        for (int attempt = 0; attempt < 6; attempt++) {
            float total = gTopH + tabZone + gPadV + n * gCardH + (n - 1) * gGap + gPadV + gFootH;
            if (total <= maxH || gCardH <= 22 * d) break;
            gCardH = Math.max(22 * d, gCardH - (total - maxH) / n);
        }
        gBH = gTopH + tabZone + gPadV + n * gCardH + (n - 1) * gGap + gPadV + gFootH;
        gBW = Math.round(w * 0.86f);
        gX0 = (w - gBW) / 2f;
        gY0 = Math.max(4 * d, (h - gBH) / 2f);
        gTabX0 = gX0 + gPadX;
        gTabX1 = gX0 + gBW - gPadX;
        gTabMid = (gTabX0 + gTabX1) / 2f;
        gTabCy = gY0 + gTopH + 5 * d + gTabH * 0.5f;
    }

    private float cardsTop() {
        return gY0 + gTopH + 5 * px.d + gTabH + 6 * px.d + gPadV;
    }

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
        px.header(c, x0, y0, bw, gTopH, 0xFFF08C00, 0xFFFFFFFF, "★", title);

        // 标题栏右侧：临时提示 > 二次确认提醒 > 计数
        String tag;
        int tbg = 0xFFFFFFFF, tfg = Ui.ACCENT;
        float tagMax = 190 * d;
        if (!notice.isEmpty()) {
            tag = notice;
            tagMax = 250 * d;
        } else if (tab == 0 && resetArmed) {
            tag = L.t("再按一次确认恢复");
            tbg = Ui.BTN_DANGER;
            tfg = 0xFFFFFFFF;
            tagMax = 150 * d;
        } else if (tab == 1 && clearArmed) {
            tag = L.t("再按一次确认清空");
            tbg = Ui.BTN_DANGER;
            tfg = 0xFFFFFFFF;
            tagMax = 150 * d;
        } else {
            tag = tab == 0 ? (L.t("已收藏 ") + names.length + "/" + Favorites.MAX) : (L.t("最近 ") + recNames.length + L.t(" 条"));
        }
        px.tagRight(c, tag, x0 + bw - 14 * d, y0 + gTopH * 0.5f, tagMax, tbg, tfg);

        // 标签页：★ 收藏 | 近 最近访问
        float gap = 6 * d;
        float tw = (gTabX1 - gTabX0 - gap) / 2f;
        drawTab(c, 0, gTabX0, gTabX0 + tw, L.t("★ 收藏 ") + names.length + "/" + Favorites.MAX);
        drawTab(c, 1, gTabX0 + tw + gap, gTabX1, L.t("近 最近访问 ") + recNames.length);

        // 卡片
        float cx0 = x0 + gPadX, cx1 = x0 + bw - gPadX;
        float ty = cardsTop();
        int n = curCount();
        if (n == 0) {
            px.card(c, cx0, ty, cx1, ty + gCardH, Ui.CARD, false, false, 0);
            float midX = (cx0 + cx1) / 2f;
            if (tab == 0) {
                if (gCardH >= 30 * d) {
                    px.text(c, L.t("还没有收藏的目录"), midX, ty + gCardH * 0.34f, 13.5f * d, Ui.TXT_SUB, Paint.Align.CENTER);
                    px.text(c, L.t("按 Y 或点这张卡：把当前目录加到快捷跳转"), midX, ty + gCardH * 0.68f,
                            11 * d, Ui.TXT_FAINT, Paint.Align.CENTER);
                } else {
                    px.text(c, L.t("还没有收藏 —— 按 Y 收藏当前目录"), midX, ty + gCardH * 0.5f, 13 * d, Ui.TXT_SUB, Paint.Align.CENTER);
                }
            } else {
                if (gCardH >= 30 * d) {
                    px.text(c, L.t("还没有最近访问记录"), midX, ty + gCardH * 0.34f, 13.5f * d, Ui.TXT_SUB, Paint.Align.CENTER);
                    px.text(c, L.t("进入任意目录后会自动记录在这里"), midX, ty + gCardH * 0.68f,
                            11 * d, Ui.TXT_FAINT, Paint.Align.CENTER);
                } else {
                    px.text(c, L.t("还没有最近访问记录"), midX, ty + gCardH * 0.5f, 13 * d, Ui.TXT_SUB, Paint.Align.CENTER);
                }
            }
        } else {
            for (int i = 0; i < n; i++) {
                if (tab == 0) drawFavCard(c, i, cx0, cx1, ty, gCardH);
                else drawRecentCard(c, i, cx0, cx1, ty, gCardH);
                ty += gCardH + gGap;
            }
        }

        // 底栏
        if (tab == 0) {
            px.footer(c, x0, y0, bw, bh, gFootH,
                    L.t("↑↓选  L1/R1移动  A移除  X改名  Y收藏当前  SELECT恢复默认  ←→切换  B返回"),
                    L.t("共 ") + names.length + L.t(" 项"));
        } else {
            px.footer(c, x0, y0, bw, bh, gFootH,
                    L.t("↑↓选择  A跳转  X收藏所选  Y清空最近  ←→切换  B返回"),
                    L.t("共 ") + recNames.length + L.t(" 条"));
        }
    }

    private void drawTab(Canvas c, int idx, float l, float r, String label) {
        float d = px.d;
        boolean on = idx == tab;
        float top = gTabCy - gTabH / 2f;
        px.shadow(c, l, top, r, top + gTabH, Ui.SHADOW, on ? 3f : 2.5f);
        px.fillBox(c, l, top, r, top + gTabH, on ? Ui.ACCENT : Ui.CARD, Ui.INK, 2.5f);
        px.p.setTypeface(on ? Ui.FB : Ui.F);
        px.p.setTextSize(12.5f * d);
        px.text(c, Ui.fit(px.p, label, r - l - 16 * d), (l + r) / 2f, gTabCy,
                12.5f * d, on ? Ui.ON_ACCENT : Ui.TXT_SUB, Paint.Align.CENTER, on);
    }

    private void drawFavCard(Canvas c, int i, float l, float r, float t, float h) {
        float d = px.d;
        boolean selected = i == selFav;
        boolean on = i < exists.length && exists[i];
        float cy = t + h * 0.5f;

        px.card(c, l, t, r, t + h, Ui.CARD, selected, false, 0);

        float ts = Math.min(22 * d, h - 8 * d);
        px.tile(c, l + 10 * d, cy - ts / 2f, ts, on ? COLORS[i % COLORS.length] : 0xFF8E8BA0,
                0xFFFFFFFF, String.valueOf(i + 1));

        float tx = l + 10 * d + ts + 11 * d;
        float rx = r - 12 * d;

        String tag = on ? L.t("存在") : L.t("目录不存在");
        int tbg = on ? Ui.OK_BG : Ui.SOFT_RED;
        int tfg = on ? Ui.OK : Ui.BTN_DANGER;
        float hw = px.tagRight(c, tag, rx, cy, 120 * d, tbg, tfg);

        float maxW = Math.max(40 * d, rx - hw - 10 * d - tx);
        String name = names[i] == null ? "" : names[i];
        String path = i < paths.length && paths[i] != null ? paths[i] : "";
        if (h >= 30 * d) {
            px.p.setTypeface(Ui.F);
            px.p.setTextSize(14.5f * d);
            px.text(c, Ui.fit(px.p, name, maxW), tx, cy - 6.5f * d, 14.5f * d,
                    on ? Ui.TXT : Ui.TXT_SUB, Paint.Align.LEFT);
            px.p.setTypeface(Ui.F);
            px.p.setTextSize(10.5f * d);
            px.text(c, Ui.fit(px.p, path, maxW), tx, cy + 8.5f * d, 10.5f * d,
                    on ? (selected ? Ui.TXT_SUB : Ui.TXT_FAINT) : Ui.BTN_DANGER, Paint.Align.LEFT);
        } else {
            px.p.setTypeface(Ui.F);
            px.p.setTextSize(14.5f * d);
            px.text(c, Ui.fit(px.p, name, maxW), tx, cy, 14.5f * d, Ui.TXT, Paint.Align.LEFT);
        }
    }

    private void drawRecentCard(Canvas c, int i, float l, float r, float t, float h) {
        float d = px.d;
        boolean selected = i == selRec;
        boolean on = i < recExists.length && recExists[i];
        boolean fav = i < recFav.length && recFav[i];
        float cy = t + h * 0.5f;

        px.card(c, l, t, r, t + h, Ui.CARD, selected, false, 0);

        float ts = Math.min(22 * d, h - 8 * d);
        px.tile(c, l + 10 * d, cy - ts / 2f, ts, on ? COLORS[i % COLORS.length] : 0xFF8E8BA0,
                0xFFFFFFFF, L.t("近"));

        float tx = l + 10 * d + ts + 11 * d;
        float rx = r - 12 * d;

        float hw = 0;
        if (!on) hw = px.tagRight(c, L.t("目录不存在"), rx, cy, 120 * d, Ui.SOFT_RED, Ui.BTN_DANGER);
        else if (fav) hw = px.tagRight(c, L.t("已收藏"), rx, cy, 100 * d, Ui.CARD_SEL, Ui.ACCENT);

        float maxW = Math.max(40 * d, rx - hw - 10 * d - tx);
        String name = recNames[i] == null ? "" : recNames[i];
        String path = i < recPaths.length && recPaths[i] != null ? recPaths[i] : "";
        if (h >= 30 * d) {
            px.p.setTypeface(Ui.F);
            px.p.setTextSize(14.5f * d);
            px.text(c, Ui.fit(px.p, name, maxW), tx, cy - 6.5f * d, 14.5f * d,
                    on ? Ui.TXT : Ui.TXT_SUB, Paint.Align.LEFT);
            px.p.setTypeface(Ui.F);
            px.p.setTextSize(10.5f * d);
            px.text(c, Ui.fit(px.p, path, maxW), tx, cy + 8.5f * d, 10.5f * d,
                    on ? (selected ? Ui.TXT_SUB : Ui.TXT_FAINT) : Ui.BTN_DANGER, Paint.Align.LEFT);
        } else {
            px.p.setTypeface(Ui.F);
            px.p.setTextSize(14.5f * d);
            px.text(c, Ui.fit(px.p, name, maxW), tx, cy, 14.5f * d, Ui.TXT, Paint.Align.LEFT);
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
            // 标签页点击
            if (y >= gTabCy - gTabH / 2f && y <= gTabCy + gTabH / 2f && x >= gTabX0 && x <= gTabX1) {
                setTab(x < gTabMid ? 0 : 1);
                return true;
            }
            float cx0 = gX0 + gPadX, cx1 = gX0 + gBW - gPadX;
            float ty = cardsTop();
            int n = curCount();
            if (n == 0) {
                if (x >= cx0 && x <= cx1 && y >= ty && y <= ty + gCardH && tab == 0) {
                    disarm();
                    if (listener != null) listener.onAddCurrent();
                }
                return true;
            }
            for (int i = 0; i < n; i++) {
                if (x >= cx0 && x <= cx1 && y >= ty && y <= ty + gCardH) {
                    disarm();
                    if (tab == 0) selFav = i; else selRec = i;
                    confirm();
                    return true;
                }
                ty += gCardH + gGap;
            }
        }
        return true;
    }
}
