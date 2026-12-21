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
 * 下屏全屏覆盖层（v1.35 像素卡片式）：搬运「选目标文件夹 → 摘要确认」。
 * 选目录层：主蓝标题栏（移动到… / 复制到… + 项数/大小）+ 白色路径条 + 存储切换标签 +
 *   子文件夹卡片（v1.34 亮黄选中框）+ 底部「移动到这里 / 复制到这里（X）」与「取消（B）」。
 *   A 进子文件夹 · B 返回上一级（根目录再按 B = 取消）· ←→ 切存储 · X 校验后进入摘要页。
 * 摘要页：白色摘要卡（项数/大小、目标路径、同名冲突提示、移动删除源文件警示）+
 *   三张选项卡「确认复制/确认移动」「重选目录」「取消搬运」；↑↓ 选择 · A 执行 · B 返回选目录。
 */
final class TransferView extends View {

    interface Listener {
        void onNavigate(File dir);        // 选目录层所在文件夹变化（上屏目标预览同步）
        void onFinalConfirm(File dest);   // 摘要页选了「确认复制 / 确认移动」
        void onCancel();                  // 整个搬运流程取消
    }

    private static final int STAGE_PICK = 0, STAGE_CONFIRM = 1;

    private Listener listener;
    private final Pix px = new Pix();
    private boolean move;
    private boolean pickOnly;          // v1.36：只选目录（ZIP 解压「换个位置」），按 X 直接回调 onFinalConfirm(dir)
    private String pickTitle = L.t("选择文件夹"), pickOkLabel = L.t("选择这里");
    private final List<File> src = new ArrayList<>();
    private File srcDir, dir, dest;

    private final List<File> dirs = new ArrayList<>();
    private int sel = 0, topIndex = 0;
    private String sizeText = L.t("统计中…");
    private long bytes = 0;
    private boolean bytesReady = false;
    private int stage = STAGE_PICK;
    private int confirmSel = 0;
    private String err;

    // 选目录层缓存
    private float topH, pathH, storeH, listTop, listBottom, rowH, tipH, btnH;
    private float btnTopY, btnBotY, pickL, pickR, cancelL, cancelR;
    private float newTop, newBot;      // v1.39：只选目录模式下的「新建文件夹」按钮（Y）
    private final float[] tabX = new float[6], tabW = new float[6];
    private int tabN = 0;
    private float tabTop, tabH;
    // 摘要页缓存
    private float cfPadX, cfInfoT, cfInfoH, cfOptTop, cfOptH, cfOptGap;

    TransferView(Context c) {
        super(c);
        setFocusable(true);
    }

    void setListener(Listener l) { listener = l; }

    /** v1.36：只选目标文件夹模式（不选搬运源、不显示摘要页）。 */
    void setupPickDir(File startDir, String title, String okLabel) {
        this.pickOnly = true;
        this.move = false;
        this.pickTitle = title == null || title.isEmpty() ? L.t("选择文件夹") : title;
        this.pickOkLabel = okLabel == null || okLabel.isEmpty() ? L.t("选择这里") : okLabel;
        this.src.clear();
        this.srcDir = null;
        this.dest = null;
        this.sizeText = "";
        this.bytes = 0;
        this.bytesReady = false;
        this.stage = STAGE_PICK;
        this.confirmSel = 0;
        this.err = null;
        File s = startDir;
        if (s == null || !s.isDirectory()) {
            List<File> rs = FileOps.roots();
            s = rs.isEmpty() ? new File("/storage/emulated/0") : rs.get(0);
        }
        File r = rootOf(s);
        if (r != null && !s.getAbsolutePath().startsWith(r.getAbsolutePath())) s = r;
        dir = s;
        load();
    }

    void setup(boolean move, List<File> sources, File startDir) {
        this.pickOnly = false;
        this.move = move;
        src.clear();
        if (sources != null) src.addAll(sources);
        srcDir = startDir;
        sizeText = L.t("统计中…");
        bytes = 0;
        bytesReady = false;
        stage = STAGE_PICK;
        confirmSel = 0;
        dest = null;
        err = null;
        File s = startDir;
        if (s == null || !s.isDirectory()) {
            List<File> rs = FileOps.roots();
            s = rs.isEmpty() ? new File("/storage/emulated/0") : rs.get(0);
        }
        File r = rootOf(s);
        if (r != null && !s.getAbsolutePath().startsWith(r.getAbsolutePath())) s = r;
        dir = s;
        load();
        notifyDir();
    }

    void setSummary(long b, boolean ready, String text) {
        bytes = b;
        bytesReady = ready;
        sizeText = (text == null || text.isEmpty()) ? L.t("统计中…") : text;
        invalidate();
    }

    boolean isConfirmStage() { return stage == STAGE_CONFIRM; }

    /* ---------- 存储根 ---------- */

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

    private void load() {
        dirs.clear();
        sel = 0;
        topIndex = 0;
        err = null;
        if (dir == null) { invalidate(); return; }
        File[] fs = dir.listFiles();
        if (fs == null) { invalidate(); return; }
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

    private void notifyDir() {
        if (listener != null && dir != null) listener.onNavigate(dir);
    }

    private void ensurePickLayout() {
        int w = getWidth(), h = getHeight();
        if (w > 0 && h > 0) {
            px.d = Ui.densPx(w, h);
            layoutPick(w, h);
        }
    }

    /* ---------- 操作 ---------- */

    boolean handleKey(int code) {
        if (stage == STAGE_CONFIRM) {
            if (code == 19) move(-1);
            else if (code == 20) move(1);
            else if (code == 23) confirm();
            else if (code == 99) activateConfirm(0);
            else if (code == 4 || code == 106 || code == 82) up();
            return true;
        }
        if (code == 19) move(-1);
        else if (code == 20) move(1);
        else if (code == 21) switchStorage(-1);
        else if (code == 22) switchStorage(1);
        else if (code == 23) confirm();
        else if (code == 99) confirmDest();
        else if (code == 100 && pickOnly) openNewFolder();
        else if (code == 4 || code == 106 || code == 82) up();
        return true;
    }

    /** ↑↓：选目录层移动光标 / 摘要页换选项。 */
    void move(int delta) {
        if (stage == STAGE_CONFIRM) {
            confirmSel = ((confirmSel + delta) % 3 + 3) % 3;
            invalidate();
            return;
        }
        ensurePickLayout();
        int n = dirs.size();
        if (n == 0) return;
        sel = ((sel + delta) % n + n) % n;
        clampScroll();
        err = null;
        invalidate();
    }

    /** A：选目录层进入子文件夹 / 摘要页执行选中项。 */
    void confirm() {
        if (stage == STAGE_CONFIRM) {
            activateConfirm(confirmSel);
            return;
        }
        if (dirs.isEmpty() || sel < 0 || sel >= dirs.size()) return;
        dir = dirs.get(sel);
        load();
        notifyDir();
    }

    /** B：选目录层返回上一级（根目录取消）/ 摘要页回到选目录。 */
    void up() {
        if (stage == STAGE_CONFIRM) {
            stage = STAGE_PICK;
            confirmSel = 0;
            err = null;
            invalidate();
            return;
        }
        ensurePickLayout();
        if (dir == null || isRoot(dir)) {
            cancel();
            return;
        }
        File par = dir.getParentFile();
        if (par == null) {
            cancel();
            return;
        }
        dir = par;
        load();
        notifyDir();
    }

    /** X：选目录层校验并进入摘要 / 摘要页直接确认第一个选项。 */
    void confirmDest() {
        if (stage == STAGE_CONFIRM) {
            activateConfirm(0);
            return;
        }
        if (dir == null || !dir.isDirectory()) {
            err = L.t("目标目录无效");
            invalidate();
            return;
        }
        if (pickOnly) {
            dest = dir;
            if (listener != null) listener.onFinalConfirm(dir);
            return;
        }
        String dp = dir.getAbsolutePath();
        if (srcDir != null && dp.equals(srcDir.getAbsolutePath())) {
            err = L.t("不能选源目录本身，请换个文件夹");
            invalidate();
            return;
        }
        for (File s : src) {
            if (s.isDirectory()) {
                String sp = s.getAbsolutePath();
                if (dp.equals(sp) || dp.startsWith(sp + "/")) {
                    err = L.t("不能复制/移动到它自己里面");
                    invalidate();
                    return;
                }
            }
        }
        dest = dir;
        stage = STAGE_CONFIRM;
        confirmSel = 0;
        err = null;
        invalidate();
    }

    void cancel() {
        if (listener != null) listener.onCancel();
    }

    /** v1.39：只选目录模式下 Y / 点按钮 新建文件夹：建在当前目录并直接进去，然后按 X「解压到这里」。 */
    private void openNewFolder() {
        if (!pickOnly || dir == null) return;
        final FileBottomActivity act = (getContext() instanceof FileBottomActivity)
                ? (FileBottomActivity) getContext() : FileBottomActivity.inst;
        if (act == null) return;
        err = null;
        invalidate();
        act.showTextInput(L.t("新建文件夹"), "", L.t("输入新文件夹名，建在当前目录"), new TextInputView.Listener() {
            public void onConfirm(String name) {
                act.hideTextInput();
                String n = name == null ? "" : name.trim();
                if (n.isEmpty()) { err = L.t("文件夹名不能为空"); invalidate(); return; }
                if (n.indexOf('/') >= 0 || n.indexOf('\\') >= 0 || n.equals(".") || n.equals("..") || n.startsWith(".")) {
                    err = L.t("名字非法（不能含 / 或 \\，不能以 . 开头）");
                    invalidate();
                    return;
                }
                File nd = new File(dir, n);
                if (nd.exists()) {
                    if (nd.isDirectory()) {
                        dir = nd;
                        sel = 0;
                        topIndex = 0;
                        err = null;
                        load();
                        notifyDir();
                        invalidate();
                        return;
                    }
                    err = L.t("已有同名文件：") + n;
                    invalidate();
                    return;
                }
                if (!nd.mkdirs() && !nd.isDirectory()) {
                    err = L.t("无法创建文件夹：") + n;
                    invalidate();
                    return;
                }
                dir = nd;
                sel = 0;
                topIndex = 0;
                err = null;
                load();
                notifyDir();
                invalidate();
            }
            public void onCancel() { act.hideTextInput(); }
        });
    }

    void switchStorage(int delta) {
        if (stage != STAGE_PICK) return;
        ensurePickLayout();
        List<File> rs = FileOps.roots();
        int n = rs.size();
        if (n <= 1) return;
        int cur = rootIndexOf(dir);
        int ni = cur < 0 ? 0 : ((cur + delta) % n + n) % n;
        File nd = rs.get(ni);
        if (dir != null && dir.getAbsolutePath().equals(nd.getAbsolutePath())) return;
        dir = nd;
        load();
        notifyDir();
    }

    private void switchToRoot(int idx) {
        List<File> rs = FileOps.roots();
        if (idx < 0 || idx >= rs.size()) return;
        if (dir != null && dir.getAbsolutePath().equals(rs.get(idx).getAbsolutePath())) return;
        dir = rs.get(idx);
        load();
        notifyDir();
    }

    private void activateConfirm(int i) {
        if (i == 0) {
            if (dest != null && listener != null) listener.onFinalConfirm(dest);
        } else if (i == 1) {
            stage = STAGE_PICK;
            confirmSel = 0;
            err = null;
            invalidate();
        } else {
            cancel();
        }
    }

    private int conflictsIn(File d) {
        if (d == null) return 0;
        int n = 0;
        for (File f : src) if (new File(d, f.getName()).exists()) n++;
        return n;
    }

    private int visibleRows() {
        int h = getHeight();
        if (h <= 0 || rowH <= 1f) return 1;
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

    /* ---------- 布局 ---------- */

    private void layoutPick(int w, int h) {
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
        if (pickOnly) {
            float nh = 34 * d;
            newBot = btnTopY - 8 * d;
            newTop = newBot - nh;
            listBottom = newTop - 8 * d;
        } else {
            newTop = 0;
            newBot = 0;
            listBottom = btnTopY - 8 * d;
        }
        float bw = w - 2 * pad;
        float pw = (bw - gap) * 0.54f;
        pickL = pad;
        pickR = pickL + pw;
        cancelL = pickR + gap;
        cancelR = w - pad;
        computeTabs(w);
    }

    private void layoutConfirm(int w, int h) {
        px.d = Ui.densPx(w, h);
        float d = px.d;
        topH = 44 * d;
        tipH = 26 * d;
        cfPadX = 14 * d;
        cfInfoT = topH + 16 * d;
        cfInfoH = 136 * d;
        cfOptTop = cfInfoT + cfInfoH + 16 * d;
        cfOptGap = 8 * d;
        float footY = h - tipH;
        float avail = footY - cfOptTop - 10 * d;
        cfOptH = Math.max(36 * d, Math.min(52 * d, (avail - 2 * cfOptGap) / 3f));
    }

    /* ---------- 绘制 ---------- */

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        px.d = Ui.densPx(w, h);
        c.drawColor(Ui.BG);
        if (stage == STAGE_CONFIRM) drawConfirm(c, w, h);
        else drawPick(c, w, h);
    }

    private void drawPick(Canvas c, int w, int h) {
        layoutPick(w, h);
        float d = px.d;
        px.p.setStyle(Paint.Style.FILL);
        px.p.setTextAlign(Paint.Align.LEFT);

        // 标题栏
        px.p.setColor(Ui.ACCENT);
        c.drawRect(0, 0, w, topH, px.p);
        px.p.setColor(Ui.INK);
        c.drawRect(0, topH - 2.5f * d, w, topH, px.p);
        float ts = 22 * d;
        px.tile(c, 14 * d, (topH - ts) / 2f, ts, 0xFFFFFFFF, Ui.ACCENT, "▤");
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(17.5f * d);
        String title = pickOnly ? pickTitle : (move ? L.t("移动到…") : L.t("复制到…"));
        float titleX = 14 * d + ts + 10 * d;
        float badgeMax = Math.min(w * 0.44f, 250 * d);
        px.text(c, Ui.fit(px.p, title, w - titleX - badgeMax - 26 * d), titleX, topH * 0.5f,
                17.5f * d, Ui.ON_ACCENT, Paint.Align.LEFT);
        if (!pickOnly) {
            px.tagRight(c, L.t("共 ") + src.size() + L.t(" 项 · ") + sizeText, w - 14 * d, topH * 0.5f,
                    badgeMax, 0xFFFFFFFF, Ui.ACCENT);
        }

        // 路径条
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

        // 存储标签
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

        // 子文件夹列表
        int vis = visibleRows();
        float cardL = 12 * d, cardR = w - 12 * d;
        for (int i = 0; i < vis; i++) {
            int idx = topIndex + i;
            if (idx >= dirs.size()) break;
            File f = dirs.get(idx);
            float y = listTop + i * rowH;
            float ct = y + 2 * d, cb = y + rowH - 3 * d;
            boolean on = idx == sel;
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

        String okLabel = pickOnly ? pickOkLabel : (move ? L.t("移动到这里") : L.t("复制到这里"));
        if (dirs.isEmpty()) {
            float midX = w / 2f;
            px.text(c, L.t("这里没有子文件夹"), midX, listTop + 42 * d, 14 * d, Ui.TXT_SUB, Paint.Align.CENTER);
            px.text(c, L.t("可以直接按 X「") + okLabel + "」" + (pickOnly ? L.t("选中当前文件夹") : L.t("放到当前文件夹")),
                    midX, listTop + 66 * d, 12 * d, Ui.TXT_FAINT, Paint.Align.CENTER);
        }

        // v1.39：只选目录模式多一个「新建文件夹」长条按钮
        if (pickOnly) {
            drawActionBtn(c, pickL, newTop, cancelR, newBot, "＋", L.t("新建文件夹"), "Y",
                    Ui.BTN_SOFT, Ui.TXT, false, Ui.SHADOW, Ui.CARD_DIM, Ui.TXT_SUB);
        }
        // 底部两张大按钮卡
        drawActionBtn(c, pickL, btnTopY, pickR, btnBotY, "→", okLabel, "X",
                Ui.BTN_PRIMARY, Ui.ON_ACCENT, true, Ui.ACCENT, 0xFFFFFFFF, Ui.ACCENT);
        drawActionBtn(c, cancelL, btnTopY, cancelR, btnBotY, "", L.t("取消"), "B",
                Ui.CARD, Ui.TXT, false, Ui.SHADOW, Ui.CARD_DIM, Ui.TXT_SUB);

        // 底栏提示 / 校验错误
        float fy = h - tipH;
        px.p.setColor(Ui.BAR);
        c.drawRect(0, fy, w, h, px.p);
        px.p.setColor(Ui.INK);
        c.drawRect(0, fy, w, fy + 3.5f * d, px.p);
        float cy = fy + (tipH + 2 * d) * 0.5f;
        if (err != null) {
            px.p.setTypeface(Ui.FB);
            px.p.setTextSize(12 * d);
            px.text(c, Ui.fit(px.p, L.t("不能选这里：") + err, w - 32 * d), 16 * d, cy,
                    12 * d, Ui.BTN_DANGER, Paint.Align.LEFT);
        } else {
            String tip = L.t("↑↓ 选择 · A 进入 · ←→ 切存储")
                    + (pickOnly ? L.t(" · Y 新建文件夹") : "")
                    + " · X " + okLabel
                    + " · B " + (isRoot(dir) ? L.t("取消") : L.t("返回上一级"));
            px.p.setTypeface(Ui.F);
            px.p.setTextSize(11.5f * d);
            px.text(c, Ui.fit(px.p, tip, w - 32 * d), 16 * d, cy, 11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
        }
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

    private void drawConfirm(Canvas c, int w, int h) {
        layoutConfirm(w, h);
        float d = px.d;
        px.p.setStyle(Paint.Style.FILL);
        px.p.setTextAlign(Paint.Align.LEFT);

        // 标题栏
        px.p.setColor(Ui.ACCENT);
        c.drawRect(0, 0, w, topH, px.p);
        px.p.setColor(Ui.INK);
        c.drawRect(0, topH - 2.5f * d, w, topH, px.p);
        float ts = 22 * d;
        px.tile(c, 14 * d, (topH - ts) / 2f, ts, 0xFFFFFFFF, Ui.ACCENT, move ? "!" : "→");
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(18 * d);
        px.text(c, move ? L.t("确认移动") : L.t("确认复制"), 14 * d + ts + 10 * d, topH * 0.5f,
                18 * d, Ui.ON_ACCENT, Paint.Align.LEFT);

        // 摘要卡
        float l = cfPadX, r = w - cfPadX;
        float t = cfInfoT, b = cfInfoT + cfInfoH;
        px.shadow(c, l, t, r, b, Ui.SHADOW, 5f);
        px.fillBox(c, l, t, r, b, Ui.CARD, Ui.INK, 3f);
        float tx = l + 16 * d, maxW = r - l - 32 * d;
        px.p.setTypeface(Ui.FB);
        px.p.setTextSize(18 * d);
        px.text(c, Ui.fit(px.p, (move ? L.t("移动 ") : L.t("复制 ")) + src.size() + L.t(" 项 · ") + sizeText, maxW),
                tx, t + 24 * d, 18 * d, Ui.TXT, Paint.Align.LEFT, true);
        px.p.setTypeface(Ui.F);
        px.p.setTextSize(11.5f * d);
        px.text(c, L.t("目标文件夹"), tx, t + 52 * d, 11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
        String path = dest == null ? "-" : dest.getAbsolutePath();
        px.p.setTypeface(Ui.FB);
        px.p.setTextSize(15 * d);
        px.text(c, Ui.fit(px.p, path, maxW), tx, t + 76 * d, 15 * d, Ui.ACCENT, Paint.Align.LEFT, true);
        int cf = conflictsIn(dest);
        if (cf > 0) {
            px.p.setTypeface(Ui.FB);
            px.text(c, Ui.fit(px.p, L.t("目标已有 ") + cf + L.t(" 项同名，确认后再选处理方式"), maxW),
                    tx, t + 100 * d, 11.5f * d, Ui.MARK, Paint.Align.LEFT, true);
        } else {
            px.p.setTypeface(Ui.F);
            px.text(c, L.t("目标没有同名文件"), tx, t + 100 * d, 11.5f * d, Ui.TXT_FAINT, Paint.Align.LEFT);
        }
        if (move) {
            px.p.setTypeface(Ui.FB);
            px.text(c, Ui.fit(px.p, L.t("注意：移动完成后源文件会被删除"), maxW),
                    tx, t + 122 * d, 11.5f * d, Ui.BTN_DANGER, Paint.Align.LEFT, true);
        } else {
            px.p.setTypeface(Ui.F);
            px.text(c, Ui.fit(px.p, L.t("源文件保留，这些内容会新增到目标文件夹"), maxW),
                    tx, t + 122 * d, 11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
        }

        // 三个选项卡
        for (int i = 0; i < 3; i++) {
            float ot = cfOptTop + i * (cfOptH + cfOptGap);
            drawOption(c, i, l, ot, r, ot + cfOptH, i == confirmSel);
        }

        // 底栏
        px.footer(c, 0, 0, w, h, tipH, L.t("↑↓ 选择 · A 执行 · B 返回选目录"),
                L.t("共 ") + src.size() + L.t(" 项 · ") + sizeText);
    }

    private void drawOption(Canvas c, int i, float l, float t, float r, float b, boolean selected) {
        float d = px.d;
        px.shadow(c, l, t, r, b, Ui.SHADOW, 5f);
        px.fillBox(c, l, t, r, b, Ui.CARD, Ui.INK, 3f);
        if (selected) Ui.focusInside(c, px.p, l, t, r, b, d);
        float cy = (t + b) / 2f;
        float ts = Math.min(24 * d, (b - t) - 10 * d);
        String glyph, title, sub;
        int tileBg;
        if (i == 0) {
            glyph = move ? "!" : "→";
            tileBg = move ? Ui.BTN_DANGER : Ui.ACCENT;
            title = move ? L.t("确认移动") : L.t("确认复制");
            sub = move ? L.t("开始移动，源文件会被删除") : L.t("开始复制到目标文件夹");
        } else if (i == 1) {
            glyph = "↶";
            tileBg = 0xFFF08C00;
            title = L.t("重选目录");
            sub = L.t("回到文件夹选择");
        } else {
            glyph = "×";
            tileBg = 0xFF4A5568;
            title = L.t("取消搬运");
            sub = L.t("不执行任何操作");
        }
        px.tile(c, l + 14 * d, cy - ts / 2f, ts, tileBg, 0xFFFFFFFF, glyph);
        float tx = l + 14 * d + ts + 12 * d;
        float maxW = r - 16 * d - tx;
        px.text(c, Ui.fit(px.p, title, maxW), tx, cy - 10 * d, 15 * d, Ui.TXT, Paint.Align.LEFT, true);
        px.text(c, Ui.fit(px.p, sub, maxW), tx, cy + 11 * d, 11.5f * d, Ui.TXT_SUB, Paint.Align.LEFT);
    }

    /* ---------- 触摸 ---------- */

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_UP) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return true;
            px.d = Ui.densPx(w, h);
            float x = e.getX(), y = e.getY();
            if (stage == STAGE_CONFIRM) {
                layoutConfirm(w, h);
                for (int i = 0; i < 3; i++) {
                    float t = cfOptTop + i * (cfOptH + cfOptGap);
                    if (y >= t && y <= t + cfOptH && x >= cfPadX && x <= w - cfPadX) {
                        confirmSel = i;
                        activateConfirm(i);
                        break;
                    }
                }
                return true;
            }
            layoutPick(w, h);
            if (pickOnly && y >= newTop && y <= newBot && x >= pickL && x <= cancelR) {
                openNewFolder();
                return true;
            }
            if (y >= btnTopY && y <= btnBotY) {
                if (x >= pickL && x <= pickR) confirmDest();
                else if (x >= cancelL && x <= cancelR) cancel();
                return true;
            }
            if (y >= topH + pathH && y < listTop) {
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
