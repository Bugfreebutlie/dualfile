package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 下屏全屏覆盖层（v1.28 像素卡片式改版）：选择要加入底部「快捷跳转」的文件夹。
 * 主蓝标题栏（图标块 + 标题 + 已收藏计数标签）+ 白色路径条 + 存储切换标签卡片（内部存储 / TF卡）
 * + 文件夹卡片列表（选中浅蓝底 + 左侧主蓝竖条 + 主蓝硬投影）+ 底部两张大按钮卡片 + 底栏提示。
 * 浏览式选择：列表只列子文件夹，A 进入选中子文件夹，X / 底部按钮收藏「当前所在文件夹」，
 * B 返回上一级（在存储根目录再按 B = 取消返回设置）。↑↓ 到顶 / 到底自动回绕。
 */
final class FolderPickerView extends View {

    interface Listener {
        void onPick(File dir);
        void onCancel();
    }

    private Listener listener;
    private final Pix px = new Pix();
    private final List<File> dirs = new ArrayList<>();
    private File dir;
    private int sel = 0, topIndex = 0;
    private String error;
    private int favCount, favMax = Favorites.MAX;

    private float topH, pathH, storeH, listTop, listBottom, rowH, tipH, btnH;
    private float btnTopY, btnBotY, pickL, pickR, cancelL, cancelR;
    private final float[] tabX = new float[6], tabW = new float[6];
    private int tabN = 0;
    private float tabTop, tabH;

    FolderPickerView(Context c) {
        super(c);
        setFocusable(true);
    }

    void setListener(Listener l) { listener = l; }

    void setFavCount(int count, int max) { favCount = count; favMax = max; }

    /** 从 start 开始浏览（不存在则退回内部存储根目录）。 */
    void setStart(File start) {
        File s = start;
        if (s == null || !s.isDirectory()) s = new File("/storage/emulated/0");
        File r = rootOf(s);
        if (r != null && !s.getAbsolutePath().startsWith(r.getAbsolutePath())) s = r;
        dir = s;
        load();
    }

    private File rootOf(File f) {
        List<File> roots = FileOps.roots();
        for (File r : roots) {
            String rp = r.getAbsolutePath();
            if (f.getAbsolutePath().equals(rp) || f.getAbsolutePath().startsWith(rp + "/")) return r;
        }
        return roots.isEmpty() ? null : roots.get(0);
    }

    private boolean isRoot(File f) {
        if (f == null) return true;
        for (File r : FileOps.roots()) {
            if (r.getAbsolutePath().equals(f.getAbsolutePath())) return true;
        }
        return false;
    }

    /** dir 属于第几个存储根（-1 = 不在任何已知根下）。 */
    private int rootIndexOf(File f) {
        if (f == null) return -1;
        String pth = f.getAbsolutePath();
        List<File> rs = FileOps.roots();
        for (int i = 0; i < rs.size(); i++) {
            String rp = rs.get(i).getAbsolutePath();
            if (pth.equals(rp) || pth.startsWith(rp + "/")) return i;
        }
        return -1;
    }

    private String rootLabel(File r, int i) {
        if (i == 0) return L.t("内部存储");
        return i == 1 ? L.t("TF卡") : L.t("TF卡") + (i + 1);
    }

    private void computeTabs(int w) {
        List<File> rs = FileOps.roots();
        float d = px.d;
        tabN = Math.min(rs.size(), 5);
        float pad = 12 * d, gap = 8 * d;
        float x = pad;
        tabH = 28 * d;
        tabTop = topH + pathH + (storeH - tabH) / 2f;
        px.p.setTextAlign(Paint.Align.LEFT);
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(13 * d);
        for (int i = 0; i < tabN; i++) {
            String label = rootLabel(rs.get(i), i);
            float tw = px.p.measureText(label) + 32 * d;
            tabX[i] = x;
            tabW[i] = tw;
            x += tw + gap;
        }
    }

    /** ← → / 点击存储标签：在内部存储与 TF 卡之间切换。 */
    void switchStorage(int delta) {
        List<File> rs = FileOps.roots();
        int n = rs.size();
        if (n <= 1) return;
        int cur = rootIndexOf(dir);
        int ni = cur < 0 ? 0 : ((cur + delta) % n + n) % n;
        dir = rs.get(ni);
        load();
    }

    private void switchToRoot(int idx) {
        List<File> rs = FileOps.roots();
        if (idx < 0 || idx >= rs.size()) return;
        if (dir != null && dir.getAbsolutePath().equals(rs.get(idx).getAbsolutePath())) return;
        dir = rs.get(idx);
        load();
    }

    private void load() {
        dirs.clear();
        sel = 0;
        topIndex = 0;
        error = null;
        if (dir == null) { error = L.t("没有可浏览的目录"); invalidate(); return; }
        File[] fs = dir.listFiles();
        if (fs == null) {
            error = L.t("无法读取此文件夹");
            invalidate();
            return;
        }
        for (File f : fs) {
            if (f.isDirectory() && !f.getName().startsWith(".")) dirs.add(f);
        }
        Collections.sort(dirs, new Comparator<File>() {
            public int compare(File a, File b) {
                return a.getName().toLowerCase(Locale.ROOT).compareTo(b.getName().toLowerCase(Locale.ROOT));
            }
        });
        invalidate();
    }

    private void layout(int w, int h) {
        px.d = Ui.densPx(w, h);
        float d = px.d;
        topH = 44 * d;
        pathH = 30 * d;
        storeH = 40 * d;
        listTop = topH + pathH + storeH;
        rowH = 42 * d;
        tipH = 26 * d;
        btnH = 46 * d;
        float pad = 12 * d, gap = 10 * d;
        btnBotY = h - tipH - 8 * d;
        btnTopY = btnBotY - btnH;
        listBottom = btnTopY - 8 * d;
        float bw = w - 2 * pad;
        float pw = (bw - gap) * 0.56f;
        pickL = pad;
        pickR = pickL + pw;
        cancelL = pickR + gap;
        cancelR = w - pad;
        computeTabs(w);
    }

    private int visibleRows() {
        int h = getHeight();
        if (h <= 0) return 1;
        return Math.max(1, (int) ((listBottom - listTop) / rowH));
    }

    private void clampScroll() {
        int vis = visibleRows();
        int n = dirs.size();
        int maxTop = Math.max(0, n - vis);
        if (topIndex > maxTop) topIndex = maxTop;
        if (topIndex < 0) topIndex = 0;
        if (sel < topIndex) topIndex = sel;
        if (sel >= topIndex + vis) topIndex = sel - vis + 1;
    }

    /* ---------- 操作（FileBottomActivity 按键 / 触摸都走这里） ---------- */

    /** ↑↓ 移动：到顶再上 = 到底，到底再下 = 到顶。 */
    void move(int delta) {
        int n = dirs.size();
        if (n == 0) return;
        sel = ((sel + delta) % n + n) % n;
        clampScroll();
        invalidate();
    }

    /** A / 点击：进入选中的子文件夹。 */
    void confirm() {
        if (dirs.isEmpty() || sel < 0 || sel >= dirs.size()) return;
        dir = dirs.get(sel);
        load();
    }

    /** B：返回上一级；已在存储根目录 = 取消返回设置。 */
    void up() {
        if (dir == null || isRoot(dir)) {
            if (listener != null) listener.onCancel();
            return;
        }
        File par = dir.getParentFile();
        if (par == null) {
            if (listener != null) listener.onCancel();
            return;
        }
        dir = par;
        load();
    }

    /** X / 「收藏此文件夹」：收藏当前所在文件夹。 */
    void pick() {
        if (dir == null) return;
        if (listener != null) listener.onPick(dir);
    }

    void cancel() {
        if (listener != null) listener.onCancel();
    }

    /* ---------- 绘制 ---------- */

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        layout(w, h);
        float d = px.d;
        c.drawColor(Ui.BG);
        px.p.setStyle(Paint.Style.FILL);
        px.p.setTextAlign(Paint.Align.LEFT);

        // 标题栏：主蓝底 + 墨线
        px.p.setColor(Ui.ACCENT);
        c.drawRect(0, 0, w, topH, px.p);
        px.p.setColor(Ui.INK);
        c.drawRect(0, topH - 2.5f * d, w, topH, px.p);
        float ts = 22 * d;
        px.tile(c, 14 * d, (topH - ts) / 2f, ts, 0xFFFFFFFF, Ui.ACCENT, "▤");
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(17.5f * d);
        String title = L.t("选择要收藏的文件夹");
        float titleX = 14 * d + ts + 10 * d;
        float badgeW = 0;
        {
            px.p.setTypeface(Ui.F);
            px.p.setTextSize(11.5f * d);
            badgeW = px.p.measureText(L.t("已收藏 ") + favCount + "/" + favMax) + 16 * d;
        }
        px.text(c, Ui.fit(px.p, title, w - titleX - badgeW - 44 * d), titleX, topH * 0.5f,
                17.5f * d, Ui.ON_ACCENT, Paint.Align.LEFT);
        px.tagRight(c, L.t("已收藏 ") + favCount + "/" + favMax, w - 14 * d, topH * 0.5f,
                160 * d, 0xFFFFFFFF, Ui.ACCENT);

        // 路径条：白底 + 墨线
        px.p.setColor(Ui.BAR);
        c.drawRect(0, topH, w, topH + pathH, px.p);
        px.p.setColor(Ui.INK);
        c.drawRect(0, topH + pathH - 2.5f * d, w, topH + pathH, px.p);
        px.p.setColor(Ui.TXT_SUB);
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(12.5f * d);
        String path = dir == null ? "-" : dir.getAbsolutePath();
        px.text(c, Ui.fit(px.p, path, w - 28 * d), 14 * d, topH + pathH * 0.5f,
                12.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);

        // 存储切换标签卡片
        List<File> rs = FileOps.roots();
        int curRoot = rootIndexOf(dir);
        for (int i = 0; i < tabN && i < rs.size(); i++) {
            boolean on = (i == curRoot);
            if (on) {
                px.shadow(c, tabX[i], tabTop, tabX[i] + tabW[i], tabTop + tabH, Ui.ACCENT, 3f);
                px.fillBox(c, tabX[i], tabTop, tabX[i] + tabW[i], tabTop + tabH, Ui.ACCENT, Ui.INK, 2.5f);
            } else {
                px.shadow(c, tabX[i], tabTop, tabX[i] + tabW[i], tabTop + tabH, Ui.SHADOW, 2.5f);
                px.fillBox(c, tabX[i], tabTop, tabX[i] + tabW[i], tabTop + tabH, Ui.CARD, Ui.INK, 2.5f);
            }
            px.text(c, rootLabel(rs.get(i), i), tabX[i] + tabW[i] / 2f, tabTop + tabH * 0.5f,
                    13 * d, on ? Ui.ON_ACCENT : Ui.TXT_SUB, Paint.Align.CENTER);
        }
        if (tabN > 1) {
            px.p.setTypeface(Ui.F);
            px.p.setTextSize(11.5f * d);
            px.text(c, L.t("←→ 切换存储"), w - 14 * d, topH + pathH + storeH * 0.5f,
                    11.5f * d, Ui.TXT_FAINT, Paint.Align.RIGHT);
        }
        px.p.setColor(Ui.DIVIDER);
        c.drawRect(0, listTop - 1.5f * d, w, listTop, px.p);

        // 文件夹卡片列表
        int vis = visibleRows();
        float cardL = 12 * d, cardR = w - 12 * d;
        for (int i = 0; i < vis; i++) {
            int idx = topIndex + i;
            if (idx >= dirs.size()) break;
            File f = dirs.get(idx);
            float y = listTop + i * rowH;
            float ct = y + 2 * d, cb = y + rowH - 3 * d;
            boolean on = idx == sel;
            // v1.34：选中不改底色，只套亮黄选中框（与下屏右栏焦点同款）
            px.shadow(c, cardL, ct, cardR, cb, Ui.SHADOW, 2.5f);
            px.fillBox(c, cardL, ct, cardR, cb, Ui.CARD, Ui.INK, on ? 3f : 2.5f);
            if (on) Ui.focusInside(c, px.p, cardL, ct, cardR, cb, px.d);
            float cy = (ct + cb) / 2f;
            float tagW = px.tagAt(c, L.t("目录"), cardL + 12 * d, cy, 90 * d, Ui.ACCENT, Ui.ON_ACCENT);
            float nameX = cardL + 12 * d + tagW + 9 * d;
            float arrowW = 22 * d;
            px.p.setTypeface(Ui.F);
            px.p.setTextSize(14.5f * d);
            px.text(c, Ui.fit(px.p, f.getName(), cardR - 14 * d - arrowW - nameX), nameX, cy,
                    14.5f * d, on ? Ui.ACCENT : Ui.TXT, Paint.Align.LEFT);
            px.text(c, "›", cardR - 14 * d, cy, 17 * d, on ? Ui.ACCENT : Ui.TXT_FAINT, Paint.Align.RIGHT);
        }

        if (error != null || dirs.isEmpty()) {
            float midX = w / 2f;
            if (error != null) {
                px.text(c, error, midX, listTop + 46 * d, 14 * d, Ui.BTN_DANGER, Paint.Align.CENTER);
            } else {
                px.text(c, L.t("此文件夹里没有子文件夹"), midX, listTop + 42 * d, 14 * d, Ui.TXT_SUB, Paint.Align.CENTER);
                px.text(c, L.t("要收藏它：按 X 或点下方「收藏此文件夹」"), midX, listTop + 64 * d,
                        12 * d, Ui.TXT_FAINT, Paint.Align.CENTER);
            }
        }

        // 底部两张大按钮卡片
        drawActionBtn(c, pickL, btnTopY, pickR, btnBotY, "★", L.t("收藏此文件夹"), "X",
                Ui.BTN_PRIMARY, Ui.ON_ACCENT, true, Ui.ACCENT, 0xFFFFFFFF, Ui.ACCENT);
        drawActionBtn(c, cancelL, btnTopY, cancelR, btnBotY, "", L.t("取消"), "B",
                Ui.CARD, Ui.TXT, false, Ui.SHADOW, Ui.CARD_DIM, Ui.TXT_SUB);

        // 底栏提示
        float fy = h - tipH;
        px.p.setColor(Ui.BAR);
        c.drawRect(0, fy, w, h, px.p);
        px.p.setColor(Ui.INK);
        c.drawRect(0, fy, w, fy + 3.5f * d, px.p);
        String tip = L.t("↑↓ 选择 · A 进入 · X 收藏当前 · ←→ 切存储 · B ")
                + (isRoot(dir) ? L.t("取消回设置") : L.t("返回上一级"));
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(11.5f * d);
        px.text(c, Ui.fit(px.p, tip, w - 32 * d), 16 * d, fy + (tipH + 2 * d) * 0.5f,
                11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
    }

    private void drawActionBtn(Canvas c, float l, float t, float r, float b, String glyph, String label,
                               String key, int bg, int fg, boolean bold, int shadowColor,
                               int badgeBg, int badgeFg) {
        float d = px.d;
        float cy = (t + b) / 2f;
        px.shadow(c, l, t, r, b, shadowColor, 4f);
        px.fillBox(c, l, t, r, b, bg, Ui.INK, 3f);
        float tx = l + 12 * d;
        if (glyph != null && !glyph.isEmpty()) {
            float ts = Math.min(20 * d, (b - t) - 12 * d);
            px.tile(c, tx, cy - ts / 2f, ts, 0xFFFFFFFF, Ui.ACCENT, glyph);
            tx += ts + 10 * d;
        }
        // 右侧按键徽标
        float keyW = 24 * d;
        float kx = r - 12 * d - keyW, ky = cy - 11 * d;
        px.fillBox(c, kx, ky, kx + keyW, ky + 22 * d, badgeBg, Ui.INK, 2.5f);
        px.text(c, key, kx + keyW / 2f, cy, 11.5f * d, badgeFg, Paint.Align.CENTER, true);
        px.p.setTypeface(bold ? Ui.FB : Ui.F);
        px.p.setTextSize(15 * d);
        px.text(c, Ui.fit(px.p, label, kx - 8 * d - tx), tx, cy, 15 * d, fg, Paint.Align.LEFT, bold);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_UP) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return true;
            layout(w, h);
            float x = e.getX(), y = e.getY();
            if (y >= btnTopY && y <= btnBotY) {
                if (x >= pickL && x <= pickR) pick();
                else if (x >= cancelL && x <= cancelR) cancel();
                return true;
            }
            if (y >= topH + pathH && y < listTop) {
                // 点顶部存储标签：内部存储 ↔ TF卡
                computeTabs(w);
                for (int i = 0; i < tabN; i++) {
                    if (x >= tabX[i] && x <= tabX[i] + tabW[i]) { switchToRoot(i); break; }
                }
                return true;
            }
            if (y >= listTop && y < listBottom) {
                int idx = topIndex + (int) ((y - listTop) / rowH);
                if (idx >= 0 && idx < dirs.size()) {
                    sel = idx;
                    confirm();
                }
            }
        }
        return true;
    }
}
