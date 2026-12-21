package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/**
 * 操作说明覆盖层（上屏，大字好读；v1.28 像素卡片式改版）。按 MENU 打开，任意键 / 点一下关闭。
 * 暖纸面板 + 主蓝标题栏，9 组说明各占一张白色墨框卡片（彩色图标块 + 分组标题 + 说明正文，正文自动换行 /
 * 缩字号塞进两行），底部白底墨线提示条。上屏 16:9 基准，按 View 真实像素自适应。
 */
final class HelpView extends View {

    private static final String[][] GROUPS = {
            {L.t("上屏 · 展示"), L.t("选中即展示：图片点图或按 A 全屏（1.55× 触摸拖动平移）；文本自动识别 UTF-8/GBK/UTF-16，底部分页“继续加载”；点目录网格可直接进入")},
            {L.t("下屏 · 列表操作"), L.t("↑↓ 选文件（到顶/到底回绕）· 触摸上下拖动列表 · A 进目录 · B 返回 · X 标记 · Y 全选 · L1/R1 收藏")},
            {L.t("右侧按钮区"), L.t("→ 跳到右边按钮 · ↑↓←→ 选按钮 · A 执行 · B 回列表；删除：→ ↓ A 再按 A 确认，B 取消")},
            {L.t("编辑文本"), L.t("选中文本 →「编辑文本」：下屏键盘 + 光标条（←字/字→/↑行/↓行）；Y 保存 · B 退出 · A 换行 · X 退格")},
            {L.t("播放 / 外部打开"), L.t("选中视频 → A 直接播放，或 → 选「▶ 播放视频」跳转本机播放器（多个可选）；音频/图片等也能外部打开")},
            {L.t("搬运（复制 / 移动）"), L.t("L3 复制 · R3 移动 → 下屏选目标文件夹 → 摘要页 A 确认 · B 取消；SELECT 多步撤销（最多 20 步），面板「重做操作」恢复")},
            {L.t("菜单 / 设置"), L.t("L2 操作面板（22 项）：编辑/新建/批量改名/搜索/找大文件/排序/解压压缩/撤销重做/属性与 MD5；R2 设置：收藏/最近访问/隐藏/退出；共享带 PIN")},
            {L.t("收藏 · 最近访问"), L.t("底栏「＋ 收藏」= 收藏当前 / 选文件夹（含TF卡）/ 管理；顶栏存储胶囊点一下切内部存储↔TF卡；管理：↑↓选 · L1/R1调序 · A移除 · X改名 · Y收藏当前 · ←→最近访问（A跳转/X收藏/Y清空）")},
            {L.t("退出软件"), L.t("START 连按两次退出 · 或 → 设置 → 退出软件（A/点击两次确认）· 长按 B 直接退出回桌面 · MENU 看本说明")}
    };
    private static final String[] ICONS = {"▦", "☰", "▸", "A", "▶", "↶", "☰", "★", "×"};
    private static final int[] TILE_COLORS = {
            0xFF3B6FE0, 0xFF00897B, 0xFF7B3FB8, 0xFF00897B,
            0xFF7B3FB8, 0xFFF08C00, 0xFF3B6FE0, 0xFFF08C00, 0xFFE5484D
    };

    interface Listener { void onClose(); }

    private final Pix px = new Pix();
    private Listener listener;

    HelpView(Context c) {
        super(c);
        setFocusable(true);
    }

    void setListener(Listener l) { listener = l; }

    private void close() { if (listener != null) listener.onClose(); }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        px.d = Ui.densPx(w, h);
        float d = px.d;
        c.drawColor(0x99000000);

        float bw = Math.round(w * 0.94f);
        float padX = 14 * d, padV = 8 * d, gap = 5 * d;
        float topH = 46 * d, footH = 26 * d;
        int n = GROUPS.length;
        float maxBox = h - 14 * d;
        float cardH = Math.max(28 * d, (maxBox - topH - footH - 2 * padV - (n - 1) * gap) / n);
        float bh = topH + padV + n * cardH + (n - 1) * gap + padV + footH;
        if (bh > maxBox) {
            cardH = Math.max(24 * d, (maxBox - topH - footH - 2 * padV - (n - 1) * gap) / n);
            bh = topH + padV + n * cardH + (n - 1) * gap + padV + footH;
        }
        float x0 = (w - bw) / 2f, y0 = Math.max(6 * d, (h - bh) / 2f);

        px.panel(c, x0, y0, bw, bh);
        px.header(c, x0, y0, bw, topH, 0xFFFFFFFF, Ui.ACCENT, "▤", L.t("操作说明 · 按任意键 / 点一下关闭"));

        float cx0 = x0 + padX, cx1 = x0 + bw - padX;
        float ty = y0 + topH + padV;
        for (int i = 0; i < n; i++) {
            drawGroup(c, i, cx0, cx1, ty, cardH);
            ty += cardH + gap;
        }

        px.footer(c, x0, y0, bw, bh, footH,
                L.t("MENU 打开 / 关闭本说明    ·    任意键或点一下关闭"),
                L.t("共 ") + n + L.t(" 组"));
    }

    private void drawGroup(Canvas c, int i, float l, float r, float t, float h) {
        float d = px.d;
        px.card(c, l, t, r, t + h, Ui.CARD, false, false, 4f);

        float ts = Math.min(24 * d, h - 16 * d);
        px.tile(c, l + 12 * d, t + (h - ts) / 2f, ts, TILE_COLORS[i % TILE_COLORS.length],
                0xFFFFFFFF, ICONS[i % ICONS.length]);

        float tx = l + 12 * d + ts + 12 * d;
        float maxW = Math.max(80 * d, r - 14 * d - tx);

        // 标题
        float titleSize = Math.min(15 * d, h * 0.34f);
        px.p.setTypeface(Ui.FB);
        px.p.setTextSize(titleSize);
        float titleY = t + h * 0.27f;
        px.text(c, Ui.fit(px.p, GROUPS[i][0], maxW), tx, titleY, titleSize, Ui.TXT, Paint.Align.LEFT, true);

        // 正文：优先一行（小幅缩字号），放不下再排两行；两行字号受卡片行高约束，避免压到标题 / 互相重叠
        String desc = GROUPS[i][1];
        float fsMax = Math.min(14 * d, h * 0.30f);
        float fsSoft = Math.max(9.5f * d, fsMax * 0.78f);
        float fs = fsMax;
        boolean single = false;
        while (true) {
            px.p.setTypeface(Ui.F);
            px.p.setTextSize(fs);
            if (px.p.measureText(desc) <= maxW) { single = true; break; }
            if (fs <= fsSoft + 0.01f) break;
            fs = Math.max(fsSoft, fs - 0.5f * d);
        }
        if (single) {
            px.text(c, desc, tx, t + h * 0.68f, fs, Ui.TXT_SUB, Paint.Align.LEFT);
        } else {
            float fs2 = Math.min(fsMax, h * 0.24f);
            boolean[] complete = {false};
            String[] lines = wrap(desc, maxW, fs2, complete);
            if (lines.length == 1) {
                px.text(c, lines[0], tx, t + h * 0.68f, fs2, Ui.TXT_SUB, Paint.Align.LEFT);
            } else {
                px.text(c, lines[0], tx, t + h * 0.59f, fs2, Ui.TXT_SUB, Paint.Align.LEFT);
                px.text(c, lines[1], tx, t + h * 0.84f, fs2, Ui.TXT_SUB, Paint.Align.LEFT);
            }
        }
    }

    /** 按 maxW 把文字折成 1~2 行；complete[0] 表示全部放得下，否则第二行以省略号截断。 */
    private String[] wrap(String s, float maxW, float fs, boolean[] complete) {
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(fs);
        if (px.p.measureText(s) <= maxW) {
            complete[0] = true;
            return new String[]{s};
        }
        int lo = 1, hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (px.p.measureText(s.substring(0, mid)) <= maxW) lo = mid; else hi = mid - 1;
        }
        // v1.49：两行折行优先在标点处断开，避免拆词或第二行只剩一两个字
        int minLo = Math.max(1, (int) (lo * 0.55f));
        boolean cut = false;
        for (int k = lo; k > minLo; k--) {
            char ch = s.charAt(k - 1);
            if (ch == '；' || ch == '·' || ch == '，') { lo = k; cut = true; break; }
        }
        if (!cut) {
            for (int k = lo; k > minLo; k--) {
                char ch = s.charAt(k - 1);
                if (ch == ' ') { lo = k; break; }
                if (ch == '（') { lo = Math.max(1, k - 1); break; }
            }
        }
        String first = s.substring(0, lo).trim();
        String rest = s.substring(lo).trim();
        if (rest.isEmpty()) {
            complete[0] = true;
            return new String[]{first};
        }
        if (px.p.measureText(rest) <= maxW) {
            complete[0] = true;
            return new String[]{first, rest};
        }
        complete[0] = false;
        return new String[]{first, Ui.fit(px.p, rest, maxW)};
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_UP) close();
        return true;
    }
}
