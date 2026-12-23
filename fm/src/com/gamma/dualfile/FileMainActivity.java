package com.gamma.dualfile;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.StrictMode;
import android.provider.Settings;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 上屏（display 0）：展示屏 + 全局协调者。
 *  - 上屏 ShowView：按选中项展示（预览 / 存储概览 / 搬运确认 / 进度 / 结果）
 *  - 下屏 FileBottomActivity 里的 ConsoleView：列表 + 操作按钮 + 快捷跳转
 *  - 所有物理键统一在这里分发（下屏把按键转发进来）
 *  - 搬运闭环：选目标目录 → 同名冲突处理 → 进度 → 结果 → 可撤销
 */
public class FileMainActivity extends Activity implements ConsoleView.Listener {

    private static final String TAG = "DualFile";
    public static FileMainActivity inst;
    private static final String PKG = "com.gamma.dualfile";
    /** v1.54：主界面被从副屏（下屏桌面）拉起后搬到上屏重开时带的标记。 */
    private static final String EXTRA_MOVED_TOP = "moved_top";
    private boolean movedTop;
    private boolean bottomAttached;

    private ShowView show;
    private FrameLayout container;
    // v1.57：上屏左右分屏 —— 左预览 + 右对侧匣（第二个目录，可点进 / 返回上级 / 切换存储根）
    private SidePaneView sidePane;
    private boolean splitNow;
    private int splitLw, splitRw, splitShowX;
    private boolean sideLeft, splitLeft;   // v1.58：对侧匣换到左侧（⇄ 换边，持久化 side_left；v1.59 默认左侧）
    private boolean sideCollapsed, splitCollapsed;   // v1.59：收起为侧边细把手（预览临时全屏，临时态不持久化）
    private boolean sideFocus;                       // v1.61：键盘焦点在上屏对侧匣（跨屏联动）
    private boolean quickSplitReturn, quickSplitFromSide;   // v1.62：分屏内直达对侧目录的快速搬运完成后自动回到分屏预览
    private int lastContainerW, lastContainerH;
    private HelpView helpView;
    private boolean helpOpen;
    private boolean helpFromSettings;
    private int favReturnSetting = -1;   // v1.49：收藏管理从哪个设置项进入（关闭后回到该项），-1 = 非设置入口
    private String lastFavMsg = "";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private long lastKeyAt;
    private int lastKeyCode = -1;
    private boolean quitting, confirmQuit;

    // 搬运状态（v1.35：弹出选目标层 → 摘要确认 → 传输）
    private boolean targetMode, targetMove, transferring;
    // v1.36 ZIP 解压 / 压缩
    private boolean zipMenuOpen, zipBusy;
    private String[] zipMenuKinds;   // v1.57：ZIP 二级菜单当前选项对应的动作（随「对侧匣」可用性动态增减）
    private File zipSrc;
    private String zipCharset = "UTF-8";
    private int zipEntries;
    private long zipUnpacked;
    private File zipBaseDir;
    private volatile boolean zipCancelFlag;
    private List<File> pendingSrc = new ArrayList<>();
    private File pendingSrcDir, pendingDest, targetPreviewDir;
    private long pendingBytes;
    private boolean pendingBytesReady;

    // 删除确认
    private boolean deleteConfirm;
    private List<File> pendingDelete;

    // 撤销
    private boolean undoConfirm;
    private static final class LastOp {
        int kind;              // 0 搬运 1 重命名 2 批量重命名 3 新建文件夹 4 新建文本 5 解压 6 压缩
        boolean move;
        List<File[]> pairs;
        File created;          // 新建的文件夹 / 文本 / 压缩包
        ZipOps.Result zip;     // 解压结果（可撤销新建文件）
        File zipSrc, zipDest;  // v1.48：解压来源 / 目标目录（重做用）
        int zipPolicy;
        String zipCharset;
        List<File> zipPicks;   // v1.48：压缩来源（重做用）
        String desc = "";
    }
    /** v1.48：多步撤销 / 重做（栈尾 = 最近一步，最多 20 步）。 */
    private static final int UNDO_MAX = 20;
    private final List<LastOp> undoStack = new ArrayList<LastOp>();
    private final List<LastOp> redoStack = new ArrayList<LastOp>();
    // 本次解压 / 压缩的原始参数（onZipDone 写进 LastOp，供重做）
    private File zipLastSrc, zipLastDest;
    private int zipLastPolicy;
    private String zipLastCharset;
    private List<File> zipLastPicks;

    // 上屏是否被手动切到存储概览
    private boolean overviewMode;

    // 文本编辑（v1.7）
    private TextEditor editor;
    private EditTopView editTop;
    private boolean editing;

    private int flashSeq;

    // v1.27：网页上传一开始自动弹出下屏传输控制面板（暂停 / 继续 / 取消并删除），同类批次只弹一次
    private boolean hudWasActive;
    private long hudLastActiveAt;
    private final Runnable hudTick = new Runnable() {
        public void run() {
            if (quitting) return;
            try { watchHudForAutoOpen(); } catch (Throwable ignored) {}
            ui.postDelayed(this, 600);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        inst = this;
        // v1.54：从下屏桌面（副屏）点图标启动时，系统会把主界面投到下屏，两屏就对不上了；
        // 主界面（上屏展示）必须在默认屏（上屏），这里立刻搬到上屏重开，本实例退场。
        if (b == null && fixDisplayIfNeeded()) return;
        Log.i(TAG, "main created on display " + getWindowManager().getDefaultDisplay().getDisplayId());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        try {
            // v1.12：外部打开视频要把 file:// 真路径交给播放器（本机播放器按真实路径取文件），
            // targetSdk 34 默认的 FileUriExposure 拦截会抛异常，这里换成不带该检测的 VmPolicy。
            StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder().build());
        } catch (Throwable ignored) {
        }

        Nano.claimBottom(PKG);
        Nano.disableBottomIdleSleep();
        Nano.clearPendingExit();
        Nano.sanitizeControlCenter();

        show = new ShowView(this);
        // v1.47：上屏展示也支持触摸——点目录网格里的子文件夹直接让下屏进入
        show.setTapListener(new ShowView.TapListener() {
            public void onOpenDir(File dir) {
                ConsoleView c = console();
                if (c != null && dir != null && dir.isDirectory()) {
                    c.setDir(dir);
                    flash(L.t("进入 ") + dir.getName());
                }
            }
        });
        sidePane = new SidePaneView(this);
        // v1.58：读取上次的换边状态 + 接「⇄ 换边」回调
        try {
            // v1.60：默认布局改为「对侧匣在左 + 预览在右」；老版本（side_ver<2）升级后一次性重置到默认左侧
            android.content.SharedPreferences sp = getSharedPreferences("dualfile", MODE_PRIVATE);
            if (sp.getInt("side_ver", 0) < 2) {
                sideLeft = true;
                sp.edit().putBoolean("side_left", true).putInt("side_ver", 2).apply();
            } else {
                sideLeft = sp.getBoolean("side_left", true);
            }
        } catch (Throwable ignored) {}
        sidePane.setSideLeft(sideLeft);
        sidePane.setListener(new SidePaneView.Listener() {
            public void onDirChanged(File dir) { refreshSideInfo(); }
            public void onSwapSide() { toggleSplitSide(); }
            public void onCollapseSide() { setSideCollapsed(true); }
            public void onExpandSide() { setSideCollapsed(false); }
            public void onSelChanged(File f) { refreshSideInfo(); }
            public void onSideTouched() { enterSideFocus(false); }
        });
        container = new FrameLayout(this);
        container.addView(show, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(container);
        // v1.57：预览模式自动左右分屏（左预览 56% + 右对侧匣 44%）；其它全屏页自动收起右栏
        show.setModeListener(new Runnable() {
            public void run() { syncSplit(); }
        });
        container.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                int cw = r - l, ch = b - t;
                if (cw != lastContainerW || ch != lastContainerH) {
                    lastContainerW = cw;
                    lastContainerH = ch;
                    syncSplit();
                }
            }
        });

        File start = FileOps.roots().get(0);
        show.showMessage(L.t("正在启动双屏…"), L.t("上屏展示 · 下屏操作台"), L.t("请稍候"), Ui.ACCENT);

        FileBottomActivity.ensureRunning(this);
        Log.i(TAG, "main ready, root=" + start.getAbsolutePath());
    }

    public static boolean isQuitting() { return inst != null && inst.quitting; }

    private ConsoleView console() {
        FileBottomActivity b = FileBottomActivity.inst;
        return b == null ? null : b.console;
    }

    private File currentSel() {
        ConsoleView c = console();
        return c == null ? null : c.selectedFile();
    }

    /* ---------- 生命周期 ---------- */

    @Override protected void onResume() {
        super.onResume();
        if (movedTop) return;
        // v1.54：应用已经在跑时又从下屏桌面点图标，系统会把本任务（singleTop 复用）整条搬到下屏；
        // 这里再兜一次，把主界面搬回上屏。
        if (fixDisplayIfNeeded()) return;
        Nano.watch(this);
        // v1.54：主界面被重新打开（例如从桌面再点图标、任务从下屏搬到上屏）时，下屏操作台还在的话直接补接，
        // 否则上屏会一直停在「正在启动双屏…」；操作台不在了就重新拉起。
        if (!bottomAttached) {
            FileBottomActivity b = FileBottomActivity.inst;
            if (b != null && !b.isFinishing() && !b.isDestroyed() && !b.isOnPrimary()) attachBottom();
            else FileBottomActivity.ensureRunning(this);
        }
        // v1.22：从「安装未知应用」设置页返回后，若之前有待装 APK 且权限已开，自动继续安装
        if (pendingInstallApk != null) {
            boolean ok = true;
            if (Build.VERSION.SDK_INT >= 26) {
                try { ok = getPackageManager().canRequestPackageInstalls(); } catch (Throwable ignored) {}
            }
            if (ok) {
                final File ff = pendingInstallApk;
                pendingInstallApk = null;
                ui.postDelayed(new Runnable() { public void run() { doInstallApk(ff); } }, 500);
            }
        }
        ui.removeCallbacks(hudTick);
        ui.postDelayed(hudTick, 800);
    }
    @Override protected void onPause() {
        super.onPause();
        ui.removeCallbacks(hudTick);
        Nano.uiHidden(this);
    }
    @Override protected void onStart() { super.onStart(); Nano.watch(this); }
    @Override protected void onStop() { super.onStop(); Nano.watchStop(this); }

    /* ---------- 下屏就绪 ---------- */

    public void onBottomCreated() {
        attachBottom();
        Log.i(TAG, "bottom console ready");
    }

    /** v1.54：下屏操作台已就绪时，把监听与上屏展示接过来（新建走 onBottomCreated，重开/补接走 onResume）。 */
    private void attachBottom() {
        FileBottomActivity b = FileBottomActivity.inst;
        if (b == null || b.console == null || show == null || b.isOnPrimary()) return;
        bottomAttached = true;
        b.console.setListener(this);
        // v1.61：触摸下屏任意处 → 焦点从上屏对侧匣收回下屏
        b.console.setTouchHook(new Runnable() {
            public void run() { exitSideFocus(false); }
        });
        if (b.console.dir == null) {
            b.console.setDir(FileOps.roots().get(0));
        }
        if (b.console.selectedFile() != null) show.showPreview(b.console.selectedFile());
        else show.showOverview();
        if (!b.resumed) bringBottomToFront(b);
    }

    /** v1.54：如果主界面被系统挪到了下屏（副屏），立即搬回上屏。返回 true 表示正在搬。 */
    private boolean fixDisplayIfNeeded() {
        if (movedTop) return false;
        if (getIntent().getBooleanExtra(EXTRA_MOVED_TOP, false)) return false;
        try {
            Display cur = getWindowManager().getDefaultDisplay();
            if (cur != null && cur.getDisplayId() != Display.DEFAULT_DISPLAY) {
                Log.i(TAG, "main on display " + cur.getDisplayId() + ", move to primary");
                return moveToPrimaryDisplay();
            }
        } catch (Throwable ignored) {}
        return false;
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // singleTop 复用：从下屏桌面再点图标时，任务可能被整条搬到下屏且不经过 onResume
        if (fixDisplayIfNeeded()) return;
        if (!bottomAttached) attachBottom();
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (fixDisplayIfNeeded()) return;
        if (movedTop) return;
        if (!bottomAttached) attachBottom();
        else {
            FileBottomActivity b = FileBottomActivity.inst;
            if (b != null && !b.resumed) bringBottomToFront(b);
        }
    }

    /** v1.54：下屏操作台被压到后台（比如下屏按了主页）时，主界面回来顺手把操作台重新提到下屏最前。 */
    private void bringBottomToFront(FileBottomActivity b) {
        if (b == null || b.isFinishing() || b.isDestroyed()) return;
        try {
            Intent i = new Intent(this, FileBottomActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
            o.setLaunchDisplayId(b.displayId());
            startActivity(i, o.toBundle());
        } catch (Throwable ignored) {}
    }

    /** v1.54：把主界面挪回上屏（默认显示）重开，避免与下屏操作台叠在同一块屏上。 */
    private boolean moveToPrimaryDisplay() {
        try {
            Intent i = new Intent(this, FileMainActivity.class);
            // 必须带 MULTIPLE_TASK：否则同任务里的 singleTop 会把请求送回本实例（result=3），搬不动
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            i.putExtra(EXTRA_MOVED_TOP, true);
            android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
            o.setLaunchDisplayId(Display.DEFAULT_DISPLAY);
            startActivity(i, o.toBundle());
            movedTop = true;
            Log.i(TAG, "main moved to display 0");
        } catch (Throwable t) {
            Log.e(TAG, "move main to primary failed", t);
            return false;
        }
        ui.postDelayed(new Runnable() { public void run() { finish(); } }, 300);
        return true;
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (inst == this) inst = null;
    }

    /* ---------- ConsoleView.Listener ---------- */

    @Override
    public void onSelect(File f) {
        if (targetMode || transferring) return;
        if (overviewMode) return;
        if (deleteConfirm || undoConfirm) return;
        // v1.56：下屏传输控制面板（WebShareView）盖在最前时，列表目录自动刷新触发的 onSelect 不能把上屏从
        // 「网页共享」页顶回文件预览（否则中雕等机型目录一有变动，上屏进度条/二维码就消失）。
        FileBottomActivity wb = FileBottomActivity.inst;
        if (wb != null && wb.isWebShareOpen()) return;
        // v1.63：焦点在上屏对侧匣时，下屏列表的选中通知不能把右侧预览从「侧栏选中项」顶回下屏选中项
        if (sideFocus) return;
        show.showPreview(f);
    }

    @Override
    public void onDirChanged(File dir) {
        // v1.49：记入「最近访问」（选目标 / 搬运中不记；已在最前时 noteVisit 内部直接返回）
        if (dir != null && !targetMode && !transferring && !zipBusy) Favorites.noteVisit(this, dir);
        ConsoleView c = console();
        show.setLocation(dir, c == null ? 0 : c.entries.size());
        if (targetMode) updateTargetShow();
        FileBottomActivity b = FileBottomActivity.inst;
        if (b != null && b.isSettingsOpen()) refreshSettings(b);
    }

    @Override
    public void onSearchUpdate(String title, int count, boolean done, String note) {
        String nt = note == null ? "" : note;
        if (done) {
            String d = count > 0 ? (L.t("找到 ") + count + L.t(" 项")) : L.t("没有找到匹配项");
            if (!nt.isEmpty()) d += " · " + nt;
            show.showMessage(title, d, L.t("结果在下屏列表 · B 退出搜索"), Ui.ACCENT);
        } else {
            show.showMessage(title, L.t("正在搜索…"), nt.isEmpty() ? L.t("请稍候") : nt, Ui.ACCENT);
        }
    }

    @Override
    public void onQuick(File dir) {
        ConsoleView c = console();
        if (c == null || dir == null || !dir.isDirectory()) return;
        c.setDir(dir);
    }

    /** v1.27：ConsoleView 自动刷新前的可行性检查（搬运 / 退出时不要动列表）。 */
    @Override
    public boolean canAutoRefresh() {
        return !quitting && !transferring && !zipBusy && !zipMenuOpen && !isFinishing();
    }

    @Override
    public void onAction(String id) {
        Log.i(TAG, "action " + id);
        if ("confirm_target".equals(id)) {
            if (targetMode && targetPreviewDir != null) confirmTarget(targetPreviewDir);
            return;
        }
        if ("cancel_target".equals(id)) { cancelTarget(); return; }
        if ("exit_search".equals(id)) {
            ConsoleView c = console();
            if (c != null) c.exitSearch();
            return;
        }
        if ("fav_add".equals(id)) { addFavCurrent(); return; }
        if ("fav_edit".equals(id)) { openFavorites(-1); return; }
        if ("fav_menu".equals(id)) { openFavMenu(); return; }
        if ("refresh".equals(id)) {
            ConsoleView c = console();
            if (c != null) { c.autoRefresh(); flash(L.t("已刷新目录 · ") + c.entries.size() + L.t(" 项")); }
            return;
        }
        if ("webshare_toggle".equals(id)) { toggleWebShareFromPanel(); return; }
        if ("quit".equals(id)) {
            ConsoleView c = console();
            if (c == null || c.armQuitOrConfirm()) quitApp();
            return;
        }
        if (targetMode || transferring || zipBusy) { flash(L.t("请先完成当前任务")); return; }

        if ("settings".equals(id)) { openSettings(); return; }
        if ("edit".equals(id)) { startEdit(); return; }
        if ("newtxt".equals(id)) { promptNewText(); return; }
        if ("sortdir".equals(id)) { toggleSortDir(); return; }
        if ("redo".equals(id)) { requestRedo(); return; }
        if ("attr".equals(id)) { openAttr(); return; }
        if ("batchname".equals(id)) { promptBatchRename(); return; }
        if ("large".equals(id)) { promptLargeScope(); return; }
        if ("open".equals(id)) { openSelected(); return; }
        if ("copy".equals(id)) startTransferFlow(false);
        else if ("move".equals(id)) startTransferFlow(true);
        else if ("rename".equals(id)) promptRename();
        else if ("delete".equals(id)) requestDelete();
        else if ("delete_confirm".equals(id)) doDelete();
        else if ("mkdir".equals(id)) promptMkdir();
        else if ("search".equals(id)) promptSearch();
        else if ("sort".equals(id)) cycleSort();
        else if ("hidden".equals(id)) toggleHidden();
        else if ("overview".equals(id)) { overviewMode = true; show.showOverview(); }
        else if ("undo".equals(id)) requestUndo();
        else if ("unzip".equals(id)) startUnzipFlow();
        else if ("zip".equals(id)) promptCompress();
        else if ("help".equals(id)) openHelp();
        else if ("webshare".equals(id)) openWebShare();
    }

    /* ---------- 状态反馈（画在下屏底栏；本机 Toast 常不显示） ---------- */

    private void flash(String s) {
        final ConsoleView c = console();
        if (c != null) c.setStatus(s);
        final int seq = ++flashSeq;
        ui.postDelayed(new Runnable() {
            public void run() {
                if (seq == flashSeq) {
                    ConsoleView cc = console();
                    if (cc != null) cc.setStatus(null);
                }
            }
        }, 2800);
    }

    /* ---------- 按键分发 ---------- */

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int raw = e.getKeyCode();
        int code = raw;
        if (raw == KeyEvent.KEYCODE_BUTTON_A || raw == KeyEvent.KEYCODE_ENTER
                || raw == KeyEvent.KEYCODE_NUMPAD_ENTER) code = KeyEvent.KEYCODE_DPAD_CENTER;
        else if (raw == KeyEvent.KEYCODE_BUTTON_B || raw == KeyEvent.KEYCODE_ESCAPE) code = KeyEvent.KEYCODE_BACK;
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (handleKey(code, e.getRepeatCount())) return true;
        }
        if (code != e.getKeyCode()) {
            return super.dispatchKeyEvent(new KeyEvent(e.getDownTime(), e.getEventTime(),
                    e.getAction(), code, e.getRepeatCount()));
        }
        return super.dispatchKeyEvent(e);
    }

    boolean handleKey(int code, int repeat) {
        if (quitting || isFinishing()) return true;
        // v1.12：每次按键顺手清掉残留的「控制中心盖在本应用上」标记，保证长按返回走系统正常的「退出应用」分支
        Nano.sanitizeControlCenter();

        // 上屏操作说明：任意键关闭（下屏有焦点时也生效）
        if (helpOpen) { closeHelp(); return true; }

        // 文本编辑中：所有按键交给编辑会话（方向键光标 / A 换行 / X 退格 / Y 保存 / B 退出…）
        if (editing) return handleEditKey(code, repeat);

        // 下屏覆盖层（文本输入 / 操作面板 / 设置 / 收藏 / 冲突选择）优先
        FileBottomActivity b = FileBottomActivity.inst;
        if (b != null && b.handleOverlayKey(code)) return true;

        // 删除确认：A / SELECT 确认；B / L3 / MENU 取消；其它键忽略
        if (deleteConfirm) {
            if (code == 23 || code == 109) doDelete();
            else if (code == 4 || code == 106 || code == 82) cancelDelete();
            return true;
        }
        // 撤销确认：A / SELECT 确认；B / L3 / MENU 取消；其它键忽略
        if (undoConfirm) {
            if (code == 23 || code == 109) { undoConfirm = false; doUndo(); }
            else if (code == 4 || code == 106 || code == 82) {
                undoConfirm = false;
                show.showPreview(currentSel());
                flash(L.t("已取消撤销"));
            }
            return true;
        }

        // v1.47：上屏图片全屏查看时，A 退出全屏 / B 关闭全屏（触摸同样可操作）
        if (show != null && show.isImageFull()) {
            if (code == 23) { show.toggleImageFull(); return true; }
            if (code == 4) { show.exitImageFull(); return true; }
            if (code == 19 || code == 20 || code == 21 || code == 22) return true;
        }

        // 80ms 去重（手柄 A 同时发 BUTTON_A + DPAD_CENTER）
        long now = SystemClock.uptimeMillis();
        if (code == lastKeyCode && now - lastKeyAt < 80 && repeat == 0) return true;
        lastKeyAt = now;
        lastKeyCode = code;

        // v1.61：焦点在上屏对侧匣时，按键全部用于操作侧栏（↑↓ 选择 / A 进入 / B 返回 / L3 复制 / R3 移动）
        if (sideFocus) {
            if (isSideActive() && !sideCollapsed) return handleSideKey(code, repeat);
            exitSideFocus(false);
        }

        final ConsoleView c = console();
        switch (code) {
            case 19:  // UP
                if (c != null) {
                    if (c.panelFocus) c.panelVertical(-1);
                    else if (repeat == 0 && c.mode == ConsoleView.MODE_NORMAL && c.selected <= 0
                            && !c.entries.isEmpty() && !targetMode && !transferring
                            && isSideActive() && !sideCollapsed && isVolRoot(c.dir)) {
                        enterSideFocus(true);   // v1.61：下屏第一行再按 ↑ → 跳到上屏对侧匣最后一行（v1.64：仅卷根）
                    } else c.move(repeat >= 14 ? -15 : (repeat >= 5 ? -5 : -1));
                }
                return true;
            case 20:  // DOWN
                if (c != null) {
                    if (c.panelFocus) c.panelVertical(1);
                    else c.move(repeat >= 14 ? 15 : (repeat >= 5 ? 5 : 1));
                }
                return true;
            case 23:  // A：面板焦点 = 执行按钮；列表焦点 = 进目录
                if (c == null) return true;
                if (c.panelFocus) {
                    String id = c.panelConfirm();
                    if (id != null) onAction(id);
                    return true;
                }
                {
                    File f = c.selectedFile();
                    if (f != null && f.isDirectory()) {
                        c.enter();
                    } else if (targetMode) {
                        flash(L.t("请在下屏弹层里选择目标文件夹"));
                    } else if (f != null && f.isFile() && Ui.isImage(Ui.ext(f.getName()))) {
                        if (!show.toggleImageFull()) flash(L.t("图片还在加载，请稍候"));   // v1.47：A 切换图片全屏
                    } else if (isZipFile(f)) {
                        startUnzipFlow();   // v1.37：按 A 直接弹「解压到…」提示与选项（仿 MT），不再让选应用打开
                    } else if (f != null && Ui.canOpenExternal(f)) {
                        openExternal(f);   // v1.12：视频/音频等按 A 直接跳外部播放器
                    } else {
                        flash(L.t("文件：按 → 到右侧选择 复制 / 移动 / 删除 / 重命名"));
                    }
                }
                return true;
            case 4:   // B（长按产生的重复 DOWN 一律忽略，避免一路连退多级目录）
                if (repeat > 0) return true;
                if (c != null && c.panelFocus) { c.focusList(); return true; }
                if (targetMode) { cancelTarget(); return true; }
                if (overviewMode) { overviewMode = false; show.showPreview(currentSel()); return true; }
                if (c != null) c.back();
                return true;
            case 99:  // X：选目标弹层打开时由覆盖层消费；主列表 = 标记当前项
                if (targetMode) return true;
                if (c != null) c.toggleMark();
                return true;
            case 21:  // LEFT：面板焦点 → 列间左移 / 最左列回列表；列表焦点 → 无动作（收藏切换在 L1/R1）
                if (c != null && c.panelFocus) c.panelHorizontal(-1);
                return true;
            case 22:  // RIGHT：列表焦点 → 跳到右侧按钮区；面板焦点 → 列间右移
                if (c != null) {
                    if (c.panelFocus) c.panelHorizontal(1);
                    else c.focusPanel();
                }
                return true;
            case 100: // Y 全选 / 反选
                if (c != null) {
                    if (c.marked.isEmpty()) c.selectAll();
                    else c.invertMark();
                }
                return true;
            // v1.43：L1/R1（肩键更好按）切快捷跳转收藏；操作面板 / 设置挪到 L2/R2
            case 102: // L1 上一个快捷跳转收藏
                if (c != null && !targetMode && !transferring) c.jumpFavorite(-1);
                return true;
            case 103: // R1 下一个快捷跳转收藏
                if (c != null && !targetMode && !transferring) c.jumpFavorite(1);
                return true;
            case 104: // L2 操作面板（只开界面，误触 B 关掉）
                if (!targetMode && !transferring) openAction();
                return true;
            case 105: // R2 设置菜单
                if (!targetMode && !transferring) openSettings();
                return true;
            case 107: // R3 移动（v1.35：先弹「移动到…」选目标文件夹，不再直接切隐式模式）
                if (!targetMode && !transferring) startTransferFlow(true);
                return true;
            case 82:  // MENU 说明
                if (helpOpen) closeHelp(); else openHelp();
                return true;
            case 106: // L3 复制（v1.35：先弹「复制到…」选目标文件夹）
                if (!targetMode && !transferring) startTransferFlow(false);
                return true;
            case 108: // START 两段退出
                if (confirmQuit) { quitApp(); }
                else {
                    confirmQuit = true;
                    flash(L.t("再按一次 START 退出软件"));
                    ui.postDelayed(new Runnable() {
                        public void run() { confirmQuit = false; }
                    }, 3500);
                }
                return true;
            case 109: // SELECT 撤销上次搬运
                if (!targetMode && !transferring) requestUndo();
                return true;
        }
        return false;
    }

    /* ---------- v1.61：跨屏联动——焦点在上屏对侧匣 ---------- */

    /** v1.64：当前目录是否为某个存储卷的根（跨屏跳转只在卷根生效，进入子目录后边界不再跨屏）。 */
    private boolean isVolRoot(File d) {
        if (d == null) return false;
        String ap = d.getAbsolutePath();
        for (File r : FileOps.roots()) {
            if (ap.equals(r.getAbsolutePath())) return true;
        }
        return false;
    }

    /** 焦点交给上屏对侧匣；last=true 从下屏第一行 ↑ 上来时落到侧栏最后一行。 */
    private void enterSideFocus(boolean last) {
        if (!isSideActive() || sideCollapsed || sidePane == null) return;
        ConsoleView c = console();
        if (c == null) return;
        if (!sideFocus) {
            sideFocus = true;
            sidePane.setFocused(true);
            c.setDimFocus(true);
            if (last) sidePane.focusLast();
            else if (sidePane.hasEntries() && sidePane.selIndex() < 0) sidePane.focusFirst();
            c.setInfoOverride(sidePane.selectedFile());
        } else if (last) {
            sidePane.focusLast();
            c.setInfoOverride(sidePane.selectedFile());
        }
    }

    /** 焦点收回下屏；bottomFirst=true 时把下屏选中落到第一行（侧栏最后一行 ↓ 下来）。 */
    private void exitSideFocus(boolean bottomFirst) {
        if (!sideFocus) return;
        sideFocus = false;
        if (sidePane != null) sidePane.setFocused(false);
        ConsoleView c = console();
        if (c != null) {
            c.setDimFocus(false);
            c.setInfoOverride(null);
            if (bottomFirst && c.mode == ConsoleView.MODE_NORMAL) c.jumpTop();
        }
        // v1.63：焦点回下屏后，右侧预览恢复显示下屏当前选中项
        if (show != null && show.isSplitPreview()) show.showPreview(currentSel());
    }

    /** 侧栏当前目录/选中变化时，把下屏信息卡里的「上屏选中项」和右侧预览一起刷新。 */
    private void refreshSideInfo() {
        if (!sideFocus || sidePane == null) return;
        File sf = sidePane.selectedFile();
        ConsoleView c = console();
        if (c != null) c.setInfoOverride(sf);
        // v1.63：焦点在对侧匣时，右侧预览跟随侧栏选中项（空目录时保留原预览）
        if (sf != null && show != null && show.isSplitPreview()) show.showPreview(sf);
    }

    /** 焦点在上屏对侧匣时的按键：↑↓ 选择 / A 进入目录 / B 返回上级（到根回下屏）/ L3 复制 / R3 移动。 */
    private boolean handleSideKey(int code, int repeat) {
        if (sidePane == null) return true;
        switch (code) {
            case 19:   // UP：到顶停住；长按加速（与下屏一致：5 连发起 5 行、14 连发起 15 行）
                sidePane.moveSel(repeat >= 14 ? -15 : (repeat >= 5 ? -5 : -1));
                return true;
            case 20:   // DOWN：子目录内末行停住；卷根末行再按 ↓ → 回下屏第一行；长按加速
                {
                    int step = repeat >= 14 ? 15 : (repeat >= 5 ? 5 : 1);
                    if (!sidePane.moveSel(step) && repeat == 0 && sidePane.atRoot()) exitSideFocus(true);
                }
                return true;
            case 23:   // A：文件夹进入；文件给出键位提示
                if (!sidePane.enterSel()) flash(L.t("选中文件夹按 A 进入 · L3 复制 · R3 移动"));
                return true;
            case 4:    // B：返回上级；已在根目录 → 焦点回下屏
                if (repeat == 0) {
                    if (!sidePane.backSel()) exitSideFocus(false);
                }
                return true;
            case 106:  // L3 复制：源=上屏侧栏选中项，目标=下屏当前目录
                if (!transferring && !targetMode) startTransferFromSide(false);
                return true;
            case 107:  // R3 移动
                if (!transferring && !targetMode) startTransferFromSide(true);
                return true;
            case 82:   // MENU 说明
                openHelp();
                return true;
            default:
                return true;   // 焦点在上屏时其余键不作用于下屏，避免误操作
        }
    }

    /** 焦点在上屏时按 L3/R3：源取侧栏选中项，目标默认下屏当前目录（可「换个位置…」进选目录层）。 */
    private void startTransferFromSide(final boolean move) {
        final ConsoleView c = console();
        final FileBottomActivity b = FileBottomActivity.inst;
        if (c == null || b == null || sidePane == null || transferring || targetMode) return;
        final File f = sidePane.selectedFile();
        if (f == null) { flash(L.t("没有选中项")); return; }
        final File sideDir = sidePane.currentDir();
        if (sideDir == null || !sideDir.isDirectory()) { flash(L.t("当前目录无效")); return; }
        final File dest = c.dir;
        if (dest == null || !dest.isDirectory()) { flash(L.t("当前目录无效")); return; }
        final ArrayList<File> picks = new ArrayList<File>();
        picks.add(f);
        String[] labels = {
                (move ? L.t("移动到下屏目录：") : L.t("复制到下屏目录：")) + shortDir(dest),
                L.t("换个位置…")
        };
        String[] subs = {
                dest.getAbsolutePath() + L.t("  ·  直接开始"),
                L.t("自己选一个文件夹（内部存储 / TF 卡）")
        };
        b.showChoice(move ? L.t("移动到哪里？") : L.t("复制到哪里？"), labels, subs, 0, new ChoiceView.Listener() {
            public void onPick(int index) {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideChoice();
                if (index == 0) quickTransferToSide(move, picks, sideDir, dest);
                else startTransferPickerSrc(move, picks, sideDir, dest);
            }
            public void onCancel() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideChoice();
            }
        });
        Log.i(TAG, "transfer from side " + f.getAbsolutePath() + " -> " + dest.getAbsolutePath() + " move=" + move);
    }

    /* ---------- 说明页（上屏） ---------- */

    private void openHelp() {
        if (helpView == null) {
            helpView = new HelpView(this);
            helpView.setListener(new HelpView.Listener() {
                public void onClose() { closeHelp(); }
            });
        }
        if (helpView.getParent() == null) {
            container.addView(helpView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        helpOpen = true;
    }

    private void closeHelp() {
        helpOpen = false;
        if (helpView != null && helpView.getParent() != null) container.removeView(helpView);
        if (helpFromSettings) {
            helpFromSettings = false;
            openSettings(7);
        }
    }

    /* ---------- 局域网网页共享（v1.24，L2 操作面板进入；下屏面板 + 上屏地址/二维码） ---------- */

    private void openWebShare() {
        final FileBottomActivity b = FileBottomActivity.inst;
        if (b == null) return;
        b.showWebShare(new WebShareView.Listener() {
            public void onToggle() {
                if (WebShare.running()) {
                    WebShare.stop();
                    flash(L.t("局域网共享已停止"));
                } else {
                    boolean ok = WebShare.start(FileMainActivity.this);
                    if (ok) hudWasActive = true;   // 面板正开着，本批上传不用再自动弹一次
                    flash(ok ? (L.t("局域网共享已启动：") + WebShare.url()) : (L.t("启动失败：") + WebShare.error()));
                }
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.refreshWebShare();
            }

            public void onClose() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideWebShare();
                endWebShare();
            }
        });
        show.showWebShare();
    }

    /** v1.26：下屏右栏「网页共享」按钮——直接开关服务（开时上屏切到地址+二维码页）。
     *  v1.27：服务开着且正在上传 / 暂停时，按它改为打开下屏传输控制面板（暂停 / 继续 / 取消并删除）。 */
    private void toggleWebShareFromPanel() {
        ConsoleView c = console();
        if (WebShare.running()) {
            WebServer.Hud h = WebShare.hud();
            boolean active = h != null && ("run".equals(h.state) || "paused".equals(h.state));
            if (active) {
                hudWasActive = true;
                openWebShare();
                return;
            }
            WebShare.stop();
            if (overviewMode) show.showOverview();
            else show.showPreview(currentSel());
            flash(L.t("网页共享已停止"));
        } else {
            boolean ok = WebShare.start(this);
            flash(ok ? (L.t("网页共享已启动：") + WebShare.url()) : (L.t("启动失败：") + WebShare.error()));
            if (ok) {
                hudWasActive = false;
                show.showWebShare();
            }
        }
        if (c != null) c.invalidate();
    }

    /** v1.27：盯着传输 HUD——新一批上传开始时，若当前在主界面且没有弹层，自动弹出传输控制面板。
     *  同一批连续多个文件之间（或已暂停）不重复弹；面板被手动关掉后不会反复冒出。 */
    private void watchHudForAutoOpen() {
        if (!WebShare.running()) { hudWasActive = false; return; }
        WebServer.Hud h = WebShare.hud();
        boolean active = h != null && ("run".equals(h.state) || "paused".equals(h.state));
        long now = SystemClock.uptimeMillis();
        if (!active) {
            if (hudWasActive && now - hudLastActiveAt > 8000) hudWasActive = false;
            return;
        }
        hudLastActiveAt = now;
        if (hudWasActive) return;
        hudWasActive = true;
        FileBottomActivity b = FileBottomActivity.inst;
        ConsoleView c = console();
        if (b == null || c == null) return;
        if (b.isWebShareOpen()) return;
        if (targetMode || transferring || editing || helpOpen || overviewMode) return;
        if (b.hasBlockingOverlay()) return;
        if (c.mode != ConsoleView.MODE_NORMAL) return;
        openWebShare();
        flash(L.t("网页上传中：下屏可暂停 / 继续 / 取消并删除"));
    }

    private void endWebShare() {
        if (WebShare.running()) flash(L.t("局域网共享仍在运行（L2 → 局域网网页共享 可停止）"));
        if (overviewMode) show.showOverview();
        else show.showPreview(currentSel());
    }

    /* ---------- 操作面板（下屏） ---------- */

    private void openAction() {
        final FileBottomActivity b = FileBottomActivity.inst;
        if (b == null) return;
        b.showAction(L.t("操作面板"), new ActionView.Listener() {
            public void onItem(String id) {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideAction();
                onAction(id);
            }
            public void onClose() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideAction();
            }
        });
        refreshAction(b);
    }

    /** v1.47：双列卡片副标题——排序方式 / 方向 / 隐藏开关 / 上次可撤销操作 / 收藏 / 大文件范围。 */
    private void refreshAction(FileBottomActivity b) {
        ConsoleView c = console();
        String[] v = new String[ActionView.IDS.length];
        if (c != null) {
            int iSort = ActionView.indexOf("sort");
            int iDir = ActionView.indexOf("sortdir");
            int iHid = ActionView.indexOf("hidden");
            int iUndo = ActionView.indexOf("undo");
            int iRedo = ActionView.indexOf("redo");
            int iFav = ActionView.indexOf("fav_add");
            int iLarge = ActionView.indexOf("large");
            if (iSort >= 0) v[iSort] = c.sortName();
            if (iDir >= 0) v[iDir] = c.sortDirName();
            if (iHid >= 0) v[iHid] = c.showHidden ? L.t("开") : L.t("关");
            if (iUndo >= 0) {
                if (undoStack.isEmpty()) {
                    v[iUndo] = "";
                } else {
                    String d = lastOpDesc(undoStack.get(undoStack.size() - 1));
                    v[iUndo] = undoStack.size() > 1 ? d + L.t(" · 共 ") + undoStack.size() + L.t(" 步") : d;
                }
            }
            if (iRedo >= 0) {
                v[iRedo] = redoStack.isEmpty() ? "" : lastOpDesc(redoStack.get(redoStack.size() - 1));
            }
            if (iFav >= 0) v[iFav] = (c.dir != null && Favorites.contains(this, c.dir)) ? L.t("已在快捷跳转") : "";
            if (iLarge >= 0) v[iLarge] = L.t("范围：") + c.largeScopeName();
        }
        b.setActionData(v);
    }

    /** v1.48：压入撤销栈（最多 20 步），任何新操作都会清空重做栈。 */
    private void pushUndo(LastOp op) {
        if (op == null) return;
        undoStack.add(op);
        while (undoStack.size() > UNDO_MAX) undoStack.remove(0);
        redoStack.clear();
        refreshActionPanel();
    }

    private void clearUndo() {
        undoStack.clear();
        redoStack.clear();
        refreshActionPanel();
    }

    private void refreshActionPanel() {
        FileBottomActivity b = FileBottomActivity.inst;
        if (b != null) refreshAction(b);
    }

    /** v1.48：文件属性 + MD5/SHA-1 校验值（下屏覆盖层，后台计算）。 */
    private void openAttr() {
        final ConsoleView c = console();
        final FileBottomActivity b = FileBottomActivity.inst;
        if (c == null || b == null) return;
        final File f = c.selectedFile();
        if (f == null) { flash(L.t("没有选中项")); return; }
        overviewMode = false;
        b.showProp(f, new PropView.Listener() {
            public void onClose() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideProp();
                ConsoleView cc = console();
                show.showPreview(cc == null ? null : cc.selectedFile());
            }
        });
        Log.i(TAG, "attr open " + f.getAbsolutePath());
    }

    /* ---------- 设置面板（下屏，底部「设置」/ R2 直达 / L2 操作面板） ---------- */

    private void openSettings() { openSettings(0); }

    private void openSettings(int idx) {
        final FileBottomActivity b = FileBottomActivity.inst;
        if (b == null) return;
        b.showSettings(L.t("设置"), new SettingsView.Listener() {
            public void onItem(String id) { handleSetting(id); }
            public void onClose() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideSettings();
            }
        });
        refreshSettings(b);
        if (idx > 0) b.selectSetting(idx);
    }

    private void refreshSettings(FileBottomActivity b) {
        ConsoleView c = console();
        File dir = c == null ? null : c.dir;
        String[] labels = new String[SettingsView.IDS.length];
        String[] values = new String[SettingsView.IDS.length];
        labels[0] = L.t("★  收藏当前目录");
        values[0] = dir == null ? "" : (Favorites.contains(this, dir)
                ? L.t("已在快捷跳转里") : L.t("加入：") + Favorites.name(this, dir));
        labels[1] = L.t("▸  选择文件夹收藏");
        values[1] = L.t("浏览目录后选择");
        labels[2] = L.t("☰  管理快捷跳转");
        values[2] = L.t("已有 ") + Favorites.list(this).size() + " / " + Favorites.MAX;
        labels[3] = L.t("近  最近访问");
        int nRec = Favorites.recent(this).size();
        values[3] = nRec == 0 ? L.t("暂无记录") : (L.t("共 ") + nRec + L.t(" 条"));
        labels[4] = L.t("◐  显示隐藏文件");
        values[4] = (c != null && c.showHidden) ? L.t("开") : L.t("关");
        labels[5] = L.t("↕  排序方式");
        values[5] = (c == null ? "" : c.sortName()) + L.t("（点一下切换）");
        labels[6] = L.t("▦  自定义按钮");
        int hidN = BtnPrefs.totalHidden(this);
        values[6] = hidN > 0 ? (L.t("已隐藏 ") + hidN + L.t(" 项")) : L.t("默认");
        labels[7] = L.t("▤  按键与操作说明");
        values[7] = L.t("上屏显示");
        labels[8] = L.t("×  退出软件");
        values[8] = "";
        labels[9] = L.t("i  版本信息");
        values[9] = "v" + appVersion();
        b.setSettingsData(labels, values);
    }

    /** v1.47：软件版本号（Manifest 的 versionName + versionCode）。 */
    private String appVersion() {
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(PKG, 0);
            if (Build.VERSION.SDK_INT >= 28) {
                return pi.versionName + " (" + pi.getLongVersionCode() + ")";
            }
            return pi.versionName + " (" + pi.versionCode + ")";
        } catch (Throwable t) {
            return "1.66 (67)";
        }
    }

    private void handleSetting(String id) {
        final FileBottomActivity b = FileBottomActivity.inst;
        if (b == null) return;
        if ("fav_add".equals(id)) {
            addFavCurrent();
            refreshSettings(b);
            b.setSettingNotice(lastFavMsg);
        }
        else if ("fav_path".equals(id)) openFavPicker(true);
        else if ("fav_manage".equals(id)) { b.hideSettings(); openFavorites(2); }
        else if ("fav_recent".equals(id)) { b.hideSettings(); openFavorites(3); }
        else if ("hidden".equals(id)) { toggleHidden(); refreshSettings(b); }
        else if ("sort".equals(id)) { cycleSort(); refreshSettings(b); }
        else if ("btnedit".equals(id)) { b.hideSettings(); openBtnEdit(); }
        else if ("help".equals(id)) { b.hideSettings(); helpFromSettings = true; openHelp(); }
        else if ("about".equals(id)) { flash(L.t("双匣 v") + appVersion()); }
        else if ("quit".equals(id)) {
            boolean armed = b.isQuitArmed();
            if (armed) {
                b.hideSettings();
                quitApp();
            } else {
                b.setQuitArmed(true);
            }
        }
    }

    /* ---------- v1.66：自定义按钮（右栏 12 项 + L2 操作面板 22 项可隐藏 / 调整顺序） ---------- */

    private void openBtnEdit() {
        final FileBottomActivity b = FileBottomActivity.inst;
        if (b == null) return;
        b.showBtnEdit(new BtnEditView.Listener() {
            public void onChanged() {
                ConsoleView c = console();
                if (c != null) c.reloadButtons();
            }
            public void onClose() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) {
                    bb.hideBtnEdit();
                    openSettings(6);
                }
            }
        });
    }

    /** v1.52：下屏底栏「＋ 收藏」入口——收藏当前目录 / 浏览选文件夹（内部存储+TF卡）/ 管理快捷跳转。 */
    private void openFavMenu() {
        final FileBottomActivity b = FileBottomActivity.inst;
        final ConsoleView c = console();
        if (b == null || c == null) return;
        File dir = c.dir;
        String[] labels = {L.t("★  收藏当前目录"), L.t("▸  选择文件夹收藏"), L.t("☰  管理快捷跳转")};
        String[] subs = new String[3];
        if (dir == null) subs[0] = "";
        else if (Favorites.contains(this, dir)) subs[0] = L.t("当前目录已在快捷跳转里：") + Favorites.name(this, dir);
        else subs[0] = L.t("加入：") + Favorites.name(this, dir);
        subs[1] = L.t("浏览内部存储 / TF卡，选一个文件夹");
        subs[2] = L.t("已有 ") + Favorites.list(this).size() + " / " + Favorites.MAX + L.t(" 个 · 改名 / 排序 / 移除");
        b.showChoice(L.t("添加快捷跳转"), labels, subs, -1, new ChoiceView.Listener() {
            public void onPick(int index) {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideChoice();
                if (index == 0) addFavCurrent();
                else if (index == 1) openFavPicker(false);
                else if (index == 2) openFavorites(-1);   // 从底栏进来：关闭收藏管理直接回主界面，不跳设置页
            }
            public void onCancel() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideChoice();
            }
        });
    }

    /** v1.9：浏览式选择要收藏的文件夹（替代原来的手动输入路径）。v1.52：backToSettings=false 时从底栏入口进来，不跳设置页。 */
    private void openFavPicker(final boolean backToSettings) {
        final FileBottomActivity b = FileBottomActivity.inst;
        if (b == null) return;
        if (backToSettings) b.hideSettings();
        File start = new File("/storage/emulated/0");
        ConsoleView c = console();
        if (c != null && c.dir != null && c.dir.isDirectory()) start = c.dir;
        b.showFolderPicker(start, new FolderPickerView.Listener() {
            public void onPick(File dir) {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideFolderPicker();
                String msg;
                int r = Favorites.add(FileMainActivity.this, dir);
                if (r == Favorites.OK) {
                    msg = L.t("★ 已收藏: ") + Favorites.name(FileMainActivity.this, dir);
                    ConsoleView cc = console();
                    if (cc != null) cc.invalidate();
                } else if (r == Favorites.EXISTS) {
                    msg = L.t("该文件夹已在快捷跳转里");
                } else if (r == Favorites.FULL) {
                    msg = L.t("最多收藏 ") + Favorites.MAX + L.t(" 个，先移除一个");
                } else {
                    msg = L.t("收藏失败");
                }
                if (backToSettings) {
                    openSettings(1);
                    FileBottomActivity bb2 = FileBottomActivity.inst;
                    if (bb2 != null) bb2.setSettingNotice(msg);
                } else {
                    flash(msg);
                }
            }
            public void onCancel() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideFolderPicker();
                if (backToSettings) openSettings(1);
            }
        });
    }

    /* ---------- 快捷跳转收藏（底部那排胶囊） ---------- */

    private void addFavCurrent() {
        final ConsoleView c = console();
        if (c == null || c.dir == null) return;
        int r = Favorites.add(this, c.dir);
        if (r == Favorites.OK) {
            lastFavMsg = L.t("★ 已收藏: ") + Favorites.name(this, c.dir);
            flash(lastFavMsg);
            c.invalidate();
        } else if (r == Favorites.EXISTS) {
            lastFavMsg = L.t("当前目录已在快捷跳转里");
            flash(lastFavMsg);
        } else if (r == Favorites.FULL) {
            lastFavMsg = L.t("最多收藏 ") + Favorites.MAX + L.t(" 个，先移除一个");
            flash(lastFavMsg);
        } else {
            lastFavMsg = L.t("收藏失败");
            flash(lastFavMsg);
        }
    }

    /** v1.49：打开收藏管理。returnSetting ≥ 0 表示从设置面板某项进入（关闭后回到该项）；3 = 直接落在「最近访问」标签。 */
    private void openFavorites(final int returnSetting) {
        final FileBottomActivity b = FileBottomActivity.inst;
        final ConsoleView c = console();
        if (b == null || c == null) return;
        favReturnSetting = returnSetting;
        b.showFavorites(L.t("快捷跳转收藏"), returnSetting == 3 ? 1 : 0, new FavoritesView.Listener() {
            public void onRemove(int idx) {
                FileBottomActivity bb = FileBottomActivity.inst;
                ConsoleView cc = console();
                List<File> cur = Favorites.list(FileMainActivity.this);
                if (idx < 0 || idx >= cur.size()) return;
                String nm = Favorites.name(FileMainActivity.this, cur.get(idx));
                Favorites.remove(FileMainActivity.this, idx);
                if (bb != null) {
                    refreshFavPanel(bb);
                    bb.setFavoritesNotice(L.t("已移除：") + nm);
                }
                if (cc != null) cc.invalidate();
                flash(L.t("已移除: ") + nm);
            }
            public void onRename(final int idx) {
                final FileBottomActivity bb = FileBottomActivity.inst;
                List<File> cur = Favorites.list(FileMainActivity.this);
                if (bb == null || idx < 0 || idx >= cur.size()) return;
                final File f = cur.get(idx);
                final String curName = Favorites.name(FileMainActivity.this, f);
                bb.showTextInput(L.t("收藏改名"), curName, L.t("新名字（留空恢复默认名）"), new TextInputView.Listener() {
                    public void onConfirm(String n) {
                        FileBottomActivity b2 = FileBottomActivity.inst;
                        if (b2 != null) b2.hideTextInput();
                        Favorites.setAlias(FileMainActivity.this, f, n);
                        String nm = Favorites.name(FileMainActivity.this, f);
                        if (b2 != null) {
                            refreshFavPanel(b2);
                            b2.setFavoritesNotice(L.t("已改名：") + nm);
                        }
                        ConsoleView cc = console();
                        if (cc != null) cc.invalidate();
                    }
                    public void onCancel() {
                        FileBottomActivity b2 = FileBottomActivity.inst;
                        if (b2 != null) b2.hideTextInput();
                    }
                });
            }
            public void onMove(int idx, int delta) {
                FileBottomActivity bb = FileBottomActivity.inst;
                ConsoleView cc = console();
                List<File> cur = Favorites.list(FileMainActivity.this);
                int ni = idx + delta;
                if (idx < 0 || idx >= cur.size() || ni < 0 || ni >= cur.size()) {
                    if (bb != null) bb.setFavoritesNotice(delta < 0 ? L.t("已在最前") : L.t("已在最后"));
                    return;
                }
                Favorites.move(FileMainActivity.this, idx, delta);
                if (bb != null) {
                    refreshFavPanel(bb);
                    bb.setFavoritesNotice(delta < 0 ? L.t("已上移") : L.t("已下移"));
                }
                if (cc != null) cc.invalidate();
            }
            public void onAddCurrent() {
                FileBottomActivity bb = FileBottomActivity.inst;
                addFavCurrent();
                if (bb != null) {
                    refreshFavPanel(bb);
                    bb.setFavoritesNotice(lastFavMsg);
                }
            }
            public void onResetDefaults() {
                FileBottomActivity bb = FileBottomActivity.inst;
                ConsoleView cc = console();
                Favorites.resetDefaults(FileMainActivity.this);
                if (bb != null) {
                    refreshFavPanel(bb);
                    bb.setFavoritesNotice(L.t("已恢复默认快捷跳转"));
                }
                if (cc != null) cc.invalidate();
                flash(L.t("已恢复默认快捷跳转"));
            }
            public void onJumpRecent(int idx) {
                FileBottomActivity bb = FileBottomActivity.inst;
                List<File> rec = Favorites.recent(FileMainActivity.this);
                if (idx < 0 || idx >= rec.size()) return;
                File dir = rec.get(idx);
                if (dir == null || !dir.isDirectory()) {
                    if (bb != null) {
                        refreshFavPanel(bb);
                        bb.setFavoritesNotice(L.t("目录不存在或存储已移除"));
                    }
                    return;
                }
                if (bb != null) bb.hideFavorites();
                favReturnSetting = -1;
                ConsoleView cc = console();
                if (cc != null) cc.setDir(dir);
                flash(L.t("进入 ") + Favorites.name(FileMainActivity.this, dir));
            }
            public void onFavRecent(int idx) {
                FileBottomActivity bb = FileBottomActivity.inst;
                ConsoleView cc = console();
                List<File> rec = Favorites.recent(FileMainActivity.this);
                if (idx < 0 || idx >= rec.size()) return;
                File dir = rec.get(idx);
                int r = Favorites.add(FileMainActivity.this, dir);
                String msg;
                if (r == Favorites.OK) {
                    msg = L.t("★ 已收藏: ") + Favorites.name(FileMainActivity.this, dir);
                    if (cc != null) cc.invalidate();
                } else if (r == Favorites.EXISTS) {
                    msg = L.t("该目录已在快捷跳转里");
                } else if (r == Favorites.FULL) {
                    msg = L.t("最多收藏 ") + Favorites.MAX + L.t(" 个，先移除一个");
                } else {
                    msg = L.t("收藏失败（目录不存在）");
                }
                if (bb != null) {
                    refreshFavPanel(bb);
                    bb.setFavoritesNotice(msg);
                }
            }
            public void onClearRecent() {
                FileBottomActivity bb = FileBottomActivity.inst;
                Favorites.clearRecent(FileMainActivity.this);
                if (bb != null) {
                    refreshFavPanel(bb);
                    bb.setFavoritesNotice(L.t("已清空最近访问"));
                }
            }
            public void onClose() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideFavorites();
                if (favReturnSetting >= 0) {
                    int rt = favReturnSetting;
                    favReturnSetting = -1;
                    openSettings(rt);
                }
            }
        });
        refreshFavPanel(b);
    }

    private void refreshFavPanel(FileBottomActivity b) {
        List<File> fs = Favorites.list(this);
        String[] names = new String[fs.size()], paths = new String[fs.size()];
        boolean[] ex = new boolean[fs.size()];
        Set<String> favPaths = new HashSet<>();
        for (int i = 0; i < fs.size(); i++) {
            File f = fs.get(i);
            names[i] = Favorites.name(this, f);
            paths[i] = f.getAbsolutePath();
            ex[i] = f.isDirectory();
            favPaths.add(paths[i]);
        }
        List<File> rec = Favorites.recent(this);
        String[] rn = new String[rec.size()], rp = new String[rec.size()];
        boolean[] re = new boolean[rec.size()], rf = new boolean[rec.size()];
        for (int i = 0; i < rec.size(); i++) {
            File f = rec.get(i);
            rp[i] = f.getAbsolutePath();
            rn[i] = Favorites.name(this, f);
            re[i] = f.isDirectory();
            rf[i] = favPaths.contains(rp[i]);
        }
        b.setFavoritesData(names, paths, ex, rn, rp, re, rf);
    }

    /* ---------- 排序 / 隐藏 / 概览 / 大文件 ---------- */

    private void cycleSort() {
        ConsoleView c = console();
        if (c == null) return;
        c.cycleSort();
        flash(L.t("排序 → ") + c.sortName());
    }

    private void toggleSortDir() {
        ConsoleView c = console();
        if (c == null) return;
        c.toggleSortDir();
        flash(L.t("排序方向 → ") + c.sortDirName() + "（" + c.sortName() + "）");
    }

    private void toggleHidden() {
        ConsoleView c = console();
        if (c == null) return;
        c.toggleHidden();
        flash(c.showHidden ? L.t("显示隐藏文件（点文件）") : L.t("隐藏点文件"));
    }

    /** v1.47：找大文件前先选扫描范围（内部存储 / TF卡 / 全部存储）。 */
    private void promptLargeScope() {
        final ConsoleView c = console();
        final FileBottomActivity b = FileBottomActivity.inst;
        if (c == null || b == null) return;
        if (transferring || targetMode || zipBusy) { flash(L.t("请先完成当前任务")); return; }
        final List<File> roots = FileOps.roots();
        final boolean hasTf = roots.size() > 1;
        final String tfPath = hasTf ? roots.get(1).getAbsolutePath() : "/storage/sdcard1";
        String[] labels = {L.t("内部存储"), L.t("TF 卡"), L.t("全部存储")};
        String[] subs = {
                roots.get(0).getAbsolutePath() + L.t(" · 不扫外置卡，最快"),
                hasTf ? (tfPath + L.t(" · 只在内存卡上找")) : L.t("未检测到 TF 卡（存在时才会扫描）"),
                L.t("内部存储 + TF 卡 · 较慢，最多 100 个 / 限时 8 秒")
        };
        b.showChoice(L.t("找大文件 · 选择扫描范围"), labels, subs, c.largeScope(), new ChoiceView.Listener() {
            public void onPick(int index) {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideChoice();
                ConsoleView cc = console();
                if (cc == null) return;
                cc.setLargeScope(index);
                overviewMode = false;
                cc.startLargeFiles();
                flash(L.t("找大文件 · 范围：") + cc.largeScopeName());
            }
            public void onCancel() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideChoice();
                show.showPreview(currentSel());
            }
        });
    }

    /* ---------- 重命名 / 新建 / 搜索（下屏自绘文本输入） ---------- */

    private void promptRename() {
        final ConsoleView c = console();
        final FileBottomActivity b = FileBottomActivity.inst;
        if (c == null || b == null) return;
        final File f = c.selectedFile();
        if (f == null) { flash(L.t("没有选中项")); return; }
        b.showTextInput(L.t("重命名"), f.getName(), L.t("新名字"), new TextInputView.Listener() {
            public void onConfirm(String n) {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideTextInput();
                if (FileOps.rename(f, n)) {
                    File to = new File(f.getParentFile(), n);
                    LastOp op = new LastOp();
                    op.kind = 1;
                    op.pairs = new ArrayList<>();
                    op.pairs.add(new File[]{f, to});
                    op.desc = f.getName() + " → " + n;
                    pushUndo(op);
                    c.reloadKeep();
                    c.selectPath(to.getAbsolutePath());
                    flash(L.t("已重命名: ") + n + L.t(" · SELECT 可撤销"));
                    show.showPreview(c.selectedFile());
                } else {
                    flash(L.t("重命名失败（名字非法或目标已存在）"));
                }
            }
            public void onCancel() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideTextInput();
                show.showPreview(c.selectedFile());
            }
        });
    }

    /** v1.47：新建空文本文件 → 自动选中并进入编辑器（无扩展名自动补 .txt）。 */
    private void promptNewText() {
        final ConsoleView c = console();
        final FileBottomActivity b = FileBottomActivity.inst;
        if (c == null || b == null) return;
        if (transferring || targetMode || zipBusy) { flash(L.t("请先完成当前任务")); return; }
        if (c.dir == null || !c.dir.isDirectory()) { flash(L.t("当前目录无效")); return; }
        b.showTextInput(L.t("新建文本文件"), "", L.t("文件名（无扩展名自动加 .txt）"), new TextInputView.Listener() {
            public void onConfirm(String n) {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideTextInput();
                ConsoleView cc = console();
                if (cc == null || cc.dir == null) return;
                File f = FileOps.createText(cc.dir, n);
                if (f == null) { flash(L.t("新建失败（名字为空 / 非法 / 已存在）")); return; }
                LastOp op = new LastOp();
                op.kind = 4;
                op.created = f;
                pushUndo(op);
                cc.reloadKeep();
                cc.selectPath(f.getAbsolutePath());
                flash(L.t("已新建 ") + f.getName() + L.t(" · 正在进入编辑"));
                startEdit();
            }
            public void onCancel() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideTextInput();
                show.showPreview(currentSel());
            }
        });
    }

    /** v1.47：批量重命名标记项——模板支持 {name} 原名 / {n} 序号（按总数补零），扩展名保留。 */
    private void promptBatchRename() {
        final ConsoleView c = console();
        final FileBottomActivity b = FileBottomActivity.inst;
        if (c == null || b == null) return;
        if (transferring || targetMode || zipBusy) { flash(L.t("请先完成当前任务")); return; }
        final List<File> picks = new ArrayList<>(c.markedFiles());
        if (picks.isEmpty()) { flash(L.t("先用 X 标记要批量改名的项（Y 全选）")); return; }
        b.showTextInput(L.t("批量重命名 · ") + picks.size() + L.t(" 项"), "", L.t("模板：{name} 原名 · {n} 序号（如 照片_{n}）"),
                new TextInputView.Listener() {
                    public void onConfirm(String tpl) {
                        FileBottomActivity bb = FileBottomActivity.inst;
                        if (bb != null) bb.hideTextInput();
                        final String t = tpl == null ? "" : tpl.trim();
                        if (t.isEmpty()) { flash(L.t("模板为空，已取消")); return; }
                        if (t.contains("/") || t.contains("\\") || t.startsWith(".")) {
                            flash(L.t("模板非法（不能含 / 或 \\，不能以 . 开头）"));
                            return;
                        }
                        final ConsoleView cc = console();
                        if (cc == null) return;
                        if (transferring || targetMode || zipBusy) { flash(L.t("请先完成当前任务")); return; }
                        transferring = true;
                        overviewMode = false;
                        flash(L.t("正在批量重命名 ") + picks.size() + L.t(" 项…"));
                        show.showMessage(L.t("正在批量重命名…"), L.t("共 ") + picks.size() + L.t(" 项 · 模板：") + t, L.t("请稍候"), Ui.ACCENT);
                        new Thread(new Runnable() {
                            public void run() {
                                final List<File[]> pairs = new ArrayList<>();
                                final int[] r = FileOps.batchRename(picks, t, pairs);
                                ui.post(new Runnable() {
                                    public void run() {
                                        transferring = false;
                                        ConsoleView c2 = console();
                                        if (r[0] > 0) {
                                            LastOp op = new LastOp();
                                            op.kind = 2;
                                            op.pairs = pairs;
                                            op.desc = L.t("批量重命名 ") + r[0] + L.t(" 项");
                                            pushUndo(op);
                                            if (c2 != null) {
                                                c2.clearMarks();
                                                c2.reloadKeep();
                                                if (!pairs.isEmpty()) {
                                                    c2.selectPath(pairs.get(pairs.size() - 1)[1].getAbsolutePath());
                                                }
                                            }
                                        }
                                        boolean allOk = r[0] > 0 && r[1] == 0;
                                        overviewMode = false;
                                        show.showResult(allOk,
                                                L.t("批量重命名") + (r[0] > 0 ? (allOk ? L.t("完成") : L.t("部分完成")) : L.t("失败")),
                                                L.t("成功 ") + r[0] + L.t(" 项 · 失败 ") + r[1] + L.t(" 项"),
                                                L.t("模板：") + t + (r[0] > 0 ? L.t(" · SELECT 可撤销") : ""));
                                        flash(L.t("批量重命名：成功 ") + r[0] + L.t(" · 失败 ") + r[1]);
                                        Log.i(TAG, "batch rename tpl=" + t + " ok=" + r[0] + " fail=" + r[1]);
                                    }
                                });
                            }
                        }, "fm-batch-rename").start();
                    }
                    public void onCancel() {
                        FileBottomActivity bb = FileBottomActivity.inst;
                        if (bb != null) bb.hideTextInput();
                        show.showPreview(currentSel());
                    }
                });
    }

    private void promptMkdir() {
        final ConsoleView c = console();
        final FileBottomActivity b = FileBottomActivity.inst;
        if (c == null || b == null) return;
        if (c.dir == null) return;
        b.showTextInput(L.t("新建文件夹"), "", L.t("新文件夹名"), new TextInputView.Listener() {
            public void onConfirm(String n) {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideTextInput();
                if (FileOps.mkdir(c.dir, n)) {
                    File d = new File(c.dir, n);
                    LastOp op = new LastOp();
                    op.kind = 3;
                    op.created = d;
                    pushUndo(op);
                    c.reloadKeep();
                    c.selectPath(d.getAbsolutePath());
                    flash(L.t("已创建 ") + n + L.t(" · SELECT 可撤销"));
                } else {
                    flash(L.t("创建失败（名字为空、非法或已存在）"));
                }
            }
            public void onCancel() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideTextInput();
            }
        });
    }

    private void promptSearch() {
        final ConsoleView c = console();
        final FileBottomActivity b = FileBottomActivity.inst;
        if (c == null || b == null) return;
        b.showTextInput(L.t("搜索（当前目录内）"), "", L.t("关键字"), new TextInputView.Listener() {
            public void onConfirm(String q) {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideTextInput();
                if (q == null || q.trim().isEmpty()) return;
                overviewMode = false;
                c.startSearch(q.trim());
            }
            public void onCancel() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideTextInput();
                show.showPreview(currentSel());
            }
        });
    }

    /* ---------- v1.57：上屏左右分屏（左预览 + 右对侧匣） ---------- */

    private void syncSplit() {
        if (container == null || show == null || sidePane == null) return;
        int cw = container.getWidth(), ch = container.getHeight();
        if (cw <= 0 || ch <= 0) return;
        float dd = Ui.densPx(cw, ch);
        show.setDensOverride(dd);
        sidePane.setDens(dd);
        boolean want = show.isSplitPreview();
        if (want) {
            ConsoleView c = console();
            sidePane.ensureInit(c == null ? null : c.dir);
        }
        // v1.58/1.59：默认对侧匣在左 44% + 预览在右 56%；换边后对调；
        // 收起（全屏）时预览占满整屏，对侧匣缩成贴边细把手（约 26dp），点把手恢复分屏。
        int pw = Math.round(cw * 0.56f), sw = cw - pw;
        int hw = Math.max(44, Math.round(26 * dd));
        int showW, showL, sideW, sideLm;
        if (!want) {
            showW = cw; showL = 0; sideW = 0; sideLm = 0;
        } else if (sideCollapsed) {
            // 收起：预览尽量铺满（让出细把手宽度，避免把手盖住预览内容），把手贴原侧边
            showW = cw - hw;
            showL = sideLeft ? hw : 0;
            sideW = hw;
            sideLm = sideLeft ? 0 : cw - hw;
        } else {
            // 预览恒占 56%（pw），对侧匣占 44%（sw）；换边只是左右对调：
            // 侧匣在左 → 侧匣 [0,sw) + 预览 [sw,cw)；侧匣在右 → 预览 [0,pw) + 侧匣 [pw,cw)
            showW = pw;
            showL = sideLeft ? sw : 0;
            sideW = sw;
            sideLm = sideLeft ? 0 : pw;
        }
        if (splitNow == want && splitLw == showW && splitRw == sideW && splitShowX == showL
                && splitLeft == sideLeft && splitCollapsed == sideCollapsed) return;
        splitNow = want;
        splitLw = showW;
        splitRw = sideW;
        splitShowX = showL;
        splitLeft = sideLeft;
        splitCollapsed = sideCollapsed;
        FrameLayout.LayoutParams slp = (FrameLayout.LayoutParams) show.getLayoutParams();
        if (slp == null) slp = new FrameLayout.LayoutParams(showW, FrameLayout.LayoutParams.MATCH_PARENT);
        slp.gravity = Gravity.TOP | Gravity.LEFT;
        slp.width = showW;
        slp.height = FrameLayout.LayoutParams.MATCH_PARENT;
        slp.leftMargin = showL;
        slp.rightMargin = 0;
        show.setLayoutParams(slp);
        if (want) {
            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(sideW, FrameLayout.LayoutParams.MATCH_PARENT);
            plp.gravity = Gravity.TOP | Gravity.LEFT;
            plp.leftMargin = sideLm;
            if (sidePane.getParent() == null) container.addView(sidePane, plp);
            else sidePane.setLayoutParams(plp);
            sidePane.setVisibility(View.VISIBLE);
        } else {
            if (sidePane.getVisibility() != View.GONE) sidePane.setVisibility(View.GONE);
        }
        // v1.61：离开分屏预览 / 收起侧栏 / 侧栏不可用时，焦点自动回下屏
        if (sideFocus && (!want || sideCollapsed || !sidePane.isUsable())) exitSideFocus(false);
    }

    /** v1.59：「⤢ 全屏」/ 点细把手 —— 收起或恢复对侧匣（临时态，不写 prefs）。 */
    private void setSideCollapsed(boolean v) {
        if (sideCollapsed == v) return;
        sideCollapsed = v;
        if (v && sideFocus) exitSideFocus(false);
        if (sidePane != null) sidePane.setCollapsed(v);
        syncSplit();
        Log.i(TAG, "split collapsed=" + v);
    }

    /** v1.58：「⇄ 换边」——预览与对侧匣左右互换（记住选择，下次启动保持）。 */
    private void toggleSplitSide() {
        sideLeft = !sideLeft;
        try {
            getSharedPreferences("dualfile", MODE_PRIVATE).edit().putBoolean("side_left", sideLeft).apply();
        } catch (Throwable ignored) {}
        if (sidePane != null) sidePane.setSideLeft(sideLeft);
        syncSplit();
        Log.i(TAG, "split side left=" + sideLeft);
    }

    /** 右侧对侧匣当前是否可见可用（分屏预览中）。 */
    private boolean isSideActive() {
        return splitNow && sidePane != null && sidePane.getVisibility() == View.VISIBLE && sidePane.isUsable();
    }

    /** 目标目录短名：存储根用「内部存储 / TF卡」，普通目录用文件夹名。 */
    private String shortDir(File d) {
        if (d == null) return "";
        List<File> rs = FileOps.roots();
        for (File r : rs) if (r.getAbsolutePath().equals(d.getAbsolutePath())) return FileOps.volLabel(rs, r);
        String n = d.getName();
        return n == null || n.isEmpty() ? d.getAbsolutePath() : n;
    }

    /** 搬运目标校验：无效 / 源目录本身 / 自身或子目录 → 返回提示文案；可搬运返回 null。 */
    private String destProblem(File dest, List<File> src, File srcDir) {
        if (dest == null || !dest.isDirectory()) return L.t("目标目录无效");
        String dp = dest.getAbsolutePath();
        if (srcDir != null && dp.equals(srcDir.getAbsolutePath())) return L.t("不能选源目录本身，请换个文件夹");
        if (src != null) {
            for (File s : src) {
                if (s != null && s.isDirectory()) {
                    String sp = s.getAbsolutePath();
                    if (dp.equals(sp) || dp.startsWith(sp + "/")) return L.t("不能复制/移动到自身或其子目录");
                }
            }
        }
        return null;
    }

    /* ---------- 搬运：选目标 → 冲突 → 进度 → 结果 → 撤销 ---------- */

    /**
     * v1.35：按 L3(复制)/R3(移动) 或右栏复制/移动 → 选目标。
     * v1.57：上屏分屏预览时，右侧对侧匣当前目录就是默认目标，先弹小卡「复制/移动到对侧匣：xxx」（A 一步直达），
     * 第二项「换个位置…」回原来的选目录层；不在分屏预览（没有对侧匣）时直接进选目录层。
     */
    private void startTransferFlow(final boolean move) {
        final ConsoleView c = console();
        final FileBottomActivity b = FileBottomActivity.inst;
        if (c == null || b == null || transferring || targetMode) return;
        final List<File> picks = c.markedFiles();
        if (picks.isEmpty()) { flash(L.t("没有选中项")); return; }
        if (c.dir == null || !c.dir.isDirectory()) { flash(L.t("当前目录无效")); return; }
        final File srcDir = c.dir;
        if (isSideActive()) {
            final File sideDir = sidePane.currentDir();
            String[] labels = {
                    (move ? L.t("移动到对侧匣：") : L.t("复制到对侧匣：")) + shortDir(sideDir),
                    L.t("换个位置…")
            };
            String[] subs = {
                    sideDir.getAbsolutePath() + L.t("  ·  直接开始"),
                    L.t("自己选一个文件夹（内部存储 / TF 卡）")
            };
            b.showChoice(move ? L.t("移动到哪里？") : L.t("复制到哪里？"), labels, subs, 0, new ChoiceView.Listener() {
                public void onPick(int index) {
                    FileBottomActivity bb = FileBottomActivity.inst;
                    if (bb != null) bb.hideChoice();
                    if (index == 0) quickTransferToSide(move, picks, srcDir, sideDir);
                    else startTransferPicker(move);
                }
                public void onCancel() {
                    FileBottomActivity bb = FileBottomActivity.inst;
                    if (bb != null) bb.hideChoice();
                }
            });
            Log.i(TAG, "transfer choose side=" + sideDir.getAbsolutePath() + " move=" + move);
            return;
        }
        startTransferPicker(move);
    }

    /** 原选目录层流程（下屏全屏 TransferView + 上屏搬运确认页）。 */
    private void startTransferPicker(final boolean move) {
        final ConsoleView c = console();
        if (c == null) return;
        startTransferPickerSrc(move, c.markedFiles(), c.dir, c.dir);
    }

    /** v1.61：通用选目录层流程——源可以是下屏选中项，也可以是上屏对侧匣选中项；startDir 为选目录层起点。 */
    private void startTransferPickerSrc(final boolean move, final List<File> picks, final File srcDir, File startDir) {
        final ConsoleView c = console();
        final FileBottomActivity b = FileBottomActivity.inst;
        if (c == null || b == null || transferring || targetMode) return;
        if (picks == null || picks.isEmpty()) { flash(L.t("没有选中项")); return; }
        if (srcDir == null || !srcDir.isDirectory()) { flash(L.t("当前目录无效")); return; }
        final File sd = (startDir != null && startDir.isDirectory()) ? startDir : srcDir;
        quickSplitReturn = false;
        quickSplitFromSide = false;
        targetMode = true;
        targetMove = move;
        pendingSrc = picks;
        pendingSrcDir = srcDir;
        pendingDest = null;
        targetPreviewDir = sd;
        pendingBytes = 0;
        pendingBytesReady = false;
        overviewMode = false;
        c.setDeleteArmed(false);
        final List<File> src = picks;
        b.showTransfer(move, new ArrayList<>(picks), sd, new TransferView.Listener() {
            public void onNavigate(File dir) {
                if (!targetMode || dir == null) return;
                targetPreviewDir = dir;
                updateTargetShow();
            }
            public void onFinalConfirm(File dest) {
                if (targetMode) confirmTarget(dest);
            }
            public void onCancel() {
                if (targetMode) cancelTarget();
            }
        });
        updateTargetShow();
        new Thread(new Runnable() {
            public void run() {
                final long bytes = FileOps.totalSize(src);
                ui.post(new Runnable() {
                    public void run() {
                        if (targetMode && pendingSrc == src) {
                            pendingBytes = bytes;
                            pendingBytesReady = true;
                            FileBottomActivity bb = FileBottomActivity.inst;
                            if (bb != null) bb.setTransferSummary(bytes, true, FileOps.sizeText(bytes));
                            updateTargetShow();
                        }
                    }
                });
            }
        }, "fm-size").start();
        Log.i(TAG, "transfer flow start move=" + move + " items=" + picks.size());
    }

    /** v1.57：一步搬到对侧匣当前目录（校验 → 同名冲突才询问 → 进度 / 结果 / 撤销全走原流程）。 */
    private void quickTransferToSide(final boolean move, final List<File> picks, final File srcDir, final File dest) {
        if (transferring || targetMode) return;
        final ConsoleView c = console();
        if (c == null) return;
        String bad = destProblem(dest, picks, srcDir);
        if (bad != null) { flash(bad); Log.i(TAG, "quick transfer reject: " + bad); return; }
        boolean splitPrev = isSideActive() && !sideCollapsed;
        quickSplitReturn = splitPrev;
        quickSplitFromSide = splitPrev && sideFocus;
        targetMode = true;
        targetMove = move;
        pendingSrc = picks;
        pendingSrcDir = srcDir;
        pendingDest = dest;
        targetPreviewDir = dest;
        pendingBytes = 0;
        pendingBytesReady = false;
        overviewMode = false;
        c.setDeleteArmed(false);
        final List<File> srcRef = picks;
        new Thread(new Runnable() {
            public void run() {
                final long bytes = FileOps.totalSize(srcRef);
                ui.post(new Runnable() {
                    public void run() {
                        if (targetMode && pendingSrc == srcRef) pendingBytes = bytes;
                    }
                });
            }
        }, "fm-size").start();
        final int conflicts = FileOps.conflicts(picks, dest);
        Log.i(TAG, "quick transfer dest=" + dest.getAbsolutePath() + " move=" + move + " conflicts=" + conflicts);
        if (conflicts > 0) {
            String sample = "";
            for (File s : picks) {
                if (new File(dest, s.getName()).exists()) { sample = s.getName(); break; }
            }
            show.showMessage(L.t("目标已有同名文件"), L.t("共 ") + conflicts + L.t(" 项同名，例如：") + sample,
                    L.t("请在下屏选择处理方式"), Ui.MARK);
            final FileBottomActivity b = FileBottomActivity.inst;
            if (b != null) {
                b.showConflict(conflicts, sample, new ConflictView.Listener() {
                    public void onChoose(int policy) {
                        FileBottomActivity bb = FileBottomActivity.inst;
                        if (bb != null) bb.hideConflict();
                        if (targetMode && pendingDest != null) startTransferTo(pendingDest, policy);
                    }
                    public void onCancel() {
                        FileBottomActivity bb = FileBottomActivity.inst;
                        if (bb != null) bb.hideConflict();
                        if (targetMode) cancelTarget();
                    }
                });
            }
        } else {
            startTransferTo(dest, FileOps.POLICY_RENAME);
        }
    }

    private void updateTargetShow() {
        if (!targetMode) return;
        File dest = targetPreviewDir != null ? targetPreviewDir : pendingSrcDir;
        String size = pendingBytesReady ? FileOps.sizeText(pendingBytes) : L.t("统计中…");
        show.showTarget(targetMove, new ArrayList<>(pendingSrc), size, pendingBytes, pendingBytesReady, dest);
    }

    private void cancelTarget() {
        targetMode = false;
        pendingDest = null;
        targetPreviewDir = null;
        quickSplitReturn = false;
        quickSplitFromSide = false;
        FileBottomActivity b = FileBottomActivity.inst;
        if (b != null) b.hideTransfer();
        ConsoleView c = console();
        if (c != null) c.setMode(ConsoleView.MODE_NORMAL, null);
        show.showPreview(currentSel());
        flash(L.t("已取消搬运"));
    }

    /** 摘要页点了「确认复制 / 确认移动」后：校验 → 同名冲突 → 开始传输。 */
    private void confirmTarget(final File dest) {
        if (transferring || !targetMode) return;
        final ConsoleView c = console();
        if (c == null) return;
        if (dest == null || !dest.isDirectory()) { flash(L.t("目标目录无效")); return; }
        String destPath = dest.getAbsolutePath();
        String bad = destProblem(dest, pendingSrc, pendingSrcDir);
        if (bad != null) { flash(bad); return; }
        pendingDest = dest;
        final int conflicts = FileOps.conflicts(pendingSrc, dest);
        Log.i(TAG, "confirm target " + destPath + " conflicts=" + conflicts);
        if (conflicts > 0) {
            String sample = "";
            for (File s : pendingSrc) {
                if (new File(dest, s.getName()).exists()) { sample = s.getName(); break; }
            }
            show.showMessage(L.t("目标已有同名文件"), L.t("共 ") + conflicts + L.t(" 项同名，例如：") + sample,
                    L.t("请在下屏选择处理方式"), Ui.MARK);
            final FileBottomActivity b = FileBottomActivity.inst;
            if (b != null) {
                b.showConflict(conflicts, sample, new ConflictView.Listener() {
                    public void onChoose(int policy) {
                        FileBottomActivity bb = FileBottomActivity.inst;
                        if (bb != null) bb.hideConflict();
                        if (targetMode && pendingDest != null) startTransferTo(pendingDest, policy);
                    }
                    public void onCancel() {
                        FileBottomActivity bb = FileBottomActivity.inst;
                        if (bb != null) bb.hideConflict();
                        if (targetMode) updateTargetShow();
                        else show.showPreview(currentSel());
                    }
                });
            }
        } else {
            startTransferTo(dest, FileOps.POLICY_RENAME);
        }
    }

    private void startTransferTo(final File dest, final int policy) {
        final ConsoleView c = console();
        if (c == null || dest == null) return;
        final List<File> src = new ArrayList<>(pendingSrc);
        final boolean move = targetMove;
        final long estBytes = pendingBytes;
        targetMode = false;
        pendingDest = null;
        targetPreviewDir = null;
        FileBottomActivity b = FileBottomActivity.inst;
        if (b != null) b.hideTransfer();
        c.setMode(ConsoleView.MODE_NORMAL, null);
        c.setDeleteArmed(false);
        transferring = true;
        final long t0 = SystemClock.uptimeMillis();
        show.showProgress(move, 0, src.size(), "", 0, estBytes, 0, dest);
        flash((move ? L.t("正在移动 ") : L.t("正在复制 ")) + src.size() + L.t(" 项…"));
        new Thread(new Runnable() {
            public void run() {
                final long[] lastPost = {0};
                FileOps.Progress pg = new FileOps.Progress() {
                    public void onStart(int total, long tb) {}
                    public void onProgress(int doneItems, int total, long doneBytes, long tb, String name) {
                        long now = SystemClock.uptimeMillis();
                        if (now - lastPost[0] < 120) return;
                        lastPost[0] = now;
                        final long elapsed = Math.max(1, now - t0);
                        final long speed = doneBytes * 1000 / elapsed;
                        final int di = doneItems, dt = total;
                        final long dn = doneBytes, tn = tb;
                        final String nm = name;
                        ui.post(new Runnable() {
                            public void run() {
                                if (transferring) show.showProgress(move, di, dt, nm, dn, tn, speed, dest);
                            }
                        });
                    }
                    public void onDone(int ok, int skipped, int fail) {}
                };
                final FileOps.Result r = move
                        ? FileOps.move(src, dest, policy, pg)
                        : FileOps.copy(src, dest, policy, pg);
                final long cost = Math.max(1, SystemClock.uptimeMillis() - t0);
                final long bytes = r.ok > 0 ? FileOps.totalSizeOfPairs(r.pairs) : 0;
                ui.post(new Runnable() {
                    public void run() {
                        onTransferDone(move, src, dest, r, cost, bytes);
                    }
                });
            }
        }, "fm-transfer").start();
    }

    private void onTransferDone(boolean move, List<File> src, File dest, FileOps.Result r, long costMs, long bytes) {
        transferring = false;
        if (sidePane != null) sidePane.refresh();
        final ConsoleView c = console();
        if (c != null) {
            c.clearMarks();
            c.reloadKeep();
        }
        if (!r.pairs.isEmpty()) {
            LastOp op = new LastOp();
            op.kind = 0;
            op.move = move;
            op.pairs = r.pairs;
            pushUndo(op);
        }
        boolean ok = r.fail == 0 && r.ok > 0;
        // v1.62：分屏预览下的快速搬运成功完成后自动回到「对侧匣 + 预览」分屏，不再停留在全屏结果页
        if (quickSplitReturn && ok) {
            boolean fromSide = quickSplitFromSide;
            quickSplitReturn = false;
            quickSplitFromSide = false;
            overviewMode = false;
            show.showPreview(currentSel());
            if (fromSide && isSideActive() && !sideCollapsed && sidePane.hasEntries()) enterSideFocus(false);
            flash((move ? L.t("移动") : L.t("复制")) + " " + r.ok + "/" + src.size() + L.t(" 项"));
            Log.i(TAG, "transfer done (split return) move=" + move + " ok=" + r.ok + " skip=" + r.skipped + " fail=" + r.fail);
            return;
        }
        quickSplitReturn = false;
        quickSplitFromSide = false;
        String title = (move ? L.t("移动") : L.t("复制")) + (ok ? L.t("完成") : (r.ok > 0 ? L.t("部分完成") : L.t("失败")));
        String detail = L.t("共 ") + src.size() + L.t(" 项") + (!r.pairs.isEmpty() ? L.t(" · 可按 SELECT 撤销") : "");
        String hint = L.t("目标：") + dest.getAbsolutePath();
        overviewMode = false;
        show.showResult(ok, title, detail, hint,
                new String[]{L.t("成功"), L.t("跳过"), L.t("失败"), L.t("大小"), L.t("用时")},
                new String[]{r.ok + L.t(" 项"), r.skipped + L.t(" 项"), r.fail + L.t(" 项"), FileOps.sizeText(bytes),
                        String.format(java.util.Locale.ROOT, "%.1fs", costMs / 1000.0)},
                new int[]{Ui.OK, 0xFFE65100, Ui.BTN_DANGER, Ui.BTN_PRIMARY, 0xFF6A1B9A});
        flash((move ? L.t("移动") : L.t("复制")) + " " + r.ok + "/" + src.size() + L.t(" 项"));
        Log.i(TAG, "transfer done move=" + move + " ok=" + r.ok + " skip=" + r.skipped + " fail=" + r.fail);
    }

    /* ---------- ZIP 解压 / 压缩（v1.36：L2 操作面板 → 解压到… / 压缩为 ZIP） ---------- */

    /** v1.37：.zip 文件判定（按 A / 右侧整行按钮 / L2 解压到… 共用）。 */
    private static boolean isZipFile(File f) {
        return f != null && f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".zip");
    }

    /** 列表焦点按 A / 右侧整行按钮：ZIP 走解压到…流程（仿 MT 直接弹选项），其余走外部打开。 */
    private void openSelected() {
        ConsoleView c = console();
        if (c == null) return;
        File f = c.selectedFile();
        if (isZipFile(f)) { startUnzipFlow(); return; }
        openExternal();
    }

    /** 操作面板「解压 ZIP…」/ 按 A：光标须在 .zip 上；后台读取压缩包概况后弹出下屏二级菜单（v1.39：避免大包在 TF 卡上卡死主线程）。 */
    private void startUnzipFlow() {
        final ConsoleView c = console();
        final FileBottomActivity b = FileBottomActivity.inst;
        if (c == null || b == null) return;
        if (transferring || targetMode || zipBusy) { flash(L.t("请先完成当前任务")); return; }
        File f = c.selectedFile();
        if (!isZipFile(f)) {
            flash(L.t("请先把光标移到 ZIP 压缩包上"));
            return;
        }
        if (c.dir == null || !c.dir.isDirectory()) { flash(L.t("当前目录无效")); return; }
        final File src = f;
        final File base = c.dir;
        zipSrc = src;
        zipBaseDir = base;
        zipEntries = 0;
        zipUnpacked = 0;
        zipCharset = "UTF-8";
        zipCancelFlag = false;
        zipBusy = true;
        overviewMode = false;
        c.setDeleteArmed(false);
        b.showZipBusy(L.t("正在读取压缩包…"), L.t("取消"), zipCancelAction());
        b.setZipProgress("", 0, 0, 0, 0);
        flash(L.t("正在读取 ") + src.getName() + "…");
        Log.i(TAG, "unzip inspect " + src.getAbsolutePath());
        new Thread(new Runnable() {
            public void run() {
                final ZipOps.Info info = ZipOps.inspect(src, new ZipOps.Cancel() {
                    public boolean cancelled() { return zipCancelFlag; }
                });
                ui.post(new Runnable() {
                    public void run() {
                        if (!zipBusy) return;
                        zipBusy = false;
                        FileBottomActivity bb = FileBottomActivity.inst;
                        if (bb != null) bb.hideZip();
                        if (zipCancelFlag || (info != null && info.cancelled)) {
                            zipCancelFlag = false;
                            flash(L.t("已取消读取压缩包"));
                            return;
                        }
                        if (info == null || info.error != null) {
                            flash(L.t("无法读取压缩包：") + (info == null ? L.t("未知错误") : info.error));
                            return;
                        }
                        zipEntries = info.entries;
                        zipUnpacked = info.unpacked;
                        zipCharset = info.charset;
                        showZipMenuOverlay();
                        flash(L.t("解压 ") + src.getName() + L.t(" · 选一种方式"));
                        Log.i(TAG, "unzip menu " + src.getAbsolutePath() + " entries=" + info.entries
                                + " unpacked=" + info.unpacked + " cs=" + info.charset);
                    }
                });
            }
        }, "fm-zip-inspect").start();
    }

    /** 弹出（或重弹）ZIP 二级菜单；选项名称仿 Windows 右键菜单，好理解。v1.57：分屏时多一项「解压到对侧匣」。 */
    private void showZipMenuOverlay() {
        final FileBottomActivity b = FileBottomActivity.inst;
        if (b == null || zipSrc == null || zipBaseDir == null) return;
        String folder = ZipOps.folderNameOf(zipSrc.getName());
        final File sideDir = isSideActive() ? sidePane.currentDir() : null;
        boolean hasSide = sideDir != null && sideDir.isDirectory();
        List<String> kinds = new ArrayList<String>();
        List<String> labelList = new ArrayList<String>();
        List<String> subList = new ArrayList<String>();
        kinds.add("here");
        labelList.add(L.t("解压到当前文件夹"));
        subList.add(L.t("不新建文件夹，直接散开放进当前目录"));
        kinds.add("folder");
        labelList.add(L.t("解压到「") + folder + "」");
        subList.add(L.t("新建同名文件夹，解压内容都在里面（推荐）"));
        if (hasSide) {
            kinds.add("side");
            labelList.add(L.t("解压到对侧匣：") + shortDir(sideDir));
            subList.add(sideDir.getAbsolutePath());
        }
        kinds.add("pick");
        labelList.add(L.t("解压到…"));
        subList.add(L.t("自己选一个文件夹（内部存储 / TF 卡）"));
        kinds.add("open");
        labelList.add(L.t("用其它应用打开…"));
        subList.add(L.t("交给手机里已安装的应用处理"));
        zipMenuKinds = kinds.toArray(new String[0]);
        String[] labels = labelList.toArray(new String[0]);
        String[] subs = subList.toArray(new String[0]);
        zipMenuOpen = true;
        b.showZipMenu(zipSrc.getName(), zipEntries + L.t(" 项 · ") + FileOps.sizeText(zipUnpacked),
                labels, subs, new ZipMenuView.Listener() {
                    public void onPick(int index) { onZipMenuPick(index); }
                    public void onCancel() { cancelZipMenu(); }
                });
    }

    private void hideZipMenuOverlay() {
        zipMenuOpen = false;
        FileBottomActivity b = FileBottomActivity.inst;
        if (b != null) b.hideZipMenu();
    }

    private void cancelZipMenu() {
        hideZipMenuOverlay();
        zipCancelFlag = false;
        show.showPreview(currentSel());
        flash(L.t("已取消解压"));
    }

    /** 二级菜单选项：here 当前文件夹 / folder 同名文件夹 / side 对侧匣 / pick 解压到…（选目录）/ open 用其它应用打开。 */
    private void onZipMenuPick(int idx) {
        if (!zipMenuOpen || zipSrc == null || zipBaseDir == null) return;
        String kind = (zipMenuKinds != null && idx >= 0 && idx < zipMenuKinds.length) ? zipMenuKinds[idx] : "";
        if ("here".equals(kind)) {
            final File dir = zipBaseDir;
            hideZipMenuOverlay();
            beginZipExtractTo(dir);
        } else if ("folder".equals(kind)) {
            final File dir = new File(zipBaseDir, ZipOps.folderNameOf(zipSrc.getName()));
            hideZipMenuOverlay();
            beginZipExtractTo(dir);
        } else if ("side".equals(kind)) {
            File dir = sidePane == null ? null : sidePane.currentDir();
            hideZipMenuOverlay();
            if (dir == null || !dir.isDirectory()) { zipFail(L.t("对侧匣目录不可用")); return; }
            Log.i(TAG, "unzip side -> " + dir.getAbsolutePath());
            beginZipExtractTo(dir);
        } else if ("pick".equals(kind)) {
            hideZipMenuOverlay();
            pickZipOtherDir();
        } else if ("open".equals(kind)) {
            final File f = zipSrc;
            hideZipMenuOverlay();
            openExternal(f);
        }
    }

    /** 「解压到…」：复用搬运选目录层只选目录，选定后直接解进该目录；取消回菜单。 */
    private void pickZipOtherDir() {
        final FileBottomActivity b = FileBottomActivity.inst;
        if (b == null || zipBaseDir == null) return;
        b.showTransferPick(zipBaseDir, L.t("解压到…"), L.t("解压到这里"), new TransferView.Listener() {
            public void onNavigate(File dir) {}
            public void onFinalConfirm(File dest) {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideTransfer();
                if (zipBusy || dest == null) return;
                Log.i(TAG, "unzip other -> " + dest.getAbsolutePath());
                beginZipExtractTo(dest);
            }
            public void onCancel() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideTransfer();
                showZipMenuOverlay();   // 取消选目录 → 回到二级菜单
            }
        });
    }

    /** 校验目标目录 / 空间 → 同名冲突一次询问（全部适用）→ 开始解压。v1.39：空间与冲突检查也放后台，TF 卡大包不再卡死。 */
    private void beginZipExtractTo(final File dest) {
        if (zipBusy || zipSrc == null || dest == null) return;
        final File src = zipSrc;
        final String cs = zipCharset;
        final long needBytes = zipUnpacked;
        File parent = dest.getParentFile();
        if (parent == null || (!dest.isDirectory() && !parent.isDirectory())) {
            zipFail(L.t("解压位置无效：") + dest.getAbsolutePath());
            return;
        }
        if (dest.exists() && !dest.isDirectory()) {
            zipFail(L.t("目标位置已有同名文件：") + dest.getName());
            return;
        }
        zipBusy = true;
        zipCancelFlag = false;
        FileBottomActivity b = FileBottomActivity.inst;
        if (b != null) {
            b.showZipBusy(L.t("正在检查目标文件夹…"), L.t("取消"), zipCancelAction());
            b.setZipProgress("", 0, 0, 0, 0);
        }
        Log.i(TAG, "unzip check " + dest.getAbsolutePath() + " entries=" + zipEntries);
        new Thread(new Runnable() {
            public void run() {
                final long avail = FileOps.disk(dest.isDirectory() ? dest : dest.getParentFile())[2];
                final String[] sample = new String[1];
                final int cf = ZipOps.countConflicts(src, dest, cs, sample, new ZipOps.Cancel() {
                    public boolean cancelled() { return zipCancelFlag; }
                });
                final String smp = sample[0] == null ? "" : sample[0];
                ui.post(new Runnable() {
                    public void run() {
                        if (!zipBusy) return;
                        zipBusy = false;
                        FileBottomActivity bb = FileBottomActivity.inst;
                        if (bb != null) bb.hideZip();
                        if (zipCancelFlag) {
                            zipCancelFlag = false;
                            flash(L.t("已取消解压"));
                            return;
                        }
                        if (avail > 0 && needBytes > avail) {
                            zipFail(L.t("空间不足：解压需要 ") + FileOps.sizeText(needBytes) + L.t("，剩余 ") + FileOps.sizeText(avail));
                            return;
                        }
                        if (cf > 0) {
                            show.showMessage(L.t("解压遇到同名文件"), L.t("共 ") + cf + L.t(" 项同名，例如：") + smp,
                                    L.t("请在下屏选择处理方式（对全部同名生效）"), Ui.MARK);
                            final FileBottomActivity b2 = FileBottomActivity.inst;
                            if (b2 != null) {
                                b2.showConflictMode(1, cf, smp, new ConflictView.Listener() {
                                    public void onChoose(int policy) {
                                        FileBottomActivity bb2 = FileBottomActivity.inst;
                                        if (bb2 != null) bb2.hideConflict();
                                        if (!zipBusy) startZipExtract(dest, policy);
                                    }
                                    public void onCancel() {
                                        FileBottomActivity bb2 = FileBottomActivity.inst;
                                        if (bb2 != null) bb2.hideConflict();
                                        showZipMenuOverlay();
                                    }
                                });
                            }
                        } else {
                            startZipExtract(dest, FileOps.POLICY_RENAME);
                        }
                    }
                });
            }
        }, "fm-zip-check").start();
    }

    /** 校验失败：不离开流程，重弹二级菜单并在底栏红字提示，方便改选其它选项。 */
    private void zipFail(String msg) {
        flash(msg);
        Log.i(TAG, "unzip reject: " + msg);
        if (zipSrc != null && zipBaseDir != null) {
            showZipMenuOverlay();
            FileBottomActivity b = FileBottomActivity.inst;
            if (b != null) b.setZipMenuError(msg);
        }
    }

    private Runnable zipCancelAction() {
        return new Runnable() {
            public void run() {
                if (zipBusy) { zipCancelFlag = true; flash(L.t("正在取消…")); }
            }
        };
    }

    private void startZipExtract(final File dest, final int policy) {
        if (zipBusy || zipSrc == null || dest == null) return;
        final File src = zipSrc;
        final String cs = zipCharset;
        final long totalBytes = zipUnpacked;
        zipMenuOpen = false;
        FileBottomActivity b = FileBottomActivity.inst;
        if (b != null) {
            b.hideZipMenu();
            b.hideConflict();
            b.showZipProgress(false, zipCancelAction());
            b.setZipProgress("", 0, 0, 0, totalBytes);
        }
        zipBusy = true;
        zipCancelFlag = false;
        overviewMode = false;
        zipLastSrc = src;
        zipLastDest = dest;
        zipLastPolicy = policy;
        zipLastCharset = cs;
        final long t0 = SystemClock.uptimeMillis();
        show.showMessage(L.t("正在解压…"), src.getName() + " → " + dest.getAbsolutePath(), L.t("下屏显示进度，B 可取消"), Ui.BTN_PRIMARY);
        flash(L.t("正在解压 ") + src.getName() + "…");
        new Thread(new Runnable() {
            public void run() {
                final long[] last = {0};
                ZipOps.Progress pg = new ZipOps.Progress() {
                    public void onProgress(int done, int total, long doneBytes, long tb, String name) {
                        long now = SystemClock.uptimeMillis();
                        if (now - last[0] < 120) return;
                        last[0] = now;
                        final int di = done, dt = total;
                        final long dn = doneBytes, tn = tb;
                        final String nm = name;
                        ui.post(new Runnable() {
                            public void run() {
                                if (!zipBusy) return;
                                FileBottomActivity bb = FileBottomActivity.inst;
                                if (bb != null) bb.setZipProgress(nm, di, dt, dn, tn);
                            }
                        });
                    }
                };
                final ZipOps.Result r = ZipOps.extract(src, dest, policy, cs, totalBytes, pg, new ZipOps.Cancel() {
                    public boolean cancelled() { return zipCancelFlag; }
                });
                final long cost = Math.max(1, SystemClock.uptimeMillis() - t0);
                ui.post(new Runnable() {
                    public void run() { onZipDone(false, src, dest, r, cost); }
                });
            }
        }, "fm-unzip").start();
        Log.i(TAG, "unzip start " + src.getAbsolutePath() + " -> " + dest.getAbsolutePath()
                + " policy=" + policy + " cs=" + cs);
    }

    /** 操作面板「压缩为 ZIP」：先输包名（默认按选中项生成），同名再问，输出到当前目录。 */
    private void promptCompress() {
        final ConsoleView c = console();
        final FileBottomActivity b = FileBottomActivity.inst;
        if (c == null || b == null || transferring || targetMode || zipBusy) return;
        if (c.dir == null || !c.dir.isDirectory()) { flash(L.t("当前目录无效")); return; }
        final List<File> picks = c.markedFiles();
        if (picks.isEmpty()) { flash(L.t("没有选中项")); return; }
        final String def = ZipOps.defaultZipName(picks, c.dir);
        b.showTextInput(L.t("压缩为 ZIP"), def, L.t("保存到当前目录，可改包名"), new TextInputView.Listener() {
            public void onConfirm(String name) {
                final FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideTextInput();
                String n = name == null ? "" : name.trim();
                if (n.isEmpty()) n = def;
                if (n.indexOf('/') >= 0 || n.indexOf('\\') >= 0 || n.startsWith(".")) {
                    flash(L.t("名字非法（不能含 / 或 \\，不能以 . 开头）"));
                    return;
                }
                if (!n.toLowerCase(Locale.ROOT).endsWith(".zip")) n = n + ".zip";
                final String fname = n;
                final File out = new File(c.dir, fname);
                if (picks.size() == 1 && picks.get(0).getAbsolutePath().equals(out.getAbsolutePath())) {
                    flash(L.t("不能用压缩包自己作为来源"));
                    return;
                }
                if (out.exists()) {
                    show.showMessage(L.t("同名压缩包已存在"), L.t("已有：") + fname, L.t("请在下屏选择处理方式"), Ui.MARK);
                    if (bb != null) {
                        bb.showConflictMode(2, 1, fname, new ConflictView.Listener() {
                            public void onChoose(int policy) {
                                FileBottomActivity b2 = FileBottomActivity.inst;
                                if (b2 != null) b2.hideConflict();
                                if (policy == FileOps.POLICY_SKIP) { flash(L.t("已取消压缩")); return; }
                                File target = out;
                                if (policy == FileOps.POLICY_RENAME) target = ZipOps.uniqueName(c.dir, fname);
                                startZipCompress(picks, target);
                            }
                            public void onCancel() {
                                FileBottomActivity b2 = FileBottomActivity.inst;
                                if (b2 != null) b2.hideConflict();
                                flash(L.t("已取消压缩"));
                            }
                        });
                    }
                } else {
                    startZipCompress(picks, out);
                }
            }
            public void onCancel() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideTextInput();
            }
        });
    }

    private void startZipCompress(final List<File> picks, final File outZip) {
        if (zipBusy || outZip == null) return;
        FileBottomActivity b = FileBottomActivity.inst;
        if (b == null) return;
        b.showZipProgress(true, zipCancelAction());
        b.setZipProgress("", 0, 0, 0, 0);
        zipBusy = true;
        zipCancelFlag = false;
        overviewMode = false;
        zipLastPicks = new ArrayList<File>(picks);
        final long t0 = SystemClock.uptimeMillis();
        show.showMessage(L.t("正在压缩…"), outZip.getName() + L.t(" ← 共 ") + picks.size() + L.t(" 项"), L.t("下屏显示进度，B 可取消"), Ui.BTN_PRIMARY);
        flash(L.t("正在压缩 ") + outZip.getName() + "…");
        new Thread(new Runnable() {
            public void run() {
                final long[] last = {0};
                ZipOps.Progress pg = new ZipOps.Progress() {
                    public void onProgress(int done, int total, long doneBytes, long tb, String name) {
                        long now = SystemClock.uptimeMillis();
                        if (now - last[0] < 120) return;
                        last[0] = now;
                        final int di = done, dt = total;
                        final long dn = doneBytes, tn = tb;
                        final String nm = name;
                        ui.post(new Runnable() {
                            public void run() {
                                if (!zipBusy) return;
                                FileBottomActivity bb = FileBottomActivity.inst;
                                if (bb != null) bb.setZipProgress(nm, di, dt, dn, tn);
                            }
                        });
                    }
                };
                final ZipOps.Result r = ZipOps.compress(picks, outZip, pg, new ZipOps.Cancel() {
                    public boolean cancelled() { return zipCancelFlag; }
                });
                final long cost = Math.max(1, SystemClock.uptimeMillis() - t0);
                ui.post(new Runnable() {
                    public void run() { onZipDone(true, null, outZip, r, cost); }
                });
            }
        }, "fm-zip").start();
        Log.i(TAG, "zip start " + outZip.getAbsolutePath() + " items=" + picks.size());
    }

    private void onZipDone(boolean compress, File src, File dest, ZipOps.Result r, long costMs) {
        zipBusy = false;
        if (sidePane != null) sidePane.refresh();
        zipMenuOpen = false;
        zipCancelFlag = false;
        FileBottomActivity b = FileBottomActivity.inst;
        if (b != null) { b.hideZipMenu(); b.hideZip(); b.hideConflict(); }
        ConsoleView c = console();
        if (c != null) c.reloadKeep();
        boolean ok = !r.cancelled && r.error == null && r.fail == 0 && r.ok > 0;
        String title;
        if (r.cancelled) title = compress ? L.t("已取消压缩") : L.t("已取消解压");
        else title = (compress ? L.t("压缩") : L.t("解压")) + (ok ? L.t("完成") : (r.ok > 0 ? L.t("部分完成") : L.t("失败")));
        String detail = L.t("成功 ") + r.ok + L.t(" 项 · 跳过 ") + r.skipped + L.t(" 项 · 失败 ") + r.fail + L.t(" 项");
        if (r.error != null) detail += "（" + r.error + "）";
        String hint = (compress ? L.t("生成：") : L.t("目标：")) + dest.getAbsolutePath();
        // v1.47：解压（未覆盖旧文件时）可撤销——删掉本次新建的文件；压缩可撤销——删掉刚生成的压缩包
        boolean undoable = false;
        if (ok && !compress && !r.overwrote && !r.created.isEmpty()) {
            LastOp op = new LastOp();
            op.kind = 5;
            op.zip = r;
            op.zipSrc = zipLastSrc != null ? zipLastSrc : src;
            op.zipDest = zipLastDest != null ? zipLastDest : dest;
            op.zipPolicy = zipLastPolicy;
            op.zipCharset = zipLastCharset;
            op.desc = L.t("解压 ") + src.getName() + " → " + dest.getName();
            pushUndo(op);
            undoable = true;
        } else if (ok && compress && dest != null && dest.isFile()) {
            LastOp op = new LastOp();
            op.kind = 6;
            op.created = dest;
            op.zipPicks = zipLastPicks == null ? null : new ArrayList<File>(zipLastPicks);
            op.desc = L.t("压缩 ") + dest.getName();
            pushUndo(op);
            undoable = true;
        }
        if (undoable) hint += L.t(" · SELECT 可撤销");
        overviewMode = false;
        show.showResult(ok, title, detail, hint,
                new String[]{L.t("成功"), L.t("跳过"), L.t("失败"), L.t("大小"), L.t("用时")},
                new String[]{r.ok + L.t(" 项"), r.skipped + L.t(" 项"), r.fail + L.t(" 项"), FileOps.sizeText(r.bytes),
                        String.format(Locale.ROOT, "%.1fs", costMs / 1000.0)},
                new int[]{Ui.OK, 0xFFE65100, Ui.BTN_DANGER, Ui.BTN_PRIMARY, 0xFF6A1B9A});
        flash(title + (r.ok > 0 ? " · " + r.ok + L.t(" 项") : ""));
        Log.i(TAG, (compress ? "zip" : "unzip") + " done ok=" + r.ok + " skip=" + r.skipped + " fail=" + r.fail
                + " cancel=" + r.cancelled + " bytes=" + r.bytes + (r.error != null ? " err=" + r.error : ""));
    }

    /* ---------- 删除（两段确认） ---------- */

    private void requestDelete() {
        final ConsoleView c = console();
        if (c == null || transferring) return;
        List<File> picks = c.markedFiles();
        if (picks.isEmpty()) { flash(L.t("没有选中项")); return; }
        pendingDelete = picks;
        deleteConfirm = true;
        overviewMode = false;
        c.setDeleteArmed(true);
        c.focusDeleteConfirm();   // 焦点落到右侧「确认删除」，此时按 A 即确认
        show.showMessage(L.t("删除 ") + picks.size() + L.t(" 项？"), L.t("删除后不可恢复"),
                L.t("按 A 或点「确认删除」执行 · B 取消"), Ui.BTN_DANGER);
        ui.postDelayed(new Runnable() {
            public void run() { if (deleteConfirm) cancelDelete(); }
        }, 8000);
        Log.i(TAG, "delete armed items=" + picks.size());
    }

    private void cancelDelete() {
        deleteConfirm = false;
        pendingDelete = null;
        ConsoleView c = console();
        if (c != null) { c.setDeleteArmed(false); c.focusList(); }
        overviewMode = false;
        show.showPreview(currentSel());
    }

    private void doDelete() {
        final ConsoleView c = console();
        final List<File> picks = pendingDelete;
        deleteConfirm = false;
        pendingDelete = null;
        if (c != null) c.setDeleteArmed(false);
        if (picks == null || picks.isEmpty()) return;
        transferring = true;
        final File loc = c == null ? null : c.dir;
        final long t0 = SystemClock.uptimeMillis();
        final FileOps.Progress pg = batchProgress(2, loc, t0);
        show.showOpProgress(2, 0, 0, "", 0, loc);
        flash(L.t("正在删除 ") + picks.size() + L.t(" 项…"));
        new Thread(new Runnable() {
            public void run() {
                final int ok = FileOps.delete(picks, pg);
                final long cost = Math.max(1, SystemClock.uptimeMillis() - t0);
                ui.post(new Runnable() {
                    public void run() {
                        transferring = false;
                        if (c != null) {
                            c.clearMarks();
                            c.reloadKeep();
                        }
                        onDeleteDone(ok, picks.size());
                        Log.i(TAG, "delete done ok=" + ok + " total=" + picks.size() + " cost=" + cost);
                    }
                });
            }
        }, "fm-delete").start();
    }

    /** v1.40：删除 / 撤销共用的上屏进度回调（120ms 节流；速度=项/秒，扫描阶段 total=0）。 */
    private FileOps.Progress batchProgress(final int kind, final File loc, final long t0) {
        return new FileOps.Progress() {
            long lastUi, lastT = t0;
            int lastDone = -1, speed;

            public synchronized void onStart(final int total, long tb) {
                lastDone = -1;
                lastT = SystemClock.uptimeMillis();
                lastUi = 0;
                ui.post(new Runnable() {
                    public void run() {
                        if (transferring) show.showOpProgress(kind, 0, total, "", 0, loc);
                    }
                });
            }

            public synchronized void onProgress(final int done, final int total, long dB, long tb, final String name) {
                long now = SystemClock.uptimeMillis();
                if (now - lastUi < 120) return;
                lastUi = now;
                if (total > 0) {
                    if (lastDone >= 0 && now > lastT && done > lastDone) {
                        speed = (int) Math.max(1, (long) (done - lastDone) * 1000 / (now - lastT));
                    }
                    lastDone = done;
                    lastT = now;
                }
                final int sp = speed, dt = total, dn = done;
                ui.post(new Runnable() {
                    public void run() {
                        if (transferring) show.showOpProgress(kind, dn, dt, name, sp, loc);
                    }
                });
            }

            public void onDone(int ok, int skipped, int fail) {}
        };
    }

    private void onDeleteDone(int ok, int total) {
        clearUndo();   // 删除不可撤销；清空历史，避免撤销引用已删文件
        overviewMode = false;
        show.showResult(ok == total, L.t("已删除 ") + ok + L.t(" 项"),
                (total - ok > 0 ? L.t("失败 ") + (total - ok) + L.t(" 项") : L.t("操作完成")),
                L.t("选文件继续浏览"));
        flash(L.t("已删除 ") + ok + L.t(" 项"));
    }

    /* ---------- 撤销上次搬运 ---------- */

    private static String lastOpDesc(LastOp op) {
        if (op == null) return "";
        switch (op.kind) {
            case 0:
                return (op.move ? L.t("移动 ") : L.t("复制 ")) + (op.pairs == null ? 0 : op.pairs.size()) + L.t(" 项");
            case 1:
                return L.t("重命名 → ") + op.desc;
            case 2:
                return L.t("批量重命名 ") + (op.pairs == null ? 0 : op.pairs.size()) + L.t(" 项");
            case 3:
                return L.t("新建文件夹 ") + (op.created == null ? "" : op.created.getName());
            case 4:
                return L.t("新建文本 ") + (op.created == null ? "" : op.created.getName());
            case 5:
                return L.t("解压出 ") + (op.zip == null ? 0 : op.zip.created.size()) + L.t(" 个文件");
            case 6:
                return L.t("压缩生成 ") + (op.created == null ? "" : op.created.getName());
            default:
                return "";
        }
    }

    private void requestUndo() {
        if (undoStack.isEmpty()) { flash(L.t("没有可撤销的操作")); return; }
        if (transferring || targetMode || zipBusy) { flash(L.t("请先完成当前任务")); return; }
        final int step = undoStack.size();
        final LastOp op = undoStack.get(step - 1);
        undoConfirm = true;
        overviewMode = false;
        String title, detail;
        switch (op.kind) {
            case 0:
                title = L.t("撤销上次") + (op.move ? L.t("移动") : L.t("复制")) + "？";
                detail = (op.move ? L.t("把搬走的 ") : L.t("删除刚复制出的 "))
                        + (op.pairs == null ? 0 : op.pairs.size()) + L.t(" 项");
                break;
            case 1:
                title = L.t("撤销重命名？");
                detail = L.t("改回原名：") + (op.pairs != null && !op.pairs.isEmpty()
                        ? op.pairs.get(0)[0].getName() : "");
                break;
            case 2:
                title = L.t("撤销批量重命名？");
                detail = L.t("把 ") + (op.pairs == null ? 0 : op.pairs.size()) + L.t(" 项改回原名");
                break;
            case 3:
                title = L.t("撤销新建文件夹？");
                detail = L.t("删除刚建的文件夹：") + (op.created == null ? "" : op.created.getName());
                break;
            case 4:
                title = L.t("撤销新建文本？");
                detail = L.t("删除刚建的文件：") + (op.created == null ? "" : op.created.getName());
                break;
            case 5:
                title = L.t("撤销解压？");
                detail = L.t("删除刚解压出的 ") + (op.zip == null ? 0 : op.zip.created.size())
                        + L.t(" 个文件（同名覆盖的旧文件无法恢复）");
                if (op.zip != null && op.zip.created.isEmpty()) {
                    flash(L.t("没有可撤销的新建文件"));
                    undoStack.remove(step - 1);
                    undoConfirm = false;
                    refreshActionPanel();
                    return;
                }
                break;
            case 6:
                title = L.t("撤销压缩？");
                detail = L.t("删除刚生成的压缩包：") + (op.created == null ? "" : op.created.getName());
                break;
            default:
                flash(L.t("没有可撤销的操作"));
                return;
        }
        String more = step > 1 ? L.t(" · 之后还可撤 ") + (step - 1) + L.t(" 步") : "";
        String hint = L.t("按 A 或 SELECT 确认 · B 取消") + (redoStack.isEmpty() ? "" : L.t(" · 可重做 ") + redoStack.size() + L.t(" 步"));
        show.showMessage(title, detail + more, hint, Ui.ACCENT);
    }

    private void doUndo() {
        if (undoStack.isEmpty()) { undoConfirm = false; flash(L.t("没有可撤销的操作")); return; }
        final LastOp op = undoStack.remove(undoStack.size() - 1);
        final ConsoleView c = console();
        transferring = true;
        final File loc = c == null ? null : c.dir;
        final long t0 = SystemClock.uptimeMillis();
        final int kind = op.kind;
        refreshActionPanel();
        show.showOpProgress(3, 0, 0, "", 0, loc);
        flash(kind == 0 ? (op.move ? L.t("正在撤销移动…") : L.t("正在撤销复制…")) : L.t("正在撤销…"));
        new Thread(new Runnable() {
            public void run() {
                int ok = 0, total = 0;
                if (kind == 0) {
                    final FileOps.Progress pg = batchProgress(3, loc, t0);
                    total = op.pairs == null ? 0 : op.pairs.size();
                    pg.onStart(total, 0);
                    ok = FileOps.undo(op.pairs, op.move, pg);
                } else if (kind == 1 || kind == 2) {
                    List<File[]> ps = op.pairs;
                    if (ps != null) {
                        total = ps.size();
                        for (int i = ps.size() - 1; i >= 0; i--) {
                            File[] p = ps.get(i);
                            if (p[0] == null || p[1] == null) continue;
                            if (p[0].exists()) continue;               // 原路径已被占用则跳过
                            if (p[1].renameTo(p[0])) ok++;
                        }
                    }
                } else if (kind == 3 || kind == 4 || kind == 6) {
                    total = 1;
                    if (op.created != null && op.created.exists()) {
                        if (kind == 4 || kind == 6) {
                            if (op.created.delete()) ok = 1;
                        } else {
                            String[] ch = op.created.list();
                            if (ch != null && ch.length == 0 && op.created.delete()) ok = 1;
                        }
                    }
                } else if (kind == 5) {
                    total = op.zip == null ? 0 : op.zip.created.size();
                    if (op.zip != null) ok = ZipOps.removeCreated(op.zip);
                }
                final int fok = ok, ftotal = total;
                final long cost = Math.max(1, SystemClock.uptimeMillis() - t0);
                ui.post(new Runnable() {
                    public void run() {
                        transferring = false;
                        if (c != null) c.reloadKeep();
                        overviewMode = false;
                        boolean all = ftotal > 0 && fok == ftotal;
                        if (fok > 0) {
                            redoStack.add(op);
                            while (redoStack.size() > UNDO_MAX) redoStack.remove(0);
                        }
                        refreshActionPanel();
                        show.showResult(all, L.t("已撤销 ") + fok + L.t(" 项"),
                                all ? L.t("已恢复到操作前状态") : L.t("部分项未能撤销（可能已被改动）"),
                                fok > 0
                                        ? L.t("SELECT 可继续撤销（剩 ") + undoStack.size() + L.t(" 步）· 面板「重做」可恢复")
                                        : L.t("选文件继续浏览"));
                        flash(L.t("已撤销 ") + fok + L.t(" 项") + (fok > 0 ? L.t(" · 可重做") : ""));
                        Log.i(TAG, "undo done kind=" + kind + " ok=" + fok + "/" + ftotal + " cost=" + cost
                                + " undoLeft=" + undoStack.size() + " redo=" + redoStack.size());
                    }
                });
            }
        }, "fm-undo").start();
    }

    /** v1.48：重做最近一次撤销（面板「重做操作」；无可重做时提示）。 */
    private void requestRedo() {
        if (redoStack.isEmpty()) { flash(L.t("没有可重做的操作")); return; }
        if (transferring || targetMode || zipBusy) { flash(L.t("请先完成当前任务")); return; }
        doRedo();
    }

    private void doRedo() {
        if (redoStack.isEmpty()) { flash(L.t("没有可重做的操作")); return; }
        final LastOp op = redoStack.remove(redoStack.size() - 1);
        final int kind = op.kind;
        final ConsoleView c = console();
        transferring = true;
        overviewMode = false;
        final File loc = c == null ? null : c.dir;
        final long t0 = SystemClock.uptimeMillis();
        refreshActionPanel();
        show.showOpProgress(3, 0, 0, "", 0, loc);
        flash(L.t("正在重做（") + lastOpDesc(op) + "）…");
        new Thread(new Runnable() {
            public void run() {
                int ok = 0, total = 0;
                if (kind == 0) {
                    List<File[]> ps = op.pairs;
                    total = ps == null ? 0 : ps.size();
                    if (ps != null) {
                        for (File[] pr : ps) {
                            if (pr == null || pr.length < 2 || pr[0] == null || pr[1] == null) continue;
                            File src = pr[0], dst = pr[1];
                            if (!src.exists() || dst.exists()) continue;
                            File parent = dst.getParentFile();
                            if (parent != null && !parent.exists()) parent.mkdirs();
                            boolean done;
                            if (op.move) {
                                done = src.renameTo(dst);
                                if (!done) {
                                    done = FileOps.copyTo(src, dst)
                                            && FileOps.delete(java.util.Collections.singletonList(src), null) > 0;
                                }
                            } else {
                                done = FileOps.copyTo(src, dst);
                            }
                            if (done) ok++;
                        }
                    }
                } else if (kind == 1 || kind == 2) {
                    List<File[]> ps = op.pairs;
                    if (ps != null) {
                        total = ps.size();
                        for (File[] pr : ps) {
                            if (pr == null || pr.length < 2 || pr[0] == null || pr[1] == null) continue;
                            if (pr[0].exists() && !pr[1].exists() && pr[0].renameTo(pr[1])) ok++;
                        }
                    }
                } else if (kind == 3) {
                    total = 1;
                    if (op.created != null && (op.created.mkdirs() || op.created.isDirectory())) ok = 1;
                } else if (kind == 4) {
                    total = 1;
                    if (op.created != null && !op.created.exists()) {
                        java.io.FileOutputStream fo = null;
                        try {
                            File par = op.created.getParentFile();
                            if (par != null && !par.exists()) par.mkdirs();
                            fo = new java.io.FileOutputStream(op.created);
                            ok = 1;
                        } catch (Throwable ignored) {
                        } finally {
                            if (fo != null) try { fo.close(); } catch (Throwable ignored) {}
                        }
                    }
                } else if (kind == 5) {
                    total = 1;
                    if (op.zipSrc != null && op.zipDest != null && op.zipSrc.isFile()) {
                        ZipOps.Result nr = ZipOps.extract(op.zipSrc, op.zipDest, op.zipPolicy, op.zipCharset,
                                -1, null, null);
                        if (!nr.cancelled && nr.error == null && nr.fail == 0 && nr.ok > 0) {
                            ok = 1;
                            op.zip = nr;
                        }
                    }
                } else if (kind == 6) {
                    total = 1;
                    if (op.zipPicks != null && !op.zipPicks.isEmpty() && op.created != null) {
                        ZipOps.Result nr = ZipOps.compress(op.zipPicks, op.created, null, null);
                        if (!nr.cancelled && nr.error == null && nr.fail == 0 && nr.ok > 0) ok = 1;
                    }
                }
                final int fok = ok, ftotal = total;
                final long cost = Math.max(1, SystemClock.uptimeMillis() - t0);
                ui.post(new Runnable() {
                    public void run() {
                        transferring = false;
                        if (c != null) c.reloadKeep();
                        overviewMode = false;
                        boolean all = ftotal > 0 && fok == ftotal;
                        if (fok > 0) {
                            undoStack.add(op);
                            while (undoStack.size() > UNDO_MAX) undoStack.remove(0);
                        }
                        refreshActionPanel();
                        show.showResult(all, fok > 0 ? L.t("已重做 ") + fok + L.t(" 项") : L.t("重做未执行"),
                                fok > 0 ? L.t("上一步操作已重新应用") : L.t("目标已变化，无法重做（可重新执行该操作）"),
                                fok > 0
                                        ? L.t("SELECT 可撤销 · 面板还可重做 ") + redoStack.size() + L.t(" 步")
                                        : L.t("选文件继续浏览"));
                        flash(fok > 0 ? (L.t("已重做 ") + fok + L.t(" 项")) : L.t("重做未执行"));
                        Log.i(TAG, "redo done kind=" + kind + " ok=" + fok + "/" + ftotal + " cost=" + cost);
                    }
                });
            }
        }, "fm-redo").start();
    }

    /* ---------- 文本编辑（v1.7）：上屏画布 EditTopView + 下屏操作台 EditorView ---------- */

    private EditorView bottomEditor() {
        FileBottomActivity b = FileBottomActivity.inst;
        return b == null ? null : b.editorView;
    }

    private void startEdit() {
        final ConsoleView c = console();
        if (c == null) return;
        if (transferring || targetMode) { flash(L.t("请先完成当前搬运")); return; }
        File f = c.selectedFile();
        String why = Ui.editBlockReason(f);
        if (why != null) { flash(why); return; }
        final FileBottomActivity b = FileBottomActivity.inst;
        if (b == null) { flash(L.t("下屏尚未就绪")); return; }
        TextEditor ed = new TextEditor(f);
        String err = ed.load();
        if (err != null) { flash(err); return; }

        editor = ed;
        editing = true;
        overviewMode = false;
        deleteConfirm = false;
        undoConfirm = false;
        c.setDeleteArmed(false);
        c.focusList();

        if (editTop == null) {
            editTop = new EditTopView(this);
            editTop.setListener(new EditTopView.Listener() {
                public void onChanged(boolean textChanged) { refreshEdit(textChanged); }
                public void onNotice(String msg, boolean error) { showEditNotice(msg, error); }
            });
        }
        editTop.setModel(ed);
        if (editTop.getParent() == null) {
            container.addView(editTop, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        b.showEditor(ed, new EditorView.Listener() {
            public void onType(String s) { editType(s); }
            public void onBackspace() { editBackspace(); }
            public void onSave() { saveEdit(); }
            public void onUndo() { editUndo(); }
            public void onRedo() { editRedo(); }
            public void onPaste() { editPaste(); }
            public void onExit() { requestExitEdit(); }
            public void onConfirm(int which) { editConfirm(which); }
            public void onMove(int kind) { editMoveKind(kind); }
        });
        refreshEdit(true);
        Log.i(TAG, "edit start " + f.getAbsolutePath() + " size=" + ed.length() + " ro=" + ed.isReadOnly());
    }

    private void refreshEdit(boolean textChanged) {
        if (!editing) return;
        if (editTop != null) {
            if (textChanged) editTop.onExternalChange();
            else { editTop.kickCaret(); editTop.invalidate(); }
        }
        EditorView ev = bottomEditor();
        if (ev != null) ev.invalidate();
    }

    private void showEditNotice(String msg, boolean err) {
        EditorView ev = bottomEditor();
        if (ev != null) ev.setNotice(msg, err);
    }

    private boolean editCanModify() {
        if (editor == null) return false;
        if (!editor.isReadOnly()) return true;
        showEditNotice(editor.readOnlyReason.isEmpty() ? L.t("只读文件，无法编辑") : editor.readOnlyReason, true);
        return false;
    }

    private void editType(String s) {
        if (!editCanModify()) return;
        if (s == null || s.isEmpty()) return;
        boolean typed = s.length() == 1 && s.charAt(0) != '\n' && s.charAt(0) != '\t';
        editor.insert(s, typed);
        refreshEdit(true);
    }

    private void editBackspace() {
        if (!editCanModify()) return;
        editor.backspace();
        refreshEdit(true);
    }

    private void editUndo() {
        if (editor == null) return;
        if (!editor.canUndo()) { showEditNotice(L.t("没有可撤销的操作"), false); return; }
        editor.undo();
        refreshEdit(true);
    }

    private void editRedo() {
        if (editor == null) return;
        if (!editor.canRedo()) { showEditNotice(L.t("没有可重做的操作"), false); return; }
        editor.redo();
        refreshEdit(true);
    }

    private void editPaste() {
        if (!editCanModify()) return;
        if (TextEditor.clipboard == null || TextEditor.clipboard.isEmpty()) {
            showEditNotice(L.t("剪贴板为空：先长按拖动选中文字再「复制」"), true);
            return;
        }
        editor.paste();
        refreshEdit(true);
    }

    private void editSelectAllToggle() {
        if (editor == null) return;
        if (editor.hasSelection()) editor.clearSelection();
        else editor.selectAll();
        refreshEdit(false);
    }

    /** 下屏光标条：0 左 1 右 2 上 3 下 4 行首 5 行尾（点一下一步，按住由 EditorView 连发）。 */
    private void editMoveKind(int kind) {
        if (editor == null) return;
        switch (kind) {
            case 0: editor.moveLeft(); break;
            case 1: editor.moveRight(); break;
            case 2: editor.moveVertical(-1); break;
            case 3: editor.moveVertical(1); break;
            case 4: editor.moveLineStart(); break;
            case 5: editor.moveLineEnd(); break;
            default: return;
        }
        refreshEdit(false);
    }

    private void editMove(int dx, int dy, int repeat) {
        if (editor == null) return;
        int steps = repeat >= 14 ? 6 : (repeat >= 6 ? 3 : 1);
        for (int i = 0; i < steps; i++) {
            if (dx < 0) editor.moveLeft();
            else if (dx > 0) editor.moveRight();
            else editor.moveVertical(dy);
        }
        refreshEdit(false);
    }

    /** v1.49 复检：新建文本一旦编辑保存，就移出撤销栈（避免「撤销新建」把已写内容的文件删掉）。 */
    private void forgetNewTextUndo(File f) {
        if (f == null) return;
        String p = f.getAbsolutePath();
        for (int i = undoStack.size() - 1; i >= 0; i--) {
            LastOp o = undoStack.get(i);
            if (o.kind == 4 && o.created != null && p.equals(o.created.getAbsolutePath())) {
                undoStack.remove(i);
                redoStack.clear();
                refreshActionPanel();
                break;
            }
        }
    }

    private void saveEdit() {
        if (editor == null) return;
        if (editor.isReadOnly()) {
            showEditNotice(editor.readOnlyReason.isEmpty() ? L.t("只读文件，无法保存") : editor.readOnlyReason, true);
            return;
        }
        if (!editor.isDirty()) { showEditNotice(L.t("没有需要保存的修改"), false); return; }
        String err = editor.save();
        if (err != null) {
            showEditNotice(err, true);
            refreshEdit(false);
            return;
        }
        if (editor != null) forgetNewTextUndo(editor.file);
        showEditNotice(L.t("已保存 · ") + FileOps.sizeText(editor.file.length()) + L.t("（已写回原文件）"), false);
        ConsoleView c = console();
        if (c != null) c.invalidate();
        refreshEdit(false);
        Log.i(TAG, "edit saved " + editor.file.getAbsolutePath() + " bytes=" + editor.file.length());
    }

    private void requestExitEdit() {
        if (editor == null) return;
        if (editor.isDirty()) {
            EditorView ev = bottomEditor();
            if (ev != null) ev.setConfirm(true);
            return;
        }
        exitEdit();
    }

    private void editConfirm(int which) {
        if (editor == null) return;
        EditorView ev = bottomEditor();
        if (which == 0) {
            if (editor.isReadOnly()) {
                if (ev != null) ev.setConfirm(false);
                showEditNotice(L.t("只读文件，无法保存"), true);
                return;
            }
            String err = editor.save();
            if (err != null) {
                if (ev != null) ev.setConfirm(false);
                showEditNotice(err, true);
                refreshEdit(false);
                return;
            }
            Log.i(TAG, "edit saved&exit " + editor.file.getAbsolutePath());
            forgetNewTextUndo(editor.file);
            exitEdit();
        } else if (which == 1) {
            Log.i(TAG, "edit discard " + editor.file.getAbsolutePath());
            exitEdit();
        } else {
            if (ev != null) ev.setConfirm(false);
            refreshEdit(false);
        }
    }

    private void exitEdit() {
        if (!editing) return;
        editing = false;
        if (editTop != null && editTop.getParent() != null) container.removeView(editTop);
        FileBottomActivity b = FileBottomActivity.inst;
        if (b != null) b.hideEditor();
        editor = null;
        ConsoleView c = console();
        if (c != null) {
            c.reloadKeep();
            show.setLocation(c.dir, c.entries.size());
        }
        overviewMode = false;
        show.showPreview(currentSel());
        flash(L.t("已退出编辑"));
    }

    /** 编辑模式按键：方向键光标 / A 换行 / X 退格 / Y 保存 / L1 撤销 / R1 重做 / L2 行首 / R2 行尾 / L3 粘贴 / R3 全选 / B 退出。 */
    private boolean handleEditKey(int code, int repeat) {
        if (editor == null) return true;
        EditorView ev = bottomEditor();
        if (ev != null && ev.isConfirm()) {
            if (code == 21 || code == 19) ev.confirmMove(-1);
            else if (code == 22 || code == 20) ev.confirmMove(1);
            else if (code == 23) editConfirm(ev.confirmIndex());
            else if (code == 4 || code == 82) { ev.setConfirm(false); refreshEdit(false); }
            return true;
        }
        switch (code) {
            case 19: editMove(0, -1, repeat); break;
            case 20: editMove(0, 1, repeat); break;
            case 21: editMove(-1, 0, repeat); break;
            case 22: editMove(1, 0, repeat); break;
            case 23: editType("\n"); break;            // A 换行
            case 99: editBackspace(); break;           // X 退格
            case 100: saveEdit(); break;               // Y 保存
            case 102: editUndo(); break;               // L1 撤销
            case 103: editRedo(); break;               // R1 重做
            case 104: if (editor != null) { editor.moveLineStart(); refreshEdit(false); } break;  // L2 行首
            case 105: if (editor != null) { editor.moveLineEnd(); refreshEdit(false); } break;    // R2 行尾
            case 106: editPaste(); break;              // L3 粘贴
            case 107: editSelectAllToggle(); break;    // R3 全选 / 取消
            case 4: requestExitEdit(); break;          // B 退出
            default: break;                            // 编辑期间其它键（菜单/撤销搬运/退出软件等）忽略
        }
        return true;
    }

    /* ---------- 外部打开（v1.12）：视频/音频等跳转本机其它应用（如「双览」播放器） ---------- */

    /** 右侧整行「▶ 播放 / 打开」、列表焦点按 A、L2 菜单触发。 */
    private void openExternal() {
        ConsoleView c = console();
        if (c == null) return;
        File f = c.selectedFile();
        if (f == null) { flash(L.t("没有选中文件")); return; }
        openExternal(f);
    }

    private void openExternal(final File f) {
        if (transferring || targetMode) { flash(L.t("请先完成当前搬运")); return; }
        if (f == null || !f.isFile()) { flash(L.t("只能打开文件，不能打开文件夹")); return; }
        final String mime = Ui.openMime(f.getName());
        if (mime == null) { flash(L.t("这种文件类型不支持外部打开")); return; }
        // v1.22：APK 走真正的安装流程（content:// Uri 交系统安装器），不再当普通文件外部打开
        if ("application/vnd.android.package-archive".equals(mime)) { installApk(f); return; }
        Intent probe = new Intent(Intent.ACTION_VIEW);
        probe.setDataAndType(Uri.fromFile(f), mime);
        probe.addCategory(Intent.CATEGORY_DEFAULT);
        List<ResolveInfo> all;
        try {
            all = getPackageManager().queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY);
        } catch (Throwable t) {
            Log.w(TAG, "query external handlers failed", t);
            all = new ArrayList<>();
        }
        final List<ResolveInfo> cand = new ArrayList<>();
        if (all != null) {
            for (ResolveInfo ri : all) {
                if (ri == null || ri.activityInfo == null) continue;
                if (PKG.equals(ri.activityInfo.packageName)) continue;   // 别把文件再丢回自己
                cand.add(ri);
            }
        }
        if (cand.isEmpty()) {
            String et = Ui.ext(f.getName()).toUpperCase(java.util.Locale.ROOT);
            flash(L.t("没有能打开 ") + (et.isEmpty() ? L.t("该类型") : et) + L.t(" 文件的应用（可先安装播放器）"));
            Log.i(TAG, "open external: no handler for " + mime + " " + f);
            return;
        }
        if (cand.size() == 1) {
            launchExternal(f, mime, cand.get(0).activityInfo);
            return;
        }
        // 多个候选应用：下屏弹出「打开方式」让用户挑（↑↓ 选 · A 打开 · B 取消）
        final FileBottomActivity b = FileBottomActivity.inst;
        if (b == null) { launchExternal(f, mime, cand.get(0).activityInfo); return; }
        final PackageManager pm = getPackageManager();
        String[] labels = new String[cand.size()];
        String[] subs = new String[cand.size()];
        for (int i = 0; i < cand.size(); i++) {
            ActivityInfo ai = cand.get(i).activityInfo;
            CharSequence lb = cand.get(i).loadLabel(pm);
            labels[i] = lb == null ? ai.packageName : lb.toString();
            subs[i] = ai.packageName;
        }
        b.showOpenWith(L.t("打开方式 · ") + f.getName(), labels, subs, new OpenWithView.Listener() {
            public void onPick(int index) {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideOpenWith();
                if (index >= 0 && index < cand.size()) launchExternal(f, mime, cand.get(index).activityInfo);
            }
            public void onClose() {
                FileBottomActivity bb = FileBottomActivity.inst;
                if (bb != null) bb.hideOpenWith();
            }
        });
        Log.i(TAG, "open external: chooser with " + cand.size() + " handlers for " + mime);
    }

    private void launchExternal(File f, String mime, ActivityInfo ai) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.fromFile(f), mime);
        i.setClassName(ai.packageName, ai.name);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
            flash(L.t("正在用外部应用打开：") + f.getName());
            Log.i(TAG, "open external -> " + ai.packageName + "/" + ai.name + " " + f.getAbsolutePath());
        } catch (Throwable t) {
            Log.e(TAG, "open external failed", t);
            flash(L.t("打开失败：") + t.getClass().getSimpleName());
        }
    }

    /* ---------- APK 安装（v1.22，仿 MT 管理器） ---------- */

    private static final int REQ_UNKNOWN_SRC = 9001;
    private File pendingInstallApk;

    /** 入口：右侧面板按钮 / 列表按 A / L2 菜单的 open，遇到 APK 都会进这里。 */
    private void installApk(File f) {
        if (f == null || !f.isFile()) return;
        if (!f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".apk")) {
            flash(L.t("不是 APK 文件")); return;
        }
        // Android 8+ 安装未知来源应用需要用户授权；未授权则先引导去设置页，授权回来再装。
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                if (!getPackageManager().canRequestPackageInstalls()) {
                    pendingInstallApk = f;
                    flash(L.t("请先允许「安装未知应用」，返回后自动继续"));
                    Intent in = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + PKG));
                    in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try {
                        startActivityForResult(in, REQ_UNKNOWN_SRC);
                    } catch (Throwable t) {
                        // 某些精简系统没有该设置页，退回全局设置
                        startActivityForResult(new Intent(Settings.ACTION_SECURITY_SETTINGS), REQ_UNKNOWN_SRC);
                    }
                    return;
                }
            } catch (Throwable t) {
                Log.w(TAG, "canRequestPackageInstalls probe failed", t);
            }
        }
        doInstallApk(f);
    }

    /** content:// Uri + 读权限交给系统安装器，这是 targetSdk34 下唯一可靠的方式。 */
    private void doInstallApk(File f) {
        try {
            Uri uri = ApkProvider.uriFor(f);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            // 明确指向系统安装器，避免弹「用其它应用打开」把我们自己的 file 阅读器列进去
            i.setPackage("com.android.packageinstaller");
            PackageManager pm = getPackageManager();
            if (pm.resolveActivity(i, 0) == null) i.setPackage(null);  // 该机没有标准安装器则放开
            startActivity(i);
            flash(L.t("正在安装：") + f.getName());
            Log.i(TAG, "install apk -> " + f.getAbsolutePath() + " via " + uri);
        } catch (Throwable t) {
            Log.e(TAG, "install apk failed", t);
            flash(L.t("安装启动失败：") + t.getClass().getSimpleName());
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_UNKNOWN_SRC && pendingInstallApk != null) {
            File f = pendingInstallApk;
            pendingInstallApk = null;
            ui.postDelayed(new Runnable() {
                public void run() { doInstallApk(f); }
            }, 400);
        }
    }

    /* ---------- 退出 ---------- */

    @Override
    public void onBackPressed() {
        if (helpOpen) { closeHelp(); return; }
        handleKey(4, 0);
    }

    private void quitApp() {
        if (quitting) return;
        quitting = true;
        ui.removeCallbacks(hudTick);
        WebShare.stop();   // v1.24：退出应用同时停掉局域网网页服务
        Nano.holdForQuit();
        FileBottomActivity.stop();
        finishAndRemoveTask();
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            public void run() {
                Nano.finishQuitRelease();
                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    public void run() { android.os.Process.killProcess(android.os.Process.myPid()); }
                }, 600);
            }
        }, 400);
    }
}
