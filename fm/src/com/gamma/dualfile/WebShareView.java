package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;

import java.util.List;

/**
 * 下屏覆盖层（v1.24 起）：局域网网页共享面板。
 * v1.25 对齐主线 2.3 的传输 HUD：浏览器往本机上传时，面板里实时画文件名 / 进度条 / 百分比 /
 * 已传大小 / 速度 / 剩余时间。
 * v1.27：传输中操作卡固定四张——「暂停传输」「继续传输」「取消传输并删除（点两下确认）」「关闭面板」，
 * 暂停 / 继续各自独立成键（按错了只给提示，不会误触别的）；取消会删除未传完的 .part 断点缓存，
 * 以及本次上传建出来、现在已空的子文件夹（v1.29）。
 * 空闲时仍是原样：状态 / 访问地址 / 二维码 / 最近日志 + 「启动|停止服务」「关闭面板」。
 */
final class WebShareView extends View {

    interface Listener {
        void onToggle();
        void onClose();
    }

    private Listener listener;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int sel = 0;
    private float d = 1.78f;

    // 传输 HUD 状态（layoutBox 里从 WebShare 取快照）
    private WebServer.Hud hud;
    private boolean xferMode;     // 有进行中 / 已暂停的传输
    private boolean showXfer;     // 显示传输卡（进行中 / 已暂停 / 刚刚完成）
    private int nCards = 2;
    private boolean cancelArm;
    private long cancelArmAt;
    private String ctlMsg = "";
    private long ctlMsgAt;

    // 布局缓存（draw 时算，touch 用）
    private float gTopH, gFootH, gPadX, gPadV, gGap, gCardH, gInfoH, gXferH, gBW, gBH, gX0, gY0;

    // 二维码缓存
    private Bitmap qr;
    private String qrFor;

    private static long nowMs() {
        return System.nanoTime() / 1000000L;
    }

    private final Runnable tick = new Runnable() {
        public void run() {
            long now = nowMs();
            if (cancelArm && now - cancelArmAt > 3600) cancelArm = false;
            if (!ctlMsg.isEmpty() && now - ctlMsgAt > 3800) ctlMsg = "";
            invalidate();
            ui.postDelayed(this, 450);
        }
    };

    public WebShareView(Context c) { super(c); setFocusable(true); }
    public WebShareView(Context c, android.util.AttributeSet a) { super(c, a); setFocusable(true); }
    public WebShareView(Context c, android.util.AttributeSet a, int s) { super(c, a, s); setFocusable(true); }

    void setListener(Listener l) { listener = l; }
    void reset() { sel = 0; cancelArm = false; ctlMsg = ""; invalidate(); }

    void move(int delta) {
        int n = Math.max(1, nCards);
        int old = sel;
        sel = ((sel + delta) % n + n) % n;
        if (sel != old) cancelArm = false;
        invalidate();
    }

    void confirm() {
        if (listener == null) return;
        int w = getWidth(), h = getHeight();
        if (w > 0 && h > 0) layoutBox(w, h);
        long now = nowMs();
        if (!xferMode) cancelArm = false;
        if (xferMode && sel < nCards) {
            boolean paused = hud != null && "paused".equals(hud.state);
            if (sel == 0) {                         // 暂停传输
                if (paused) note(L.t("当前已是暂停状态，选「继续传输」接着传"));
                else noteCtl(WebShare.hudControl("pause"));
            } else if (sel == 1) {                  // 继续传输
                if (!paused) note(L.t("当前正在上传中，无需点「继续传输」"));
                else noteCtl(WebShare.hudControl("resume"));
            } else if (sel == 2) {                  // 取消传输并删除（两下确认）
                if (!cancelArm || now - cancelArmAt > 3600) {
                    cancelArm = true;
                    cancelArmAt = now;
                } else {
                    cancelArm = false;
                    noteCtl(WebShare.hudControl("cancel"));
                }
            } else {
                listener.onClose();
            }
        } else {
            if (sel == 0) listener.onToggle();
            else listener.onClose();
        }
        invalidate();
    }

    private void activate(int i) {
        if (i != sel) cancelArm = false;
        sel = i;
        confirm();
    }

    private void note(String msg) {
        ctlMsg = msg == null ? "" : msg;
        ctlMsgAt = nowMs();
    }

    private void noteCtl(String res) {
        if ("queued".equals(res) || "done".equals(res)) {
            ctlMsg = "";
            return;
        }
        String msg;
        if ("no_browser".equals(res)) msg = L.t("浏览器页面已断开：先在电脑 / 手机重新打开网页再继续");
        else if ("running".equals(res)) msg = L.t("当前没有已暂停的任务");
        else if ("paused".equals(res)) msg = L.t("当前没有正在上传的任务");
        else if ("idle".equals(res)) msg = L.t("当前没有传输任务");
        else msg = L.t("操作没有生效（") + res + "）";
        note(msg);
    }

    /** 外部（B 键 / 返回键）触发关闭。 */
    void close() {
        if (listener != null) listener.onClose();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, 450);
    }

    @Override
    protected void onDetachedFromWindow() {
        ui.removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    private void layoutBox(int w, int h) {
        d = Ui.densPx(w, h);
        hud = WebShare.hud();
        boolean wasXfer = xferMode;
        xferMode = WebShare.running() && hud != null
                && ("run".equals(hud.state) || "paused".equals(hud.state));
        if (xferMode != wasXfer) {
            sel = 0;              // 传输开始 / 结束时卡片组变了，落点回到第一项，避免误按到取消
            cancelArm = false;
        }
        showXfer = WebShare.running() && hud != null && (xferMode || hud.doneAge >= 0);
        nCards = xferMode ? 4 : 2;      // v1.27：暂停 / 继续 / 取消并删除 / 关闭面板
        if (!xferMode) cancelArm = false;
        if (sel >= nCards) sel = nCards - 1;
        gTopH = 44 * d;
        gFootH = 27 * d;
        gPadX = 14 * d;
        gPadV = 6 * d;
        gGap = 4 * d;
        float infoH = 178 * d;
        float xferH = showXfer ? 112 * d : 0;
        float cardH = 26 * d;
        for (int attempt = 0; attempt < 8; attempt++) {
            float total = totalH(infoH, xferH, cardH);
            if (total <= h - 10 * d) break;
            float over = total - (h - 10 * d);
            if (infoH > 132 * d) infoH -= Math.min(over, infoH - 132 * d);
            else if (showXfer && xferH > 86 * d) xferH -= Math.min(over, xferH - 86 * d);
            else if (cardH > 22 * d) cardH -= Math.min(over / nCards, cardH - 22 * d);
            else break;
        }
        gInfoH = infoH;
        gXferH = showXfer ? xferH : 0;
        gCardH = cardH;
        gBH = totalH(gInfoH, gXferH, gCardH);
        gBW = Math.round(w * 0.86f);
        gX0 = (w - gBW) / 2f;
        gY0 = Math.max(4 * d, (h - gBH) / 2f);
    }

    private float totalH(float infoH, float xferH, float cardH) {
        return gTopH + gPadV + infoH
                + (showXfer ? 6 * d : 0) + (showXfer ? xferH : 0)
                + 6 * d + nCards * cardH + (nCards - 1) * gGap
                + gPadV + gFootH;
    }

    private float cardsTop() {
        return gY0 + gTopH + gPadV + gInfoH + (showXfer ? 6 * d + gXferH : 0) + 6 * d;
    }

    /* ---------- 绘制小工具（与 ActionView / SettingsView 同一套像素卡片样式） ---------- */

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

    /** 自动缩小字号到塞进 maxW（minD 下限），仍超则省略号。 */
    private void autoText(Canvas c, String s, float x, float base, float maxW, float startD, float minD, int color) {
        if (s == null) return;
        float ts = startD * d, minTs = minD * d;
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(Ui.F);
        p.setColor(color);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTextSize(ts);
        while (ts > minTs && p.measureText(s) > maxW) {
            ts -= 0.5f * d;
            p.setTextSize(ts);
        }
        c.drawText(Ui.fit(p, s, maxW), x, base, p);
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

    private void tile(Canvas c, float l, float t, float size, int bg, int fg, String glyph) {
        float sh = 2.5f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.INK);
        c.drawRect(l + sh, t + sh, l + size + sh, t + size + sh, p);
        fillBox(c, l, t, l + size, t + size, bg, Ui.INK, 2.5f);
        text(c, glyph, l + size / 2f, t + size / 2f, size * 0.50f, fg, Paint.Align.CENTER);
    }

    private void tag(Canvas c, String s, float l, float cy, int bg, int fg) {
        float size = 11.5f * d;
        p.setTypeface(Ui.F);
        p.setTextSize(size);
        String str = Ui.fit(p, s, 240 * d);
        float tw = p.measureText(str);
        float w = tw + 16 * d, h = 19 * d;
        float top = cy - h / 2f;
        fillBox(c, l, top, l + w, cy + h / 2f, bg, Ui.INK, 2.5f);
        text(c, str, l + w / 2f, cy, size, fg, Paint.Align.CENTER);
    }

    private float tagWidth(String s) {
        p.setTypeface(Ui.F);
        p.setTextSize(11.5f * d);
        return p.measureText(Ui.fit(p, s, 240 * d)) + 16 * d;
    }

    private static String fmtBytes(long b) {
        if (b < 0) b = 0;
        if (b < 1024) return b + " B";
        double v = b / 1024.0;
        if (v < 1024) return num(v) + " KB";
        v /= 1024.0;
        if (v < 1024) return num(v) + " MB";
        v /= 1024.0;
        return num(v) + " GB";
    }

    private static String num(double v) {
        if (v >= 100) return String.valueOf(Math.round(v));
        return String.valueOf(Math.round(v * 10.0) / 10.0);
    }

    private static String etaText(double s) {
        int sec = (int) Math.max(1, Math.round(s));
        if (sec < 60) return sec + L.t(" 秒");
        int m = sec / 60, ss = sec % 60;
        if (m < 60) return ss > 0 ? (m + L.t(" 分 ") + ss + L.t(" 秒")) : (m + L.t(" 分"));
        return (m / 60) + L.t(" 小时 ") + (m % 60) + L.t(" 分");
    }

    private static String pctText(float pct) {
        if (pct >= 100f) return "100%";
        float v = Math.round(pct * 10f) / 10f;
        if (v == Math.round(v)) return Math.round(v) + "%";
        return v + "%";
    }

    /* ---------- 绘制 ---------- */

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        layoutBox(w, h);
        c.drawColor(0x99000000);
        float bw = gBW, bh = gBH, x0 = gX0, y0 = gY0;

        // 整块面板：硬投影 + 墨框
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.SHADOW);
        c.drawRect(x0 + 7, y0 + 7, x0 + bw + 7, y0 + bh + 7, p);
        fillBox(c, x0, y0, x0 + bw, y0 + bh, Ui.BG, Ui.INK, 4f);

        // 标题栏
        p.setColor(Ui.ACCENT);
        c.drawRect(x0 + 4, y0 + 4, x0 + bw - 4, y0 + gTopH, p);
        float tt = 21 * d;
        tile(c, x0 + 16 * d, y0 + (gTopH - tt) / 2f, tt, 0xFFFFFFFF, Ui.ACCENT, "↗");
        text(c, L.t("局域网网页共享"), x0 + 16 * d + tt + 10 * d, y0 + gTopH * 0.5f,
                18 * d, Ui.ON_ACCENT, Paint.Align.LEFT);
        p.setColor(Ui.INK);
        c.drawRect(x0 + 4, y0 + gTopH - 2 * d, x0 + bw - 4, y0 + gTopH, p);

        float cx0 = x0 + gPadX, cx1 = x0 + bw - gPadX;
        float iy0 = y0 + gTopH + gPadV;
        drawInfo(c, cx0, iy0, cx1, iy0 + gInfoH);

        float ty = iy0 + gInfoH;
        if (showXfer && gXferH > 0) {
            ty += 6 * d;
            drawXferCard(c, cx0, ty, cx1, ty + gXferH);
            ty += gXferH;
        }
        ty += 6 * d;
        for (int i = 0; i < nCards; i++) {
            drawCard(c, i, cx0, cx1, ty, gCardH);
            ty += gCardH + gGap;
        }

        // 底栏
        float fy = y0 + bh - gFootH;
        fillBox(c, x0, fy, x0 + bw, y0 + bh, Ui.BAR, 0, 0);
        p.setColor(Ui.INK);
        c.drawRect(x0 + 4, fy, x0 + bw - 4, fy + 3.5f, p);
        text(c, L.t("↑↓ 选择    A / 点击：执行    B：关闭面板"), x0 + 16 * d, fy + (gFootH + 2 * d) * 0.5f,
                11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
        text(c, L.t("共 ") + nCards + L.t(" 项"), x0 + bw - 16 * d, fy + (gFootH + 2 * d) * 0.5f,
                11.5f * d, Ui.TXT_FAINT, Paint.Align.RIGHT);
    }

    private void drawInfo(Canvas c, float l, float t, float r, float b) {
        fillBox(c, l, t, r, b, 0xFFFFFFFF, Ui.INK, 2.5f);

        boolean on = WebShare.running();
        String err = WebShare.error();
        String url = on ? WebShare.url() : null;

        float ih = b - t;
        float qrs = Math.max(74 * d, Math.min(150 * d, ih - 20 * d));
        float qx = r - 10 * d - qrs;
        float qy = t + (ih - qrs) / 2f;
        float tx = l + 12 * d;
        float tw = Math.max(60 * d, qx - tx - 12 * d);
        float sc = Math.max(0.80f, Math.min(1f, ih / (178 * d)));

        // 状态标签
        String st;
        int bg, fg;
        if (on) {
            st = L.t("运行中");
            bg = Ui.OK_BG;
            fg = Ui.OK;
        } else if (err != null && !err.isEmpty()) {
            st = L.t("启动失败");
            bg = Ui.SOFT_RED;
            fg = Ui.BTN_DANGER;
        } else {
            st = L.t("未启动");
            bg = Ui.CARD_DIM;
            fg = Ui.TXT_SUB;
        }
        float stW = tagWidth(st);
        tag(c, st, tx, t + 20 * sc * d, bg, fg);
        // v1.48：PIN 标签（浏览器打开后需输入）
        String pn = on ? WebShare.pin() : "";
        if (!pn.isEmpty()) {
            tag(c, "PIN " + pn, tx + stW + 8 * d, t + 20 * sc * d, 0xFFFFE08A, Ui.INK);
        }

        // 主行：访问地址 / 状态
        float yMain = t + 64 * sc * d;
        if (on) {
            if (url != null) {
                autoText(c, url, tx, yMain, tw, 17, 11, Ui.ACCENT);
            } else {
                autoText(c, L.t("未连接局域网 WiFi"), tx, yMain, tw, 15, 11, Ui.BTN_DANGER);
            }
        } else if (err != null && !err.isEmpty()) {
            autoText(c, L.t("启动失败：") + err, tx, yMain, tw, 13, 10, Ui.BTN_DANGER);
        } else {
            autoText(c, L.t("服务未启动"), tx, yMain, tw, 16, 11, Ui.TXT_SUB);
        }

        // 说明行
        String h1, h2, h3 = "";
        if (on) {
            if (url != null) {
                h1 = L.t("同一 WiFi：浏览器打开地址 → 输入 PIN ") + (pn.isEmpty() ? "" : pn + " ") + L.t("，或扫二维码后输入");
                h2 = L.t("支持浏览 / 上传 / 下载 / 打包 ZIP / 重命名 / 删除 / 搜索");
            } else {
                h1 = L.t("请先让本机连上 WiFi，这里会自动显示访问地址");
                h2 = L.t("连上后不需要重启服务；仍不可用时可停止再启动");
            }
            List<String> lg = WebShare.logs();
            if (!lg.isEmpty()) h3 = L.t("最近：") + lg.get(0);
        } else if (err != null && !err.isEmpty()) {
            h1 = L.t("检查 8080 端口是否被占用，或稍后重试");
            h2 = L.t("按 A / 点击下方「重试启动」");
            List<String> lg = WebShare.logs();
            if (!lg.isEmpty()) h3 = L.t("最近：") + lg.get(0);
        } else {
            h1 = L.t("按 A / 点击下方「启动服务」");
            h2 = L.t("启动后这里显示访问地址与二维码");
        }
        autoText(c, h1, tx, t + 94 * sc * d, tw, 12, 9.5f, Ui.TXT_SUB);
        autoText(c, h2, tx, t + 116 * sc * d, tw, 12, 9.5f, Ui.TXT_FAINT);
        if (!h3.isEmpty() && ih >= 160 * d) {
            autoText(c, h3, tx, t + 146 * sc * d, tw, 11, 9.5f, Ui.TXT_FAINT);
        }

        // 二维码区
        RectF qrRect = new RectF(qx, qy, qx + qrs, qy + qrs);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        c.drawRect(qrRect, p);
        Bitmap bmp = null;
        if (on && url != null) {
            ensureQr(url);
            bmp = qr;
        }
        if (bmp != null) {
            RectF inner = new RectF(qx + 5 * d, qy + 5 * d, qx + qrs - 5 * d, qy + qrs - 5 * d);
            p.setFilterBitmap(false);
            c.drawBitmap(bmp, null, inner, p);
        } else {
            p.setColor(Ui.CARD_DIM);
            c.drawRect(qx + 5 * d, qy + 5 * d, qx + qrs - 5 * d, qy + qrs - 5 * d, p);
            String tip = on ? L.t("暂无地址") : L.t("启动后显示");
            text(c, tip, qx + qrs / 2f, qy + qrs / 2f, 12 * d, Ui.TXT_FAINT, Paint.Align.CENTER);
        }
        frame(c, qx, qy, qx + qrs, qy + qrs, Ui.INK, 2.5f);
    }

    /** 传输进度卡：文件名 / 进度条 / 百分比 / 已传大小 / 速度 / 剩余时间（对齐主线 HUD）。 */
    private void drawXferCard(Canvas c, float l, float t, float r, float b) {
        fillBox(c, l, t, r, b, 0xFFFFFFFF, Ui.INK, 2.5f);
        WebServer.Hud h = hud;
        if (h == null) return;
        boolean active = xferMode;
        boolean paused = active && "paused".equals(h.state);
        String name;
        long have, size;
        float pct;
        if (active) {
            name = h.name;
            have = h.have;
            size = h.size;
            pct = h.pct;
        } else {
            name = h.doneName;
            have = h.doneSize;
            size = h.doneSize;
            pct = 100f;
        }
        float xh = b - t;
        float sc = Math.max(0.78f, Math.min(1f, xh / (112 * d)));
        float pad = 12 * d;

        // 第 1 行：状态标签 + 文件名 + 百分比
        float cy1 = t + 23 * d * sc;
        String st = active ? (paused ? L.t("已暂停") : L.t("上传中")) : L.t("传输完成");
        int sbg = active ? (paused ? 0xFFFFE8C4 : Ui.OK_BG) : Ui.OK_BG;
        int sfg = active ? (paused ? 0xFFB45309 : Ui.OK) : Ui.OK;
        String fitSt = st;
        tag(c, fitSt, l + pad, cy1, sbg, sfg);
        float stW = tagWidth(fitSt);

        String pctStr = pctText(pct);
        p.setTypeface(Ui.FB);
        p.setTextSize(20 * d);
        p.setColor(paused ? 0xFFB45309 : (active ? Ui.ACCENT : Ui.OK));
        float pctW = p.measureText(pctStr);
        float pctX = r - pad;
        text(c, pctStr, pctX, cy1, 20 * d, p.getColor(), Paint.Align.RIGHT);

        float nameX = l + pad + stW + 10 * d;
        float nameW = Math.max(30 * d, pctX - pctW - 12 * d - nameX);
        p.setTypeface(Ui.F);
        p.setTextSize(13.5f * d);
        String shownName = Ui.fit(p, name == null ? "" : name, nameW);
        text(c, shownName, nameX, cy1, 13.5f * d, Ui.TXT, Paint.Align.LEFT);

        // 第 2 行：进度条
        float bx0 = l + pad, bx1 = r - pad;
        float barTop = t + 36 * d * sc;
        float barH = Math.max(9 * d, 14 * d * sc);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFF1E9D6);
        c.drawRect(bx0, barTop, bx1, barTop + barH, p);
        float ratio = Math.max(0f, Math.min(1f, pct / 100f));
        if (ratio > 0f) {
            p.setColor(active ? (paused ? Ui.MARK : Ui.ACCENT) : Ui.OK);
            c.drawRect(bx0, barTop, bx0 + (bx1 - bx0) * ratio, barTop + barH, p);
        }
        frame(c, bx0, barTop, bx1, barTop + barH, Ui.INK, 2.5f);

        // 第 3 行：已传 / 总大小 · 速度 · 剩余时间；右侧多任务计数
        float metaY = t + 72 * d * sc;
        String meta;
        if (active) {
            StringBuilder sb = new StringBuilder();
            sb.append(L.t("已传 ")).append(fmtBytes(have)).append(" / ").append(fmtBytes(size));
            if (!paused) {
                if (h.speed > 0) sb.append("  ·  ").append(fmtBytes((long) h.speed)).append("/s");
                if (h.eta >= 0) sb.append(L.t("  ·  剩 ")).append(etaText(h.eta));
                else if (h.have > 0 && h.speed <= 0) sb.append(L.t("  ·  计算速度中"));
            } else {
                sb.append(L.t("  ·  已暂停"));
            }
            meta = sb.toString();
        } else {
            meta = L.t("已保存 ") + fmtBytes(have) + " / " + fmtBytes(size) + L.t("  ·  目标目录已刷新");
        }
        float metaMax = bx1 - bx0;
        String cnt = "";
        if (active && (h.runs + h.paused) > 1) {
            cnt = L.t("多任务：") + h.runs + L.t(" 上传中 / ") + h.paused + L.t(" 已暂停");
            p.setTypeface(Ui.F);
            p.setTextSize(11 * d);
            float cw = p.measureText(cnt);
            text(c, Ui.fit(p, cnt, metaMax * 0.45f), bx1, metaY, 11 * d, Ui.TXT_FAINT, Paint.Align.RIGHT);
            metaMax = Math.max(80 * d, metaMax - Math.min(cw, metaMax * 0.45f) - 12 * d);
        }
        autoText(c, meta, bx0, metaY, metaMax, 12, 9.5f, Ui.TXT_SUB);

        // 第 4 行：操作提示 / 控制结果反馈
        float hintY = t + 95 * d * sc;
        String note = (!ctlMsg.isEmpty() && nowMs() - ctlMsgAt < 3800) ? ctlMsg : "";
        if (!note.isEmpty()) {
            autoText(c, note, bx0, hintY, bx1 - bx0, 11.5f, 9.5f, Ui.BTN_DANGER);
        } else {
            String hint;
            if (active && paused) {
                hint = h.browser ? L.t("下屏选「继续传输」接着传；「取消传输并删除」清掉未传完的断点")
                        : L.t("浏览器页面已断开：断点还在，重开网页可继续；也可取消并删除断点");
            } else if (active) {
                hint = L.t("上传中可继续浏览别的目录；下屏可「暂停传输 / 继续传输 / 取消传输并删除」");
            } else {
                hint = L.t("传输完成：文件已保存到目标目录");
            }
            autoText(c, hint, bx0, hintY, bx1 - bx0, 11.5f, 9.5f, Ui.TXT_FAINT);
        }
    }

    private void ensureQr(String url) {
        if (url == null) return;
        if (url.equals(qrFor) && qr != null) return;
        try {
            byte[] png = WebQr.png(url, 8, 2);
            Bitmap b = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (b != null) {
                qr = b;
                qrFor = url;
            }
        } catch (Throwable ignored) {
        }
    }

    private void drawCard(Canvas c, int i, float l, float r, float t, float h) {
        boolean selected = i == sel;
        boolean on = WebShare.running();
        String err = WebShare.error();
        String title, hint, icon;
        int tileColor;
        boolean danger;
        if (xferMode && hud != null) {
            boolean paused = "paused".equals(hud.state);
            if (i == 0) {                          // 暂停传输
                title = L.t("暂停传输");
                hint = paused ? L.t("已暂停 · 用下一项继续") : L.t("保留断点，可继续");
                icon = "||";
                tileColor = 0xFFF08C00;
                danger = false;
            } else if (i == 1) {                   // 继续传输
                title = L.t("继续传输");
                hint = paused ? (hud.browser ? L.t("从断点接着传") : L.t("浏览器需仍开着")) : L.t("上传中 · 无需点继续");
                icon = "▶";
                tileColor = 0xFF00897B;
                danger = false;
            } else if (i == 2) {                   // 取消传输并删除
                title = cancelArm ? L.t("再按一次确认取消并删除") : L.t("取消传输并删除");
                hint = cancelArm ? L.t("删断点缓存和空目录") : L.t("删断点·空目录 · 点两下");
                icon = "×";
                tileColor = 0xFFE5484D;
                danger = true;
            } else {
                title = L.t("关闭面板");
                hint = on ? L.t("服务保持运行") : L.t("返回文件列表");
                icon = "×";
                tileColor = 0xFF4A5568;
                danger = false;
            }
        } else {
            danger = on && i == 0;
            if (i == 0) {
                if (on) {
                    title = L.t("停止服务");
                    hint = L.t("停止后网页断开");
                    icon = "■";
                    tileColor = 0xFFF08C00;
                } else {
                    title = (err != null && !err.isEmpty()) ? L.t("重试启动") : L.t("启动服务");
                    hint = L.t("端口 ") + WebShare.PORT + L.t(" · 局域网可访问");
                    icon = "▶";
                    tileColor = 0xFF00897B;
                }
            } else {
                title = L.t("关闭面板");
                hint = on ? L.t("服务保持运行") : L.t("返回文件列表");
                icon = "×";
                tileColor = 0xFF4A5568;
            }
        }
        float cy = t + h * 0.5f;

        // v1.34：硬投影统一用浅棕；选中不改底色，只套亮黄选中框（与下屏右栏焦点同款）
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.SHADOW);
        c.drawRect(l + 5, t + 5, r + 5, t + h + 5, p);
        boolean armedRed = xferMode && i == 2 && cancelArm;
        int fill = armedRed ? Ui.SOFT_RED : Ui.CARD;
        fillBox(c, l, t, r, t + h, fill, Ui.INK, 3f);
        if (selected) Ui.focusInside(c, p, l, t, r, t + h, d);

        float ts = Math.min(19 * d, h - 9 * d);
        tile(c, l + 10 * d, cy - ts / 2f, ts, tileColor, 0xFFFFFFFF, icon);

        float tx = l + 10 * d + ts + 11 * d;
        float rx = r - 12 * d;

        // 右侧说明标签宽度
        float hintSize = 11 * d;
        p.setTypeface(Ui.F);
        p.setTextSize(hintSize);
        String hs = Ui.fit(p, hint, rx - tx - 150 * d);
        float hw = p.measureText(hs) + 16 * d;
        tag(c, hs, rx - hw, cy, Ui.CARD_DIM,
                selected ? (danger ? Ui.BTN_DANGER : Ui.ACCENT) : Ui.TXT_SUB);

        // 标题
        float titleSize = 14.5f * d;
        p.setTypeface(Ui.F);
        p.setTextSize(titleSize);
        float titleMax = Math.max(40 * d, rx - hw - 14 * d - tx);
        String ts2 = Ui.fit(p, title, titleMax);
        text(c, ts2, tx, cy, titleSize, danger ? Ui.BTN_DANGER : Ui.TXT, Paint.Align.LEFT);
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
            float cx0 = gX0 + gPadX, cx1 = gX0 + gBW - gPadX;
            float ty = cardsTop();
            for (int i = 0; i < nCards; i++) {
                if (x >= cx0 && x <= cx1 && y >= ty && y <= ty + gCardH) {
                    activate(i);
                    return true;
                }
                ty += gCardH + gGap;
            }
        }
        return true;
    }
}
