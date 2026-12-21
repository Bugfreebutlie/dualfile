package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

import java.io.File;

/**
 * 下屏全屏覆盖层（v1.36 像素卡片式）：ZIP 解压设置 + 解压/压缩进度。
 * 设置层（解压）：主蓝标题栏（▤ 解压到… + 条目数/解压后大小）+ 白卡片（包名/编码/大小）+
 *   解压位置卡（目标路径、同名冲突数 / 空间不足提示）+ 同名文件夹开关卡（Y 切换）+
 *   底部两张大按钮「解压到这里（A）」「换个位置…（X）」+ 底栏提示（B 取消）。
 * 进度层：主蓝标题栏（正在解压…/正在压缩…）+ 白卡（当前文件、进度条、项数/字节）+「取消（B）」。
 */
final class ZipView extends View {

    interface Listener {
        void onExtract();                 // 设置层：按 A 开始解压
        void onPickOther();               // 设置层：按 X 换个位置（弹选目录层）
        void onToggleFolder(boolean on);  // 设置层：按 Y 切换同名文件夹
        void onCancelSetup();             // 设置层：按 B 取消
        void onCancelWork();              // 进度层：按 B 取消当前任务
    }

    private static final int STAGE_SETUP = 0, STAGE_PROGRESS = 1;

    private Listener listener;
    private final Pix px = new Pix();
    private int stage = STAGE_SETUP;

    // 设置层数据
    private String zipName = "";
    private String folderName = L.t("解压");
    private int entries = 0;
    private long unpacked = 0;
    private String charset = "UTF-8";
    private File baseDir;
    private boolean sameFolder = true;
    private long avail = -1;
    private int conflicts = 0;
    private String conflictSample = "";
    private String err;

    // 进度层数据
    private boolean compressing;
    private String readTitle;      // v1.39：读取压缩包 / 检查目标目录的等待标题（null = 解压/压缩中）
    private String readCancel;
    private String workName = "";
    private int done = 0, total = 0;
    private long doneBytes = 0, totalBytes = 0;

    // 布局缓存
    private float topH, tipH;
    private float infoTop, infoH, destTop, destH, togTop, togH;
    private float btnTop, btnBot, pickL, pickR, pickXL, pickXR, togL, togR;
    private float cardTop, cardBot, barL, barR, barTop, barBot, cancelTop, cancelBot, cancelL, cancelR;

    ZipView(Context c) {
        super(c);
        setFocusable(true);
    }

    void setListener(Listener l) { listener = l; }

    void setupExtract(File zip, File startBase, int entries, long unpacked, String charset) {
        this.zipName = zip == null ? "" : zip.getName();
        this.folderName = ZipOps.folderNameOf(this.zipName);
        this.entries = entries;
        this.unpacked = unpacked;
        this.charset = charset == null ? "UTF-8" : charset;
        this.baseDir = startBase;
        this.sameFolder = true;
        this.avail = -1;
        this.conflicts = 0;
        this.conflictSample = "";
        this.err = null;
        this.stage = STAGE_SETUP;
        invalidate();
    }

    void setBaseDir(File dir) { baseDir = dir; invalidate(); }

    void setExtractInfo(long avail, int conflicts, String sample) {
        this.avail = avail;
        this.conflicts = conflicts;
        this.conflictSample = sample == null ? "" : sample;
        invalidate();
    }

    void setError(String msg) { err = msg; invalidate(); }

    boolean isSetupStage() { return stage == STAGE_SETUP; }
    boolean sameFolderOn() { return sameFolder; }
    File baseDir() { return baseDir; }

    File destDir() {
        if (baseDir == null) return null;
        return sameFolder ? new File(baseDir, folderName) : baseDir;
    }

    /* ---------- 进度层 ---------- */

    /** v1.39：等待页（后台读取压缩包 / 检查目标目录），按 B 触发取消回调。 */
    void beginRead(String title, String cancelLabel) {
        this.readTitle = (title == null || title.isEmpty()) ? L.t("请稍候…") : title;
        this.readCancel = (cancelLabel == null || cancelLabel.isEmpty()) ? L.t("取消") : cancelLabel;
        this.compressing = false;
        this.stage = STAGE_PROGRESS;
        this.workName = "";
        this.done = 0;
        this.total = 0;
        this.doneBytes = 0;
        this.totalBytes = 0;
        invalidate();
    }

    void beginWork(boolean compressing) {
        this.readTitle = null;
        this.readCancel = null;
        this.compressing = compressing;
        this.stage = STAGE_PROGRESS;
        this.workName = "";
        this.done = 0;
        this.total = 0;
        this.doneBytes = 0;
        this.totalBytes = 0;
        invalidate();
    }

    void setProgress(String name, int done, int total, long doneBytes, long totalBytes) {
        this.workName = name == null ? "" : name;
        this.done = done;
        this.total = total;
        this.doneBytes = doneBytes;
        this.totalBytes = totalBytes;
        invalidate();
    }

    /* ---------- 操作 ---------- */

    boolean handleKey(int code) {
        if (stage == STAGE_PROGRESS) {
            if (code == 4 || code == 106 || code == 82) {
                if (listener != null) listener.onCancelWork();
            }
            return true;
        }
        if (code == 23) { if (listener != null) listener.onExtract(); }
        else if (code == 99) { if (listener != null) listener.onPickOther(); }
        else if (code == 100) toggleFolder();
        else if (code == 4 || code == 106 || code == 82) { if (listener != null) listener.onCancelSetup(); }
        return true;
    }

    private void toggleFolder() {
        if (stage != STAGE_SETUP) return;
        sameFolder = !sameFolder;
        err = null;
        invalidate();
        if (listener != null) listener.onToggleFolder(sameFolder);
    }

    /* ---------- 布局 ---------- */

    private void layoutSetup(int w, int h) {
        px.d = Ui.densPx(w, h);
        float d = px.d;
        topH = 44 * d;
        tipH = 26 * d;
        float padX = 14 * d;
        infoTop = topH + 10 * d;
        infoH = 70 * d;
        destTop = infoTop + infoH + 8 * d;
        destH = 106 * d;
        togTop = destTop + destH + 8 * d;
        togH = 46 * d;
        btnBot = h - tipH - 8 * d;
        btnTop = btnBot - 46 * d;
        float bw = w - 2 * padX, gap = 10 * d;
        float pw = (bw - gap) * 0.54f;
        pickL = padX;
        pickR = pickL + pw;
        pickXL = pickR + gap;
        pickXR = w - padX;
        togL = padX;
        togR = w - padX;
    }

    private void layoutProgress(int w, int h) {
        px.d = Ui.densPx(w, h);
        float d = px.d;
        topH = 44 * d;
        tipH = 26 * d;
        cardTop = topH + 18 * d;
        cardBot = cardTop + 170 * d;   // v1.39：增高卡片，底部「已处理 / 大小」不再压在边框线上
        barL = 30 * d;
        barR = w - 30 * d;
        barTop = cardTop + 86 * d;
        barBot = barTop + 24 * d;
        cancelBot = h - tipH - 10 * d;
        cancelTop = cancelBot - 44 * d;
        cancelL = w * 0.18f;
        cancelR = w * 0.82f;
    }

    /* ---------- 绘制 ---------- */

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        px.d = Ui.densPx(w, h);
        c.drawColor(Ui.BG);
        if (stage == STAGE_PROGRESS) drawProgress(c, w, h);
        else drawSetup(c, w, h);
    }

    private void drawTopBar(Canvas c, int w, String glyph, String title, String badge) {
        float d = px.d;
        px.p.setStyle(Paint.Style.FILL);
        px.p.setColor(Ui.ACCENT);
        c.drawRect(0, 0, w, topH, px.p);
        px.p.setColor(Ui.INK);
        c.drawRect(0, topH - 2.5f * d, w, topH, px.p);
        float ts = 22 * d;
        px.tile(c, 14 * d, (topH - ts) / 2f, ts, 0xFFFFFFFF, Ui.ACCENT, glyph);
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(17.5f * d);
        float titleX = 14 * d + ts + 10 * d;
        float badgeMax = Math.min(w * 0.48f, 260 * d);
        px.text(c, Ui.fit(px.p, title, w - titleX - badgeMax - 26 * d), titleX, topH * 0.5f,
                17.5f * d, Ui.ON_ACCENT, Paint.Align.LEFT);
        if (badge != null && !badge.isEmpty()) {
            px.tagRight(c, badge, w - 14 * d, topH * 0.5f, badgeMax, 0xFFFFFFFF, Ui.ACCENT);
        }
    }

    private void drawSetup(Canvas c, int w, int h) {
        layoutSetup(w, h);
        float d = px.d;
        float padX = 14 * d;
        float l = padX, r = w - padX;

        drawTopBar(c, w, "▤", L.t("解压到…"), L.t("共 ") + entries + L.t(" 项 · ") + FileOps.sizeText(unpacked));

        // 包信息卡
        px.card(c, l, infoTop, r, infoTop + infoH, Ui.CARD, false, false, 3f);
        float tx = l + 14 * d;
        float maxW = r - l - 28 * d;
        px.p.setTypeface(Ui.FB);
        px.p.setTextSize(15 * d);
        px.text(c, Ui.fit(px.p, zipName, maxW), tx, infoTop + 22 * d, 15 * d, Ui.TXT, Paint.Align.LEFT, true);
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(11.5f * d);
        px.text(c, Ui.fit(px.p, L.t("编码 ") + charset + L.t(" · 条目 ") + entries + L.t(" · 解压后 ") + FileOps.sizeText(unpacked), maxW),
                tx, infoTop + 44 * d, 11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
        px.text(c, Ui.fit(px.p, L.t("同名时自动改名 / 跳过 / 覆盖；取消会清理当前临时文件"), maxW),
                tx, infoTop + 60 * d, 10.5f * d, Ui.TXT_FAINT, Paint.Align.LEFT);

        // 解压位置卡
        px.card(c, l, destTop, r, destTop + destH, Ui.CARD, false, false, 3f);
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(11.5f * d);
        px.text(c, L.t("解压位置"), tx, destTop + 18 * d, 11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
        File dest = destDir();
        String path = dest == null ? "-" : dest.getAbsolutePath();
        px.p.setTypeface(Ui.FB);
        px.p.setTextSize(15 * d);
        px.text(c, Ui.fit(px.p, path, maxW), tx, destTop + 42 * d, 15 * d, Ui.ACCENT, Paint.Align.LEFT, true);
        px.p.setTypeface(Ui.F);
        boolean lowSpace = avail >= 0 && unpacked > avail;
        String line3;
        int col3;
        if (err != null) {
            line3 = err;
            col3 = Ui.BTN_DANGER;
            px.p.setTypeface(Ui.FB);
        } else if (lowSpace) {
            line3 = L.t("空间不足：需要 ") + FileOps.sizeText(unpacked) + L.t("，剩余 ") + FileOps.sizeText(avail);
            col3 = Ui.BTN_DANGER;
            px.p.setTypeface(Ui.FB);
        } else if (conflicts > 0) {
            line3 = L.t("目标已有 ") + conflicts + L.t(" 项同名（") + conflictSample + L.t("），开始后再选处理方式");
            col3 = Ui.MARK;
            px.p.setTypeface(Ui.FB);
        } else {
            line3 = L.t("目标没有同名文件") + (avail >= 0 ? L.t(" · 剩余 ") + FileOps.sizeText(avail) : "");
            col3 = Ui.TXT_FAINT;
            px.p.setTypeface(Ui.F);
        }
        px.p.setTextSize(11.5f * d);
        px.text(c, Ui.fit(px.p, line3 == null ? "" : line3, maxW), tx, destTop + 68 * d, 11.5f * d, col3, Paint.Align.LEFT);
        px.p.setTypeface(Ui.F);
        px.text(c, Ui.fit(px.p, sameFolder ? L.t("自动建同名文件夹「") + folderName + L.t("」，解压内容都在里面") : L.t("不建新文件夹，直接解到上面这个目录里"), maxW),
                tx, destTop + 88 * d, 10.5f * d, Ui.TXT_FAINT, Paint.Align.LEFT);

        // 同名文件夹开关卡
        px.card(c, l, togTop, togR, togTop + togH, Ui.CARD, false, false, 3f);
        float cy = togTop + togH * 0.5f;
        px.tile(c, togL + 12 * d, cy - 11 * d, 22 * d, 0xFF00897B, 0xFFFFFFFF, "▣");
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(14.5f * d);
        px.text(c, L.t("放入同名文件夹"), togL + 12 * d + 22 * d + 10 * d, cy, 14.5f * d, Ui.TXT, Paint.Align.LEFT);
        px.tagRight(c, sameFolder ? L.t("开") : L.t("关"), togR - 12 * d, cy, 80 * d,
                sameFolder ? Ui.OK : Ui.CARD_DIM, sameFolder ? 0xFFFFFFFF : Ui.TXT_SUB);
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(11 * d);
        px.text(c, L.t("按 Y 切换"), togR - 12 * d - 52 * d, cy, 11 * d, Ui.TXT_FAINT, Paint.Align.RIGHT);

        // 底部两张大按钮
        drawActionBtn(c, pickL, btnTop, pickR, btnBot, "→", L.t("解压到这里"), "A",
                Ui.BTN_PRIMARY, Ui.ON_ACCENT, true, Ui.ACCENT, 0xFFFFFFFF, Ui.ACCENT);
        drawActionBtn(c, pickXL, btnTop, pickXR, btnBot, "▸", L.t("换个位置…"), "X",
                Ui.CARD, Ui.TXT, false, Ui.SHADOW, Ui.CARD_DIM, Ui.TXT_SUB);

        // 底栏
        float fy = h - tipH;
        px.p.setColor(Ui.BAR);
        c.drawRect(0, fy, w, h, px.p);
        px.p.setColor(Ui.INK);
        c.drawRect(0, fy, w, fy + 3.5f * d, px.p);
        float fcy = fy + (tipH + 2 * d) * 0.5f;
        String tip = L.t("Y 同名文件夹:") + (sameFolder ? L.t("开") : L.t("关")) + L.t(" · X 换个位置… · B 取消");
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(11.5f * d);
        px.text(c, Ui.fit(px.p, tip, w - 32 * d), 16 * d, fcy, 11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
    }

    private void drawProgress(Canvas c, int w, int h) {
        layoutProgress(w, h);
        float d = px.d;
        boolean waiting = readTitle != null;
        String title = waiting ? readTitle : (compressing ? L.t("正在压缩…") : L.t("正在解压…"));
        drawTopBar(c, w, "▤", title, waiting ? L.t("请稍候") : L.t("处理中"));

        float l = 14 * d, r = w - 14 * d;
        px.card(c, l, cardTop, r, cardBot, Ui.CARD, false, false, 5f);
        float tx = l + 16 * d;
        float maxW = r - l - 32 * d;
        int pct = 0;
        if (totalBytes > 0) pct = (int) Math.min(100, Math.max(0, doneBytes * 100 / totalBytes));
        else if (total > 0) pct = (int) Math.min(100, Math.max(0, done * 100L / total));
        boolean inProgress = stage == STAGE_PROGRESS && (workName != null && !workName.isEmpty()) || done > 0 || doneBytes > 0;
        if (!inProgress && doneBytes == 0 && done == 0) pct = 0;

        px.p.setTypeface(Ui.F);
        px.p.setTextSize(11.5f * d);
        px.text(c, L.t("当前文件"), tx, cardTop + 20 * d, 11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
        px.p.setTypeface(Ui.FB);
        px.p.setTextSize(25 * d);
        px.text(c, pct + "%", r - 16 * d, cardTop + 22 * d, 25 * d, Ui.ACCENT, Paint.Align.RIGHT, true);
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(14.5f * d);
        String nm = workName == null || workName.isEmpty() ? (waiting ? L.t("请稍候…") : L.t("准备中…")) : workName;
        px.text(c, Ui.fit(px.p, nm, maxW - 74 * d), tx, cardTop + 44 * d, 14.5f * d, Ui.TXT, Paint.Align.LEFT);

        // 进度条
        px.fillBox(c, barL, barTop, barR, barBot, 0xFFE8DFC8, Ui.INK, 3f);
        float innerW = (barR - barL - 8 * d) * pct / 100f;
        if (innerW > 1f) {
            px.p.setColor(Ui.ACCENT);
            c.drawRect(barL + 4 * d, barTop + 4 * d, barL + 4 * d + innerW, barBot - 4 * d, px.p);
        }

        px.p.setTypeface(Ui.F);
        px.p.setTextSize(12 * d);
        String left = waiting ? L.t("后台处理，不会卡住界面") : ((total > 0) ? (L.t("已处理 ") + done + " / " + total + L.t(" 项")) : L.t("正在统计…"));
        px.text(c, Ui.fit(px.p, left, (barR - barL) * 0.5f - 8 * d), tx, barBot + 24 * d, 12 * d, Ui.TXT_SUB, Paint.Align.LEFT);
        String right = FileOps.sizeText(doneBytes) + (totalBytes > 0 ? " / " + FileOps.sizeText(totalBytes) : "");
        px.text(c, Ui.fit(px.p, right, (barR - barL) * 0.5f - 8 * d), r - 16 * d, barBot + 24 * d, 12 * d, Ui.TXT_SUB, Paint.Align.RIGHT);

        // 取消按钮
        drawActionBtn(c, cancelL, cancelTop, cancelR, cancelBot, "×",
                waiting ? (readCancel == null ? L.t("取消") : readCancel) : (compressing ? L.t("取消压缩") : L.t("取消解压")), "B",
                Ui.CARD, Ui.BTN_DANGER, true, Ui.SHADOW, Ui.CARD_DIM, Ui.TXT_SUB);

        // 底栏
        float fy = h - tipH;
        px.p.setColor(Ui.BAR);
        c.drawRect(0, fy, w, h, px.p);
        px.p.setColor(Ui.INK);
        c.drawRect(0, fy, w, fy + 3.5f * d, px.p);
        float fcy = fy + (tipH + 2 * d) * 0.5f;
        String tip = waiting ? L.t("B 取消 · 后台处理中") : L.t("B 取消任务 · 已解出的文件保留，当前临时文件会清理");
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(11.5f * d);
        px.text(c, Ui.fit(px.p, tip, w - 32 * d), 16 * d, fcy, 11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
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
        float keyW = 24 * d;
        float kx = r - 12 * d - keyW, ky = cy - 11 * d;
        px.fillBox(c, kx, ky, kx + keyW, ky + 22 * d, badgeBg, Ui.INK, 2.5f);
        px.text(c, key, kx + keyW / 2f, cy, 11.5f * d, badgeFg, Paint.Align.CENTER, true);
        px.p.setTypeface(bold ? Ui.FB : Ui.F);
        px.p.setTextSize(15 * d);
        px.text(c, Ui.fit(px.p, label, kx - 8 * d - tx), tx, cy, 15 * d, fg, Paint.Align.LEFT, bold);
    }

    /* ---------- 触摸 ---------- */

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_UP) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return true;
            px.d = Ui.densPx(w, h);
            float x = e.getX(), y = e.getY();
            if (stage == STAGE_PROGRESS) {
                layoutProgress(w, h);
                if (y >= cancelTop && y <= cancelBot && x >= cancelL && x <= cancelR) {
                    if (listener != null) listener.onCancelWork();
                }
                return true;
            }
            layoutSetup(w, h);
            if (y >= btnTop && y <= btnBot) {
                if (x >= pickL && x <= pickR) { if (listener != null) listener.onExtract(); }
                else if (x >= pickXL && x <= pickXR) { if (listener != null) listener.onPickOther(); }
                return true;
            }
            if (y >= togTop && y <= togTop + togH && x >= togL && x <= togR) toggleFolder();
        }
        return true;
    }
}
