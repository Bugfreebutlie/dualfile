package com.gamma.dualfile;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.widget.OverScroller;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 下屏（display 1）—— 一体化操作台：左侧文件列表 + 右侧操作按钮 + 底部快捷跳转。
 * 三种模式：
 *  NORMAL  浏览/多选/搬运入口
 *  TARGET  搬运时选择目标目录（列表照常浏览，右侧变成「确认复制/确认移动 · 取消」）
 *  SEARCH  搜索结果 / 大文件结果（列表显示结果项）
 * 自绘 + 触摸热区，物理键由 FileMainActivity 统一分发到本视图的方法。
 */
final class ConsoleView extends View {

    static final int MODE_NORMAL = 0, MODE_TARGET = 1, MODE_SEARCH = 2;

    interface Listener {
        void onSelect(File f);
        void onDirChanged(File dir);
        void onAction(String id);
        void onQuick(File dir);
        /** v1.47：note 为结果边界提示（可能不全 / 扫描范围），无提示为空串。 */
        void onSearchUpdate(String title, int count, boolean done, String note);
        /** v1.27：列表自动刷新前问一遍（搬运中 / 退出中不要动列表）。 */
        boolean canAutoRefresh();
    }

    private static final class Hit {
        float l, t, r, b;
        String id;
        int pidx = -1;      // 右侧操作面板按钮下标，-1 = 非面板按钮
        Hit(float l, float t, float r, float b, String id) {
            this.l = l; this.t = t; this.r = r; this.b = b; this.id = id;
        }
        boolean has(float x, float y) { return x >= l && x <= r && y >= t && y <= b; }
    }

    /** v1.66：当前可见按钮顺序（按自定义偏好动态刷新；默认同 BtnPrefs.PANEL_ALL）。 */
    private String[] panelBtns = BtnPrefs.PANEL_ALL.clone();

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Hit> hits = new ArrayList<>();

    private Listener listener;
    File dir;
    final List<File> entries = new ArrayList<>();
    int selected = 0, topIndex = 0;
    final Set<String> marked = new HashSet<>();
    boolean showHidden = false;
    int sortIdx = 0;
    boolean sortDesc = false;                 // v1.47：排序方向（false 升序 / true 降序），带记忆
    Comparator<File> sort = FileOps.SORT_NAME;
    private SharedPreferences prefs;
    int mode = MODE_NORMAL;
    boolean panelFocus = false;   // false = 焦点在左侧列表；true = 焦点在右侧按钮区
    int panelIdx = 0;
    // v1.61：跨屏联动——焦点在上屏对侧匣时，下屏列表选中行只留细灰线、信息卡改显示上屏选中项
    boolean dimFocus;
    File infoOverride;
    private Runnable touchHook;

    private File preSearchDir;
    private String searchQuery, searchTitle, searchScope;
    private String searchNote = "";
    private boolean searching;
    private int largeScope = 0;   // v1.47：0 内部存储 / 1 TF卡 / 2 全部存储
    private String targetLabel = "";
    private boolean deleteArmed;
    private boolean panelQuitArmed;        // v1.26：右栏「退出」两步确认（3.6 秒自动复位）
    private long panelQuitArmedAt;
    private static final long QUIT_ARM_MS = 3600;
    private String status;
    private String panelAvailPath;
    private boolean editAvail;
    private boolean openAvail;

    private long lastTapAt;
    private int lastTapRow = -1;

    // v1.42：左列表触摸拖动滚动（像素级偏移 + 惯性滑动 + 滚动条）
    private OverScroller scroller;
    private float scrollPos;             // 列表内容纵向偏移 px（0..maxScrollPx）
    private float downX, downY, lastMoveY;
    private boolean dragCandidate, dragging;
    private int activePointer = -1;
    private VelocityTracker vt;
    private float touchSlop;
    private final Runnable flingTick = new Runnable() {
        public void run() {
            if (scroller != null && scroller.computeScrollOffset()) {
                applyScrollPx(scroller.getCurrY());
                invalidate();
                postOnAnimation(this);
            } else if (!dragging) {
                settleSelection();
            }
        }
    };

    // 尺寸（px，onSizeChanged 里算）
    private float d;
    private float topH, botH, rowH;
    private int listW;
    private long volRetryUntil;   // 冷启动最初几秒可能还列不到 TF 卡：该时间点前每 700ms 自动重绘重试
    // v1.27：目录自动刷新（网页上传 / 外部改动落盘后列表自己更新，不用手动退出重进）
    private long dirSig;
    private boolean attached;
    private final Runnable autoTick = new Runnable() {
        public void run() {
            if (!attached) return;
            try {
                if (getWindowVisibility() == View.VISIBLE && isShown()
                        && mode != MODE_SEARCH && !searching && dir != null && !dragging
                        && (listener == null || listener.canAutoRefresh())) {
                    if (computeDirSig() != dirSig) autoRefresh();
                }
            } catch (Throwable ignored) {
            }
            ui.postDelayed(this, 1400);
        }
    };

    ConsoleView(Context c) {
        super(c);
        d = Ui.dens(getContext());
        scroller = new OverScroller(c);
        touchSlop = Math.max(10f, 7f * d);
        // v1.47：读取上次的排序方式与方向
        try {
            prefs = c.getApplicationContext().getSharedPreferences("dualfile", Context.MODE_PRIVATE);
            sortIdx = Math.max(0, Math.min(2, prefs.getInt("sort_idx", 0)));
            sortDesc = prefs.getBoolean("sort_desc", false);
        } catch (Throwable ignored) {
        }
        applySort();
        reloadButtons();
        setFocusable(true);
    }

    /** v1.66：重新读取右栏按钮自定义顺序 / 隐藏项。 */
    void reloadButtons() {
        String[] vis = BtnPrefs.visibleAll(getContext(), BtnPrefs.SCOPE_PANEL);
        panelBtns = (vis != null && vis.length > 0) ? vis : BtnPrefs.PANEL_ALL.clone();
        if (panelFocus && panelBtns.length > 0) {
            panelIdx = Math.max(0, Math.min(panelCount() - 1, panelIdx));
        }
        invalidate();
    }

    void setListener(Listener l) { listener = l; }

    /** v1.61：焦点离开下屏（在上屏对侧匣）时，下屏选中行改成细灰线。 */
    void setDimFocus(boolean v) {
        if (dimFocus != v) { dimFocus = v; invalidate(); }
    }

    /** v1.61：信息卡临时显示上屏选中项（null = 恢复显示下屏选中项）。 */
    void setInfoOverride(File f) {
        String a = f == null ? null : f.getAbsolutePath();
        String b = infoOverride == null ? null : infoOverride.getAbsolutePath();
        if (a == null ? b == null : a.equals(b)) return;
        infoOverride = f;
        invalidate();
    }

    /** v1.61：用户触摸下屏时回调（主界面把焦点从上屏收回下屏）。 */
    void setTouchHook(Runnable r) { touchHook = r; }

    private void computeDims(int w, int h) {
        d = Ui.densPx(w, h);   // 按 View 真实像素自适应
        topH = 52 * d;   // v1.46：与上屏 barH 一致，顶栏统一为单行 52dp
        botH = 62 * d;
        rowH = 42 * d;
        listW = (int) (w * 0.62f);
        touchSlop = Math.max(10f, 7f * d);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        computeDims(w, h);
        clampScroll();
    }

    private int visibleRows() {
        int h = getHeight();
        if (h <= 0) return 1;
        return Math.max(1, (int) ((h - topH - botH) / rowH));
    }

    /* ================= 数据与导航 ================= */

    void setDir(File dd) {
        boolean keepTarget = (mode == MODE_TARGET);
        dir = dd;
        if (!keepTarget) {
            mode = MODE_NORMAL;
            searchQuery = null;
            searchTitle = null;
            searching = false;
            preSearchDir = null;
            targetLabel = "";
        }
        deleteArmed = false;
        panelQuitArmed = false;
        panelFocus = false;
        panelIdx = 0;
        reload();
    }

    private static long mixSig(long h, String name, long len, long mtime) {
        long x = ((long) name.hashCode()) * 0x9E3779B97F4A7C15L;
        x ^= len * 0xBF58476D1CE4E5B9L;
        x ^= mtime * 0x94D049BB133111EBL;
        x ^= (x >>> 29);
        return h + x;
    }

    private static boolean skipEntry(File f, boolean showHidden) {
        String nm = f.getName();
        if (nm.endsWith(".part")) return true;            // 网页上传的断点临时文件不混进列表
        return !showHidden && nm.startsWith(".");
    }

    /** 当前目录快照签名：只看列表上会出现的条目（名称 + 大小 + 修改时间），变化才刷新。 */
    private long computeDirSig() {
        File dd = dir;
        if (dd == null) return 0;
        File[] kids = dd.listFiles();
        if (kids == null) return 1;
        long h = kids.length;
        int n = 0;
        for (File f : kids) {
            if (skipEntry(f, showHidden)) continue;
            h = mixSig(h, f.getName(), f.length(), f.lastModified());
            n++;
        }
        return mixSig(h, "#", n, 0);
    }

    private void fillEntries() {
        panelAvailPath = null;
        entries.clear();
        long h = 0;
        int n = 0;
        if (dir != null) {
            File[] kids = dir.listFiles();
            if (kids != null) {
                h = kids.length;
                for (File f : kids) {
                    if (skipEntry(f, showHidden)) continue;
                    entries.add(f);
                    h = mixSig(h, f.getName(), f.length(), f.lastModified());
                    n++;
                }
                Collections.sort(entries, sort);
            }
        }
        dirSig = mixSig(h, "#", n, 0);
    }

    /** v1.27：自动刷新——保留光标所选 / 已标记 / 滚动位置，不动右侧面板落点与状态提示。 */
    void autoRefresh() {
        File keep = selectedFile();
        int oldIdx = selected;
        String keepPath = keep == null ? null : keep.getAbsolutePath();
        fillEntries();
        Set<String> present = new HashSet<>();
        for (File f : entries) present.add(f.getAbsolutePath());
        marked.retainAll(present);
        selected = entries.isEmpty() ? 0 : Math.max(0, Math.min(oldIdx, entries.size() - 1));
        if (keepPath != null) {
            for (int i = 0; i < entries.size(); i++) {
                if (entries.get(i).getAbsolutePath().equals(keepPath)) { selected = i; break; }
            }
        }
        clampScroll();
        notifySel();
        notifyDir();
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        ui.removeCallbacks(autoTick);
        ui.postDelayed(autoTick, 1400);
    }

    @Override
    protected void onDetachedFromWindow() {
        attached = false;
        ui.removeCallbacks(autoTick);
        super.onDetachedFromWindow();
    }

    void reload() {
        fillEntries();
        marked.clear();
        selected = 0;
        resetScroll();
        status = null;
        panelFocus = false;
        panelIdx = 0;
        notifySel();
        notifyDir();
        invalidate();
    }

    /** 操作后刷新，保留选中项。搜索模式下直接退出搜索。 */
    void reloadKeep() {
        if (mode == MODE_SEARCH) { exitSearch(); return; }
        File keep = selectedFile();
        fillEntries();
        selected = 0;
        status = null;
        if (keep != null) {
            for (int i = 0; i < entries.size(); i++) {
                if (entries.get(i).getAbsolutePath().equals(keep.getAbsolutePath())) { selected = i; break; }
            }
        }
        clampScroll();
        notifySel();
        notifyDir();
        invalidate();
    }

    private void clampScroll() {
        int vis = visibleRows();
        int maxTop = Math.max(0, entries.size() - vis);
        if (topIndex > maxTop) topIndex = maxTop;
        if (topIndex < 0) topIndex = 0;
        if (selected < topIndex) topIndex = selected;
        if (selected >= topIndex + vis) topIndex = selected - vis + 1;
        if (scroller != null && !scroller.isFinished()) scroller.forceFinished(true);
        scrollPos = topIndex * rowH;
        float max = maxScrollPx();
        if (scrollPos > max) scrollPos = max;
    }

    /* ---------- v1.42：列表触摸拖动滚动辅助 ---------- */

    private float maxScrollPx() {
        int vis = visibleRows();
        return Math.max(0f, (entries.size() - vis) * rowH);
    }

    /** 把列表滚动到绝对偏移 y（px）：同步更新 topIndex，供键盘/重绘使用。 */
    private void applyScrollPx(float y) {
        float max = maxScrollPx();
        if (y < 0f) y = 0f; else if (y > max) y = max;
        scrollPos = y;
        int n = entries.size();
        topIndex = n <= 0 ? 0 : Math.max(0, Math.min(n - 1, (int) (scrollPos / rowH)));
    }

    private void resetScroll() {
        if (scroller != null) scroller.forceFinished(true);
        removeCallbacks(flingTick);
        scrollPos = 0f;
        topIndex = 0;
    }

    /** v1.42：触摸滚动停下后，若原选中行已滚出可视区，把选中项移到最近的可视行，保证高亮与右侧信息始终对应当前屏幕。 */
    private void settleSelection() {
        if (entries.isEmpty()) return;
        int h = getHeight();
        if (h <= 0) return;
        float max = maxScrollPx();
        if (scrollPos > max) scrollPos = max;
        float vpH = h - topH - botH;
        int first = Math.max(0, Math.min(entries.size() - 1, (int) ((scrollPos + rowH * 0.5f) / rowH)));
        int last = Math.max(first, Math.min(entries.size() - 1, (int) ((scrollPos + vpH - rowH * 0.5f) / rowH)));
        int ns = selected;
        if (ns < first) ns = first;
        else if (ns > last) ns = last;
        if (ns != selected) {
            selected = ns;
            notifySel();
        }
        // 滚动停下后吸附到最近的行边界，避免顶部/底部半行悬着（用短动画，不突兀）
        int nearest = Math.round(scrollPos / rowH);
        float target = Math.max(0f, Math.min(max, nearest * rowH));
        if (Math.abs(scrollPos - target) > 0.5f) {
            scroller.startScroll(0, Math.round(scrollPos), 0, Math.round(target - scrollPos), 150);
            postOnAnimation(flingTick);
        } else {
            applyScrollPx(target);
        }
        invalidate();
    }

    private void notifySel() { if (listener != null) listener.onSelect(selectedFile()); }
    private void notifyDir() { if (listener != null) listener.onDirChanged(dir); }

    File selectedFile() {
        return (selected >= 0 && selected < entries.size()) ? entries.get(selected) : null;
    }

    List<File> markedFiles() {
        List<File> out = new ArrayList<>();
        if (!marked.isEmpty()) {
            for (File f : entries) if (marked.contains(f.getAbsolutePath())) out.add(f);
        } else {
            File f = selectedFile();
            if (f != null) out.add(f);
        }
        return out;
    }

    /** ↑↓ 移动：v1.9 起到头 / 到尾自动回绕（最后一项再按下 = 第一项，第一项再按上 = 最后一项）。 */
    void move(int delta) {
        int n = entries.size();
        if (n == 0 || delta == 0) return;
        int ns = ((selected + delta) % n + n) % n;
        if (ns == selected) return;
        selected = ns;
        clampScroll();
        notifySel();
        invalidate();
    }

    void jumpTop() { selected = 0; resetScroll(); notifySel(); invalidate(); }

    void jumpBottom() {
        if (entries.isEmpty()) return;
        selected = entries.size() - 1;
        clampScroll();
        notifySel();
        invalidate();
    }

    /** v1.47：按绝对路径选中并滚动到可见（新建文件 / 批量操作后用）。返回是否找到。 */
    boolean selectPath(String abs) {
        if (abs == null) return false;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).getAbsolutePath().equals(abs)) {
                selected = i;
                clampScroll();
                notifySel();
                invalidate();
                return true;
            }
        }
        return false;
    }

    /** ←/→ 在快捷跳转收藏之间切换（null 收藏时提示）。 */
    void jumpFavorite(int delta) {
        List<Object[]> qs = quickJumps();
        if (qs.isEmpty()) {
            setStatus(L.t("还没有收藏目录：点底栏「＋ 收藏」或 R2 设置 → 收藏当前目录"));
            return;
        }
        int cur = -1;
        if (dir != null) {
            for (int i = 0; i < qs.size(); i++) {
                File f = (File) qs.get(i)[1];
                if (f.getAbsolutePath().equals(dir.getAbsolutePath())) { cur = i; break; }
            }
        }
        int n = qs.size();
        int ni = cur < 0 ? (delta > 0 ? 0 : n - 1) : (cur + delta + n) % n;
        File target = (File) qs.get(ni)[1];
        String nm = (String) qs.get(ni)[0];
        setDir(target);
        setStatus(L.t("▸ 快捷跳转：") + nm);
        invalidate();
    }

    void enter() {
        File f = selectedFile();
        if (f != null && f.isDirectory()) {
            preSearchDir = null;
            setDir(f);
        }
    }

    private boolean isRoot(File f) {
        for (File r : FileOps.roots()) {
            if (r.getAbsolutePath().equals(f.getAbsolutePath())) return true;
        }
        return false;
    }

    void back() {
        if (mode == MODE_SEARCH) { exitSearch(); return; }
        if (dir == null) return;
        if (isRoot(dir)) { setStatus(L.t("已在根目录")); return; }
        File par = dir.getParentFile();
        if (par != null) setDir(par);
    }

    void toggleMark() {
        File f = selectedFile();
        if (f == null) return;
        String k = f.getAbsolutePath();
        if (marked.contains(k)) marked.remove(k); else marked.add(k);
        invalidate();
    }

    void selectAll() {
        for (File f : entries) marked.add(f.getAbsolutePath());
        invalidate();
    }

    void invertMark() {
        for (File f : entries) {
            String k = f.getAbsolutePath();
            if (marked.contains(k)) marked.remove(k); else marked.add(k);
        }
        invalidate();
    }

    void clearMarks() {
        marked.clear();
        invalidate();
    }

    /** v1.47：按当前排序方式 + 方向生成比较器；文件夹始终在前，只反转同组内顺序。 */
    private void applySort() {
        final Comparator<File> base = sortIdx == 0 ? FileOps.SORT_NAME
                : (sortIdx == 1 ? FileOps.SORT_SIZE : FileOps.SORT_TIME);
        final boolean desc = sortDesc;
        sort = new Comparator<File>() {
            public int compare(File a, File b) {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                int c = base.compare(a, b);
                return desc ? -c : c;
            }
        };
    }

    private void saveSort() {
        try {
            if (prefs == null) prefs = getContext().getApplicationContext()
                    .getSharedPreferences("dualfile", Context.MODE_PRIVATE);
            prefs.edit().putInt("sort_idx", sortIdx).putBoolean("sort_desc", sortDesc).apply();
        } catch (Throwable ignored) {
        }
    }

    void cycleSort() {
        sortIdx = (sortIdx + 1) % 3;
        applySort();
        saveSort();
        reloadKeep();
    }

    /** v1.47：升序 / 降序切换（同一排序方式下反转）。 */
    void toggleSortDir() {
        sortDesc = !sortDesc;
        applySort();
        saveSort();
        reloadKeep();
    }

    String sortName() {
        return (sortIdx == 0 ? L.t("名称") : (sortIdx == 1 ? L.t("大小") : L.t("时间"))) + (sortDesc ? " ↓" : " ↑");
    }

    String sortDirName() {
        return sortDesc ? L.t("降序 ↓") : L.t("升序 ↑");
    }

    void toggleHidden() {
        showHidden = !showHidden;
        reloadKeep();
    }

    void setMode(int m, String label) {
        mode = m;
        targetLabel = label == null ? "" : label;
        if (m == MODE_TARGET) deleteArmed = false;
        panelFocus = false;
        panelIdx = 0;
        invalidate();
    }

    /** TARGET 模式确认按钮的文案：按 targetLabel 的「移动 / 复制」前缀动态给出。 */
    private String confirmWord() {
        return targetLabel.startsWith(L.t("移动")) ? L.t("确认移动") : L.t("确认复制");
    }

    void setStatus(String s) {
        status = s;
        invalidate();
    }

    void setDeleteArmed(boolean a) {
        deleteArmed = a;
        invalidate();
    }

    /* ---------- 焦点：左侧列表 ↔ 右侧操作按钮 ---------- */

    /** 选中项变化时重算「能否编辑文本 / 能否外部打开」（按路径缓存，避免每帧做 IO）。 */
    private void refreshPanelAvail() {
        File f = selectedFile();
        if (f == null) { panelAvailPath = null; editAvail = false; openAvail = false; return; }
        String path = f.getAbsolutePath();
        if (!path.equals(panelAvailPath)) {
            panelAvailPath = path;
            editAvail = Ui.isEditableText(f);
            openAvail = Ui.canOpenExternal(f);
        }
    }

    /** 当前选中项是可编辑文本时，右侧按钮区第一行多出一个整行「编辑文本」按钮。 */
    private boolean panelHasEdit() {
        if (mode != MODE_NORMAL) return false;
        refreshPanelAvail();
        return editAvail;
    }

    /** 当前选中项可外部打开（视频/音频/图片/PDF/APK/ZIP）时，右侧按钮区多出一个整行「播放 / 打开」按钮。 */
    private boolean panelHasOpen() {
        if (mode != MODE_NORMAL) return false;
        refreshPanelAvail();
        return openAvail;
    }

    /** 右侧面板顶部整行按钮的数量（「播放/打开」在前，「编辑文本」在后）。 */
    private int panelFullCount() {
        return (panelHasOpen() ? 1 : 0) + (panelHasEdit() ? 1 : 0);
    }

    private String panelFullIdAt(int i) {
        if (panelHasOpen()) {
            if (i == 0) return "open";
            i--;
        }
        if (panelHasEdit() && i == 0) return "edit";
        return null;
    }

    int panelCount() {
        if (mode == MODE_TARGET) return 2;
        if (mode == MODE_SEARCH) return 1;
        return panelFullCount() + panelBtns.length;
    }

    /** 面板第 i 个按钮对应的动作 id（随删除确认态 / 是否有整行按钮变化）。 */
    String panelIdAt(int i) {
        if (mode == MODE_TARGET) return i == 0 ? "confirm_target" : (i == 1 ? "cancel_target" : null);
        if (mode == MODE_SEARCH) return i == 0 ? "exit_search" : null;
        int full = panelFullCount();
        if (i < full) return panelFullIdAt(i);
        int k = i - full;
        if (k < 0 || k >= panelBtns.length) return null;
        String id = panelBtns[k];
        return "delete".equals(id) ? (deleteArmed ? "delete_confirm" : "delete") : id;
    }

    int panelIndexOf(String id) {
        int n = panelCount();
        for (int i = 0; i < n; i++) if (id.equals(panelIdAt(i))) return i;
        return -1;
    }

    /** → 进入右侧按钮区（停在当前 / 第一个按钮；文本文件时第一项就是「编辑文本」）。 */
    void focusPanel() {
        panelFocus = true;
        panelIdx = Math.max(0, Math.min(panelIdx, panelCount() - 1));
        invalidate();
    }

    /** ← / B 回到左侧列表（下次 → 重新从第一个按钮开始，落点固定可预期）。 */
    void focusList() {
        if (!panelFocus) return;
        panelFocus = false;
        panelIdx = 0;
        invalidate();
    }

    void panelMove(int delta) {
        if (!panelFocus) return;
        int n = panelCount();
        panelIdx = Math.max(0, Math.min(n - 1, panelIdx + delta));
        invalidate();
    }

    /** 面板内上下：普通模式按两列网格（顶部可有一到两个整行按钮）在同列里上下；单列模式逐项。 */
    void panelVertical(int dir) {
        if (!panelFocus) return;
        int n = panelCount();
        if (panelIdx >= n) panelIdx = n - 1;
        if (mode == MODE_NORMAL) {
            int full = panelFullCount();
            if (panelIdx < full) {                       // 焦点在整行按钮上
                if (dir > 0) panelIdx = (panelIdx + 1 < full) ? panelIdx + 1 : Math.min(full, n - 1);
                else if (panelIdx > 0) panelIdx = panelIdx - 1;
                invalidate();
                return;
            }
            int k = panelIdx - full;
            int nk = k + dir * 2;
            if (nk >= panelBtns.length) { invalidate(); return; }
            if (nk < 0) {
                if (full > 0 && k < 2) panelIdx = full - 1;   // 复制 / 移动 再向上 = 整行按钮（播放 / 编辑）
                invalidate();
                return;
            }
            panelIdx = full + nk;
        } else {
            panelIdx = Math.max(0, Math.min(n - 1, panelIdx + dir));
        }
        invalidate();
    }

    /** 面板内左右：普通模式在左右列间移动；整行按钮 → 右到「复制」、左回列表；最左列再按左 = 回列表。 */
    void panelHorizontal(int dir) {
        if (!panelFocus) return;
        if (mode != MODE_NORMAL) {
            if (dir < 0) focusList();
            return;
        }
        int n = panelCount();
        if (panelIdx >= n) panelIdx = n - 1;
        int full = panelFullCount();
        if (panelIdx < full) {
            if (dir > 0 && n > full) panelIdx = full; else focusList();
            invalidate();
            return;
        }
        int k = panelIdx - full;
        int col = k % 2;
        if (dir > 0) {
            if (col == 0 && panelIdx + 1 < n) panelIdx = panelIdx + 1;
        } else {
            if (col == 1) panelIdx = panelIdx - 1;
            else if (full > 0 && k < 2) panelIdx = full - 1;
            else focusList();
        }
        invalidate();
    }

    /** 面板焦点下按 A：返回当前按钮的动作 id。 */
    String panelConfirm() {
        if (!panelFocus) return null;
        if (panelIdx < 0 || panelIdx >= panelCount()) return null;
        return panelIdAt(panelIdx);
    }

    /** v1.26：右栏「退出」两步确认——第一次按进入确认态返回 false；3.6 秒内再按一次返回 true。 */
    boolean armQuitOrConfirm() {
        long now = System.currentTimeMillis();
        if (panelQuitArmed && now - panelQuitArmedAt <= QUIT_ARM_MS) {
            panelQuitArmed = false;
            invalidate();
            return true;
        }
        panelQuitArmed = true;
        panelQuitArmedAt = now;
        invalidate();
        return false;
    }

    /** 右栏「网页共享」按钮文字：关 / 开 / 上传百分比 / 已暂停百分比。 */
    private String webShareLabel() {
        if (!WebShare.running()) return L.t("网页共享:关");
        WebServer.Hud h = WebShare.hud();
        if (h != null && ("run".equals(h.state) || "paused".equals(h.state))) {
            String pct = (h.pct >= 100f) ? "100%" : (Math.round(h.pct) + "%");
            return ("paused".equals(h.state) ? L.t("已暂停 ") : L.t("上传 ")) + pct;
        }
        return L.t("网页共享:开");
    }

    /** 进入「确认删除」时，把焦点落到右侧的确认删除按钮上（这样直接按 A 就是确认）。 */
    void focusDeleteConfirm() {
        if (mode != MODE_NORMAL) return;
        panelFocus = true;
        int idx = panelIndexOf("delete_confirm");
        panelIdx = Math.max(0, idx);
        invalidate();
    }

    /* ---------- 搜索 / 大文件 ---------- */

    void startSearch(final String q) {
        if (q == null || q.trim().isEmpty()) return;
        if (mode != MODE_SEARCH) preSearchDir = dir;
        mode = MODE_SEARCH;
        searchQuery = q;
        searchTitle = L.t("搜索: ") + q;
        searchScope = (preSearchDir != null ? preSearchDir : dir).getAbsolutePath();
        searchNote = "";
        searching = true;
        deleteArmed = false;
        panelFocus = false;
        panelIdx = 0;
        entries.clear();
        selected = 0;
        resetScroll();
        if (listener != null) listener.onSearchUpdate(searchTitle, 0, false, "");
        notifyDir();
        invalidate();
        final File root = preSearchDir != null ? preSearchDir : dir;
        final boolean hid = showHidden;
        new Thread(new Runnable() {
            public void run() {
                final int[] flags = new int[1];
                final List<File> res = FileOps.search(root, q, hid, 300, flags);
                final String note = flags[0] == 1 ? L.t("结果可能不全：已达 300 项上限或遍历上限") : "";
                ui.post(new Runnable() {
                    public void run() {
                        if (mode != MODE_SEARCH || !q.equals(searchQuery)) return;
                        searching = false;
                        entries.clear();
                        entries.addAll(res);
                        selected = 0;
                        resetScroll();
                        searchNote = note;
                        status = res.isEmpty() ? L.t("没有找到匹配项")
                                : (L.t("找到 ") + res.size() + L.t(" 项") + (note.isEmpty() ? "" : L.t(" · 结果可能不全")));
                        notifySel();
                        if (listener != null) listener.onSearchUpdate(searchTitle, res.size(), true, note);
                        invalidate();
                    }
                });
            }
        }, "fm-search").start();
    }

    void setLargeScope(int scope) {
        largeScope = Math.max(0, Math.min(2, scope));
    }

    int largeScope() { return largeScope; }

    String largeScopeName() {
        return largeScope == 1 ? L.t("TF卡") : (largeScope == 2 ? L.t("全部存储") : L.t("内部存储"));
    }

    void startLargeFiles() {
        if (mode != MODE_SEARCH) preSearchDir = dir;
        mode = MODE_SEARCH;
        searchQuery = "__large__";
        final String scopeName = largeScopeName();
        searchTitle = L.t("大文件 (>50MB) · ") + scopeName;
        final List<File> scanRoots = new ArrayList<>();
        List<File> allRoots = FileOps.roots();
        if (largeScope == 1) {
            if (allRoots.size() > 1) scanRoots.add(allRoots.get(1));
            else scanRoots.add(allRoots.get(0));
        } else if (largeScope == 2) {
            scanRoots.addAll(allRoots);
        } else {
            scanRoots.add(allRoots.get(0));
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < scanRoots.size(); i++) {
            if (i > 0) sb.append(" + ");
            sb.append(FileOps.volLabel(allRoots, scanRoots.get(i)));
        }
        searchScope = sb.toString();
        searchNote = "";
        searching = true;
        deleteArmed = false;
        panelFocus = false;
        panelIdx = 0;
        entries.clear();
        selected = 0;
        resetScroll();
        if (listener != null) listener.onSearchUpdate(searchTitle, 0, false, L.t("扫描 ") + scopeName + L.t("：内部存储 + TF卡 全部目录，最多列 100 个、限时 8 秒"));
        notifyDir();
        invalidate();
        new Thread(new Runnable() {
            public void run() {
                final int[] flags = new int[2];
                final List<File> res = FileOps.findLarge(scanRoots, 50L * 1024 * 1024, 100, 8000, flags);
                final String note;
                if (flags[0] == 1) note = L.t("仅列出最大的 100 个，结果可能不全");
                else if (flags[1] == 1) note = L.t("扫描超时（8 秒）提前结束，结果可能不全");
                else note = "";
                ui.post(new Runnable() {
                    public void run() {
                        if (mode != MODE_SEARCH || !"__large__".equals(searchQuery)) return;
                        searching = false;
                        entries.clear();
                        entries.addAll(res);
                        selected = 0;
                        resetScroll();
                        searchNote = note;
                        String detail = L.t("扫描范围：") + scopeName + L.t(" · 最多 100 个 · 限时 8 秒");
                        status = res.isEmpty() ? L.t("没有找到大于 50MB 的文件（") + scopeName + "）"
                                : (L.t("找到 ") + res.size() + L.t(" 个 >50MB 文件") + (note.isEmpty() ? "" : " · " + note));
                        notifySel();
                        if (listener != null) listener.onSearchUpdate(searchTitle, res.size(), true,
                                note.isEmpty() ? detail : (detail + L.t("；") + note));
                        invalidate();
                    }
                });
            }
        }, "fm-large").start();
    }

    void exitSearch() {
        mode = MODE_NORMAL;
        searchQuery = null;
        searchTitle = null;
        searching = false;
        deleteArmed = false;
        panelFocus = false;
        panelIdx = 0;
        status = null;
        if (preSearchDir != null) dir = preSearchDir;
        preSearchDir = null;
        reload();
    }

    /* ================= 绘制 ================= */

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (listW == 0) computeDims(w, h);
        c.drawColor(Ui.BG);
        hits.clear();
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.F);

        // ---- 顶栏（v1.46：与上屏统一——同高 52dp 单行、无标题无默认徽章，左面包屑、右同一套容量胶囊）----
        p.setColor(Ui.BAR);
        c.drawRect(0, 0, w, topH, p);
        float cy = topH / 2f;

        // 状态徽章（仅 选择目标 / 搜索 / 已标记 N 时出现在最右，样式与上屏模式标签一致：26dp 高填色圆角 + 白字）
        String badge = null;
        int badgeColor = 0;
        if (mode == MODE_TARGET) {
            badge = targetLabel.isEmpty() ? L.t("选择目标") : targetLabel;
            badgeColor = Ui.MARK;
        } else if (mode == MODE_SEARCH) {
            badge = searching ? L.t("搜索中…") : L.t("搜索");
            badgeColor = Ui.ACCENT;
        } else if (!marked.isEmpty()) {
            badge = L.t("已标记 ") + marked.size();
            badgeColor = Ui.MARK;
        }
        float badgeLeft = w - 16 * d;
        if (badge != null) {
            p.setTypeface(Ui.FB);
            p.setTextSize(12 * d);
            p.setTextAlign(Paint.Align.LEFT);
            float tw = p.measureText(badge) + 24 * d;
            float th = 26 * d;
            float tr = w - 16 * d, tl = tr - tw, ty = cy - th / 2f;
            p.setColor(badgeColor);
            Ui.rr(c, new RectF(tl, ty, tr, ty + th), th / 2, th / 2, p);
            p.setColor(Ui.ON_ACCENT);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(badge, (tl + tr) / 2f, cy + 4.3f * d, p);
            badgeLeft = tl;
        }

        // 容量胶囊：与上屏共用 VolStrip（带框、全称“内部存储”/“TF卡”、当前卷白底蓝框高亮）
        // v1.52：下屏胶囊可点——点「内部存储」/「TF卡」直接切到该存储根目录
        float pillsRight = badge != null ? badgeLeft - 10 * d : w - 16 * d;
        List<FileOps.Vol> vols = FileOps.volumes();
        int curVol = FileOps.volIndex(vols, dir);
        List<float[]> pillRects = new ArrayList<>();
        float vLeft = VolStrip.draw(c, p, d, pillsRight, 16 * d, cy, vols, curVol, pillRects);
        for (int i = 0; i < pillRects.size() && i < vols.size(); i++) {
            float[] pr = pillRects.get(i);
            hits.add(new Hit(pr[0], pr[1], pr[2], pr[3], "vol:" + vols.get(i).root.getAbsolutePath()));
        }

        // 左：位置面包屑（与上屏同一个 FileOps.crumb 格式；搜索时显示搜索范围）
        p.setTypeface(Ui.F);
        p.setTextSize(12 * d);
        p.setColor(0xFF6B7686);
        p.setTextAlign(Paint.Align.LEFT);
        String locLine;
        if (mode == MODE_SEARCH) {
            locLine = (searchTitle == null ? L.t("搜索") : searchTitle)
                    + L.t(" · 范围 ") + (searchScope == null ? "-" : searchScope)
                    + L.t(" · 结果 ") + entries.size() + L.t(" 项");
        } else {
            locLine = FileOps.crumb(dir, entries.size());
        }
        float rightBound = Math.min(vLeft, badgeLeft) - 14 * d;
        float maxW = rightBound - 16 * d;
        if (maxW > 40 * d) c.drawText(Ui.fit(p, locLine, maxW), 16 * d, cy + 4.5f * d, p);
        p.setColor(Ui.INK);
        c.drawRect(0, topH - 4, w, topH, p);

        drawList(c, w, h);
        drawPanel(c, w, h);
        drawBottom(c, w, h);
        if (vols.size() < 2) {
            long now = android.os.SystemClock.uptimeMillis();
            if (volRetryUntil == 0) volRetryUntil = now + 9000;
            if (now < volRetryUntil) postInvalidateDelayed(700);
        } else {
            volRetryUntil = 0;
        }
    }

    private void drawList(Canvas c, int w, int h) {
        float viewTop = topH, viewBot = h - botH;
        if (scrollPos > maxScrollPx()) scrollPos = maxScrollPx();
        int first = entries.isEmpty() ? 0
                : Math.max(0, Math.min(entries.size() - 1, (int) (scrollPos / rowH)));
        c.save();
        c.clipRect(0, viewTop, listW, viewBot);
        for (int idx = first; idx < entries.size(); idx++) {
            float y = viewTop + idx * rowH - scrollPos;
            if (y >= viewBot) break;
            if (y + rowH <= viewTop) continue;
            File f = entries.get(idx);
            p.setStyle(Paint.Style.FILL);
            if (idx % 2 == 0) {
                p.setColor(Ui.CARD_DIM);
                c.drawRect(0, y, listW, y + rowH, p);
            }
            if (idx == selected) {
                // v1.34：选中不改底色，只沿行内侧套同款亮黄框；焦点在右栏时只留细灰线，不抢焦点
                if (panelFocus || dimFocus) {
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(2.5f * d);
                    p.setColor(0xFFB4BFCC);
                    c.drawRect(1.5f * d, y + 2 * d, listW - 1.5f * d, y + rowH - 2 * d, p);
                    p.setStyle(Paint.Style.FILL);
                } else {
                    Ui.focusInside(c, p, 1.5f * d, y + 2 * d, listW - 1.5f * d, y + rowH - 2 * d, d);
                }
            }
            if (marked.contains(f.getAbsolutePath())) {
                p.setColor(Ui.MARK);
                c.drawRect(6 * d, y, 11 * d, y + rowH, p);
                p.setColor(0xFFFFF1DE);
                c.drawRect(11 * d, y, listW, y + rowH, p);
            }

            boolean isDir = f.isDirectory();
            String ext = Ui.ext(f.getName());
            float tagX = 16 * d, tagW = 40 * d, tagH = 20 * d, tagY = y + (rowH - tagH) / 2f;
            p.setColor(isDir ? Ui.ACCENT : Ui.extColor(ext));
            Ui.rr(c, new RectF(tagX, tagY, tagX + tagW, tagY + tagH), 5 * d, 5 * d, p);
            p.setColor(Ui.ON_ACCENT);
            p.setTypeface(Ui.FB);
            p.setTextSize(9.5f * d);
            p.setTextAlign(Paint.Align.CENTER);
            String tagTxt = isDir ? L.t("目录") : (ext.isEmpty() ? L.t("文件") : ext.toUpperCase(Locale.ROOT));
            if (tagTxt.length() > 4) tagTxt = tagTxt.substring(0, 4);
            c.drawText(tagTxt, tagX + tagW / 2f, tagY + tagH * 0.72f, p);
            p.setTextAlign(Paint.Align.LEFT);

            float nameX = tagX + tagW + 10 * d;
            String sizeTxt = isDir ? "" : FileOps.sizeText(f);
            String dispName = f.getName();
            if (mode == MODE_SEARCH && dir != null) {
                String base = dir.getAbsolutePath();
                String ap = f.getAbsolutePath();
                if (ap.startsWith(base + "/")) dispName = ap.substring(base.length() + 1);
                else if (searchScope != null && ap.startsWith(searchScope + "/")) dispName = ap.substring(searchScope.length() + 1);
            }
            p.setTextSize(14.5f * d);
            p.setTypeface(isDir ? Ui.FB : Ui.F);
            float sizeW = sizeTxt.isEmpty() ? 0 : p.measureText(sizeTxt);
            p.setColor(isDir ? Ui.ACCENT : Ui.TXT);
            c.drawText(Ui.fit(p, dispName, listW - nameX - sizeW - 26 * d), nameX, y + rowH * 0.64f, p);
            if (!sizeTxt.isEmpty()) {
                p.setTextAlign(Paint.Align.RIGHT);
                p.setTypeface(Ui.F);
                p.setTextSize(11.5f * d);
                p.setColor(Ui.TXT_SUB);
                c.drawText(sizeTxt, listW - 12 * d, y + rowH * 0.64f, p);
                p.setTextAlign(Paint.Align.LEFT);
            }
            p.setColor(Ui.DIVIDER);
            c.drawRect(0, y + rowH - 2, listW, y + rowH - 1, p);
        }
        if (entries.isEmpty()) {
            p.setColor(Ui.TXT_SUB);
            p.setTextSize(14 * d);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(searching ? L.t("正在搜索…") : L.t("（空目录）"), listW / 2f, topH + 70 * d, p);
            p.setTextAlign(Paint.Align.LEFT);
        }
        c.restore();
        // v1.42：可滚动时在列表右缘画细滚动条（轨道 + 滑块）
        float maxS = maxScrollPx();
        if (maxS > 0.5f) {
            float vpH = viewBot - viewTop;
            float contentH = entries.size() * rowH;
            float thumbH = Math.max(26 * d, vpH * vpH / Math.max(1f, contentH));
            if (thumbH > vpH - 8 * d) thumbH = Math.max(8 * d, vpH - 8 * d);
            float ty = viewTop + 4 * d + (vpH - 8 * d - thumbH) * Math.min(1f, Math.max(0f, scrollPos / maxS));
            float sx = listW - 7.5f * d, sw = 3.4f * d;
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x2E808A96);
            c.drawRect(sx, viewTop + 4 * d, sx + sw, viewBot - 4 * d, p);
            p.setColor(0xA6596470);
            c.drawRect(sx, ty, sx + sw, ty + thumbH, p);
        }
        p.setColor(Ui.DIVIDER);
        c.drawRect(listW, topH, listW + 1, h - botH, p);
    }

    private void drawPanel(Canvas c, int w, int h) {
        float px = listW + 12 * d;
        float pw = w - px - 12 * d;
        if (pw <= 0) return;
        float y = topH + 10 * d;
        File sel = selectedFile();

        // ---- 选中信息卡 ----
        float cardH = 54 * d;
        p.setColor(Ui.CARD_DIM);
        Ui.rr(c, new RectF(px, y, px + pw, y + cardH), 10 * d, 10 * d, p);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.FB);
        p.setTextSize(14 * d);
        p.setColor(Ui.TXT);
        String l1, l2;
        if (mode == MODE_TARGET) {
            l1 = L.t("选择目标目录");
            l2 = (targetLabel.isEmpty() ? L.t("搬运") : targetLabel) + L.t(" · A进 X确认 B取消");
        } else if (mode == MODE_SEARCH) {
            l1 = searchTitle == null ? L.t("搜索") : searchTitle;
            l2 = searching ? L.t("搜索中…") : (L.t("结果 ") + entries.size() + L.t(" 项"));
        } else if (infoOverride != null) {
            // v1.61：焦点在上屏对侧匣时，信息卡显示上屏选中项
            l1 = infoOverride.getName();
            l2 = L.t("上屏 · ") + (infoOverride.isDirectory() ? L.t("文件夹") : FileOps.sizeText(infoOverride))
                    + " · " + FileOps.timeText(infoOverride.lastModified());
        } else if (!marked.isEmpty()) {
            l1 = L.t("已标记 ") + marked.size() + L.t(" 项");
            long ms = 0;
            for (File f : entries) if (marked.contains(f.getAbsolutePath()) && !f.isDirectory()) ms += f.length();
            l2 = L.t("约 ") + FileOps.sizeText(ms) + L.t(" · 可复制/移动/删除");
        } else if (sel != null) {
            l1 = sel.getName();
            l2 = (sel.isDirectory() ? L.t("文件夹") : FileOps.sizeText(sel)) + " · " + FileOps.timeText(sel.lastModified());
        } else {
            l1 = L.t("（空）");
            l2 = "";
        }
        c.drawText(Ui.fit(p, l1, pw - 20 * d), px + 10 * d, y + 23 * d, p);
        p.setTypeface(Ui.F);
        p.setTextSize(11.5f * d);
        p.setColor(Ui.TXT_SUB);
        c.drawText(Ui.fit(p, l2, pw - 20 * d), px + 10 * d, y + 43 * d, p);
        y += cardH + 10 * d;

        float gap = 8 * d;
        if (mode == MODE_TARGET) {
            drawButton(c, px, y, pw, 46 * d, confirmWord(), Ui.BTN_PRIMARY, Ui.ON_ACCENT, true, "confirm_target", "X", 0);
            y += 46 * d + gap;
            drawButton(c, px, y, pw, 38 * d, L.t("取消"), Ui.BTN, Ui.TXT, false, "cancel_target", "B", 1);
        } else if (mode == MODE_SEARCH) {
            drawButton(c, px, y, pw, 42 * d, L.t("退出搜索"), Ui.BTN, Ui.TXT, false, "exit_search", "B", 0);
        } else {
            float bw = (pw - gap) / 2f;
            float bh = 42 * d, ch = 30 * d, cgap = 6 * d;
            String openLabel = panelHasOpen() ? Ui.openActionLabel(sel) : null;
            boolean hasOpen = openLabel != null;
            boolean hasEdit = panelHasEdit();
            int full = (hasOpen ? 1 : 0) + (hasEdit ? 1 : 0);
            // v1.66：按自定义顺序两列网格排布（隐藏项跳过）；行高取本行较高者
            int visN = panelBtns.length;
            int rows = (visN + 1) / 2;
            float availH = h - botH - y - 6 * d;
            float need = full * (bh + gap) + (full > 0 && rows > 0 ? gap : 0);
            for (int r = 0; r < rows; r++) {
                float rh = 0;
                for (int j = 0; j < 2; j++) {
                    int k = r * 2 + j;
                    if (k < visN) rh = Math.max(rh, isBigBtn(panelBtns[k]) ? bh : ch);
                }
                need += rh;
                if (r < rows - 1) need += cgap;
            }
            if (need > availH && need > 0) {
                float k = Math.max(0.72f, availH / need);
                gap *= k; bh *= k; ch *= k; cgap *= k;
            }
            int off = 0;
            if (hasOpen) {
                drawButton(c, px, y, pw, bh, openLabel, 0xFF6A1B9A, Ui.ON_ACCENT, true, "open", "", off);
                y += bh + gap;
                off++;
            }
            if (hasEdit) {
                drawButton(c, px, y, pw, bh, L.t("▸  编辑文本"), Ui.MARK, Ui.ON_ACCENT, true, "edit", "", off);
                y += bh + gap;
                off++;
            }
            for (int r = 0; r < rows; r++) {
                float rh = 0;
                for (int j = 0; j < 2; j++) {
                    int k = r * 2 + j;
                    if (k < visN) rh = Math.max(rh, isBigBtn(panelBtns[k]) ? bh : ch);
                }
                for (int j = 0; j < 2; j++) {
                    int k = r * 2 + j;
                    if (k >= visN) break;
                    String id = panelBtns[k];
                    float hh = isBigBtn(id) ? bh : ch;
                    float bx = px + j * (bw + gap);
                    float by = y + (rh - hh) / 2f;
                    drawPanelItem(c, bx, by, bw, hh, id, off + k);
                }
                y += rh + (r < rows - 1 ? cgap : 0);
            }
        }

        // 动态重绘：退出确认到点自动复位 / 网页共享上传中把进度写进按钮
        long nowQ = System.currentTimeMillis();
        if (panelQuitArmed && nowQ - panelQuitArmedAt > QUIT_ARM_MS) panelQuitArmed = false;
        if (panelQuitArmed) postInvalidateDelayed(Math.max(80L, QUIT_ARM_MS - (nowQ - panelQuitArmedAt) + 60));
        // 服务开着就保持轮询：传输一开始按钮就能马上切到「上传 xx%」（只传完一次后空闲也继续 600ms 刷，开销很小）
        if (WebShare.running()) postInvalidateDelayed(600);
    }

    private boolean isBigBtn(String id) {
        return "copy".equals(id) || "move".equals(id) || "delete".equals(id) || "rename".equals(id);
    }

    /** v1.66：按按钮 id 绘制右栏单项（颜色 / 文案 / 快捷键 / 动作 id 与原固定布局一致）。 */
    private void drawPanelItem(Canvas c, float x, float y, float bw, float bh, String id, int idx) {
        if ("copy".equals(id)) {
            drawButton(c, x, y, bw, bh, L.t("复制"), Ui.BTN_PRIMARY, Ui.ON_ACCENT, true, "copy", "L3", idx);
        } else if ("move".equals(id)) {
            drawButton(c, x, y, bw, bh, L.t("移动"), 0xFF0E4DA4, Ui.ON_ACCENT, true, "move", "R3", idx);
        } else if ("delete".equals(id)) {
            if (deleteArmed) {
                drawButton(c, x, y, bw, bh, L.t("确认删除"), Ui.BTN_DANGER, Ui.ON_ACCENT, true, "delete_confirm", "A", idx);
            } else {
                drawButton(c, x, y, bw, bh, L.t("删除"), Ui.SOFT_RED, Ui.BTN_DANGER, true, "delete", "", idx);
            }
        } else if ("rename".equals(id)) {
            drawButton(c, x, y, bw, bh, L.t("重命名"), Ui.BTN, Ui.TXT, true, "rename", "", idx);
        } else if ("mkdir".equals(id)) {
            drawButton(c, x, y, bw, bh, L.t("新建"), Ui.BTN_SOFT, Ui.TXT, false, "mkdir", "", idx);
        } else if ("search".equals(id)) {
            drawButton(c, x, y, bw, bh, L.t("搜索"), Ui.BTN_SOFT, Ui.TXT, false, "search", "", idx);
        } else if ("sort".equals(id)) {
            drawButton(c, x, y, bw, bh, L.t("排序:") + sortName(), Ui.BTN_SOFT, Ui.TXT, false, "sort", "", idx);
        } else if ("hidden".equals(id)) {
            drawButton(c, x, y, bw, bh, showHidden ? L.t("隐藏:开") : L.t("隐藏:关"),
                    showHidden ? Ui.CARD_SEL : Ui.BTN_SOFT,
                    showHidden ? Ui.ACCENT : Ui.TXT, false, "hidden", "", idx);
        } else if ("refresh".equals(id)) {
            drawButton(c, x, y, bw, bh, L.t("刷新目录"), Ui.BTN_SOFT, Ui.TXT, false, "refresh", "", idx);
        } else if ("webshare_toggle".equals(id)) {
            boolean webOn = WebShare.running();
            drawButton(c, x, y, bw, bh, webShareLabel(),
                    webOn ? Ui.CARD_SEL : Ui.BTN_SOFT, webOn ? Ui.ACCENT : Ui.TXT, false, "webshare_toggle", "", idx);
        } else if ("zip".equals(id)) {
            drawButton(c, x, y, bw, bh, L.t("压缩为 ZIP"), Ui.BTN_SOFT, Ui.TXT, false, "zip", "", idx);
        } else if ("quit".equals(id)) {
            drawButton(c, x, y, bw, bh, panelQuitArmed ? L.t("确认退出") : L.t("退出"),
                    panelQuitArmed ? Ui.BTN_DANGER : Ui.BTN_SOFT,
                    panelQuitArmed ? Ui.ON_ACCENT : Ui.TXT_SUB, false, "quit", "", idx);
        }
    }

    private void drawButton(Canvas c, float x, float y, float bw, float bh, String label,
                            int bg, int fg, boolean bold, String id, String key, int idx) {
        // v1.32：焦点只改「框」不改底色——按钮本来的底色 / 文字色 / 字重完全保留；
        // 外面套一个加宽的亮黄选中框（外墨线 + 亮黄带 + 硬投影）+ 左侧 ▶ 指针。
        boolean focus = panelFocus && idx == panelIdx;
        float rad = 9 * d;
        if (focus) {
            // 绕开 Ui.rr（它会自动叠一圈墨框）：手画「墨黑外沿 + 加宽亮黄带」，黄带不被墨线吃掉
            float o = 6.2f * d;                               // 黄框总外扩
            p.setStyle(Paint.Style.FILL);
            p.setColor(Ui.INK);                               // 硬投影
            c.drawRect(x - o + 3 * d, y - o + 3 * d, x + bw + o + 3 * d, y + bh + o + 3 * d, p);
            c.drawRect(x - o, y - o, x + bw + o, y + bh + o, p);   // 外墨边
            p.setColor(0xFFFFD43B);                           // 亮黄带（内缩 3.5px 留出外墨边）
            c.drawRect(x - o + 3.5f, y - o + 3.5f, x + bw + o - 3.5f, y + bh + o - 3.5f, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(bg);
        Ui.rr(c, new RectF(x, y, x + bw, y + bh), rad, rad, p);
        p.setColor(fg);
        p.setTypeface(bold ? Ui.FB : Ui.F);
        p.setTextSize(13.5f * d);
        p.setTextAlign(Paint.Align.LEFT);
        float lw = p.measureText(label);
        float kw = 0;
        if (key != null && !key.isEmpty()) {
            p.setTextSize(10.5f * d);
            kw = p.measureText(key);
            p.setTextSize(13.5f * d);
        }
        float gap = (key == null || key.isEmpty()) ? 0 : 7 * d;
        float leftPad = focus ? 15 * d : 0;                   // 选中时给 ▶ 让位
        float start = x + leftPad + Math.max(6 * d, (bw - leftPad - (lw + gap + kw)) / 2f);
        c.drawText(Ui.fit(p, label, bw - leftPad - gap - kw - 12 * d), start, y + bh * 0.64f, p);
        if (key != null && !key.isEmpty()) {
            p.setTextSize(10.5f * d);
            p.setAlpha(190);
            c.drawText(key, Math.min(start + lw + gap, x + bw - kw - 6 * d), y + bh * 0.64f, p);
            p.setAlpha(255);
            p.setTextSize(13.5f * d);
        }
        if (focus) {                                          // 左侧 ▶ 指针（按钮自身文字色）
            float tx = x + 7.5f * d, ty = y + bh / 2f, sw = 5.2f * d, sh = 7.2f * d;
            android.graphics.Path tri = new android.graphics.Path();
            tri.moveTo(tx, ty - sh);
            tri.lineTo(tx + sw, ty);
            tri.lineTo(tx, ty + sh);
            tri.close();
            p.setStyle(Paint.Style.FILL);
            p.setColor(fg);
            c.drawPath(tri, p);
        }
        Hit ht = new Hit(x, y, x + bw, y + bh, id);
        ht.pidx = idx;
        hits.add(ht);
    }

    private void drawBottom(Canvas c, int w, int h) {
        float fy = h - botH;
        p.setColor(Ui.BAR);
        c.drawRect(0, fy, w, h, p);
        p.setColor(Ui.INK);
        c.drawRect(0, fy, w, fy + 4, p);

        // 快捷跳转（末尾固定「＋ 收藏」入口 + 「设置」按钮，占宽 96dp）
        List<Object[]> qs = quickJumps();
        float pad = 10 * d, gap = 6 * d;
        float setW = 96 * d;
        float cy = fy + 8 * d, ch = 26 * d;
        float setX = w - pad - setW;
        float addW = 70 * d;
        float addX = setX - gap - addW;
        float chipsW = Math.max(0, addX - gap - pad);
        float cw = qs.isEmpty() ? 0 : (chipsW - gap * (qs.size() - 1)) / qs.size();
        for (int i = 0; i < qs.size(); i++) {
            String label = "▸ " + (String) qs.get(i)[0];
            File target = (File) qs.get(i)[1];
            boolean cur = mode == MODE_NORMAL && dir != null
                    && dir.getAbsolutePath().equals(target.getAbsolutePath());
            float x = pad + i * (cw + gap);
            p.setColor(cur ? Ui.CARD_SEL : Ui.BTN);
            Ui.rr(c, new RectF(x, cy, x + cw, cy + ch), ch / 2, ch / 2, p);
            p.setColor(cur ? Ui.ACCENT : Ui.TXT_SUB);
            p.setTypeface(cur ? Ui.FB : Ui.F);
            p.setTextSize(11.5f * d);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(Ui.fit(p, label, cw - 14 * d), x + cw / 2f, cy + ch * 0.68f, p);
            p.setTextAlign(Paint.Align.LEFT);
            hits.add(new Hit(x, cy, x + cw, cy + ch, "quick:" + target.getAbsolutePath()));
        }
        // v1.52：「＋ 收藏」——底栏直接入口：收藏当前目录 / 浏览选文件夹（含 TF卡）/ 管理快捷跳转
        p.setColor(Ui.ACCENT);
        Ui.rr(c, new RectF(addX, cy, addX + addW, cy + ch), ch / 2, ch / 2, p);
        p.setColor(0xFFFFFFFF);
        p.setTypeface(Ui.FB);
        p.setTextSize(11.5f * d);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(Ui.fit(p, L.t("＋ 收藏"), addW - 12 * d), addX + addW / 2f, cy + ch * 0.68f, p);
        p.setTextAlign(Paint.Align.LEFT);
        hits.add(new Hit(addX, cy, addX + addW, cy + ch, "fav_menu"));
        // 设置按钮：白底蓝框，和左边蓝底的快捷跳转一眼区分
        p.setColor(Ui.CARD);
        Ui.rr(c, new RectF(setX, cy, setX + setW, cy + ch), ch / 2, ch / 2, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.6f * d);
        p.setColor(Ui.ACCENT);
        Ui.rr(c, new RectF(setX, cy, setX + setW, cy + ch), ch / 2, ch / 2, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.ACCENT);
        p.setTypeface(Ui.FB);
        p.setTextSize(12f * d);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(L.t("设置"), setX + setW / 2f, cy + ch * 0.68f, p);
        p.setTextAlign(Paint.Align.LEFT);
        hits.add(new Hit(setX, cy, setX + setW, cy + ch, "settings"));

        // 状态 / 统计 + 按键提示（分左右两段，避免糊成一行）
        p.setColor(Ui.BTN);
        Ui.rr(c, new RectF(8 * d, fy - 1 * d, w - 8 * d, fy + 1 * d), 0, 0, p);
        if (status != null) {
            p.setTypeface(Ui.FB);
            p.setColor(Ui.ACCENT);
            p.setTextSize(11.5f * d);
            c.drawText(Ui.fit(p, status, w - 24 * d), 12 * d, h - 10 * d, p);
        } else {
            int nMark = marked.size();
            File curSel = (selected >= 0 && selected < entries.size()) ? entries.get(selected) : null;
            boolean openIsZip = curSel != null && "zip".equals(Ui.ext(curSel.getName()));
            String left = L.t("共 ") + entries.size() + L.t(" 项 · 当前 ")
                    + (entries.isEmpty() ? 0 : (selected + 1)) + "/" + entries.size()
                    + (nMark > 0 ? L.t(" · 已标记 ") + nMark : "");
            String right;
            if (panelFocus) {
                String cur = panelIdAt(panelIdx);
                String nm;
                if ("edit".equals(cur)) nm = L.t("编辑文本");
                else if ("open".equals(cur)) nm = openIsZip ? L.t("解压 ZIP") : L.t("播放 / 外部打开");
                else if ("copy".equals(cur)) nm = L.t("复制");
                else if ("move".equals(cur)) nm = L.t("移动");
                else if ("delete".equals(cur)) nm = L.t("删除");
                else if ("delete_confirm".equals(cur)) nm = L.t("确认删除");
                else if ("rename".equals(cur)) nm = L.t("重命名");
                else if ("mkdir".equals(cur)) nm = L.t("新建文件夹");
                else if ("search".equals(cur)) nm = L.t("搜索");
                else if ("sort".equals(cur)) nm = L.t("排序");
                else if ("hidden".equals(cur)) nm = L.t("显示隐藏");
                else if ("refresh".equals(cur)) nm = L.t("刷新目录");
                else if ("webshare_toggle".equals(cur)) nm = L.t("网页共享");
                else if ("zip".equals(cur)) nm = L.t("压缩为 ZIP");
                else if ("quit".equals(cur)) nm = L.t("退出软件");
                else if ("confirm_target".equals(cur)) nm = confirmWord();
                else if ("cancel_target".equals(cur)) nm = L.t("取消搬运");
                else if ("exit_search".equals(cur)) nm = L.t("退出搜索");
                else nm = "";
                if ("delete_confirm".equals(cur)) right = L.t("▶ 确认删除 · A 执行 · B 取消删除（8 秒后自动取消）");
                else if ("edit".equals(cur)) right = L.t("▶ 编辑文本 · A 进入编辑（上屏画布 + 下屏键盘）· ↓ 选其它操作 · B 回列表");
                else if ("open".equals(cur)) right = openIsZip
                        ? L.t("▶ 解压 ZIP · A 弹出菜单（当前文件夹 / 同名文件夹 / 解压到… / 其它应用）· ↓ 选其它操作 · B 回列表")
                        : L.t("▶ 播放 / 打开 · A 跳转外部应用打开选中文件 · ↓ 选其它操作 · B 回列表");
                else if ("confirm_target".equals(cur)) right = "▶ " + confirmWord() + L.t(" · A 执行 · ↓ 选取消 · X 直达 · B 取消搬运");
                else if ("cancel_target".equals(cur)) right = L.t("▶ 取消 · A 执行 · B 取消搬运");
                else if ("exit_search".equals(cur)) right = L.t("▶ 退出搜索 · A 执行 · B 退出搜索");
                else if ("refresh".equals(cur)) right = L.t("▶ 刷新目录 · A 立即重读当前目录 · ↑↓←→ 换按钮 · B 回列表");
                else if ("webshare_toggle".equals(cur)) right = L.t("▶ 网页共享 · A 开/关；上传中按 A 打开暂停/继续/取消并删除控制面 · ↑↓←→ 换按钮 · B 回列表");
                else if ("zip".equals(cur)) right = L.t("▶ 压缩为 ZIP · 把选中项（未标记则当前项）打成压缩包存到当前目录 · ↑↓←→ 换按钮 · B 回列表");
                else if ("quit".equals(cur)) right = L.t("▶ 退出软件 · A 需按两次确认 · ↑↓←→ 换按钮 · B 回列表");
                else right = "▶ " + nm + L.t(" · ↑↓←→ 换按钮 · A 执行 · B 回列表");
            } else if (dimFocus) right = L.t("上屏对侧匣 · ↑↓ 选择 · A 进入 · B 返回 · L3 复制 · R3 移动");
            else if (mode == MODE_TARGET) right = L.t("↑↓ 选择 · A 进目录 · X ") + confirmWord() + L.t(" · B 取消");
            else if (mode == MODE_SEARCH) right = L.t("↑↓ 选择 · A 进入 · → 操作 · B 退出");
            else if (openIsZip) right = L.t("↑↓ 选择 · A 解压 · → 操作 · L2 更多");
            else right = L.t("↑↓ 选择 · A 进入 · → 操作 · L2 更多");
            p.setTypeface(Ui.F);
            p.setTextSize(11.5f * d);
            p.setColor(Ui.TXT_SUB);
            c.drawText(left, 12 * d, h - 10 * d, p);
            float leftW = p.measureText(left);
            float avail = w - 24 * d - leftW - 16 * d;
            if (avail > 80 * d) {
                p.setColor(Ui.TXT_FAINT);
                p.setTextAlign(Paint.Align.RIGHT);
                c.drawText(Ui.fit(p, right, avail), w - 12 * d, h - 10 * d, p);
                p.setTextAlign(Paint.Align.LEFT);
            }
        }
    }

    private List<Object[]> quickJumps() {
        List<Object[]> out = new ArrayList<>();
        Context ctx = getContext();
        for (File f : Favorites.list(ctx)) {
            if (!f.isDirectory()) continue;          // 拔掉的存储/被删的目录先不显示，保留在收藏里
            out.add(new Object[]{Favorites.name(ctx, f), f});
        }
        return out;
    }

    /* ================= 触摸 ================= */

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        int h = getHeight();
        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                if (scroller != null) scroller.forceFinished(true);
                removeCallbacks(flingTick);
                downX = e.getX();
                downY = e.getY();
                lastMoveY = downY;
                activePointer = e.getPointerId(0);
                dragging = false;
                dragCandidate = downX < listW && downY > topH && downY < h - botH && maxScrollPx() > 0.5f;
                if (dragCandidate) {
                    if (vt == null) vt = VelocityTracker.obtain();
                    vt.clear();
                    vt.addMovement(e);
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (!dragCandidate) return true;
                int pi = e.findPointerIndex(activePointer);
                if (pi < 0) return true;
                float py = e.getY(pi);
                if (!dragging && Math.abs(py - downY) > touchSlop) {
                    dragging = true;
                    lastMoveY = py;
                }
                if (dragging) {
                    float dy = py - lastMoveY;
                    lastMoveY = py;
                    if (dy != 0f) {
                        float old = scrollPos;
                        applyScrollPx(scrollPos - dy);
                        if (scrollPos != old) invalidate();
                    }
                }
                if (vt != null) vt.addMovement(e);
                return true;
            }
            case MotionEvent.ACTION_UP: {
                float x = e.getX(), y = e.getY();
                if (dragging) {
                    dragging = false;
                    dragCandidate = false;
                    boolean flung = false;
                    if (vt != null) {
                        vt.computeCurrentVelocity(1000);
                        float vy = vt.getYVelocity(activePointer);
                        vt.clear();
                        if (Math.abs(vy) > 120f) {
                            int maxY = Math.round(maxScrollPx());
                            if (maxY > 0) {
                                scroller.fling(0, Math.round(scrollPos), 0, -Math.round(vy), 0, 0, 0, maxY);
                                postOnAnimation(flingTick);
                                flung = true;
                            }
                        }
                    }
                    activePointer = -1;
                    if (!flung) settleSelection();
                    return true;
                }
                if (!dragging && touchHook != null) touchHook.run();   // v1.61：触摸下屏 → 焦点收回下屏
                dragCandidate = false;
                activePointer = -1;
                for (int i = hits.size() - 1; i >= 0; i--) {
                    Hit ht = hits.get(i);
                    if (ht.has(x, y)) {
                        if (ht.pidx >= 0) {
                            panelFocus = true;
                            panelIdx = ht.pidx;
                        }
                        if (ht.id.startsWith("vol:")) {
                            // v1.52：点顶栏容量胶囊 → 直接切到该存储根目录
                            File target = new File(ht.id.substring(4));
                            if (target.isDirectory()) {
                                setDir(target);
                                setStatus(L.t("▸ 已切换存储：") + FileOps.volLabel(FileOps.roots(), target));
                            } else {
                                setStatus(L.t("这个存储现在读不到"));
                            }
                        } else if (ht.id.startsWith("quick:")) {
                            if (listener != null) listener.onQuick(new File(ht.id.substring(6)));
                        } else if ("delete".equals(ht.id)) {
                            if (listener != null) listener.onAction(deleteArmed ? "delete_confirm" : "delete");
                        } else {
                            if (listener != null) listener.onAction(ht.id);
                        }
                        invalidate();
                        return true;
                    }
                }
                if (y < topH) { back(); return true; }
                if (y > h - botH) return true;
                if (x < listW) {
                    panelFocus = false;
                    int row = (int) ((y - topH + scrollPos) / rowH);
                    if (row >= 0 && row < entries.size()) {
                        long now = android.os.SystemClock.uptimeMillis();
                        if (row == lastTapRow && now - lastTapAt < 400) {
                            selected = row;
                            enter();
                            lastTapRow = -1;
                        } else {
                            selected = row;
                            notifySel();
                            invalidate();
                            lastTapRow = row;
                            lastTapAt = now;
                        }
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                dragging = false;
                dragCandidate = false;
                activePointer = -1;
                if (scroller != null) scroller.forceFinished(true);
                removeCallbacks(flingTick);
                if (vt != null) vt.clear();
                return true;
            }
        }
        return true;
    }
}
