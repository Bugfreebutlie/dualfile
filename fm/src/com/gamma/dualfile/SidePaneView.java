package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * v1.57：上屏分屏的「对侧匣」——第二个目录。
 * 上屏在预览模式下左右分屏：一侧是原来的文件预览，另一侧是这个目录浏览窗；
 * 它显示另一个存储根（下屏在内部存储 → 这里默认 TF 卡，反之内部存储），可点文件夹进入、返回上级、切换存储根，
 * 当前目录就是下屏「复制 / 移动 / 解压到对侧匣」的默认目标，不用再开全屏目录选择层。
 *
 * v1.58：列表画风 / 格式 / 大小与下屏 ConsoleView 统一（行高 42dp、40×20dp 类型角标、14.5dp 文件名、
 *        11.5dp 大小、隔行浅底 + 分隔线，统一按底屏密度 DL=1.78 绘制）；顶栏新增「⇄ 换边」。
 * v1.59：默认对侧匣在左，并默认打开「下屏所在存储之外」的另一个分区；新增「全屏」收起为侧边细把手。
 * v1.60：版面重排——去掉整行路径行和底栏，只保留一条顶栏：
 *        [↑ 上级]  面包屑  [当前卷容量胶囊]  [⤢ 全屏] [⇄ 换边]
 *        点容量胶囊切换到另一个存储根；按钮放大到 34dp 高；列表区从 10 行变成 12 行。
 * v1.61：支持按键焦点（跨屏联动）——sel 选中行、focused 黄框（未聚焦时细灰线），
 *        ↑↓ 移动选中 / A 进入目录 / B 返回上级；触摸点行也会选中并通知主界面。
 */
final class SidePaneView extends View {

    interface Listener {
        void onDirChanged(File dir);
        void onSwapSide();
        void onCollapseSide();   // v1.59：点「⤢ 全屏」→ 收起为侧边细把手，预览占满上屏
        void onExpandSide();     // v1.59：点细把手 → 恢复分屏
        void onSelChanged(File f);   // v1.61：选中行变化（同步下屏信息卡）
        void onSideTouched();        // v1.61：用户触摸了侧栏列表（把焦点交给侧栏）
    }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF upRect = new RectF(), swapRect = new RectF(), fullRect = new RectF();
    private final RectF listRect = new RectF();
    private final List<float[]> pillRects = new ArrayList<float[]>();
    private File pillRoot;            // v1.60：顶栏只画「当前卷」一枚胶囊，点它切到另一个存储根

    private float df = 2.30625f;                      // 顶栏（边框）密度：与预览顶栏同高
    private static final float DL = Ui.densPx(1280, 960);   // 内容密度：与下屏 ConsoleView 同一基准（1.78）

    private Listener listener;
    private boolean sideLeft;                         // true = 对侧匣在左、预览在右
    private boolean collapsed;                        // v1.59：收起成侧边细把手

    private File root;
    private File dir;
    private File[] entries = new File[0];
    private int dirN = 0;

    private float scrollY = 0f;
    private float downY = 0f, downScroll = 0f;
    private boolean dragging;
    private int pressedRow = -1;
    private int sel = -1;              // v1.61：键盘/触摸选中的行
    private boolean focused;           // v1.61：焦点是否在上屏对侧匣（true=亮黄框）
    private String msg = "";

    SidePaneView(Context c) {
        super(c);
        setClickable(true);
        setFocusable(true);
    }

    void setListener(Listener l) { listener = l; }

    /** 顶栏密度（由主界面按上屏整块尺寸传入，保证与左侧预览顶栏同高）。 */
    void setDens(float v) {
        if (v > 0 && Math.abs(v - df) > 0.001f) { df = v; invalidate(); }
    }

    /** 当前是否在左侧（由主界面切换左右后同步过来，用于把分屏墨线画在靠预览的那一边）。 */
    void setSideLeft(boolean left) {
        if (sideLeft != left) { sideLeft = left; invalidate(); }
    }

    /** v1.59：收起 / 展开（收起时整块缩成侧边细把手，只画竖排「对侧匣 ›」，点一下展开）。 */
    void setCollapsed(boolean v) {
        if (collapsed != v) { collapsed = v; invalidate(); }
    }

    /* ---------- v1.61：按键焦点与选中 ---------- */

    void setFocused(boolean v) {
        if (focused != v) { focused = v; invalidate(); }
    }

    int selIndex() { return sel; }

    boolean hasEntries() { return entries.length > 0; }

    File selectedFile() {
        return (sel >= 0 && sel < entries.length) ? entries[sel] : null;
    }

    /** 把当前选中行滚进可视区（列表区从顶栏下沿到屏底）。 */
    void ensureSelVisible() {
        if (sel < 0) return;
        float lt = listTop(), vh = getHeight() - lt, rh = rowH();
        if (vh <= 0) return;
        float top = sel * rh, bot = top + rh;
        if (top < scrollY) scrollY = top;
        else if (bot > scrollY + vh) scrollY = bot - vh;
        float ms = maxScroll();
        if (scrollY > ms) scrollY = ms;
        if (scrollY < 0f) scrollY = 0f;
    }

    /** 选中第一行（触摸进入焦点时用）。 */
    void focusFirst() {
        if (entries.length == 0) { sel = -1; return; }
        sel = 0;
        ensureSelVisible();
        invalidate();
        notifySel();
    }

    /** 从下屏第一行按 ↑ 跳到上屏：落到侧栏最后一行。 */
    void focusLast() {
        if (entries.length == 0) { sel = -1; invalidate(); return; }
        sel = entries.length - 1;
        ensureSelVisible();
        invalidate();
        notifySel();
    }

    /** ↑↓ 移动选中：到顶/到底返回 false（由主界面决定回下屏）；v1.65 支持大步长并夹到两端。 */
    boolean moveSel(int delta) {
        if (entries.length == 0) return false;
        if (sel < 0) sel = 0;
        int ns = sel + delta;
        if (ns < 0) ns = 0;
        if (ns >= entries.length) ns = entries.length - 1;
        if (ns == sel) { ensureSelVisible(); return false; }
        sel = ns;
        ensureSelVisible();
        invalidate();
        notifySel();
        return true;
    }

    /** A：选中项是文件夹则进入，返回是否进入了目录。 */
    boolean enterSel() {
        File f = selectedFile();
        if (f == null || !f.isDirectory()) return false;
        enter(f);
        return true;
    }

    /** B：返回上级目录；已在根目录（无可退）返回 false，由主界面把焦点交回下屏。 */
    boolean backSel() {
        if (dir == null || root == null) return false;
        if (dir.getAbsolutePath().equals(root.getAbsolutePath())) return false;
        up();
        return true;
    }

    private void notifySel() {
        if (listener != null) listener.onSelChanged(selectedFile());
    }

    /** 首次显示时初始化：默认打开「下屏所在存储之外」的另一个存储根（下屏在内部存储 → TF 卡，反之内部存储）。 */
    void ensureInit(File consoleDir) {
        if (root == null || dir == null || !root.isDirectory()) {
            List<File> rs = FileOps.roots();
            if (rs.isEmpty()) { entries = new File[0]; dirN = 0; invalidate(); return; }
            File pick = null;
            if (consoleDir != null && rs.size() > 1) {
                String cp = consoleDir.getAbsolutePath();
                for (File r : rs) {
                    String rp = r.getAbsolutePath();
                    boolean same = cp.equals(rp) || cp.startsWith(rp + "/");
                    if (!same) { pick = r; break; }
                }
            }
            root = pick != null ? pick : rs.get(0);
            dir = root;
            load(dir);
            return;
        }
        if (!dir.isDirectory()) {
            dir = root;
            load(dir);
        }
    }

    boolean isUsable() { return dir != null && dir.isDirectory(); }

    /** v1.64：当前是否停在本卷根目录（跨屏 ↓ 只在卷根生效，进入子目录后边界只停住）。 */
    boolean atRoot() {
        return dir != null && root != null && dir.getAbsolutePath().equals(root.getAbsolutePath());
    }

    /** 复制 / 移动 / 解压完成后重新读取当前目录，让新出现的条目立刻可见（保留选中的文件）。 */
    void refresh() {
        if (dir == null || !dir.isDirectory()) return;
        File keep = selectedFile();
        load(dir);
        if (keep != null) {
            String kp = keep.getAbsolutePath();
            for (int i = 0; i < entries.length; i++) {
                if (entries[i].getAbsolutePath().equals(kp)) { sel = i; ensureSelVisible(); break; }
            }
        }
        invalidate();
        notifySel();
    }

    File currentDir() { return dir; }

    private void load(File f) {
        dir = f;
        scrollY = 0f;
        pressedRow = -1;
        dragging = false;
        msg = "";
        List<File> ds = new ArrayList<File>(), fs = new ArrayList<File>();
        File[] raw = null;
        try { raw = f.listFiles(); } catch (Throwable ignored) {}
        if (raw == null) {
            msg = L.t("无法读取此文件夹");
        } else {
            for (File x : raw) {
                if (x == null) continue;
                String n = x.getName();
                if (n == null || n.startsWith(".")) continue;
                if (x.isDirectory()) ds.add(x); else fs.add(x);
            }
            Comparator<File> cmp = new Comparator<File>() {
                public int compare(File a, File b) {
                    return a.getName().compareToIgnoreCase(b.getName());
                }
            };
            File[] da = ds.toArray(new File[0]);
            File[] fa = fs.toArray(new File[0]);
            try { Arrays.sort(da, cmp); Arrays.sort(fa, cmp); } catch (Throwable ignored) {}
            entries = new File[da.length + fa.length];
            System.arraycopy(da, 0, entries, 0, da.length);
            System.arraycopy(fa, 0, entries, da.length, fa.length);
            dirN = da.length;
            if (entries.length == 0) msg = L.t("（空目录）");
        }
        if (raw == null) { entries = new File[0]; dirN = 0; }
        sel = entries.length > 0 ? 0 : -1;
        invalidate();
        if (listener != null) listener.onDirChanged(dir);
        notifySel();
    }

    private void enter(File f) {
        if (f == null || !f.isDirectory()) return;
        if (!f.canRead()) { msg = L.t("无法读取此文件夹"); invalidate(); return; }
        load(f);
    }

    private void up() {
        if (dir == null || root == null) return;
        String dp = dir.getAbsolutePath(), rp = root.getAbsolutePath();
        if (dp.equals(rp)) return;
        File par = dir.getParentFile();
        if (par != null && (par.getAbsolutePath().equals(rp) || par.getAbsolutePath().startsWith(rp + "/"))) {
            load(par);
        } else {
            load(root);
        }
    }

    /** v1.60：点顶栏「当前卷」胶囊 → 切到另一个存储根（内部存储 ↔ TF 卡）。 */
    private void cycleVol() {
        List<File> rs = FileOps.roots();
        if (rs.size() < 2) return;
        int cur = -1;
        String rp = root == null ? "" : root.getAbsolutePath();
        for (int i = 0; i < rs.size(); i++) {
            if (rs.get(i).getAbsolutePath().equals(rp)) { cur = i; break; }
        }
        File next = rs.get((cur + 1) % rs.size());
        if (next == null || !next.isDirectory()) return;
        root = next;
        load(next);
    }

    /** v1.60：顶栏面包屑精简成「卷名 › 相对路径」（不再重复“共 N 项”），太长时从左侧截断保留当前目录名。 */
    private String shortCrumb() {
        if (dir == null) return "";
        String rp = root == null ? "" : root.getAbsolutePath();
        String dp = dir.getAbsolutePath();
        if (dp.equals(rp)) return L.t("根目录");     // 卷名已由右侧容量胶囊显示，这里不再重复
        if (dp.startsWith(rp)) {
            String rel = dp.substring(rp.length());
            if (rel.startsWith("/")) rel = rel.substring(1);
            if (!rel.isEmpty()) return rel.replace("/", " › ");
        }
        return dp;
    }

    /** 从左侧截断（保留尾部当前目录名），与 Ui.fit 的尾部截断相反。 */
    private String fitStart(Paint pt, String s, float maxW) {
        if (s == null) return "";
        if (maxW <= 0) return "";
        if (pt.measureText(s) <= maxW) return s;
        int lo = 0, hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (pt.measureText("…" + s.substring(s.length() - mid)) <= maxW) lo = mid; else hi = mid - 1;
        }
        return lo <= 0 ? "" : "…" + s.substring(s.length() - lo);
    }

    private boolean pillHit(float x, float y) {
        for (float[] r : pillRects) {
            if (x >= r[0] && x <= r[2] && y >= r[1] && y <= r[3]) return true;
        }
        return false;
    }

    /** 顶栏高度（52 * 顶栏密度），与预览顶栏对齐。 */
    float topBarH() { return 52 * df; }

    /** v1.60：去掉了路径行，列表紧贴顶栏。 */
    private float listTop() { return topBarH(); }

    private float rowH() { return 42 * DL; }

    private float maxScroll() {
        float lh = getHeight() - listTop();
        float content = entries.length * rowH();
        return Math.max(0f, content - Math.max(0f, lh));
    }

    private int rowAt(float y) {
        if (entries.length == 0) return -1;
        if (y < listRect.top || y > listRect.bottom) return -1;
        int i = (int) ((y - listRect.top + scrollY) / rowH());
        return (i >= 0 && i < entries.length) ? i : -1;
    }

    /** v1.59：收起态的侧边细把手——白底 + 外沿主题色细条 + 竖排「对侧匣」+ 展开方向箭头。 */
    private void drawHandle(Canvas c, int w, int h) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.BAR);
        c.drawRect(0, 0, w, h, p);
        float bar = Math.max(4f, 2f * df);
        // 外沿主题色细条（贴屏幕边）
        p.setColor(0xFF00897B);
        if (sideLeft) c.drawRect(0, 0, bar, h, p);
        else c.drawRect(w - bar, 0, w, h, p);
        // 靠预览一边墨线
        p.setColor(Ui.INK);
        if (sideLeft) c.drawRect(w - bar, 0, w, h, p);
        else c.drawRect(0, 0, bar, h, p);
        // 竖排文字：一个字一行，居中
        String lbl = L.t("对侧匣");
        float sz = 12.5f * DL;
        float step = sz * 1.24f;
        p.setTypeface(Ui.FB);
        p.setTextSize(sz);
        p.setTextAlign(Paint.Align.CENTER);
        float total = lbl.length() * step + step * 1.15f;
        float y = h / 2f - total / 2f + sz * 0.86f;
        p.setColor(Ui.TXT);
        for (int i = 0; i < lbl.length(); i++) {
            c.drawText(lbl.substring(i, i + 1), w / 2f, y, p);
            y += step;
        }
        // 展开方向箭头
        p.setTypeface(Ui.FB);
        p.setTextSize(sz * 1.45f);
        p.setColor(0xFF00897B);
        c.drawText(sideLeft ? "›" : "‹", w / 2f, y + sz * 0.15f, p);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.F);
        p.setStyle(Paint.Style.FILL);
    }

    /** v1.60：顶栏按钮统一画法（34dp 高、白底墨线框、按下主题色底）。 */
    private void headerBtn(Canvas c, RectF r, String text, boolean primary, boolean enabled) {
        float rad = 8 * DL;
        p.setStyle(Paint.Style.FILL);
        p.setColor(!enabled ? 0xFFE4DCC8 : (primary ? Ui.BTN_PRIMARY : Ui.CARD));
        Ui.rr(c, r, rad, rad, p);
        if (!primary) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(2f, 1.3f * DL));
            p.setColor(enabled ? Ui.INK : 0xFFB5AE9C);
            Ui.rr(c, new RectF(r.left + 0.65f * DL, r.top + 0.65f * DL, r.right - 0.65f * DL, r.bottom - 0.65f * DL), rad, rad, p);
            p.setStyle(Paint.Style.FILL);
        }
        p.setTypeface(Ui.FB);
        p.setTextSize(12.5f * DL);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(!enabled ? 0xFF9A9482 : (primary ? 0xFFFFFFFF : Ui.TXT));
        c.drawText(text, r.centerX(), r.centerY() + 4.5f * DL, p);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.F);
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (collapsed) { drawHandle(c, w, h); return; }
        float topH = topBarH();
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(Ui.F);
        p.setTextAlign(Paint.Align.LEFT);

        // 底色 + 分屏墨线（画在靠预览的一边）
        p.setColor(Ui.BG);
        c.drawRect(0, 0, w, h, p);
        float inkW = Math.max(4f, 2f * df);
        p.setColor(Ui.INK);
        if (sideLeft) c.drawRect(w - inkW, 0, w, h, p);
        else c.drawRect(0, 0, inkW, h, p);

        // ===== 顶栏（单行，与预览顶栏同高）：[↑] 面包屑 [当前卷胶囊] [⤢ 全屏] [⇄ 换边] =====
        p.setColor(Ui.BAR);
        c.drawRect(0, 0, w, topH, p);
        float cy = topH / 2f;
        float padX = 12 * DL;
        float btnH = 34 * DL, btnY = cy - btnH / 2f;

        // 右端两个常规按钮：[⤢ 全屏] [⇄ 换边]
        String swTxt = "⇄ " + L.t("换边");
        String fsTxt = "⤢ " + L.t("全屏");
        p.setTypeface(Ui.FB);
        p.setTextSize(12.5f * DL);
        float swW = p.measureText(swTxt) + 26 * DL;
        float fsW = p.measureText(fsTxt) + 26 * DL;
        swapRect.set(w - padX - swW, btnY, w - padX, btnY + btnH);
        fullRect.set(swapRect.left - 6 * DL - fsW, btnY, swapRect.left - 6 * DL, btnY + btnH);
        headerBtn(c, fullRect, fsTxt, false, true);
        headerBtn(c, swapRect, swTxt, false, true);

        // 左端：[↑] 上级按钮（到达根目录时置灰）
        boolean canUp = dir != null && root != null && !dir.getAbsolutePath().equals(root.getAbsolutePath());
        float upW = 44 * DL;
        upRect.set(padX, btnY, padX + upW, btnY + btnH);
        headerBtn(c, upRect, "↑", canUp, canUp);

        // 容量胶囊：只画当前卷一枚（点它切到另一个存储根）
        List<FileOps.Vol> vols = FileOps.volumes();
        int curVol = FileOps.volIndex(vols, dir);
        pillRects.clear();
        pillRoot = null;
        float crumbX = upRect.right + 8 * DL;
        float pillLeft = fullRect.left - 8 * DL;
        if (curVol >= 0 && curVol < vols.size()) {
            pillRoot = vols.get(curVol).root;
            List<FileOps.Vol> one = Collections.singletonList(vols.get(curVol));
            // 给面包屑留出至少 92dp；空间不够时 VolStrip 会自己按 去"剩" → 缩条 → 收边距 → 缩字号 适配
            float vLeft = VolStrip.draw(c, p, DL, pillLeft, crumbX + 92 * DL, cy, one, 0, pillRects);
            if (vLeft < pillLeft) pillLeft = vLeft;
        }

        // 中间：精简面包屑（卷名 › 相对路径；过长从左侧截断，当前目录名始终可见）
        String crumb = shortCrumb();
        float maxCrumb = pillLeft - 8 * DL - crumbX;
        if (maxCrumb > 24 * DL) {
            p.setTypeface(Ui.F);
            p.setTextSize(12.5f * DL);
            p.setColor(0xFF6B7686);
            c.drawText(fitStart(p, crumb, maxCrumb), crumbX, cy + 4.6f * DL, p);
        }

        p.setColor(Ui.INK);
        c.drawRect(0, topH - 4, w, topH, p);

        // ===== 列表（v1.60：去掉了路径行和底栏，列表直接铺到屏底，画风与下屏 ConsoleView 一致）=====
        float listTop = listTop();
        float listBot = h;
        listRect.set(0, listTop, w, listBot);
        float rh = rowH();
        float maxS = maxScroll();
        if (scrollY > maxS) scrollY = maxS;

        c.save();
        c.clipRect(0, listTop, w, listBot);
        if (entries.length == 0) {
            p.setTextAlign(Paint.Align.CENTER);
            p.setTypeface(Ui.F);
            p.setTextSize(14 * DL);
            p.setColor(Ui.TXT_SUB);
            c.drawText(msg.isEmpty() ? L.t("（空目录）") : msg, w / 2f, listTop + 70 * DL, p);
            p.setTextAlign(Paint.Align.LEFT);
        } else {
            int first = Math.max(0, (int) (scrollY / rh));
            int last = Math.min(entries.length - 1, (int) ((scrollY + (listBot - listTop)) / rh) + 1);
            for (int i = first; i <= last; i++) {
                drawRow(c, i, w, listTop + i * rh - scrollY, rh);
            }
        }
        c.restore();

        // 滚动条（与下屏同一画法）
        if (maxS > 0.5f) {
            float vpH = listBot - listTop;
            float contentH = entries.length * rh;
            float thumbH = Math.max(26 * DL, vpH * vpH / Math.max(1f, contentH));
            if (thumbH > vpH - 8 * DL) thumbH = Math.max(8 * DL, vpH - 8 * DL);
            float ty = listTop + 4 * DL + (vpH - 8 * DL - thumbH) * Math.min(1f, Math.max(0f, scrollY / maxS));
            float sx = w - 12 * DL, sw = 3.4f * DL;
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x2E808A96);
            c.drawRect(sx, listTop + 4 * DL, sx + sw, listBot - 4 * DL, p);
            p.setColor(0xA6596470);
            c.drawRect(sx, ty, sx + sw, ty + thumbH, p);
        }

        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.F);
        p.setStyle(Paint.Style.FILL);
    }

    /** 行绘制：与 ConsoleView.drawList 同一套样式（类型角标 / 文件名 / 大小 / 隔行底 / 分隔线）。 */
    private void drawRow(Canvas c, int i, int w, float y, float rh) {
        float dl = DL;
        File f = entries[i];
        boolean isDir = i < dirN;
        p.setStyle(Paint.Style.FILL);
        if (i % 2 == 0) {
            p.setColor(Ui.CARD_DIM);
            c.drawRect(0, y, w, y + rh, p);
        }
        if (i == sel) {
            // v1.61：焦点在侧栏 = 亮黄框；焦点在下屏时选中行只留细灰线（与下屏列表互斥规则一致）
            if (focused) {
                Ui.focusInside(c, p, 1.5f * dl, y + 2 * dl, w - 1.5f * dl, y + rh - 2 * dl, dl);
            } else {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(2.5f * dl);
                p.setColor(0xFFB4BFCC);
                c.drawRect(1.5f * dl, y + 2 * dl, w - 1.5f * dl, y + rh - 2 * dl, p);
                p.setStyle(Paint.Style.FILL);
            }
        } else if (i == pressedRow) {
            Ui.focusInside(c, p, 1.5f * dl, y + 2 * dl, w - 1.5f * dl, y + rh - 2 * dl, dl);
        }

        String ext = Ui.ext(f.getName());
        float tagX = 16 * dl, tagW = 40 * dl, tagH = 20 * dl, tagY = y + (rh - tagH) / 2f;
        p.setColor(isDir ? Ui.ACCENT : Ui.extColor(ext));
        Ui.rr(c, new RectF(tagX, tagY, tagX + tagW, tagY + tagH), 5 * dl, 5 * dl, p);
        p.setColor(Ui.ON_ACCENT);
        p.setTypeface(Ui.FB);
        p.setTextSize(9.5f * dl);
        p.setTextAlign(Paint.Align.CENTER);
        String tagTxt = isDir ? L.t("目录") : (ext.isEmpty() ? L.t("文件") : ext.toUpperCase(Locale.ROOT));
        if (tagTxt.length() > 4) tagTxt = tagTxt.substring(0, 4);
        c.drawText(tagTxt, tagX + tagW / 2f, tagY + tagH * 0.72f, p);
        p.setTextAlign(Paint.Align.LEFT);

        float nameX = tagX + tagW + 10 * dl;
        String sizeTxt = isDir ? "" : FileOps.sizeText(f);
        p.setTextSize(14.5f * dl);
        p.setTypeface(isDir ? Ui.FB : Ui.F);
        float sizeW = sizeTxt.isEmpty() ? 0 : p.measureText(sizeTxt);
        p.setColor(isDir ? Ui.ACCENT : Ui.TXT);
        c.drawText(Ui.fit(p, f.getName(), w - nameX - sizeW - 26 * dl), nameX, y + rh * 0.64f, p);
        if (!sizeTxt.isEmpty()) {
            p.setTextAlign(Paint.Align.RIGHT);
            p.setTypeface(Ui.F);
            p.setTextSize(11.5f * dl);
            p.setColor(Ui.TXT_SUB);
            c.drawText(sizeTxt, w - 12 * dl, y + rh * 0.64f, p);
            p.setTextAlign(Paint.Align.LEFT);
        }
        p.setColor(Ui.DIVIDER);
        c.drawRect(0, y + rh - 2, w, y + rh - 1, p);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        int act = e.getActionMasked();
        if (collapsed) {
            // 收起态：整条把手按一下即展开
            if (act == MotionEvent.ACTION_UP) {
                if (listener != null) listener.onExpandSide();
            }
            return true;
        }
        if (act == MotionEvent.ACTION_DOWN) {
            downY = y;
            downScroll = scrollY;
            dragging = false;
            pressedRow = -1;
            boolean inHeaderBtn = upRect.contains(x, y) || pillHit(x, y)
                    || fullRect.contains(x, y) || swapRect.contains(x, y);
            if (!inHeaderBtn && y >= listTop() && y <= getHeight()) {
                pressedRow = rowAt(y);
                // v1.61：一碰侧栏列表，焦点就交给侧栏（主界面据此点亮下屏信息卡/黄框）
                if (pressedRow >= 0 && listener != null) listener.onSideTouched();
            }
            invalidate();
            return true;
        }
        if (act == MotionEvent.ACTION_MOVE) {
            if (pressedRow >= 0 && Math.abs(y - downY) > Math.max(12f, 6f * DL)) {
                dragging = true;
                pressedRow = -1;
            }
            if (dragging) {
                float ns = downScroll - (y - downY);
                if (ns < 0f) ns = 0f;
                float ms = maxScroll();
                if (ns > ms) ns = ms;
                scrollY = ns;
                invalidate();
            }
            return true;
        }
        if (act == MotionEvent.ACTION_UP) {
            int pr = pressedRow;
            boolean dg = dragging;
            pressedRow = -1;
            dragging = false;
            if (!dg) {
                boolean onPill = pillHit(x, y);
                if (swapRect.contains(x, y)) {
                    if (listener != null) listener.onSwapSide();
                } else if (fullRect.contains(x, y)) {
                    if (listener != null) listener.onCollapseSide();
                } else if (onPill) {
                    cycleVol();
                } else if (upRect.contains(x, y)) {
                    up();
                } else if (y >= listTop() && y <= getHeight() && pr >= 0 && pr < entries.length) {
                    sel = pr;
                    File f = entries[pr];
                    invalidate();
                    if (f.isDirectory()) enter(f);
                    else notifySel();
                }
            }
            invalidate();
            return true;
        }
        if (act == MotionEvent.ACTION_CANCEL) {
            pressedRow = -1;
            dragging = false;
            invalidate();
            return true;
        }
        return super.onTouchEvent(e);
    }
}
