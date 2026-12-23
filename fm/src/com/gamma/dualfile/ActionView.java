package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * 操作面板覆盖层（下屏，v1.47 双列卡片改版 · 方案 A）：
 * 按 L2（104）打开。20 项排成 2 列 × 10 行卡片，每张卡片：左侧彩色像素图标块 + 标题 + 副标题（说明 / 当前状态），
 * 开关项右侧为像素开关。一屏看全，不再把 17 项挤成单列细条。
 * 方向键 ←→ 换列、↑↓ 换行（到边回绕）、A 确认、B 关闭；也可直接点。
 */
final class ActionView extends View {

    interface Listener {
        void onItem(String id);
        void onClose();
    }

    /** 行优先（左列、右列成对）排布，共 22 项（v1.48：新增重做 / 属性）。 */
    static final String[] IDS = {
            "edit", "newtxt",
            "mkdir", "rename",
            "search", "large",
            "batchname", "delete",
            "sort", "sortdir",
            "hidden", "overview",
            "unzip", "zip",
            "undo", "redo",
            "attr", "fav_add",
            "webshare", "open",
            "settings", "close"
    };
    private static final String[] TITLES = {
            L.t("编辑文本"), L.t("新建文本"),
            L.t("新建文件夹"), L.t("重命名"),
            L.t("搜索文件名"), L.t("找大文件"),
            L.t("批量重命名"), L.t("删除选中"),
            L.t("切换排序"), L.t("排序方向"),
            L.t("显示隐藏文件"), L.t("存储概览"),
            L.t("解压 ZIP…"), L.t("压缩为 ZIP"),
            L.t("撤销上一步"), L.t("重做操作"),
            L.t("属性 / 校验值"), L.t("收藏当前目录"),
            L.t("局域网共享"), L.t("打开 / 安装"),
            L.t("设置"), L.t("关闭面板")
    };
    private static final String[] ICONS = {
            "▸", "＋",
            "＋", "◫",
            "⌕", "◐",
            "★", "×",
            "↕", "↑",
            "◐", "▦",
            "↓", "▤",
            "↶", "↷",
            "i", "★",
            "↗", "▶",
            "☰", "×"
    };
    private static final int[] TILE_COLORS = {
            0xFF00897B, 0xFF0E4DA4,
            0xFF3B6FE0, 0xFF4A5568,
            0xFF3B6FE0, 0xFF7B3FB8,
            0xFFD98E00, 0xFFE5484D,
            0xFFF08C00, 0xFFF08C00,
            0xFF00897B, 0xFF3B6FE0,
            0xFF00897B, 0xFF7B3FB8,
            0xFFF08C00, 0xFFD98E00,
            0xFF00897B, 0xFFD98E00,
            0xFF00897B, 0xFF7B3FB8,
            0xFF3B6FE0, 0xFF4A5568
    };
    /** 静态副标题；sort / sortdir / hidden / undo / redo / fav_add 等由调用方通过 setData 覆盖为当前状态。 */
    private static final String[] HINTS = {
            L.t("上屏画布 + 下屏键盘"), L.t("新建 .txt 并编辑"),
            L.t("在当前目录新建"), L.t("给选中项改名"),
            L.t("当前目录内递归查找"), L.t("大于 50MB · 可选范围"),
            L.t("标记多项 · 模板 {n}"), L.t("需再按一次确认"),
            L.t("名称 / 大小 / 时间"), L.t("升序 / 降序"),
            L.t("点文件只显示点开头"), L.t("在上屏展示"),
            L.t("当前文件夹 / 同名 / 选位置"), L.t("压缩选中项"),
            L.t("恢复上一步（可多步）"), L.t("重做刚撤销的一步"),
            L.t("大小 / 时间 / 权限 / MD5 / SHA-1"), L.t("加到快捷跳转"),
            L.t("局域网传文件 · PIN 鉴权"), L.t("APK 安装 / 其它外开"),
            L.t("收藏 / 隐藏 / 排序 / 退出"), L.t("返回文件列表")
    };

    private String[] shown = IDS.clone();

    private Listener listener;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private String[] values = new String[IDS.length];
    private int sel = 0;
    private boolean hidOn;
    private float d;
    private String title = L.t("操作面板");
    private float gTopH, gFootH, gPadX, gPadV, gGapX, gGapY, gCardH, gBW, gBH, gX0, gY0, gColW;

    public ActionView(Context c) { super(c); init(); }
    public ActionView(Context c, android.util.AttributeSet a) { super(c, a); init(); }
    public ActionView(Context c, android.util.AttributeSet a, int s) { super(c, a, s); init(); }

    private void init() {
        d = Ui.dens(getContext());
        for (int i = 0; i < values.length; i++) values[i] = "";
        reloadShown();
        setFocusable(true);
    }

    static int indexOf(String id) {
        for (int i = 0; i < IDS.length; i++) if (IDS[i].equals(id)) return i;
        return -1;
    }

    /** v1.66：按按钮偏好刷新可见顺序（隐藏项不显示，固定项始终保留）。 */
    void reloadShown() {
        String[] vis = BtnPrefs.visibleAll(getContext(), BtnPrefs.SCOPE_ACT);
        shown = (vis != null && vis.length > 0) ? vis : IDS.clone();
        if (sel < 0 || sel >= shown.length) sel = 0;
    }

    static String titleOf(String id) {
        int i = indexOf(id);
        return i >= 0 ? TITLES[i] : id;
    }

    static String iconOf(String id) {
        int i = indexOf(id);
        return i >= 0 ? ICONS[i] : "▸";
    }

    static int colorOf(String id) {
        int i = indexOf(id);
        return i >= 0 ? TILE_COLORS[i] : 0xFF3B6FE0;
    }

    static String hintOf(String id) {
        int i = indexOf(id);
        return i >= 0 ? HINTS[i] : "";
    }

    private int rows() {
        return Math.max(1, (shown.length + 1) / 2);
    }

    void setListener(Listener l) { listener = l; }
    void setTitle(String t) { title = t == null ? L.t("操作面板") : t; }
    void reset() { reloadShown(); sel = 0; invalidate(); }

    void setData(String[] v) {
        for (int i = 0; i < values.length; i++) {
            values[i] = (v != null && i < v.length && v[i] != null) ? v[i] : "";
        }
        int hi = indexOf("hidden");
        hidOn = hi >= 0 && L.t("开").equals(values[hi]);
        invalidate();
    }

    /** 兼容旧的一维上下移动：按行移动、保持列。 */
    void move(int delta) {
        moveY(delta);
    }

    void moveY(int dir) {
        int n = shown.length;
        if (n <= 0) return;
        int rows = rows();
        int row = sel / 2;
        int col = sel % 2;
        row = ((row + dir) % rows + rows) % rows;
        int ni = row * 2 + col;
        if (ni >= n) ni = row * 2 + (n - 1) % 2;
        if (ni >= 0 && ni < n) sel = ni;
        invalidate();
    }

    void moveX(int dir) {
        int n = shown.length;
        int row = sel / 2;
        int col = (sel % 2 + dir + 2) % 2;
        int ni = row * 2 + col;
        if (ni >= n) ni = sel;
        if (ni >= 0 && ni < n) sel = ni;
        invalidate();
    }

    void confirm() {
        if (listener == null || sel < 0 || sel >= shown.length) return;
        if ("close".equals(shown[sel])) { listener.onClose(); return; }
        listener.onItem(shown[sel]);
    }

    private void layoutBox(int w, int h) {
        d = Ui.densPx(w, h);   // 按 View 真实像素自适应
        int ROWS = rows();
        gTopH = 40 * d;
        gFootH = 26 * d;
        gPadX = 12 * d;
        gPadV = 4 * d;
        gGapX = 8 * d;
        gGapY = 5 * d;
        float availH = h - 10 * d;
        gCardH = (availH - gTopH - gFootH - 2 * gPadV - (ROWS - 1) * gGapY) / ROWS;
        if (gCardH < 32 * d) {
            gGapY = 3 * d;
            gCardH = (availH - gTopH - gFootH - 2 * gPadV - (ROWS - 1) * gGapY) / ROWS;
        }
        if (gCardH > 46 * d) gCardH = 46 * d;
        gBH = gTopH + gPadV + ROWS * gCardH + (ROWS - 1) * gGapY + gPadV + gFootH;
        gBW = Math.round(w * 0.92f);
        gX0 = (w - gBW) / 2f;
        gY0 = Math.max(4 * d, (h - gBH) / 2f);
        gColW = (gBW - 2 * gPadX - gGapX) / 2f;
    }

    /* ---------- 绘制小工具（与 SettingsView 同一套像素卡片样式） ---------- */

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

    /** 彩色像素图标块：方块 + 右下 2.5px 墨色硬投影 + 2.5px 墨框 + 白色字符。 */
    private void tile(Canvas c, float l, float t, float size, int bg, int fg, String glyph) {
        float sh = 2.5f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.INK);
        c.drawRect(l + sh, t + sh, l + size + sh, t + size + sh, p);
        fillBox(c, l, t, l + size, t + size, bg, Ui.INK, 2.5f);
        text(c, glyph, l + size / 2f, t + size / 2f, size * 0.56f, fg, Paint.Align.CENTER);
    }

    /** 像素开关：绿底轨道 + 白方块滑块，左侧写 开 / 关。 */
    private void toggle(Canvas c, boolean on, float right, float cy) {
        float tw = 30 * d, th = 15 * d;
        float l = right - tw, t = cy - th / 2f;
        fillBox(c, l, t, l + tw, t + th, on ? Ui.OK : 0xFFD8CEB4, Ui.INK, 2.5f);
        float ks = th - 4 * d;
        float kx = on ? l + tw - ks - 2 * d : l + 2 * d;
        float ky = t + 2 * d;
        fillBox(c, kx, ky, kx + ks, ky + ks, 0xFFFFFFFF, Ui.INK, 2f);
    }

    private float cardLeft(int i) {
        return gX0 + gPadX + (i % 2) * (gColW + gGapX);
    }

    private float cardTop(int i) {
        return gY0 + gTopH + gPadV + (i / 2) * (gCardH + gGapY);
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
        tile(c, x0 + 16 * d, y0 + (gTopH - tt) / 2f, tt, 0xFFFFFFFF, Ui.ACCENT, "☰");
        text(c, title, x0 + 16 * d + tt + 10 * d, y0 + gTopH * 0.5f, 18 * d, Ui.ON_ACCENT, Paint.Align.LEFT);
        p.setColor(Ui.INK);
        c.drawRect(x0 + 4, y0 + gTopH - 2 * d, x0 + bw - 4, y0 + gTopH, p);

        // 双列卡片（按可见顺序）
        for (int i = 0; i < shown.length; i++) {
            drawCard(c, i, cardLeft(i), cardLeft(i) + gColW, cardTop(i), gCardH);
        }

        // 底栏
        float fy = y0 + bh - gFootH;
        fillBox(c, x0, fy, x0 + bw, y0 + bh, Ui.BAR, 0, 0);
        p.setColor(Ui.INK);
        c.drawRect(x0 + 4, fy, x0 + bw - 4, fy + 3.5f, p);
        text(c, L.t("↑↓←→ 选择    A / 点击：执行    B：返回"), x0 + 16 * d, fy + (gFootH + 2 * d) * 0.5f,
                11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
        text(c, L.t("共 ") + shown.length + L.t(" 项 · 双列"), x0 + bw - 16 * d, fy + (gFootH + 2 * d) * 0.5f,
                11.5f * d, Ui.TXT_FAINT, Paint.Align.RIGHT);
    }

    private void drawCard(Canvas c, int i, float l, float r, float t, float h) {
        String id = shown[i];
        int oi = indexOf(id);
        if (oi < 0) return;
        String title = TITLES[oi];
        String icon = ICONS[oi];
        int tileColor = TILE_COLORS[oi];
        String hint = HINTS[oi];
        boolean selected = i == sel;
        boolean danger = "delete".equals(id);
        float cy = t + h * 0.5f;

        // 硬投影（浅棕）+ 白底墨框
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.SHADOW);
        c.drawRect(l + 4, t + 4, r + 4, t + h + 4, p);
        fillBox(c, l, t, r, t + h, Ui.CARD, Ui.INK, 3f);
        if (selected) Ui.focusInside(c, p, l, t, r, t + h, d);

        // 图标块
        float ts = Math.min(23 * d, h - 12 * d);
        tile(c, l + 9 * d, cy - ts / 2f, ts, tileColor, 0xFFFFFFFF, icon);

        float tx = l + 9 * d + ts + 9 * d;
        float rx = r - 10 * d;
        boolean isToggle = "hidden".equals(id);
        String val = values[oi] == null ? "" : values[oi];
        String sub = hint;
        if ("sort".equals(id)) {
            sub = val.isEmpty() ? L.t("当前：名称 ↑") : L.t("当前：") + val;
        } else if ("sortdir".equals(id)) {
            sub = val.isEmpty() ? L.t("当前：升序 ↑") : L.t("当前：") + val;
        } else if ("hidden".equals(id)) {
            sub = L.t("当前：") + (hidOn ? L.t("开") : L.t("关"));
        } else if ("undo".equals(id)) {
            sub = val.isEmpty() ? hint : val;
        } else if ("redo".equals(id)) {
            sub = val.isEmpty() ? hint : val;
        } else if ("fav_add".equals(id)) {
            sub = val.isEmpty() ? hint : val;
        } else if (!val.isEmpty()) {
            sub = val;
        }

        // 标题（第一行）
        int titleColor = danger ? Ui.BTN_DANGER : Ui.TXT;
        float titleSize = 14 * d;
        float resW = isToggle ? 42 * d : 0;
        p.setTypeface(Ui.FB);
        p.setTextSize(titleSize);
        float titleMax = Math.max(30 * d, rx - resW - tx);
        text(c, Ui.fit(p, title, titleMax), tx, t + h * 0.34f, titleSize, titleColor, Paint.Align.LEFT);

        // 副标题 / 当前状态（第二行）
        float subSize = 10.5f * d;
        p.setTypeface(Ui.F);
        p.setTextSize(subSize);
        float subMax = Math.max(30 * d, rx - (isToggle ? 36 * d : 0) - tx);
        int subColor = selected ? Ui.ACCENT : Ui.TXT_FAINT;
        if (("undo".equals(id) || "redo".equals(id)) && val.isEmpty()) subColor = Ui.TXT_FAINT;
        text(c, Ui.fit(p, sub, subMax), tx, t + h * 0.70f, subSize, subColor, Paint.Align.LEFT);

        // 右侧：开关
        if (isToggle) {
            toggle(c, hidOn, rx, cy);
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
                if (listener != null) listener.onClose();
                return true;
            }
            for (int i = 0; i < shown.length; i++) {
                float cl = cardLeft(i), ct = cardTop(i);
                if (x >= cl && x <= cl + gColW && y >= ct && y <= ct + gCardH) {
                    sel = i;
                    confirm();
                    return true;
                }
            }
        }
        return true;
    }
}
