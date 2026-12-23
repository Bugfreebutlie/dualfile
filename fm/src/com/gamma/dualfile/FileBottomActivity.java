package com.gamma.dualfile;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.io.File;

/**
 * 下屏（display 1）：一体化操作台（ConsoleView）+ 操作覆盖层（文本输入 / 操作面板 / 冲突选择）。
 * 用 Activity 而不是 Presentation（Presentation 在这台机会阻塞主线程 ~10s）。
 * 所有按键转给 FileMainActivity.handleKey 统一分发；覆盖层打开时由 handleOverlayKey 优先消费。
 */
public class FileBottomActivity extends Activity {

    private static final String TAG = "DualFile";
    private static final String EXTRA_MOVED = "moved";
    public static FileBottomActivity inst;

    ConsoleView console;
    private FrameLayout container;

    private ActionView actionView;
    private boolean actionOpen;
    private TextInputView textInput;
    private boolean textOpen;
    private ConflictView conflictView;
    private boolean conflictOpen;
    private FavoritesView favView;
    private boolean favOpen;
    private SettingsView settingsView;
    private boolean settingsOpen;
    private BtnEditView btnEditView;
    private boolean btnEditOpen;
    private FolderPickerView pickerView;
    private boolean pickerOpen;
    private TransferView transferView;
    private boolean transferOpen;
    private ZipView zipView;
    private boolean zipOpen;
    private ZipMenuView zipMenuView;
    private boolean zipMenuOpen;
    EditorView editorView;
    private boolean editorOpen;
    private OpenWithView openWithView;
    private boolean openWithOpen;
    private WebShareView shareView;
    private boolean shareOpen;
    private ChoiceView choiceView;
    private boolean choiceOpen;
    private PropView propView;
    private boolean propOpen;

    private boolean moving;
    private static long lastLaunchAt;

    static Display pick(Activity a) {
        DisplayManager dm = (DisplayManager) a.getSystemService(Context.DISPLAY_SERVICE);
        Display best = null;
        long bestScore = -1;
        for (Display d : dm.getDisplays()) {
            if (d.getDisplayId() == Display.DEFAULT_DISPLAY) continue;
            long area = (long) d.getMode().getPhysicalWidth() * d.getMode().getPhysicalHeight();
            long score = area + (((d.getFlags() & Display.FLAG_PRESENTATION) != 0) ? (1L << 40) : 0L);
            if (score > bestScore) { bestScore = score; best = d; }
        }
        return best;
    }

    static void ensureRunning(Activity host) {
        if (host == null || host.isFinishing() || host.isDestroyed() || FileMainActivity.isQuitting()) return;
        if (inst != null && !inst.isFinishing() && !inst.isDestroyed() && !inst.isOnPrimary()) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastLaunchAt < 2000) return;
        lastLaunchAt = now;
        Display d = pick(host);
        if (d == null) { Log.w(TAG, "no secondary display"); return; }
        Intent i = new Intent(host, FileBottomActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
        o.setLaunchDisplayId(d.getDisplayId());
        try {
            host.startActivity(i, o.toBundle());
            Log.i(TAG, "bottom launched on display " + d.getDisplayId());
        } catch (Throwable t) {
            Log.e(TAG, "launch bottom failed", t);
        }
    }

    static void stop() {
        FileBottomActivity b = inst;
        inst = null;
        if (b == null) return;
        try { b.finishAndRemoveTask(); } catch (Throwable t) { try { b.finish(); } catch (Exception ignored) {} }
    }

    int displayId() {
        Display d = getWindowManager().getDefaultDisplay();
        return d == null ? -1 : d.getDisplayId();
    }
    boolean isOnPrimary() { return displayId() == Display.DEFAULT_DISPLAY; }

    private boolean moveToSecondaryIfNeeded() {
        if (getIntent().getBooleanExtra(EXTRA_MOVED, false)) return false;
        if (displayId() != Display.DEFAULT_DISPLAY) return false;
        Display target = pick(this);
        if (target == null) return false;
        Intent i = new Intent(this, FileBottomActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        i.putExtra(EXTRA_MOVED, true);
        try {
            android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
            o.setLaunchDisplayId(target.getDisplayId());
            startActivity(i, o.toBundle());
        } catch (Throwable t) {
            return false;
        }
        moving = true;
        new android.os.Handler(getMainLooper()).postDelayed(new Runnable() {
            public void run() { finish(); }
        }, 500);
        return true;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        if (b == null && moveToSecondaryIfNeeded()) return;
        inst = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        container = new FrameLayout(this);
        console = new ConsoleView(this);
        container.addView(console, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(container);
        Nano.dismiss();
        Log.i(TAG, "bottom created on display " + displayId());
        if (FileMainActivity.inst != null) FileMainActivity.inst.onBottomCreated();
    }

    boolean resumed;

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        Nano.uiVisible(this);
        if (!moving && isOnPrimary()) moveToSecondaryIfNeeded();
    }
    @Override protected void onPause() { super.onPause(); resumed = false; Nano.uiHidden(this); }
    @Override protected void onStart() { super.onStart(); Nano.watch(this); }
    @Override protected void onStop() { super.onStop(); Nano.watchStop(this); }

    /* ---------- 覆盖层 ---------- */

    void showTextInput(String title, String initial, String hint, TextInputView.Listener l) {
        if (textInput == null) textInput = new TextInputView(this);
        textInput.setListener(l);
        textInput.setTitle(title);
        textInput.setHint(hint);
        textInput.setText(initial);
        textInput.resetCursor();
        if (textInput.getParent() == null) {
            container.addView(textInput, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        textOpen = true;
    }

    void hideTextInput() {
        textOpen = false;
        if (textInput != null && textInput.getParent() != null) container.removeView(textInput);
    }

    void showAction(String title, ActionView.Listener l) {
        if (actionView == null) actionView = new ActionView(this);
        actionView.setListener(l);
        actionView.setTitle(title);
        actionView.reset();
        if (actionView.getParent() == null) {
            container.addView(actionView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        actionOpen = true;
    }

    void hideAction() {
        actionOpen = false;
        if (actionView != null && actionView.getParent() != null) container.removeView(actionView);
    }

    void setActionData(String[] values) {
        if (actionView != null) actionView.setData(values);
    }

    void showConflict(int count, String sample, ConflictView.Listener l) {
        showConflictMode(0, count, sample, l);
    }

    /** v1.36：mode 0=搬运 1=解压 2=压缩。 */
    void showConflictMode(int mode, int count, String sample, ConflictView.Listener l) {
        if (conflictView == null) conflictView = new ConflictView(this);
        conflictView.setListener(l);
        conflictView.setMode(mode);
        conflictView.setInfo(count, sample);
        if (conflictView.getParent() == null) {
            container.addView(conflictView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        conflictOpen = true;
    }

    void hideConflict() {
        conflictOpen = false;
        if (conflictView != null && conflictView.getParent() != null) container.removeView(conflictView);
    }

    /** v1.49：tab 0 = 收藏，1 = 最近访问。 */
    void showFavorites(String title, int tab, FavoritesView.Listener l) {
        if (favView == null) favView = new FavoritesView(this);
        favView.setListener(l);
        favView.setTitle(title);
        favView.setTab(tab);
        favView.setNotice("");   // v1.49 复检：重开面板不残留上次的 2 秒提示
        if (favView.getParent() == null) {
            container.addView(favView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        favOpen = true;
    }

    void hideFavorites() {
        favOpen = false;
        if (favView != null && favView.getParent() != null) container.removeView(favView);
    }

    void setFavoritesData(String[] names, String[] paths, boolean[] exists,
                          String[] recNames, String[] recPaths, boolean[] recExists, boolean[] recFav) {
        if (favView != null) favView.setData(names, paths, exists, recNames, recPaths, recExists, recFav);
    }

    void setFavoritesNotice(String s) {
        if (favView != null) favView.setNotice(s);
    }

    boolean isFavoritesOpen() { return favOpen; }

    void showSettings(String title, SettingsView.Listener l) {
        if (settingsView == null) settingsView = new SettingsView(this);
        settingsView.setListener(l);
        settingsView.setTitle(title);
        settingsView.reset();
        if (settingsView.getParent() == null) {
            container.addView(settingsView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        settingsOpen = true;
    }

    void hideSettings() {
        settingsOpen = false;
        if (settingsView != null && settingsView.getParent() != null) container.removeView(settingsView);
    }

    void setSettingsData(String[] labels, String[] values) {
        if (settingsView != null) settingsView.setData(labels, values);
    }

    void selectSetting(int idx) { if (settingsView != null) settingsView.selectIndex(idx); }

    void setSettingNotice(String s) { if (settingsView != null) settingsView.setNotice(s); }

    void setQuitArmed(boolean armed) {
        if (settingsView != null) settingsView.setQuitArmed(armed);
    }

    boolean isQuitArmed() {
        return settingsView != null && settingsView.isQuitArmed();
    }

    boolean isSettingsOpen() { return settingsOpen; }

    /* ---------- v1.66：自定义按钮 ---------- */

    void showBtnEdit(BtnEditView.Listener l) {
        if (btnEditView == null) btnEditView = new BtnEditView(this);
        btnEditView.setListener(l);
        btnEditView.setTitle(L.t("自定义按钮"));
        btnEditView.reset();
        if (btnEditView.getParent() == null) {
            container.addView(btnEditView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        btnEditOpen = true;
    }

    void hideBtnEdit() {
        btnEditOpen = false;
        if (btnEditView != null && btnEditView.getParent() != null) container.removeView(btnEditView);
    }

    boolean isBtnEditOpen() { return btnEditOpen; }

    /* ---------- 文件夹选择器（v1.9，全屏覆盖下屏，用于「选择文件夹收藏」） ---------- */

    void showFolderPicker(java.io.File start, FolderPickerView.Listener l) {
        if (pickerView == null) pickerView = new FolderPickerView(this);
        pickerView.setListener(l);
        pickerView.setFavCount(Favorites.list(this).size(), Favorites.MAX);
        pickerView.setStart(start);
        if (pickerView.getParent() == null) {
            container.addView(pickerView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        pickerOpen = true;
    }

    void hideFolderPicker() {
        pickerOpen = false;
        if (pickerView != null && pickerView.getParent() != null) container.removeView(pickerView);
    }

    boolean isFolderPickerOpen() { return pickerOpen; }

    /* ---------- 搬运选目标层（v1.35：选目标文件夹 → 摘要确认） ---------- */

    void showTransfer(boolean move, java.util.List<java.io.File> src, java.io.File startDir,
                      TransferView.Listener l) {
        if (transferView == null) transferView = new TransferView(this);
        transferView.setListener(l);
        transferView.setup(move, src, startDir);
        if (transferView.getParent() == null) {
            container.addView(transferView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        transferOpen = true;
    }

    void hideTransfer() {
        transferOpen = false;
        if (transferView != null && transferView.getParent() != null) container.removeView(transferView);
    }

    boolean isTransferOpen() { return transferOpen; }

    void setTransferSummary(long bytes, boolean ready, String text) {
        if (transferView != null) transferView.setSummary(bytes, ready, text);
    }

    /** v1.36：只选目标文件夹（ZIP 解压「换个位置」），复用 TransferView 选目录层。 */
    void showTransferPick(java.io.File startDir, String title, String okLabel, TransferView.Listener l) {
        if (transferView == null) transferView = new TransferView(this);
        transferView.setListener(l);
        transferView.setupPickDir(startDir, title, okLabel);
        if (transferView.getParent() == null) {
            container.addView(transferView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        transferOpen = true;
    }

    /* ---------- ZIP 解压设置 / 进度层（v1.36） ---------- */

    void showZip(java.io.File zip, java.io.File baseDir, int entries, long unpacked, String charset,
                 ZipView.Listener l) {
        if (zipView == null) zipView = new ZipView(this);
        zipView.setListener(l);
        zipView.setupExtract(zip, baseDir, entries, unpacked, charset);
        if (zipView.getParent() == null) {
            container.addView(zipView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        zipOpen = true;
    }

    void hideZip() {
        zipOpen = false;
        if (zipView != null && zipView.getParent() != null) container.removeView(zipView);
    }

    boolean isZipOpen() { return zipOpen; }

    ZipView zipView() { return zipView; }

    void setZipInfo(long avail, int conflicts, String sample) {
        if (zipView != null) zipView.setExtractInfo(avail, conflicts, sample);
    }

    /* ---------- ZIP 二级菜单（v1.38） ---------- */

    void showZipMenu(String zipName, String meta, String[] labels, String[] subs, ZipMenuView.Listener l) {
        if (zipMenuView == null) zipMenuView = new ZipMenuView(this);
        zipMenuView.setListener(l);
        zipMenuView.setItems(zipName, meta, labels, subs);
        if (zipMenuView.getParent() == null) {
            container.addView(zipMenuView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        zipMenuOpen = true;
    }

    void hideZipMenu() {
        zipMenuOpen = false;
        if (zipMenuView != null && zipMenuView.getParent() != null) container.removeView(zipMenuView);
    }

    boolean isZipMenuOpen() { return zipMenuOpen; }

    void setZipMenuError(String msg) {
        if (zipMenuView != null) zipMenuView.setError(msg);
    }

    /** v1.36：进度层（解压 / 压缩共用）；每次挂上新的取消回调，压缩取消也能生效（v1.38 修复）。 */
    void showZipProgress(boolean compressing, final Runnable onCancel) {
        if (zipView == null) zipView = new ZipView(this);
        zipView.setListener(new ZipView.Listener() {
            public void onExtract() {}
            public void onPickOther() {}
            public void onToggleFolder(boolean on) {}
            public void onCancelSetup() {}
            public void onCancelWork() { if (onCancel != null) onCancel.run(); }
        });
        zipView.beginWork(compressing);
        if (zipView.getParent() == null) {
            container.addView(zipView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        zipOpen = true;
    }

    /** v1.39：后台读取压缩包 / 检查目标目录时的等待层（可 B 取消）。 */
    void showZipBusy(String title, String cancelLabel, final Runnable onCancel) {
        if (zipView == null) zipView = new ZipView(this);
        zipView.setListener(new ZipView.Listener() {
            public void onExtract() {}
            public void onPickOther() {}
            public void onToggleFolder(boolean on) {}
            public void onCancelSetup() {}
            public void onCancelWork() { if (onCancel != null) onCancel.run(); }
        });
        zipView.beginRead(title, cancelLabel);
        if (zipView.getParent() == null) {
            container.addView(zipView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        zipOpen = true;
    }

    void setZipProgress(String name, int done, int total, long doneBytes, long totalBytes) {
        if (zipView != null) zipView.setProgress(name, done, total, doneBytes, totalBytes);
    }

    /* ---------- 文本编辑操作台（v1.7，全屏覆盖下屏，编辑期间独占） ---------- */

    void showEditor(TextEditor ed, EditorView.Listener l) {
        if (editorView == null) editorView = new EditorView(this);
        editorView.setListener(l);
        editorView.setModel(ed);
        if (editorView.getParent() == null) {
            container.addView(editorView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        editorOpen = true;
    }

    void hideEditor() {
        editorOpen = false;
        if (editorView != null && editorView.getParent() != null) container.removeView(editorView);
    }

    boolean isEditorOpen() { return editorOpen; }

    /* ---------- 「打开方式」选择器（v1.12，外部打开有多个候选应用时弹出） ---------- */

    void showOpenWith(String title, String[] labels, String[] subs, OpenWithView.Listener l) {
        if (openWithView == null) openWithView = new OpenWithView(this);
        openWithView.setListener(l);
        openWithView.setItems(title, labels, subs);
        if (openWithView.getParent() == null) {
            container.addView(openWithView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        openWithOpen = true;
    }

    void hideOpenWith() {
        openWithOpen = false;
        if (openWithView != null && openWithView.getParent() != null) container.removeView(openWithView);
    }

    boolean isOpenWithOpen() { return openWithOpen; }

    /* ---------- 局域网网页共享面板（v1.24） ---------- */

    void showWebShare(WebShareView.Listener l) {
        if (shareView == null) shareView = new WebShareView(this);
        shareView.setListener(l);
        shareView.reset();
        if (shareView.getParent() == null) {
            container.addView(shareView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        shareOpen = true;
    }

    void hideWebShare() {
        shareOpen = false;
        if (shareView != null && shareView.getParent() != null) container.removeView(shareView);
    }

    void refreshWebShare() {
        if (shareView != null) shareView.invalidate();
    }

    boolean isWebShareOpen() { return shareOpen; }

    /** v1.47：通用单选覆盖层（找大文件范围等）。 */
    void showChoice(String title, String[] labels, String[] subs, int current, ChoiceView.Listener l) {
        if (choiceView == null) choiceView = new ChoiceView(this);
        choiceView.setListener(l);
        choiceView.setup(title, labels, subs, current);
        if (choiceView.getParent() == null) {
            container.addView(choiceView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        choiceOpen = true;
    }

    void hideChoice() {
        choiceOpen = false;
        if (choiceView != null && choiceView.getParent() != null) container.removeView(choiceView);
    }

    boolean isChoiceOpen() { return choiceOpen; }

    /** v1.48：文件属性覆盖层（名称/大小/权限/MD5/SHA-1）。 */
    void showProp(File f, PropView.Listener l) {
        if (propView == null) propView = new PropView(this);
        propView.setListener(l);
        propView.setup(f);
        if (propView.getParent() == null) {
            container.addView(propView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        propOpen = true;
    }

    void hideProp() {
        propOpen = false;
        if (propView != null) {
            propView.setup(null);
            if (propView.getParent() != null) container.removeView(propView);
        }
    }

    /** v1.27：除网页共享外，是否还有别的全屏覆盖层开着（自动弹传输面板前要看一眼）。 */
    boolean hasBlockingOverlay() {
        return textOpen || actionOpen || settingsOpen || btnEditOpen || favOpen || conflictOpen
                || pickerOpen || transferOpen || zipMenuOpen || zipOpen || editorOpen || openWithOpen
                || choiceOpen || propOpen;
    }

    /** 覆盖层打开时消费按键；没有覆盖层返回 false。 */
    boolean handleOverlayKey(int code) {
        if (editorOpen) return false;   // 编辑按键由 FileMainActivity.handleEditKey 处理
        if (shareOpen && shareView != null) {
            if (code == 19) shareView.move(-1);
            else if (code == 20) shareView.move(1);
            else if (code == 23) shareView.confirm();
            else if (code == 4 || code == 106 || code == 82) shareView.close();
            return true;
        }
        if (choiceOpen && choiceView != null) {
            if (code == 19) choiceView.move(-1);
            else if (code == 20) choiceView.move(1);
            else if (code == 23) choiceView.confirm();
            else if (code == 4 || code == 106 || code == 82) choiceView.cancel();
            return true;
        }
        if (propOpen && propView != null) {
            if (code == 4 || code == 106 || code == 82) propView.close();
            return true;   // 属性页只读，其余按键吞掉
        }
        if (openWithOpen && openWithView != null) {
            if (code == 19) openWithView.move(-1);
            else if (code == 20) openWithView.move(1);
            else if (code == 23) openWithView.confirm();
            else if (code == 4 || code == 82 || code == 106) hideOpenWith();
            return true;
        }
        if (pickerOpen && pickerView != null) {
            if (code == 19) pickerView.move(-1);
            else if (code == 20) pickerView.move(1);
            else if (code == 21) pickerView.switchStorage(-1);  // ← 切到上一个存储（内部存储 / TF卡）
            else if (code == 22) pickerView.switchStorage(1);   // → 切到下一个存储
            else if (code == 23) pickerView.confirm();          // A 进入选中的子文件夹
            else if (code == 99 || code == 100) pickerView.pick(); // X / Y 收藏当前所在文件夹
            else if (code == 4 || code == 106 || code == 82) pickerView.up(); // B 返回上一级 / 根目录取消
            return true;
        }
        if (textOpen && textInput != null) {
            if (code == 19) textInput.move(0, -1);
            else if (code == 20) textInput.move(0, 1);
            else if (code == 21) textInput.move(-1, 0);
            else if (code == 22) textInput.move(1, 0);
            else if (code == 23) textInput.confirm();
            else if (code == 99) textInput.deleteChar();                  // X 删一位
            else if (code == 100) textInput.submit();                     // Y 确定
            else if (code == 4 || code == 106 || code == 82) textInput.cancel();
            return true;
        }
        if (actionOpen && actionView != null) {
            // v1.47：操作面板双列卡片——↑↓ 换行、←→ 换列
            if (code == 19) actionView.moveY(-1);
            else if (code == 20) actionView.moveY(1);
            else if (code == 21) actionView.moveX(-1);
            else if (code == 22) actionView.moveX(1);
            else if (code == 23) actionView.confirm();
            else if (code == 4 || code == 106 || code == 82) hideAction();
            return true;
        }
        if (conflictOpen && conflictView != null) {
            if (code == 21 || code == 19) conflictView.move(-1);
            else if (code == 22 || code == 20) conflictView.move(1);
            else if (code == 23) conflictView.confirm();
            else if (code == 4) conflictView.cancel();
            return true;
        }
        if (zipMenuOpen && zipMenuView != null) {
            if (code == 19 || code == 21) zipMenuView.move(-1);
            else if (code == 20 || code == 22) zipMenuView.move(1);
            else if (code == 23) zipMenuView.confirm();
            else if (code == 4 || code == 106 || code == 82) zipMenuView.cancel();
            return true;
        }
        if (transferOpen && transferView != null) {
            return transferView.handleKey(code);   // 选目标文件夹 / 摘要确认（盖在列表上，冲突层在其上优先）
        }
        if (zipOpen && zipView != null) {
            return zipView.handleKey(code);        // 解压·压缩进度层
        }
        if (btnEditOpen && btnEditView != null) {
            if (code == 19) btnEditView.moveY(-1);
            else if (code == 20) btnEditView.moveY(1);
            else if (code == 21) btnEditView.moveX(-1);
            else if (code == 22) btnEditView.moveX(1);
            else if (code == 23) btnEditView.confirm();
            else if (code == 99) btnEditView.upAction();
            else if (code == 100) btnEditView.downAction();
            else if (code == 102) btnEditView.switchTab(false);
            else if (code == 103) btnEditView.switchTab(true);
            else if (code == 109) btnEditView.resetDefaults();
            else if (code == 4 || code == 106 || code == 82) btnEditView.close();
            return true;
        }
        if (settingsOpen && settingsView != null) {
            if (code == 19) settingsView.move(-1);
            else if (code == 20) settingsView.move(1);
            else if (code == 23) settingsView.confirm();
            else if (code == 4 || code == 106 || code == 82) settingsView.close();
            return true;
        }
        if (favOpen && favView != null) {
            // v1.49：双标签页；←→ 切换，L1/R1 调整顺序，X/Y/SELECT 按标签页分工
            if (code == 19) favView.move(-1);
            else if (code == 20) favView.move(1);
            else if (code == 21) favView.setTab(0);
            else if (code == 22) favView.setTab(1);
            else if (code == 23) favView.confirm();
            else if (code == 102) favView.moveItem(-1);
            else if (code == 103) favView.moveItem(1);
            else if (code == 99) favView.xAction();
            else if (code == 100) favView.yAction();
            else if (code == 109) favView.resetDefaults();
            else if (code == 4 || code == 106 || code == 82) favView.close();
            return true;
        }
        return false;
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int raw = e.getKeyCode();
        int code = raw;
        if (raw == KeyEvent.KEYCODE_BUTTON_A || raw == KeyEvent.KEYCODE_ENTER
                || raw == KeyEvent.KEYCODE_NUMPAD_ENTER) code = KeyEvent.KEYCODE_DPAD_CENTER;
        else if (raw == KeyEvent.KEYCODE_BUTTON_B || raw == KeyEvent.KEYCODE_ESCAPE) code = KeyEvent.KEYCODE_BACK;
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            FileMainActivity m = FileMainActivity.inst;
            if (m != null && m.handleKey(code, e.getRepeatCount())) return true;
        }
        if (code != e.getKeyCode()) {
            return super.dispatchKeyEvent(new KeyEvent(e.getDownTime(), e.getEventTime(),
                    e.getAction(), code, e.getRepeatCount()));
        }
        return super.dispatchKeyEvent(e);
    }

    @Override public boolean dispatchGenericMotionEvent(android.view.MotionEvent ev) {
        return super.dispatchGenericMotionEvent(ev);
    }

    @Override public void onBackPressed() {
        FileMainActivity m = FileMainActivity.inst;
        if (m != null) { m.handleKey(4, 0); return; }
        super.onBackPressed();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        boolean wasCur = inst == this;
        if (wasCur) inst = null;
        if (FileMainActivity.inst == null) Nano.releaseAsync();
        Log.i(TAG, "bottom destroyed (wasCurrent=" + wasCur + ")");
    }
}
