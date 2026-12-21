package com.gamma.dualfile;

import android.graphics.Canvas;
import android.graphics.Paint;

/**
 * 像素卡片样式公共绘制工具（v1.28）。
 * 与 ActionView / SettingsView / WebShareView 同一套画法：暖纸面板 + 墨框 + 右下硬投影，
 * 主蓝标题栏（白色图标块 + 白字 + 底部墨线），条目是独立墨框卡片（左侧彩色图标块 / 选中浅蓝底 +
 * 左侧主蓝竖条 + 主蓝硬投影），底栏白底墨线 + 两侧提示。
 * 各覆盖层（帮助 / 打开方式 / 文本输入 / 选目录 / 冲突 / 收藏夹 / 编辑器）统一复用这里。
 */
final class Pix {

    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    float d = 1.78f;

    /** 垂直居中文本。 */
    void text(Canvas c, String s, float x, float cy, float size, int color, Paint.Align al) {
        text(c, s, x, cy, size, color, al, false);
    }

    void text(Canvas c, String s, float x, float cy, float size, int color, Paint.Align al, boolean bold) {
        if (s == null) return;
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(bold ? Ui.FB : Ui.F);
        p.setTextSize(size);
        p.setColor(color);
        p.setTextAlign(al);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(s, x, cy - (fm.ascent + fm.descent) / 2f, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    /** 自动缩小字号到塞进 maxW（minSize 下限），仍超则省略号。返回最终字号。 */
    float autoText(Canvas c, String s, float x, float cy, float maxW, float startSize,
                   float minSize, int color, Paint.Align al) {
        if (s == null) return startSize;
        p.setTypeface(Ui.F);
        float ts = startSize;
        p.setTextSize(ts);
        while (ts > minSize && p.measureText(s) > maxW) {
            ts = Math.max(minSize, ts - 0.5f * d);
            p.setTextSize(ts);
        }
        text(c, Ui.fit(p, s, maxW), x, cy, ts, color, al);
        return ts;
    }

    void frame(Canvas c, float l, float t, float r, float b, int col, float th) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(col);
        c.drawRect(l, t, r, t + th, p);
        c.drawRect(l, b - th, r, b, p);
        c.drawRect(l, t, l + th, b, p);
        c.drawRect(r - th, t, r, b, p);
    }

    void fillBox(Canvas c, float l, float t, float r, float b, int fill, int edge, float th) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(fill);
        c.drawRect(l, t, r, b, p);
        if (edge != 0 && th > 0) frame(c, l, t, r, b, edge, th);
    }

    /** 右下硬投影（off 为像素偏移，与卡片统一的 5px / 面板 7px）。 */
    void shadow(Canvas c, float l, float t, float r, float b, int color, float off) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        c.drawRect(l + off, t + off, r + off, b + off, p);
    }

    /** 整块面板：右下硬投影 + 暖纸底 + 墨框。 */
    void panel(Canvas c, float x0, float y0, float bw, float bh) {
        shadow(c, x0, y0, x0 + bw, y0 + bh, Ui.SHADOW, 7f);
        fillBox(c, x0, y0, x0 + bw, y0 + bh, Ui.BG, Ui.INK, 4f);
    }

    /** 标题栏：主蓝底 + 左侧图标块 + 标题 + 底部墨线。 */
    void header(Canvas c, float x0, float y0, float bw, float topH, int tileBg, int tileFg,
                String glyph, String title) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.ACCENT);
        c.drawRect(x0 + 4, y0 + 4, x0 + bw - 4, y0 + topH, p);
        float tt = 21 * d;
        tile(c, x0 + 16 * d, y0 + (topH - tt) / 2f, tt, tileBg, tileFg, glyph);
        p.setTypeface(Ui.F);
        p.setTextSize(18 * d);
        text(c, Ui.fit(p, title == null ? "" : title, bw - tt - 56 * d),
                x0 + 16 * d + tt + 10 * d, y0 + topH * 0.5f, 18 * d, Ui.ON_ACCENT, Paint.Align.LEFT);
        p.setColor(Ui.INK);
        c.drawRect(x0 + 4, y0 + topH - 2 * d, x0 + bw - 4, y0 + topH, p);
    }

    /** 底栏：白底 + 顶部墨线 + 左侧操作提示 + 右侧计数 / 状态。 */
    void footer(Canvas c, float x0, float y0, float bw, float bh, float footH, String hint, String right) {
        float fy = y0 + bh - footH;
        fillBox(c, x0, fy, x0 + bw, y0 + bh, Ui.BAR, 0, 0);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.INK);
        c.drawRect(x0 + 4, fy, x0 + bw - 4, fy + 3.5f, p);
        float cy = fy + (footH + 2 * d) * 0.5f;
        float rw = 0;
        if (right != null && !right.isEmpty()) {
            p.setTypeface(Ui.F);
            p.setTextSize(11.5f * d);
            rw = p.measureText(right) + 12 * d;
            text(c, right, x0 + bw - 16 * d, cy, 11.5f * d, Ui.TXT_FAINT, Paint.Align.RIGHT);
        }
        p.setTypeface(Ui.F);
        p.setTextSize(11.5f * d);
        text(c, Ui.fit(p, hint == null ? "" : hint, bw - 32 * d - rw),
                x0 + 16 * d, cy, 11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
    }

    /** 彩色像素图标块：方块 + 右下 2.5px 墨色硬投影 + 2.5px 墨框 + 白色字符。 */
    void tile(Canvas c, float l, float t, float size, int bg, int fg, String glyph) {
        shadow(c, l, t, l + size, t + size, Ui.INK, 2.5f);
        fillBox(c, l, t, l + size, t + size, bg, Ui.INK, 2.5f);
        text(c, glyph, l + size / 2f, t + size / 2f, size * 0.52f, fg, Paint.Align.CENTER);
    }

    /** 左对齐小墨框药丸标签，返回占用宽度。 */
    float tagAt(Canvas c, String s, float l, float cy, float maxW, int bg, int fg) {
        float size = 11.5f * d;
        p.setTypeface(Ui.F);
        p.setTextSize(size);
        String str = Ui.fit(p, s == null ? "" : s, Math.max(20 * d, maxW - 16 * d));
        float tw = p.measureText(str);
        float w = tw + 16 * d, h = 18 * d;
        float top = cy - h / 2f;
        fillBox(c, l, top, l + w, cy + h / 2f, bg, Ui.INK, 2.5f);
        text(c, str, l + w / 2f, cy, size, fg, Paint.Align.CENTER);
        return w;
    }

    /** 右对齐小墨框药丸标签，返回占用宽度（right 为右边界）。 */
    float tagRight(Canvas c, String s, float right, float cy, float maxW, int bg, int fg) {
        float size = 11.5f * d;
        p.setTypeface(Ui.F);
        p.setTextSize(size);
        String str = Ui.fit(p, s == null ? "" : s, Math.max(20 * d, maxW - 16 * d));
        float w = p.measureText(str) + 16 * d, h = 18 * d;
        float top = cy - h / 2f;
        fillBox(c, right - w, top, right, cy + h / 2f, bg, Ui.INK, 2.5f);
        text(c, str, right - w / 2f, cy, size, fg, Paint.Align.CENTER);
        return w;
    }

    /** 像素开关：绿底轨道 + 白方块滑块，左侧写 开 / 关。 */
    void toggle(Canvas c, boolean on, float right, float cy) {
        float tw = 34 * d, th = 17 * d;
        float l = right - tw, t = cy - th / 2f;
        fillBox(c, l, t, l + tw, t + th, on ? Ui.OK : 0xFFD8CEB4, Ui.INK, 2.5f);
        float ks = th - 4 * d;
        float kx = on ? l + tw - ks - 2 * d : l + 2 * d;
        float ky = t + 2 * d;
        fillBox(c, kx, ky, kx + ks, ky + ks, 0xFFFFFFFF, Ui.INK, 2f);
        text(c, on ? L.t("开") : L.t("关"), l - 8 * d, cy, 11.5f * d, on ? Ui.OK : Ui.TXT_FAINT, Paint.Align.RIGHT);
    }

    /** 条目卡片（v1.34）：墨框 + 硬投影；选中不改底色，只在内侧套统一的亮黄选中框。 */
    void card(Canvas c, float l, float t, float r, float b, int fill, boolean selected,
              boolean danger, float shadowOff) {
        float off = shadowOff > 0 ? shadowOff : 5f;
        shadow(c, l, t, r, b, Ui.SHADOW, off);
        fillBox(c, l, t, r, b, selected ? Ui.CARD : fill, Ui.INK, 3f);
        if (selected) Ui.focusInside(c, p, l, t, r, b, d);
    }
}
