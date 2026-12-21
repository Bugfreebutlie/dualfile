package com.gamma.dualfile;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

import java.util.List;

/**
 * v1.46：上下屏顶栏共用的容量胶囊——两屏完全同一套尺寸 / 配色 / 文案规范，避免风格割裂。
 * 胶囊高 24dp：当前目录所在卷白底蓝框高亮，另一卷浅牛皮底墨线框；
 * 内容：卷名全称（“内部存储” / “TF卡”，当前卷加粗蓝字）+ 38×7dp 进度条 + “剩 X / 共 Y”。
 * 两胶囊间距 8dp，整体右对齐到 right；空间不足依次：去空格 → 去“剩” → 缩条 → 收边距 → 缩字号，仍放不下则不画。
 */
final class VolStrip {
    static final float PILL_H = 24f;    // dp
    static final float GAP = 8f;        // dp

    private VolStrip() {
    }

    /**
     * 从 right 往左排容量胶囊（垂直中心 centerY），返回最左端 x；一枚都放不下时返回 right。
     * v1.52：outRects 非空时按顺序写入每枚胶囊的 {左,上,右,下} 触摸矩形（与 vols 下标一一对应），
     * 供下屏顶栏点按切换存储用。
     */
    static float draw(Canvas c, Paint p, float d, float right, float minLeft, float centerY,
                      List<FileOps.Vol> vols, int cur, List<float[]> outRects) {
        if (vols == null || vols.isEmpty()) return right;
        float padL = 12 * d, padR = 12 * d, gapIn = 7 * d, gap = GAP * d;
        float barW = 38 * d, barH = 7 * d, pillH = PILL_H * d;
        float tagSz = 12.5f * d, valSz = 12f * d;
        float avail = right - minLeft;
        if (avail < 110 * d) return right;
        int n = vols.size();
        String[] names = new String[n], vals = new String[n];
        float[] nameW = new float[n], valW = new float[n];
        float total = 0;
        int mode = 0;
        boolean fit = false;
        for (int pass = 0; pass < 6; pass++) {
            total = gap * (n - 1);
            for (int i = 0; i < n; i++) {
                FileOps.Vol v = vols.get(i);
                names[i] = v.name == null ? "?" : v.name;
                vals[i] = FileOps.capPair(v.avail, v.total, mode);
                p.setTypeface(Ui.FB);
                p.setTextSize(tagSz);
                nameW[i] = p.measureText(names[i]);
                p.setTypeface(Ui.F);
                p.setTextSize(valSz);
                valW[i] = p.measureText(vals[i]);
                total += padL + nameW[i] + gapIn + barW + gapIn + valW[i] + padR;
            }
            if (total <= avail) { fit = true; break; }
            if (pass == 0) mode = 1;
            else if (pass == 1) mode = 2;
            else if (pass == 2) barW = Math.max(16 * d, barW - 12 * d);
            else if (pass == 3) { padL = padR = 8 * d; gapIn = 5 * d; gap = 5 * d; }
            else if (pass == 4) { tagSz = 11.5f * d; valSz = 11f * d; }
        }
        if (!fit) return right;
        float x = right - total;
        float y = centerY - pillH / 2f;
        for (int i = 0; i < n; i++) {
            FileOps.Vol v = vols.get(i);
            boolean act = (i == cur);
            float pw = padL + nameW[i] + gapIn + barW + gapIn + valW[i] + padR;
            if (outRects != null) outRects.add(new float[]{x, y, x + pw, y + pillH});
            p.setStyle(Paint.Style.FILL);
            p.setColor(act ? Ui.CARD : Ui.BTN);
            Ui.rr(c, new RectF(x, y, x + pw, y + pillH), pillH / 2, pillH / 2, p);
            if (act) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1.4f * d);
                p.setColor(Ui.ACCENT);
                Ui.rr(c, new RectF(x + 0.7f * d, y + 0.7f * d, x + pw - 0.7f * d, y + pillH - 0.7f * d),
                        pillH / 2, pillH / 2, p);
                p.setStyle(Paint.Style.FILL);
            }
            float bx = x + padL;
            p.setTextAlign(Paint.Align.LEFT);
            p.setTypeface(act ? Ui.FB : Ui.F);
            p.setTextSize(tagSz);
            p.setColor(act ? Ui.ACCENT : Ui.TXT_SUB);
            c.drawText(names[i], bx, y + pillH * 0.675f, p);
            bx += nameW[i] + gapIn;
            float by = y + (pillH - barH) / 2f;
            p.setColor(act ? Ui.DIVIDER : 0xFFD3D9E1);
            Ui.rr(c, new RectF(bx, by, bx + barW, by + barH), barH / 2, barH / 2, p);
            float uw = barW * v.usedFrac();
            if (uw > 1.5f * d) {
                p.setColor(v.color());
                Ui.rr(c, new RectF(bx, by, bx + Math.max(barH, uw), by + barH), barH / 2, barH / 2, p);
            }
            bx += barW + gapIn;
            p.setTypeface(Ui.F);
            p.setTextSize(valSz);
            p.setColor(act ? Ui.TXT : Ui.TXT_SUB);
            c.drawText(vals[i], bx, y + pillH * 0.675f, p);
            x += pw + gap;
        }
        p.setTypeface(Ui.F);
        p.setTextSize(12 * d);
        p.setColor(Ui.TXT_SUB);
        return right - total;
    }
}
