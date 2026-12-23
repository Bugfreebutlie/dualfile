package com.gamma.dualfile;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.widget.OverScroller;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 上屏（display 0）—— 展示屏，只展示不操作。
 * v1.3 信息增强：顶栏（目录面包屑 + 时钟 + 模式标签）、
 *  - PREVIEW：按类型出富预览（文件夹：指标卡+图标网格+类型分布；图片：大图+信息+主色调；
 *             视频：画面+关键帧+码率；音频：封面/唱片+信息；文本：行号排版；
 *             APK：图标+安装状态+六项指标；压缩包：条目+体积对比；未知文件：文件头 hex）
 *  - OVERVIEW：存储概览（KPI + 环形图 + 分类占用条）
 *  - TARGET：搬运确认（源列表 + 目标实时刷新 + 空间检查 + 冲突提示 + 三步指引）
 *  - PROGRESS：进度（四项指标 + 当前任务卡）
 *  - RESULT / MESSAGE：结果统计卡 / 提示卡
 */
final class ShowView extends View {

    static final int MODE_PREVIEW = 0, MODE_OVERVIEW = 1, MODE_TARGET = 2,
            MODE_PROGRESS = 3, MODE_RESULT = 4, MODE_MESSAGE = 5, MODE_SHARE = 6;

    private static final int K_ID = 0, K_IMG = 1, K_TXT = 2, K_APK = 3, K_ZIP = 4, K_DIR = 5, K_VIDEO = 6, K_AUDIO = 7;

    /** v1.47：上屏触摸回调——点目录网格里的子文件夹时让下屏列表同步进入。 */
    interface TapListener {
        void onOpenDir(File dir);
    }

    /* 浅色主题补充色 */
    private static final int PAGE = 0xFFF3F6FA;       // 页面底：极浅灰蓝
    private static final int LINE = 0xFFE2E7EE;       // 卡片描边
    private static final int SOFT = 0xFFF1F4F8;       // 浅底块
    private static final int SOFT_BLUE = 0xFFE8F1FF;  // 浅蓝底
    private static final int SOFT_ORANGE = 0xFFFFF3E0;
    private static final int INK_SOFT = 0xFF3C4A5B;

    /* 分类：图片 / 视频 / 音频 / 文档 / 安装包 / 压缩包 / 其他 / 文件夹 */
    private static final String[] CAT_NAMES = {L.t("图片"), L.t("视频"), L.t("音频"), L.t("文档"), L.t("安装包"), L.t("压缩包"), L.t("其他"), L.t("文件夹")};
    private static final int[] CAT_COLORS = {0xFF00796B, 0xFF6A1B9A, 0xFFAD1457, 0xFF37474F,
            0xFF2E7D32, 0xFFEF6C00, 0xFF8D99A6, 0xFF1A56C4};

    private static final class Kt {
        String k, v;
        int color;
        Kt(String k, String v, int c) { this.k = k; this.v = v; this.color = c; }
    }

    private static final class Row {
        String name, sub;
        int color;
        boolean dir;
        long bytes;
        Row(String n, String s, int c, boolean d) { name = n; sub = s; color = c; dir = d; }
    }

    private static final class Pv {
        int kind = K_ID;
        boolean loading;
        String ext = "", name = "", meta = "", path = "", caption = "";
        long size;
        String time = "", mtimeShort = "";
        List<String> lines = new ArrayList<>();
        Bitmap bmp;

        final List<String> chipText = new ArrayList<>();
        final List<Integer> chipBg = new ArrayList<>();
        final List<Integer> chipFg = new ArrayList<>();
        final List<Kt> kvs = new ArrayList<>();
        final List<Kt> tiles = new ArrayList<>();

        // 文件夹 / 压缩包 通用
        int total;
        final List<Row> rows = new ArrayList<>();
        final List<Row> top = new ArrayList<>();
        String[] catNames = new String[0];
        long[] catBytes = new long[0];
        int[] catCounts = new int[0];
        int[] catColors = new int[0];

        // 图片 / 视频
        int imgW, imgH;
        int[] palette = new int[0];
        String durText = "";
        final List<Bitmap> frames = new ArrayList<>();

        // 音频
        String audioTitle = "", audioSub = "";
        String aqLabel = "", aqDesc = "", aqBit = "";
        int aqColor = 0xFF8D99A6;

        // APK
        String appLabel = "", appPkg = "";
        String installState = "";
        int installFg, installBg;

        // 压缩包
        long zipPacked, zipUnpacked;

        // 文本（v1.47：编码识别 + 分页继续加载）
        int lineCount, charCount;
        boolean textTruncated;
        String textEnc = "UTF-8";          // 显示名：UTF-8 / GBK / UTF-16LE / UTF-16BE
        Charset textCharset = Enc.charsetOf("UTF-8");
        long textOffset;                   // 已读取到的文件字节偏移
        String textPending = "";           // 已解码但尚未拆成行的文本
        String textCarry = "";             // 尚未遇到换行的当前行
        boolean textMore;                  // 是否还有未加载内容
        boolean textEof = true;            // 文件字节是否已读完
        // 文件夹网格（点击进入子目录用）
        final List<File> files = new ArrayList<>();

        // 未知文件
        String hex = "";
    }

    private static final class Ov {
        boolean ready;
        long total, used, avail;
        String[] names;
        long[] bytes;
        int[] colors;
        boolean hasSd;
        long sdTotal, sdUsed;
        String sdName = "";
    }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private float dens;
    private float densOverride = 0f;   // v1.57：上屏左右分屏后左窗变窄，仍沿用整块上屏的缩放系数
    private Runnable modeListener;

    private int mode = MODE_PREVIEW;
    private int barH;
    private long volRetryUntil;   // 冷启动最初几秒可能还列不到 TF 卡：该时间点前每 700ms 自动重绘重试

    // 顶栏上下文
    private File locDir;
    private int locCount;

    // 预览
    private Pv pv;
    private int pvGen;

    // v1.42：上屏触摸拖动滚动（文本行 / 文件夹网格 / 压缩包条目）
    private float scrollY, maxScrollY;          // 当前滚动偏移与上限（px）
    private float scrollAreaTop, scrollAreaBot; // 可接收拖动的区域（预览正文，px，view 坐标）
    private OverScroller scroller;
    private float downX, downY, lastMoveY;
    private boolean dragCandidate, dragging;
    private int activePointer = -1;
    private VelocityTracker vt;
    private float touchSlop;
    private final Runnable flingTick = new Runnable() {
        public void run() {
            if (scroller != null && scroller.computeScrollOffset()) {
                applyScroll(scroller.getCurrY());
                invalidate();
                postOnAnimation(this);
            }
        }
    };
    // v1.47：轻点识别 + 图片全屏 / 目录网格 / 文本「继续加载」热点
    private TapListener tapListener;
    private long downAt;
    private float lastX;
    private boolean movedBeyondSlop;
    private boolean imgFull;
    private float panX, panY;
    private float fullMaxPanX, fullMaxPanY;
    private final Paint bpaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF imgRect = new RectF();
    private boolean imgRectValid;
    private final RectF textMoreRect = new RectF();
    private boolean textMoreValid;
    private float dgX0, dgY0, dgCellW, dgCellH, dgX1, dgY1;
    private int dgRows;
    // 概览
    private Ov ov;
    private int ovGen;
    private long ovAt;
    // 搬运确认
    private boolean tMove;
    private int tCount;
    private String tSize = "";
    private List<File> tSrc = new ArrayList<>();
    private long tBytes;
    private boolean tBytesReady;
    private File tDest;
    // 进度（v1.40：prKind 0=复制 1=移动 2=删除 3=撤销）
    private int prKind;
    private boolean prMove;
    private int prDone, prTotal;
    private long prBytes, prTotalBytes, prSpeed;
    private String prName = "";
    private File prDest;
    // 结果 / 提示
    private boolean msgOk;
    private String msgTitle = "", msgDetail = "", msgHint = "";
    private String[] resLabels, resValues;
    private int[] resColors;
    private int msgColor = Ui.ACCENT;
    // 局域网共享（v1.24）
    private Bitmap shareQr;
    private String shareQrFor;

    // v1.45：顶栏时钟（分钟变化）或电量变化时才重绘，平时每秒轮询几乎零开销
    private int lastMinute = -1, lastBattPct = -2;
    private boolean lastBattChg;
    private final Runnable tick = new Runnable() {
        public void run() {
            try {
                Calendar cal = Calendar.getInstance();
                int minute = cal.get(Calendar.DAY_OF_YEAR) * 1440
                        + cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
                int bp = Batt.pct(getContext());
                boolean ch = Batt.charging(getContext());
                if (minute != lastMinute || bp != lastBattPct || ch != lastBattChg) {
                    lastMinute = minute;
                    lastBattPct = bp;
                    lastBattChg = ch;
                    invalidate();
                }
            } catch (Throwable ignored) {
            }
            ui.postDelayed(this, 1000);
        }
    };

    ShowView(Context c) {
        super(c);
        dens = Ui.dens(getContext());
        scroller = new OverScroller(c);
        touchSlop = Math.max(12f, 8f * dens);
        setFocusable(false);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, 1000);
    }

    @Override
    protected void onDetachedFromWindow() {
        ui.removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    /* ================= 对外接口 ================= */

    void setTapListener(TapListener l) { tapListener = l; }

    /** v1.57：上屏分屏时固定用整屏基准算缩放，避免被 Ui.densPx 误判成 4:3 屏缩一圈。 */
    void setDensOverride(float v) {
        if (v > 0 && Math.abs(v - densOverride) > 0.0001f) {
            densOverride = v;
            dens = v;
            barH = (int) (52 * dens);
            touchSlop = Math.max(12f, 8f * dens);
            invalidate();
        }
    }

    void setModeListener(Runnable r) { modeListener = r; }

    private void modeChanged() { if (modeListener != null) modeListener.run(); }

    /** 当前是否处于「预览」模式（上屏左右分屏：左预览 + 右对侧匣）；图片全屏查看时不分屏。 */
    boolean isSplitPreview() { return mode == MODE_PREVIEW && !imgFull; }

    void setLocation(File dir, int count) {
        locDir = dir;
        locCount = count;
        invalidate();
    }

    /** v1.47：图片全屏查看开关（A 键 / 轻点图片）。当前不是图片预览返回 false。 */
    boolean toggleImageFull() {
        if (pv == null || pv.loading || pv.kind != K_IMG || pv.bmp == null) return false;
        imgFull = !imgFull;
        panX = 0f;
        panY = 0f;
        modeChanged();
        invalidate();
        return true;
    }

    boolean isImageFull() { return imgFull == true; }

    void exitImageFull() {
        if (!imgFull) return;
        imgFull = false;
        modeChanged();
        invalidate();
    }

    void showWebShare() {
        mode = MODE_SHARE;
        resetScroll();
        modeChanged();
        invalidate();
    }

    void showPreview(File f) {
        mode = MODE_PREVIEW;
        resetScroll();
        imgFull = false;
        modeChanged();
        panX = 0f;
        panY = 0f;
        final int gen = ++pvGen;
        if (f == null) {
            pv = null;
            invalidate();
            return;
        }
        Pv ph = new Pv();
        ph.loading = true;
        ph.name = f.getName();
        ph.ext = Ui.ext(f.getName());
        ph.path = f.getAbsolutePath();
        ph.meta = L.t("读取中…");
        pv = ph;
        invalidate();
        pool.execute(new Runnable() {
            public void run() {
                if (gen != pvGen) return;
                final Pv data = loadPreview(new File(ph.path));
                if (gen != pvGen) return;
                ui.post(new Runnable() {
                    public void run() {
                        if (gen != pvGen) return;
                        pv = data;
                        scrollY = 0f;
                        invalidate();
                    }
                });
            }
        });
    }

    void showOverview() {
        mode = MODE_OVERVIEW;
        resetScroll();
        modeChanged();
        if (ov != null && ov.ready && System.currentTimeMillis() - ovAt < 15000) {
            invalidate();
            return;
        }
        final int gen = ++ovGen;
        if (ov == null || !ov.ready) {
            ov = new Ov();
            ov.names = new String[]{L.t("照片 / 视频"), L.t("下载"), L.t("文档"), L.t("音乐"), L.t("应用与系统"), L.t("其他")};
            ov.bytes = new long[6];
            ov.colors = new int[]{0xFF00796B, 0xFF2F6FD0, 0xFF6A1B9A, 0xFFAD1457, 0xFFEF6C00, 0xFF8D99A6};
        }
        invalidate();
        pool.execute(new Runnable() {
            public void run() {
                final Ov o = loadOverview();
                if (gen != ovGen) return;
                ui.post(new Runnable() {
                    public void run() {
                        if (gen != ovGen) return;
                        ov = o;
                        ovAt = System.currentTimeMillis();
                        invalidate();
                    }
                });
            }
        });
    }

    void showTarget(boolean move, List<File> src, String sizeText, long bytes, boolean bytesReady, File dest) {
        mode = MODE_TARGET;
        resetScroll();
        modeChanged();
        tMove = move;
        tSrc = src == null ? new ArrayList<File>() : src;
        tCount = tSrc.size();
        tSize = sizeText == null ? "" : sizeText;
        tBytes = bytes;
        tBytesReady = bytesReady;
        tDest = dest;
        invalidate();
    }

    void showProgress(boolean move, int doneItems, int totalItems, String name,
                      long doneBytes, long totalBytes, long speed, File dest) {
        mode = MODE_PROGRESS;
        resetScroll();
        modeChanged();
        prKind = move ? 1 : 0;
        prMove = move;
        prDone = doneItems;
        prTotal = Math.max(1, totalItems);
        prName = name == null ? "" : name;
        prBytes = doneBytes;
        prTotalBytes = totalBytes;
        prSpeed = speed;
        prDest = dest;
        invalidate();
    }

    /** v1.40：通用批量任务进度（kind 2=删除 3=撤销），按项数推进；totalItems<=0 表示正在扫描统计。 */
    void showOpProgress(int kind, int doneItems, int totalItems, String name,
                        long speedItems, File dest) {
        mode = MODE_PROGRESS;
        resetScroll();
        modeChanged();
        prKind = kind;
        prMove = false;
        prDone = doneItems;
        prTotal = totalItems;
        prName = name == null ? "" : name;
        prBytes = 0;
        prTotalBytes = 0;
        prSpeed = speedItems;
        prDest = dest;
        invalidate();
    }

    void showResult(boolean ok, String title, String detail, String hint) {
        showResult(ok, title, detail, hint, null, null, null);
    }

    void showResult(boolean ok, String title, String detail, String hint,
                    String[] labels, String[] values, int[] colors) {
        mode = MODE_RESULT;
        resetScroll();
        modeChanged();
        msgOk = ok;
        msgTitle = title == null ? "" : title;
        msgDetail = detail == null ? "" : detail;
        msgHint = hint == null ? "" : hint;
        resLabels = labels;
        resValues = values;
        resColors = colors;
        invalidate();
    }

    void showMessage(String title, String detail, String hint, int color) {
        mode = MODE_MESSAGE;
        resetScroll();
        modeChanged();
        msgTitle = title == null ? "" : title;
        msgDetail = detail == null ? "" : detail;
        msgHint = hint == null ? "" : hint;
        msgColor = color;
        invalidate();
    }

    /* ================= 小工具 ================= */

    private static void chip(Pv v, String t, int bg, int fg) {
        v.chipText.add(t);
        v.chipBg.add(bg);
        v.chipFg.add(fg);
    }

    private static void softChip(Pv v, String t) {
        chip(v, t, 0xFFE9EEF5, INK_SOFT);
    }

    private static String shortTime(String t) {
        return t != null && t.length() >= 16 ? t.substring(5) : (t == null ? "" : t);
    }

    private static String stripExt(String n) {
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    private static String shortExt(String ext) {
        if (ext == null || ext.isEmpty()) return L.t("文件");
        String u = ext.toUpperCase(Locale.ROOT);
        return u.length() > 4 ? u.substring(0, 4) : u;
    }

    private static int gcd(int a, int b) {
        while (b != 0) { int t = a % b; a = b; b = t; }
        return Math.max(1, a);
    }

    private static String bitrateText(String br) {
        if (br == null) return "-";
        try {
            long b = Long.parseLong(br.trim());
            if (b <= 0) return "-";
            if (b >= 1000000) return String.format(Locale.ROOT, "%.1f Mbps", b / 1000000.0);
            return Math.round(b / 1000.0) + " kbps";
        } catch (Throwable t) {
            return "-";
        }
    }

    private static int catOf(String ext, boolean dir) {
        if (dir) return 7;
        if (ext == null) return 6;
        switch (ext) {
            case "jpg": case "jpeg": case "png": case "webp": case "gif": case "bmp": case "heic":
                return 0;
            case "mp4": case "mkv": case "avi": case "mov": case "3gp": case "webm": case "ts":
            case "m4v": case "flv": case "wmv":
                return 1;
            case "mp3": case "flac": case "wav": case "ogg": case "m4a": case "aac": case "amr": case "mid":
                return 2;
            case "txt": case "log": case "md": case "pdf": case "doc": case "docx": case "xls":
            case "xlsx": case "ppt": case "pptx": case "csv": case "json": case "xml": case "ini":
            case "conf": case "cfg": case "html": case "htm": case "js": case "java": case "sh":
            case "py": case "prop": case "yml": case "yaml":
                return 3;
            case "apk":
                return 4;
            case "zip": case "rar": case "7z": case "tar": case "gz": case "bz2": case "xz":
                return 5;
            default:
                return 6;
        }
    }

    private static long treeSizeBudget(File dir, int[] budget) {
        if (budget[0] <= 0) return 0;
        return treeSizeBudgetKids(dir.listFiles(), budget);
    }

    private static long treeSizeBudgetKids(File[] kids, int[] budget) {
        if (kids == null) return 0;
        long s = 0;
        for (File k : kids) {
            if (--budget[0] <= 0) break;
            s += k.isDirectory() ? treeSizeBudget(k, budget) : k.length();
        }
        return s;
    }

    private static void buildCats(Pv v, int[] cnt, long[] by) {
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i < 8; i++) if (cnt[i] > 0) idx.add(i);
        Collections.sort(idx, new Comparator<Integer>() {
            public int compare(Integer a, Integer b) {
                return Long.compare(by[b], by[a]);
            }
        });
        List<String> names = new ArrayList<>();
        List<Long> bytes = new ArrayList<>();
        List<Integer> counts = new ArrayList<>();
        List<Integer> cols = new ArrayList<>();
        for (int i = 0; i < idx.size(); i++) {
            int c = idx.get(i);
            if (i < 5) {
                names.add(CAT_NAMES[c]);
                bytes.add(by[c]);
                counts.add(cnt[c]);
                cols.add(CAT_COLORS[c]);
            } else {
                int op = names.indexOf(L.t("其他"));
                if (op >= 0) {
                    bytes.set(op, bytes.get(op) + by[c]);
                    counts.set(op, counts.get(op) + cnt[c]);
                } else if (i == 5) {
                    names.add(L.t("其他"));
                    bytes.add(by[c]);
                    counts.add(cnt[c]);
                    cols.add(CAT_COLORS[6]);
                } else {
                    int last = names.size() - 1;
                    bytes.set(last, bytes.get(last) + by[c]);
                    counts.set(last, counts.get(last) + cnt[c]);
                }
            }
        }
        int n = names.size();
        v.catNames = names.toArray(new String[n]);
        v.catBytes = new long[n];
        v.catCounts = new int[n];
        v.catColors = new int[n];
        for (int i = 0; i < n; i++) {
            v.catBytes[i] = bytes.get(i);
            v.catCounts[i] = counts.get(i);
            v.catColors[i] = cols.get(i);
        }
    }

    /* ================= 预览加载（后台线程） ================= */

    private Pv loadPreview(File f) {
        Pv v = new Pv();
        v.name = f.getName();
        v.ext = Ui.ext(v.name);
        v.path = f.getAbsolutePath();
        v.size = f.isDirectory() ? 0 : f.length();
        v.time = FileOps.timeText(f.lastModified());
        v.mtimeShort = shortTime(v.time);

        if (f.isDirectory()) {
            loadDir(v, f);
            return v;
        }
        if (Ui.isImage(v.ext)) {
            Bitmap b = decodeImage(v.path, 1600);
            if (b != null) {
                loadImage(v, b);
                return v;
            }
        }
        if (Ui.isVideo(v.ext)) {
            if (loadVideo(v, f)) return v;
            return loadId(v, f);
        }
        if (Ui.isAudio(v.ext)) {
            loadAudio(v, f);
            return v;
        }
        if ("apk".equals(v.ext)) {
            if (loadApk(v, f)) return v;
        }
        if ("zip".equals(v.ext)) {
            if (loadZip(v, f)) return v;
        }
        if (Ui.isText(v.ext) || v.size <= 256 * 1024) {
            if (loadText(v, f)) return v;
        }
        return loadId(v, f);
    }

    private void loadDir(Pv v, File f) {
        v.kind = K_DIR;
        File[] kids = f.listFiles();
        int n = kids == null ? 0 : kids.length;
        List<File> list = new ArrayList<>();
        if (kids != null) list.addAll(Arrays.asList(kids));
        Collections.sort(list, FileOps.SORT_NAME);
        int[] cnt = new int[8];
        long[] by = new long[8];
        int[] budget = {20000};
        int dirs = 0, files = 0;
        long total = 0;
        long[] sizes = new long[list.size()];
        // v1.42：网格支持触摸滚动——最多收集前 120 项（含子目录项数，复用同一次 listFiles 结果）
        int rowCap = Math.min(120, list.size());
        String[] subs = new String[rowCap];
        for (int i = 0; i < list.size(); i++) {
            File k = list.get(i);
            long sz;
            if (k.isDirectory()) {
                dirs++;
                File[] ck = k.listFiles();
                if (i < rowCap) subs[i] = (ck == null ? 0 : ck.length) + L.t(" 项");
                sz = treeSizeBudgetKids(ck, budget);
            } else {
                files++;
                sz = k.length();
            }
            sizes[i] = sz;
            total += sz;
            int c = catOf(Ui.ext(k.getName()), k.isDirectory());
            cnt[c]++;
            by[c] += sz;
        }
        for (int ti = 0; ti < 3 && ti < list.size(); ti++) {
            int best = -1;
            long bv = 0;
            for (int j = 0; j < list.size(); j++) {
                if (sizes[j] > bv) { bv = sizes[j]; best = j; }
            }
            if (best < 0) break;
            File k = list.get(best);
            boolean isDir = k.isDirectory();
            Row tr = new Row(k.getName(), "", isDir ? CAT_COLORS[7] : Ui.extColor(Ui.ext(k.getName())), isDir);
            tr.bytes = sizes[best];
            v.top.add(tr);
            sizes[best] = -1;
        }
        v.total = n;
        v.meta = L.t("文件夹 · ") + n + L.t(" 项 · 共 ") + FileOps.sizeText(total) + " · " + v.time;
        v.caption = FileOps.sizeText(total);
        v.tiles.add(new Kt(L.t("子文件夹"), String.valueOf(dirs), 0xFF1A56C4));
        v.tiles.add(new Kt(L.t("文件"), String.valueOf(files), 0xFF2E7D32));
        v.tiles.add(new Kt(L.t("总大小"), FileOps.sizeText(total), 0xFF6A1B9A));
        v.tiles.add(new Kt(L.t("修改时间"), v.mtimeShort, 0xFF37474F));
        chip(v, L.t("文件夹"), CAT_COLORS[7], 0xFFFFFFFF);
        softChip(v, n + L.t(" 项"));
        softChip(v, L.t("共 ") + FileOps.sizeText(total));
        for (int i = 0; i < rowCap; i++) {
            File k = list.get(i);
            v.files.add(k);
            boolean isDir = k.isDirectory();
            String sub = isDir
                    ? (subs[i] != null ? subs[i] : L.t("文件夹"))
                    : FileOps.sizeText(k.length());
            v.rows.add(new Row(k.getName(), sub, isDir ? CAT_COLORS[7] : Ui.extColor(Ui.ext(k.getName())), isDir));
        }
        buildCats(v, cnt, by);
    }

    private void loadImage(Pv v, Bitmap b) {
        v.kind = K_IMG;
        v.bmp = b;
        v.imgW = b.getWidth();
        v.imgH = b.getHeight();
        v.caption = v.imgW + " × " + v.imgH + "  ·  " + FileOps.sizeText(v.size);
        int g = gcd(v.imgW, v.imgH);
        String ratio = (v.imgW / g <= 32 && v.imgH / g <= 32)
                ? (v.imgW / g) + ":" + (v.imgH / g)
                : String.format(Locale.ROOT, "%.2f : 1", v.imgW / (float) v.imgH);
        String mp = String.format(Locale.ROOT, "%.1f MP", v.imgW * (double) v.imgH / 1e6);
        v.kvs.add(new Kt(L.t("格式"), v.ext.toUpperCase(Locale.ROOT), 0));
        v.kvs.add(new Kt(L.t("分辨率"), v.imgW + " × " + v.imgH, 0));
        v.kvs.add(new Kt(L.t("宽高比"), ratio, 0));
        v.kvs.add(new Kt(L.t("像素"), mp, 0));
        v.kvs.add(new Kt(L.t("大小"), FileOps.sizeText(v.size), 0));
        v.kvs.add(new Kt(L.t("修改时间"), v.mtimeShort, 0));
        v.palette = paletteOf(b, 5);
        chip(v, L.t("图片"), CAT_COLORS[0], 0xFFFFFFFF);
        softChip(v, v.imgW + "×" + v.imgH);
        softChip(v, FileOps.sizeText(v.size));
        softChip(v, v.mtimeShort);
    }

    private static int[] paletteOf(Bitmap b, int n) {
        try {
            Bitmap s = Bitmap.createScaledBitmap(b, 40, 40, false);
            int[] px = new int[40 * 40];
            s.getPixels(px, 0, 40, 0, 0, 40, 40);
            if (s != b) s.recycle();
            HashMap<Integer, Integer> map = new HashMap<>();
            for (int c : px) {
                int a = (c >>> 24) & 0xFF;
                if (a < 128) continue;
                int r = (c >> 16) & 0xE0, g = (c >> 8) & 0xE0, bl = c & 0xE0;
                int key = 0xFF000000 | (r << 16) | (g << 8) | bl;
                Integer old = map.get(key);
                map.put(key, old == null ? 1 : old + 1);
            }
            List<Map.Entry<Integer, Integer>> es = new ArrayList<>(map.entrySet());
            Collections.sort(es, new Comparator<Map.Entry<Integer, Integer>>() {
                public int compare(Map.Entry<Integer, Integer> a, Map.Entry<Integer, Integer> c) {
                    return c.getValue() - a.getValue();
                }
            });
            int k = Math.min(n, es.size());
            int[] out = new int[k];
            for (int i = 0; i < k; i++) out[i] = es.get(i).getKey();
            return out;
        } catch (Throwable t) {
            return new int[0];
        }
    }

    private boolean loadVideo(Pv v, File f) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(v.path);
            String dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            String ws = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            String hs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            String rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            String br = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE);
            String fps = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE);
            long dms = 0;
            try { if (dur != null) dms = Long.parseLong(dur); } catch (Throwable ignored) {}
            int vw = 0, vh = 0;
            try {
                if (ws != null) vw = Integer.parseInt(ws);
                if (hs != null) vh = Integer.parseInt(hs);
            } catch (Throwable ignored) {}
            if ("90".equals(rot) || "270".equals(rot)) { int t = vw; vw = vh; vh = t; }
            String durTxt;
            if (dms >= 3600000) {
                durTxt = String.format(Locale.ROOT, "%d:%02d:%02d", dms / 3600000, (dms / 60000) % 60, (dms / 1000) % 60);
            } else {
                durTxt = String.format(Locale.ROOT, "%02d:%02d", (dms / 1000) / 60, (dms / 1000) % 60);
            }
            Bitmap frame = null;
            long t0 = dms > 2000 ? 1000 * 1000 : 0;
            try { frame = r.getFrameAtTime(t0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC); } catch (Throwable ignored) {}
            if (frame == null) return false;
            v.kind = K_VIDEO;
            v.bmp = frame;
            v.imgW = vw > 0 ? vw : frame.getWidth();
            v.imgH = vh > 0 ? vh : frame.getHeight();
            v.durText = durTxt;
            v.caption = durTxt + "  ·  " + v.imgW + " × " + v.imgH + "  ·  " + FileOps.sizeText(v.size);
            if (dms > 2500) {
                long[] ts = {dms * 300, dms * 700};
                for (long t : ts) {
                    try {
                        Bitmap kf = r.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                        if (kf != null) {
                            int tw = 180, th = Math.max(1, kf.getHeight() * tw / Math.max(1, kf.getWidth()));
                            Bitmap small = Bitmap.createScaledBitmap(kf, tw, th, true);
                            if (small != kf) kf.recycle();
                            v.frames.add(small);
                        }
                    } catch (Throwable ignored) {}
                }
            }
            v.meta = L.t("视频 · ") + durTxt + " · " + v.imgW + "×" + v.imgH + " · " + FileOps.sizeText(v.size) + " · " + v.time;
            v.kvs.add(new Kt(L.t("时长"), durTxt, 0));
            v.kvs.add(new Kt(L.t("分辨率"), v.imgW + " × " + v.imgH, 0));
            v.kvs.add(new Kt(L.t("大小"), FileOps.sizeText(v.size), 0));
            v.kvs.add(new Kt(L.t("码率"), bitrateText(br), 0));
            if (fps != null && !fps.isEmpty()) {
                String ft = null;
                try {
                    float fv = Float.parseFloat(fps.trim());
                    if (fv > 0 && fv < 300) ft = String.format(Locale.ROOT, "%.0f fps", fv);
                } catch (Throwable ignored) {}
                if (ft != null) v.kvs.add(new Kt(L.t("帧率"), ft, 0));
            }
            v.kvs.add(new Kt(L.t("修改时间"), v.mtimeShort, 0));
            chip(v, L.t("视频"), CAT_COLORS[1], 0xFFFFFFFF);
            softChip(v, durTxt);
            softChip(v, v.imgW + "×" + v.imgH);
            softChip(v, FileOps.sizeText(v.size));
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try { r.release(); } catch (Throwable ignored) {}
        }
    }

    private void loadAudio(Pv v, File f) {
        v.kind = K_AUDIO;
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        String title = stripExt(v.name), artist = "", album = "", durTxt = "--:--", brTxt = "-", srTxt = "";
        Bitmap art = null;
        try {
            r.setDataSource(v.path);
            String t = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
            String a = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
            String al = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
            String dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            String br = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE);
            String sr = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE);
            if (t != null && !t.trim().isEmpty()) title = t.trim();
            if (a != null) artist = a.trim();
            if (al != null) album = al.trim();
            long dms = 0;
            try { if (dur != null) dms = Long.parseLong(dur); } catch (Throwable ignored) {}
            if (dms > 0) {
                if (dms >= 3600000) {
                    durTxt = String.format(Locale.ROOT, "%d:%02d:%02d", dms / 3600000, (dms / 60000) % 60, (dms / 1000) % 60);
                } else {
                    durTxt = String.format(Locale.ROOT, "%02d:%02d", (dms / 1000) / 60, (dms / 1000) % 60);
                }
            }
            brTxt = bitrateText(br);
            try { if (sr != null) srTxt = Math.round(Integer.parseInt(sr.trim()) / 1000f) + " kHz"; } catch (Throwable ignored) {}
            byte[] pic = null;
            try { pic = r.getEmbeddedPicture(); } catch (Throwable ignored) {}
            if (pic != null) {
                Bitmap raw = BitmapFactory.decodeByteArray(pic, 0, pic.length);
                if (raw != null) {
                    int tw = 320, th = Math.max(1, raw.getHeight() * tw / Math.max(1, raw.getWidth()));
                    art = Bitmap.createScaledBitmap(raw, tw, th, true);
                    if (art != raw) raw.recycle();
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try { r.release(); } catch (Throwable ignored) {}
        }
        v.bmp = art;
        v.audioTitle = title;
        String sub = artist;
        if (!album.isEmpty()) sub = sub.isEmpty() ? album : sub + " · " + album;
        if (sub.isEmpty()) sub = v.ext.toUpperCase(Locale.ROOT) + L.t(" 音频");
        v.audioSub = sub;
        long kbps = 0;
        try {
            if (brTxt.endsWith("kbps")) kbps = Long.parseLong(brTxt.replace(" kbps", "").trim());
            else if (brTxt.contains("Mbps")) kbps = Math.round(Double.parseDouble(brTxt.replace(" Mbps", "").trim()) * 1000);
        } catch (Throwable ignored) {}
        boolean lossless = "flac".equals(v.ext) || "wav".equals(v.ext) || "ape".equals(v.ext) || "alac".equals(v.ext);
        if (lossless) {
            v.aqLabel = L.t("无损音质");
            v.aqDesc = L.t("无损编码，保留完整细节");
            v.aqColor = 0xFF00796B;
        } else if (kbps >= 256) {
            v.aqLabel = L.t("高品质");
            v.aqDesc = L.t("适合音乐欣赏与收藏");
            v.aqColor = 0xFF1A56C4;
        } else if (kbps >= 128) {
            v.aqLabel = L.t("标准音质");
            v.aqDesc = L.t("日常收听够用");
            v.aqColor = 0xFFEF6C00;
        } else if (kbps > 0) {
            v.aqLabel = L.t("低码率");
            v.aqDesc = L.t("体积小，细节较少");
            v.aqColor = 0xFF8D99A6;
        } else {
            v.aqLabel = L.t("音质未知");
            v.aqDesc = L.t("缺少码率信息");
            v.aqColor = 0xFF8D99A6;
        }
        v.aqBit = "-".equals(brTxt) ? "" : brTxt;
        v.meta = L.t("音频 · ") + durTxt + " · " + FileOps.sizeText(v.size) + " · " + v.time;
        v.kvs.add(new Kt(L.t("时长"), durTxt, 0));
        v.kvs.add(new Kt(L.t("比特率"), brTxt, 0));
        v.kvs.add(new Kt(L.t("采样率"), srTxt.isEmpty() ? "-" : srTxt, 0));
        v.kvs.add(new Kt(L.t("格式"), v.ext.toUpperCase(Locale.ROOT), 0));
        v.kvs.add(new Kt(L.t("大小"), FileOps.sizeText(v.size), 0));
        v.kvs.add(new Kt(L.t("修改时间"), v.mtimeShort, 0));
        chip(v, L.t("音频"), CAT_COLORS[2], 0xFFFFFFFF);
        softChip(v, durTxt);
        softChip(v, FileOps.sizeText(v.size));
        softChip(v, v.mtimeShort);
    }

    private boolean loadApk(Pv v, File f) {
        try {
            PackageManager pm = getContext().getPackageManager();
            PackageInfo pi = pm.getPackageArchiveInfo(v.path, PackageManager.GET_PERMISSIONS);
            if (pi == null) return false;
            ApplicationInfo ai = pi.applicationInfo;
            if (ai == null) return false;
            ai.sourceDir = v.path;
            ai.publicSourceDir = v.path;
            String label = String.valueOf(ai.loadLabel(pm));
            Bitmap ib = drawableToBitmap(ai.loadIcon(pm), 192);
            String ver = pi.versionName == null ? "-" : pi.versionName;
            String pkg = pi.packageName;
            String state;
            int stateColor, stateBg;
            try {
                PackageInfo inst = pm.getPackageInfo(pkg, 0);
                int ic = inst.versionCode, ac = pi.versionCode;
                if (ic == ac) {
                    state = L.t("本机已安装 · 同版本");
                    stateColor = Ui.OK;
                    stateBg = Ui.OK_BG;
                } else if (ic < ac) {
                    state = L.t("本机已安装 · 可更新");
                    stateColor = 0xFFE65100;
                    stateBg = SOFT_ORANGE;
                } else {
                    state = L.t("本机已安装 · 新版 v") + (inst.versionName == null ? "?" : inst.versionName);
                    stateColor = 0xFF1A56C4;
                    stateBg = SOFT_BLUE;
                }
            } catch (Throwable t) {
                state = L.t("本机未安装");
                stateColor = INK_SOFT;
                stateBg = 0xFFEDF1F6;
            }
            int perms = pi.requestedPermissions == null ? 0 : pi.requestedPermissions.length;
            int minS = ai.minSdkVersion, tgtS = ai.targetSdkVersion;
            v.kind = K_APK;
            v.bmp = ib;
            v.appLabel = label;
            v.appPkg = pkg;
            v.installState = state;
            v.installFg = stateColor;
            v.installBg = stateBg;
            v.meta = L.t("安装包 · ") + label + L.t(" · 版本 ") + ver + " · " + FileOps.sizeText(v.size);
            v.tiles.add(new Kt(L.t("版本"), "v" + ver, 0xFF1A56C4));
            v.tiles.add(new Kt(L.t("大小"), FileOps.sizeText(v.size), 0xFF2E7D32));
            v.tiles.add(new Kt(L.t("最低系统"), minS > 0 ? "Android " + minS : "-", 0xFF37474F));
            v.tiles.add(new Kt(L.t("目标系统"), tgtS > 0 ? "Android " + tgtS : "-", 0xFF37474F));
            v.tiles.add(new Kt(L.t("权限数量"), perms + L.t(" 项"), 0xFF6A1B9A));
            v.tiles.add(new Kt(L.t("修改时间"), v.mtimeShort, 0xFFEF6C00));
            chip(v, L.t("安装包"), CAT_COLORS[4], 0xFFFFFFFF);
            softChip(v, "v" + ver);
            softChip(v, FileOps.sizeText(v.size));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean loadZip(Pv v, File f) {
        ZipFile zf = null;
        try {
            zf = new ZipFile(v.path);
            int n = 0;
            long packed = 0, unpacked = 0;
            int[] cnt = new int[8];
            long[] by = new long[8];
            List<Row> all = new ArrayList<>();
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                n++;
                String name = ze.getName();
                boolean isDir = ze.isDirectory();
                long sz = Math.max(0, ze.getSize()), cs = Math.max(0, ze.getCompressedSize());
                if (isDir) continue;
                unpacked += sz;
                packed += cs;
                int c = catOf(Ui.ext(name), false);
                cnt[c]++;
                by[c] += sz;
                if (all.size() < 200) all.add(new Row(name, FileOps.sizeText(sz), CAT_COLORS[c], false));
            }
            v.kind = K_ZIP;
            v.total = n;
            v.zipPacked = packed;
            v.zipUnpacked = unpacked;
            v.rows.addAll(all);
            v.meta = L.t("压缩包 · ") + n + L.t(" 个条目 · ") + FileOps.sizeText(v.size) + " · " + v.time;
            v.tiles.add(new Kt(L.t("条目数"), String.valueOf(n), 0xFF1A56C4));
            v.tiles.add(new Kt(L.t("压缩后"), FileOps.sizeText(v.size), 0xFF2F6FD0));
            v.tiles.add(new Kt(L.t("解压后"), FileOps.sizeText(unpacked), 0xFF00796B));
            String ratio = unpacked > 0 ? Math.round(packed * 100.0 / unpacked) + "%" : "-";
            v.tiles.add(new Kt(L.t("压缩率"), ratio, 0xFFEF6C00));
            buildCats(v, cnt, by);
            chip(v, L.t("压缩包"), CAT_COLORS[5], 0xFFFFFFFF);
            softChip(v, n + L.t(" 条目"));
            softChip(v, FileOps.sizeText(v.size));
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (zf != null) try { zf.close(); } catch (IOException ignored) {}
        }
    }

    private static final int TEXT_CHUNK = 256 * 1024;    // 每次读取字节
    private static final int TEXT_PAGE_LINES = 2000;     // 首屏 / 每次「继续加载」最多显示的行数

    /** v1.47：文本预览——自动识别 UTF-8 / GBK / UTF-16，首屏最多 2000 行，余下可点「继续加载」。 */
    private boolean loadText(Pv v, File f) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(v.path);
            byte[] buf = new byte[(int) Math.min(TEXT_CHUNK, Math.max(1, v.size))];
            int n = 0;
            while (n < buf.length) {
                int r = in.read(buf, n, buf.length - n);
                if (r <= 0) break;
                n += r;
            }
            if (n <= 0) {
                v.kind = K_TXT;
                v.meta = L.t("文本 · 0B · ") + v.time;
                v.lineCount = 0;
                v.charCount = 0;
                v.tiles.add(new Kt(L.t("行数"), "0", 0xFF37474F));
                v.tiles.add(new Kt(L.t("字符"), "0", 0xFF6A1B9A));
                v.tiles.add(new Kt(L.t("大小"), "0B", 0xFF2E7D32));
                v.tiles.add(new Kt(L.t("修改时间"), v.mtimeShort, 0xFFEF6C00));
                chip(v, L.t("文本"), CAT_COLORS[3], 0xFFFFFFFF);
                softChip(v, L.t("空文件"));
                return true;
            }
            Enc.Dec dc = Enc.detect(buf, 0, n);
            if (dc == null) return false;
            boolean utf16 = dc.name.startsWith("UTF-16");
            if (!utf16) {
                int bad = 0;
                for (int i = 0; i < n; i++) {
                    int ch = buf[i] & 0xFF;
                    if (ch == 0) return false;
                    if (ch < 9 || (ch > 13 && ch < 32)) bad++;
                }
                if (bad > n / 20) return false;
            }
            v.kind = K_TXT;
            v.textEnc = dc.name;
            v.textCharset = Enc.charsetOf(dc.name);
            v.textOffset = dc.bom + dc.used;
            v.textEof = v.textOffset >= v.size;
            v.textPending = "";
            v.textCarry = "";
            v.lines.clear();
            v.lineCount = countFileLines(v.path, dc.name, dc.bom);
            feedText(v, dc.text, TEXT_PAGE_LINES);
            v.textMore = !v.textEof || !v.textPending.isEmpty() || !v.textCarry.isEmpty();
            v.textTruncated = v.textMore;
            v.charCount = dc.text.length() + (v.textEof ? 0 : (int) Math.max(0, v.size - v.textOffset));
            v.meta = L.t("文本 · ") + v.textEnc + " · " + FileOps.sizeText(v.size) + " · " + v.time;
            v.tiles.add(new Kt(L.t("行数"), String.valueOf(v.lineCount), 0xFF37474F));
            v.tiles.add(new Kt(L.t("字符"), L.t("约 ") + v.charCount, 0xFF6A1B9A));
            v.tiles.add(new Kt(L.t("大小"), FileOps.sizeText(v.size), 0xFF2E7D32));
            v.tiles.add(new Kt(L.t("修改时间"), v.mtimeShort, 0xFFEF6C00));
            chip(v, L.t("文本"), CAT_COLORS[3], 0xFFFFFFFF);
            softChip(v, v.textEnc);
            softChip(v, v.lineCount + L.t(" 行"));
            softChip(v, FileOps.sizeText(v.size));
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
        }
    }

    /** 统计整个文件的逻辑行数（UTF-8 / GBK 数 0x0A；UTF-16 数对应的换行码元）。 */
    private static int countFileLines(String path, String encName, int bom) {
        InputStream in = null;
        try {
            in = new FileInputStream(path);
            byte[] buf = new byte[65536];
            long total = 0, nl = 0;
            int prev = -1, last = -1, r;
            boolean le = "UTF-16LE".equals(encName), be = "UTF-16BE".equals(encName);
            while ((r = in.read(buf)) > 0) {
                for (int i = 0; i < r; i++) {
                    int c = buf[i] & 0xFF;
                    if (le) {
                        if (prev == 0x0A && c == 0x00) nl++;
                    } else if (be) {
                        if (prev == 0x00 && c == 0x0A) nl++;
                    } else if (c == 0x0A) nl++;
                    prev = c;
                    last = c;
                    total++;
                }
            }
            if (total - bom <= 0) return 0;
            boolean endsNl;
            if (le) endsNl = (prev == 0x0A && last == 0x00);
            else if (be) endsNl = (prev == 0x00 && last == 0x0A);
            else endsNl = (last == 0x0A);
            return (int) Math.max(0, nl + (endsNl ? 0 : 1));
        } catch (Throwable t) {
            return 0;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
        }
    }

    /** 把已解码文本拆行追加到 v.lines（最多 maxAdd 行）；未处理完的留在 pending / carry，供下次继续。 */
    private static void feedText(Pv v, String chunk, int maxAdd) {
        String all = v.textCarry + (chunk == null ? "" : chunk);
        v.textCarry = "";
        int pos = 0, added = 0, len = all.length();
        while (pos < len && added < maxAdd) {
            int nl = all.indexOf('\n', pos);
            if (nl < 0) {
                String rest = all.substring(pos);
                if (v.textEof) {
                    v.lines.add(cleanTextLine(rest));
                    added++;
                } else {
                    v.textCarry = rest;
                }
                pos = len;
                break;
            }
            String line = all.substring(pos, nl);
            if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
            v.lines.add(cleanTextLine(line));
            added++;
            pos = nl + 1;
        }
        if (pos < len) v.textPending = all.substring(pos) + v.textPending;
    }

    private static String cleanTextLine(String s) {
        return s.indexOf('\t') >= 0 ? s.replace("\t", "    ") : s;
    }

    /** 从 textOffset 继续读一块并解码追加到 pending；遇错 / 读完置 textEof。 */
    private void readNextTextChunk(Pv v) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(v.path);
            long skip = v.textOffset;
            while (skip > 0) {
                long s = in.skip(skip);
                if (s <= 0) {
                    if (in.read() < 0) { skip = 0; break; }
                    skip--;
                } else {
                    skip -= s;
                }
            }
            byte[] buf = new byte[TEXT_CHUNK];
            int n = 0;
            while (n < buf.length) {
                int r = in.read(buf, n, buf.length - n);
                if (r <= 0) break;
                n += r;
            }
            if (n <= 0) { v.textEof = true; return; }
            Enc.Dec dc = Enc.decodeChunk(buf, 0, n, v.textCharset);
            if (!dc.ok || dc.used <= 0) {
                v.textOffset += n;
                v.textEof = v.textOffset >= v.size;
                return;
            }
            v.textOffset += dc.used;
            v.textEof = v.textOffset >= v.size;
            v.textPending = dc.text + v.textPending;
        } catch (Throwable t) {
            v.textEof = true;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
        }
    }

    /** v1.47：点「继续加载」——每次最多追加 2000 行（必要时连续读多个 256KB 块，单次最多 6 块）。 */
    void loadMoreText() {
        Pv v = pv;
        if (v == null || v.kind != K_TXT || !v.textMore) return;
        int added = 0, guard = 0;
        while (added < TEXT_PAGE_LINES && guard++ < 8) {
            int before = v.lines.size();
            if (!v.textPending.isEmpty()) {
                String p = v.textPending;
                v.textPending = "";
                feedText(v, p, TEXT_PAGE_LINES - added);
            } else if (!v.textEof) {
                readNextTextChunk(v);
                if (!v.textPending.isEmpty()) {
                    String p = v.textPending;
                    v.textPending = "";
                    feedText(v, p, TEXT_PAGE_LINES - added);
                }
            } else {
                break;
            }
            added += v.lines.size() - before;
            if (v.textPending.isEmpty() && v.textCarry.isEmpty() && v.textEof) break;
            if (added >= TEXT_PAGE_LINES) break;
        }
        v.textMore = !v.textEof || !v.textPending.isEmpty() || !v.textCarry.isEmpty();
        v.textTruncated = v.textMore;
        v.charCount = (int) Math.min(Integer.MAX_VALUE - 1000L, v.charCount + added * 16L);
        invalidate();
    }

    private Pv loadId(Pv v, File f) {
        v.kind = K_ID;
        String t = v.ext.isEmpty() ? L.t("文件") : v.ext.toUpperCase(Locale.ROOT) + L.t(" 文件");
        v.meta = t + " · " + FileOps.sizeText(v.size) + " · " + v.time;
        v.hex = hexDump(f, 48);
        File par = f.getParentFile();
        v.kvs.add(new Kt(L.t("类型"), v.ext.isEmpty() ? L.t("未知") : v.ext.toUpperCase(Locale.ROOT), 0));
        v.kvs.add(new Kt(L.t("大小"), FileOps.sizeText(v.size) + "（" + v.size + L.t(" 字节）"), 0));
        v.kvs.add(new Kt(L.t("修改时间"), v.time, 0));
        v.kvs.add(new Kt(L.t("所在目录"), par == null ? "-" : par.getAbsolutePath(), 0));
        chip(v, v.ext.isEmpty() ? L.t("文件") : v.ext.toUpperCase(Locale.ROOT), Ui.extColor(v.ext), 0xFFFFFFFF);
        softChip(v, FileOps.sizeText(v.size));
        softChip(v, v.mtimeShort);
        return v;
    }

    private static String hexDump(File f, int max) {
        InputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] buf = new byte[max];
            int n = in.read(buf);
            if (n <= 0) return L.t("（空文件）");
            StringBuilder sb = new StringBuilder();
            for (int off = 0; off < n; off += 12) {
                if (off > 0) sb.append('\n');
                sb.append(String.format(Locale.ROOT, "%04X  ", off));
                StringBuilder asc = new StringBuilder();
                for (int j = 0; j < 12; j++) {
                    if (off + j < n) {
                        int b = buf[off + j] & 0xFF;
                        sb.append(String.format(Locale.ROOT, "%02X ", b));
                        asc.append(b >= 32 && b < 127 ? (char) b : '.');
                    } else {
                        sb.append("   ");
                    }
                }
                sb.append(' ').append(asc);
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
        }
    }

    private static Bitmap decodeImage(String path, int maxDim) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int ss = 1;
            while (o.outWidth / ss > maxDim || o.outHeight / ss > maxDim) ss *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = ss;
            return BitmapFactory.decodeFile(path, o2);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Bitmap drawableToBitmap(Drawable d, int sizePx) {
        if (d == null) return null;
        try {
            Bitmap b = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            d.setBounds(0, 0, sizePx, sizePx);
            d.draw(c);
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    private Ov loadOverview() {
        Ov o = new Ov();
        List<File> roots = FileOps.roots();
        File root = roots.get(0);
        long[] dk = FileOps.disk(root);
        o.total = dk[0];
        o.used = dk[1];
        o.avail = dk[2];
        o.names = new String[]{L.t("照片 / 视频"), L.t("下载"), L.t("文档"), L.t("音乐"), L.t("应用与系统"), L.t("其他")};
        o.colors = new int[]{0xFF00796B, 0xFF2F6FD0, 0xFF6A1B9A, 0xFFAD1457, 0xFFEF6C00, 0xFF8D99A6};
        long media = FileOps.dirSize(new File(root, "DCIM")) + FileOps.dirSize(new File(root, "Pictures"))
                + FileOps.dirSize(new File(root, "Movies"));
        long dl = FileOps.dirSize(new File(root, "Download"));
        long doc = FileOps.dirSize(new File(root, "Documents"));
        long music = FileOps.dirSize(new File(root, "Music"));
        long android = FileOps.dirSize(new File(root, "Android"));
        long sum = media + dl + doc + music + android;
        long other = Math.max(0, o.used - sum);
        o.bytes = new long[]{media, dl, doc, music, android, other};
        if (roots.size() > 1) {
            File sd = roots.get(1);
            long[] sk = FileOps.disk(sd);
            if (sk[0] > 0) {
                o.hasSd = true;
                o.sdTotal = sk[0];
                o.sdUsed = sk[1];
                o.sdName = L.t("TF卡");
            }
        }
        o.ready = true;
        return o;
    }

    /* ================= 通用绘制 ================= */

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w > 0 && h > 0) dens = densOverride > 0 ? densOverride : Ui.densPx(w, h);   // 按 View 真实像素自适应（分屏时固定用整屏基准）
        barH = (int) (52 * dens);
        touchSlop = Math.max(12f, 8f * dens);
    }

    private void resetScroll() {
        if (scroller != null) scroller.forceFinished(true);
        removeCallbacks(flingTick);
        scrollY = 0f;
        maxScrollY = 0f;
    }

    private void applyScroll(float y) {
        if (y < 0f) y = 0f; else if (y > maxScrollY) y = maxScrollY;
        scrollY = y;
    }

    private void drawVScroll(Canvas c, float maxScroll, float y, float top, float bot, float x, float d) {
        if (maxScroll <= 0.5f || bot - top < 24 * d) return;
        float w = 3.2f * d, hgt = bot - top;
        float thumbH = Math.max(26 * d, hgt * hgt / (hgt + maxScroll));
        if (thumbH > hgt) thumbH = hgt;
        float ty = top + (hgt - thumbH) * Math.min(1f, Math.max(0f, y / maxScroll));
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x2E808A96);
        c.drawRect(x, top, x + w, bot, p);
        p.setColor(0xA6596470);
        c.drawRect(x, ty, x + w, ty + thumbH, p);
    }

    private void card(Canvas c, float l, float t, float r, float b, float rad, float d) {
        RectF rc = new RectF(l, t, r, b);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        Ui.rr(c, rc, rad, rad, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1f * d);
        p.setColor(LINE);
        Ui.rr(c, rc, rad, rad, p);
        p.setStyle(Paint.Style.FILL);
    }

    private void sectionTitle(Canvas c, float l, float base, String text, String right, float rRight, float d) {
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.FB);
        p.setTextSize(13 * d);
        p.setColor(Ui.TXT);
        c.drawText(text, l, base, p);
        if (right != null && !right.isEmpty()) {
            p.setTypeface(Ui.F);
            p.setTextSize(10.5f * d);
            p.setColor(Ui.TXT_FAINT);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(right, rRight, base, p);
            p.setTextAlign(Paint.Align.LEFT);
        }
    }

    /** 自动缩小字号以塞进 maxW，再不行才省略号 */
    private void autoText(Canvas c, String s, float x, float base, float maxW, float startDp, float minDp, float d) {
        float ts = startDp * d, minTs = minDp * d;
        p.setTextSize(ts);
        while (ts > minTs && p.measureText(s) > maxW) {
            ts -= 0.5f * d;
            p.setTextSize(ts);
        }
        c.drawText(Ui.fit(p, s, maxW), x, base, p);
    }

    /** 指标卡：左上小标签 + 左下数值 + 左侧色条 */
    private void tile(Canvas c, RectF r, String label, String value, int accent, float d) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        Ui.rr(c, r, 10 * d, 10 * d, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1f * d);
        p.setColor(LINE);
        Ui.rr(c, r, 10 * d, 10 * d, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(accent);
        Ui.rr(c, new RectF(r.left + 8 * d, r.top + 11 * d, r.left + 11.2f * d, r.bottom - 11 * d), 1.6f * d, 1.6f * d, p);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.F);
        p.setTextSize(10 * d);
        p.setColor(Ui.TXT_FAINT);
        c.drawText(Ui.fit(p, label, r.width() - 26 * d), r.left + 18 * d, r.top + 15.5f * d, p);
        p.setTypeface(Ui.FB);
        p.setColor(Ui.TXT);
        autoText(c, value, r.left + 18 * d, r.bottom - 9.5f * d, r.width() - 26 * d, 15.5f, 10.5f, d);
    }

    /** 大指标卡（APK）：标签在上、数值在下，均左对齐 */
    private void bigTile(Canvas c, RectF r, String label, String value, int accent, float d) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        Ui.rr(c, r, 12 * d, 12 * d, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1f * d);
        p.setColor(LINE);
        Ui.rr(c, r, 12 * d, 12 * d, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(accent);
        Ui.rr(c, new RectF(r.left, r.top + 13 * d, r.left + 3.6f * d, r.bottom - 13 * d), 2 * d, 2 * d, p);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.F);
        p.setTextSize(9.8f * d);
        p.setColor(Ui.TXT_FAINT);
        c.drawText(Ui.fit(p, label, r.width() - 24 * d), r.left + 12 * d, r.top + 18 * d, p);
        p.setTypeface(Ui.FB);
        p.setColor(Ui.TXT);
        autoText(c, value, r.left + 12 * d, r.bottom - 13 * d, r.width() - 24 * d, 15.5f, 9.5f, d);
    }

    /** 结果页 KPI：数值居中在上，标签在下，顶部色条 */
    private void kpi(Canvas c, RectF r, String label, String value, int accent, float d) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        Ui.rr(c, r, 12 * d, 12 * d, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1f * d);
        p.setColor(LINE);
        Ui.rr(c, r, 12 * d, 12 * d, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(accent);
        Ui.rr(c, new RectF(r.centerX() - 12 * d, r.top + 10 * d, r.centerX() + 12 * d, r.top + 13 * d), 1.5f * d, 1.5f * d, p);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Ui.FB);
        p.setTextSize(19 * d);
        p.setColor(Ui.TXT);
        c.drawText(Ui.fit(p, value, r.width() - 16 * d), r.centerX(), r.top + 38 * d, p);
        p.setTypeface(Ui.F);
        p.setTextSize(10.5f * d);
        p.setColor(Ui.TXT_SUB);
        c.drawText(Ui.fit(p, label, r.width() - 16 * d), r.centerX(), r.top + 56 * d, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    private void iconBox(Canvas c, RectF r, String label, int color, float ts, float d) {
        p.setColor(color);
        Ui.rr(c, r, 8 * d, 8 * d, p);
        p.setColor(0xFFFFFFFF);
        p.setTypeface(Ui.FB);
        p.setTextSize(ts);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(label, r.centerX(), r.centerY() + ts * 0.36f, p);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.F);
    }

    private void drawBitmapRounded(Canvas c, Bitmap b, RectF dst, float rad, boolean centerCrop) {
        c.save();
        Path clip = new Path();
        clip.addRoundRect(dst, rad, rad, Path.Direction.CW);
        c.clipPath(clip);
        if (centerCrop) {
            float sc = Math.max(dst.width() / b.getWidth(), dst.height() / b.getHeight());
            float sw = dst.width() / sc, sh = dst.height() / sc;
            float sx = (b.getWidth() - sw) / 2f, sy = (b.getHeight() - sh) / 2f;
            android.graphics.Rect src = new android.graphics.Rect((int) sx, (int) sy, (int) (sx + sw), (int) (sy + sh));
            c.drawBitmap(b, src, dst, null);
        } else {
            c.drawBitmap(b, null, dst, null);
        }
        c.restore();
    }

    /* ================= 绘制入口 ================= */

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (barH == 0) barH = (int) (52 * dens);
        int w = getWidth(), h = getHeight();
        float d = dens;
        c.drawColor(PAGE);
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.F);
        p.setStrokeCap(Paint.Cap.BUTT);
        // v1.42：每帧先清零滚动元数据，由支持滚动的预览绘制方法（文本 / 文件夹 / 压缩包）重新给出
        scrollAreaTop = 0f;
        scrollAreaBot = 0f;
        maxScrollY = 0f;
        // v1.47：每帧重置触摸热点
        imgRectValid = false;
        textMoreValid = false;
        dgRows = 0;

        // v1.47：图片全屏查看（整屏暗底 + 放大 1.55 倍，拖动平移）
        if (mode == MODE_PREVIEW && imgFull && pv != null && !pv.loading && pv.kind == K_IMG && pv.bmp != null) {
            drawImageFull(c, w, h, d);
            return;
        }

        String tag;
        int tagBg;
        switch (mode) {
            case MODE_OVERVIEW: tag = L.t("存储概览"); tagBg = 0xFF00796B; break;
            case MODE_TARGET: tag = L.t("搬运确认"); tagBg = Ui.MARK; break;
            case MODE_PROGRESS: tag = L.t("进行中"); tagBg = Ui.BTN_PRIMARY; break;
            case MODE_RESULT: tag = L.t("完成"); tagBg = msgOk ? Ui.OK : Ui.BTN_DANGER; break;
            case MODE_MESSAGE:
                tag = L.t("提示");
                tagBg = (msgColor == Ui.BTN_DANGER) ? Ui.BTN_DANGER : (msgColor == Ui.MARK ? Ui.MARK : Ui.ACCENT);
                break;
            case MODE_SHARE: tag = L.t("局域网共享"); tagBg = 0xFF00897B; break;
            default: tag = L.t("预览"); tagBg = Ui.ACCENT; break;
        }
        drawTopBar(c, w, d, tag, tagBg);

        switch (mode) {
            case MODE_OVERVIEW: drawOverview(c, w, h, d); break;
            case MODE_TARGET: drawTarget(c, w, h, d); break;
            case MODE_PROGRESS: drawProgress(c, w, h, d); break;
            case MODE_RESULT: drawResult(c, w, h, d); break;
            case MODE_MESSAGE: drawMessage(c, w, h, d); break;
            case MODE_SHARE: drawShare(c, w, h, d); break;
            default: drawPreview(c, w, h, d); break;
        }
        if (mode == MODE_SHARE) {
            postInvalidateDelayed(1000);   // 状态 / 地址 / 日志实时刷新
        }
        if (FileOps.volumes().size() < 2) {
            long now = android.os.SystemClock.uptimeMillis();
            if (volRetryUntil == 0) volRetryUntil = now + 9000;
            if (now < volRetryUntil) postInvalidateDelayed(700);
        } else {
            volRetryUntil = 0;
        }
    }

    private String locText() {
        return FileOps.crumb(locDir, locCount);
    }

    private void drawTopBar(Canvas c, int w, float d, String tag, int tagBg) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        c.drawRect(0, 0, w, barH, p);
        p.setColor(Ui.INK);
        c.drawRect(0, barH - 4, w, barH, p);

        // 右：电量 + 时钟状态胶囊（贴右缘）
        String clk;
        try {
            clk = new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date());
        } catch (Throwable t) {
            clk = "";
        }
        float stLeft = drawStatusCapsule(c, w - 16 * d, d, clk, Batt.pct(getContext()), Batt.charging(getContext()));

        // 模式标签：默认「预览」不显示（与下方内容标题重复）；特殊状态（存储概览/搬运确认/进行中/完成/提示/局域网共享）保留
        float rightBound = stLeft - 14 * d;
        if (!L.t("预览").equals(tag)) {
            p.setTypeface(Ui.FB);
            p.setTextSize(12 * d);
            p.setTextAlign(Paint.Align.LEFT);
            float tw = p.measureText(tag) + 24 * d;
            float th = 26 * d;
            float ty = (barH - th) / 2f;
            float tr = stLeft - 10 * d;
            RectF tagR = new RectF(tr - tw, ty, tr, ty + th);
            p.setColor(tagBg);
            Ui.rr(c, tagR, th / 2, th / 2, p);
            p.setColor(0xFFFFFFFF);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(tag, tagR.centerX(), tagR.centerY() + 4.3f * d, p);
            rightBound = tagR.left - 16 * d;
        }

        // 剩余容量：与下屏共用 VolStrip 胶囊（同一套带框胶囊 / 全称“内部存储” / 尺寸配色完全一致）
        List<FileOps.Vol> vols = FileOps.volumes();
        float lx = 16 * d;
        float vLeft = VolStrip.draw(c, p, d, rightBound, lx + 96 * d, barH / 2f,
                vols, FileOps.volIndex(vols, locDir), null);

        // 目录面包屑：从左边距起排，宽度比旧版多出“览 + 上屏 · 展示”和“预览”两块
        String loc = locText();
        if (!loc.isEmpty()) {
            p.setTypeface(Ui.F);
            p.setTextSize(12 * d);
            p.setColor(0xFF6B7686);
            p.setTextAlign(Paint.Align.LEFT);
            float rb = Math.min(vLeft, rightBound) - 14 * d;
            float maxW = rb - lx;
            if (maxW > 40 * d) c.drawText(Ui.fit(p, loc, maxW), lx, barH * 0.5f + 4.5f * d, p);
        }
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.F);
    }

    /** v1.45：顶栏最右「时钟 | 🔋 百分比」状态胶囊——把时间和电量并排放在上屏一处。
     *  电量读不到（pct<0）时只画时钟；返回胶囊左缘 x。 */
    private float drawStatusCapsule(Canvas c, float right, float d, String clk, int pct, boolean chg) {
        float ch = 26 * d, padH = 10 * d, gap = 8 * d, divW = 1.2f * d;
        float bw = 22 * d, bh = 12 * d, nubW = 2.4f * d;
        float clkW = 0, pctW = 0;
        String pctTxt = null;
        p.setTypeface(Ui.FB);
        p.setTextSize(13 * d);
        if (!clk.isEmpty()) clkW = p.measureText(clk);
        if (pct >= 0) {
            pctTxt = pct + "%";
            p.setTextSize(11.5f * d);
            pctW = p.measureText(pctTxt);
        }
        float total = padH * 2 + clkW;
        if (pctTxt != null) total += gap + divW + gap + nubW + bw + 5 * d + pctW;
        float left = right - total;
        float top = (barH - ch) / 2f, cy = top + ch / 2f;

        // 浅灰胶囊底 + 细描边
        // Ui.rr 自带像素墨线边框（高 26dp 不触发投影），浅灰底 + 墨线框与全应用风格一致
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFF3F5F8);
        Ui.rr(c, new RectF(left, top, right, top + ch), ch / 2, ch / 2, p);

        // 时钟
        p.setTypeface(Ui.FB);
        p.setTextSize(13 * d);
        p.setTextAlign(Paint.Align.LEFT);
        p.setColor(Ui.TXT);
        float tx = left + padH;
        if (!clk.isEmpty()) c.drawText(clk, tx, cy + 4.5f * d, p);
        tx += clkW;

        if (pctTxt != null) {
            // 分隔竖线
            tx += gap;
            p.setColor(0xFFC9D2DC);
            c.drawRect(tx, top + 7 * d, tx + divW, top + ch - 7 * d, p);
            tx += divW + gap;
            // 像素电池：墨线外壳 + 电极凸点 + 按电量比例填充的色条
            float ix = tx + nubW, ir = ix + bw, it = cy - bh / 2f, ib = cy + bh / 2f;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.5f * d);
            p.setColor(Ui.INK);
            c.drawRoundRect(new RectF(ix + 0.75f * d, it + 0.75f * d, ir - 0.75f * d, ib - 0.75f * d),
                    2.4f * d, 2.4f * d, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(Ui.INK);
            c.drawRoundRect(new RectF(ir - 1.2f * d, cy - 2.7f * d, ir + nubW, cy + 2.7f * d),
                    0.8f * d, 0.8f * d, p);
            int col = pct <= 15 ? Ui.BTN_DANGER : (pct <= 30 ? Ui.MARK : Ui.OK);
            float inL = ix + 2.4f * d, inT = it + 2.4f * d, inR = ir - 2.4f * d, inB = ib - 2.4f * d;
            float maxIn = inR - inL;
            float fw = pct > 0 ? Math.min(maxIn, Math.max(1.8f * d, maxIn * pct / 100f)) : 0f;
            if (fw > 0) {
                p.setColor(col);
                c.drawRoundRect(new RectF(inL, inT, inL + fw, inB), 1.0f * d, 1.0f * d, p);
            }
            if (chg) {
                // 充电闪电：亮黄填充 + 细墨线勾边
                float bx = ix + bw / 2f, u = d;
                Path bolt = new Path();
                bolt.moveTo(bx + 0.8f * u, cy - 4.8f * u);
                bolt.lineTo(bx - 2.6f * u, cy + 0.5f * u);
                bolt.lineTo(bx - 0.5f * u, cy + 0.5f * u);
                bolt.lineTo(bx - 1.0f * u, cy + 4.9f * u);
                bolt.lineTo(bx + 2.8f * u, cy - 0.5f * u);
                bolt.lineTo(bx + 0.6f * u, cy - 0.5f * u);
                bolt.close();
                p.setStyle(Paint.Style.FILL);
                p.setColor(Ui.FOCUS);
                c.drawPath(bolt, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1.1f * d);
                p.setColor(Ui.INK);
                c.drawPath(bolt, p);
                p.setStyle(Paint.Style.FILL);
            }
            // 百分比
            p.setTypeface(Ui.FB);
            p.setTextSize(11.5f * d);
            p.setTextAlign(Paint.Align.LEFT);
            p.setColor(pct <= 15 ? Ui.BTN_DANGER : Ui.TXT);
            c.drawText(pctTxt, ix + bw + 5 * d, cy + 4.2f * d, p);
        }
        p.setTypeface(Ui.F);
        p.setTextSize(12 * d);
        p.setColor(Ui.TXT_SUB);
        return left;
    }

    /* ================= 预览 ================= */

    private void drawPreview(Canvas c, int w, int h, float d) {
        Pv v = pv;
        if (v == null) {
            drawIdle(c, w, h, d);
            return;
        }
        float bodyTop = drawHeader(c, w, d, v);
        // v1.60：分屏后预览变窄，左右留白收窄、上下更紧凑
        float pad = 16 * d, bot = h - 10 * d, fullW = w - 2 * pad;
        if (v.loading) {
            card(c, pad, bodyTop, w - pad, bot, 14 * d, d);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTypeface(Ui.F);
            p.setTextSize(14 * d);
            p.setColor(Ui.TXT_SUB);
            c.drawText(L.t("正在读取预览…"), w / 2f, (bodyTop + bot) / 2f, p);
            p.setTextAlign(Paint.Align.LEFT);
            return;
        }
        switch (v.kind) {
            case K_DIR: drawDir(c, v, pad, bodyTop, bot, fullW, d); break;
            case K_IMG: drawImage(c, v, pad, bodyTop, bot, fullW, d); break;
            case K_VIDEO: drawVideo(c, v, pad, bodyTop, bot, fullW, d); break;
            case K_AUDIO: drawAudio(c, v, pad, bodyTop, bot, fullW, d); break;
            case K_TXT: drawText(c, v, pad, bodyTop, bot, fullW, d); break;
            case K_APK: drawApk(c, v, pad, bodyTop, bot, fullW, d); break;
            case K_ZIP: drawZip(c, v, pad, bodyTop, bot, fullW, d); break;
            default: drawId(c, v, pad, bodyTop, bot, fullW, d); break;
        }
    }

    private void drawIdle(Canvas c, int w, int h, float d) {
        float cx = w / 2f, cy = (barH + h) / 2f;
        p.setColor(SOFT_BLUE);
        c.drawCircle(cx, cy - 46 * d, 36 * d, p);
        RectF doc = new RectF(cx - 12 * d, cy - 64 * d, cx + 12 * d, cy - 28 * d);
        p.setColor(Ui.ACCENT);
        Ui.rr(c, doc, 4 * d, 4 * d, p);
        p.setColor(0xFFFFFFFF);
        c.drawRect(cx - 7 * d, cy - 54 * d, cx + 7 * d, cy - 51 * d, p);
        c.drawRect(cx - 7 * d, cy - 46 * d, cx + 7 * d, cy - 43 * d, p);
        c.drawRect(cx - 7 * d, cy - 38 * d, cx + 2 * d, cy - 35 * d, p);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Ui.FB);
        p.setTextSize(20 * d);
        p.setColor(Ui.TXT);
        c.drawText(L.t("上屏待命"), cx, cy + 28 * d, p);
        p.setTypeface(Ui.F);
        p.setTextSize(13 * d);
        p.setColor(Ui.TXT_SUB);
        c.drawText(L.t("在下屏选中任意文件，这里立即展示内容与详情"), cx, cy + 56 * d, p);
        p.setTextSize(11.5f * d);
        p.setColor(Ui.TXT_FAINT);
        c.drawText(L.t("图片 / 视频 / 音频 / 文本 / 安装包 / 压缩包 / 文件夹"), cx, cy + 82 * d, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    private float drawHeader(Canvas c, int w, float d, Pv v) {
        // v1.60：页头压缩一档（图标 84→62dp、标题 23→18dp、chip 24→20dp），给下面的内容腾高度
        float pad = 16 * d;
        float y0 = barH + 10 * d;
        float box = 62 * d;
        RectF badge = new RectF(pad, y0, pad + box, y0 + box);
        if (v.loading) {
            p.setColor(0xFFE9EEF5);
            Ui.rr(c, badge, 14 * d, 14 * d, p);
        } else {
            drawBadge(c, badge, v, d);
        }
        float tx = pad + box + 12 * d;
        float tw = w - tx - pad;
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.FB);
        p.setTextSize(18 * d);
        p.setColor(Ui.TXT);
        c.drawText(Ui.fit(p, v.name, tw), tx, y0 + 21 * d, p);

        float cx = tx, cy = y0 + 29 * d, ch = 20 * d;
        for (int i = 0; i < v.chipText.size(); i++) {
            String t = v.chipText.get(i);
            p.setTypeface(i == 0 ? Ui.FB : Ui.F);
            p.setTextSize(10.2f * d);
            float pw = p.measureText(t) + 15 * d;
            if (cx + pw > w - pad) break;
            RectF r = new RectF(cx, cy, cx + pw, cy + ch);
            p.setColor(v.chipBg.get(i));
            Ui.rr(c, r, ch / 2, ch / 2, p);
            p.setColor(v.chipFg.get(i));
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(t, r.centerX(), r.centerY() + 3.5f * d, p);
            p.setTextAlign(Paint.Align.LEFT);
            cx += pw + 5 * d;
        }
        p.setTypeface(Ui.F);
        p.setTextSize(10.2f * d);
        p.setColor(Ui.TXT_FAINT);
        c.drawText(Ui.fit(p, v.path, tw), tx, y0 + box - 4.5f * d, p);
        return y0 + box + 8 * d;
    }

    private void drawBadge(Canvas c, RectF b, Pv v, float d) {
        float rad = 14 * d;
        if (v.kind == K_IMG || v.kind == K_VIDEO || (v.kind == K_AUDIO && v.bmp != null)) {
            p.setColor(SOFT);
            Ui.rr(c, b, rad, rad, p);
            RectF in = new RectF(b.left + 3 * d, b.top + 3 * d, b.right - 3 * d, b.bottom - 3 * d);
            drawBitmapRounded(c, v.bmp, in, rad - 3 * d, true);
            if (v.kind == K_VIDEO) {
                p.setColor(0xE6FFFFFF);
                c.drawCircle(b.centerX(), b.centerY(), 11.5f * d, p);
                Path t = new Path();
                t.moveTo(b.centerX() - 3 * d, b.centerY() - 5.2f * d);
                t.lineTo(b.centerX() - 3 * d, b.centerY() + 5.2f * d);
                t.lineTo(b.centerX() + 6 * d, b.centerY());
                t.close();
                p.setColor(Ui.BTN_PRIMARY);
                c.drawPath(t, p);
                // 时长小条
                p.setTextAlign(Paint.Align.CENTER);
                p.setTypeface(Ui.FB);
                p.setTextSize(8 * d);
                String ds = v.durText;
                float dw = p.measureText(ds) + 8 * d;
                RectF dr = new RectF(b.centerX() - dw / 2, b.bottom - 15 * d, b.centerX() + dw / 2, b.bottom - 3 * d);
                p.setColor(0xCC111418);
                Ui.rr(c, dr, 7 * d, 7 * d, p);
                p.setColor(0xFFFFFFFF);
                c.drawText(ds, dr.centerX(), dr.centerY() + 3.2f * d, p);
                p.setTextAlign(Paint.Align.LEFT);
            }
            return;
        }
        if (v.kind == K_APK && v.bmp != null) {
            p.setColor(Ui.OK_BG);
            Ui.rr(c, b, rad, rad, p);
            RectF ib = new RectF(b.left + 8 * d, b.top + 8 * d, b.right - 8 * d, b.bottom - 8 * d);
            c.drawBitmap(v.bmp, null, ib, null);
            return;
        }
        int bc;
        switch (v.kind) {
            case K_DIR: bc = CAT_COLORS[7]; break;
            case K_IMG: bc = CAT_COLORS[0]; break;
            case K_VIDEO: bc = CAT_COLORS[1]; break;
            case K_AUDIO: bc = CAT_COLORS[2]; break;
            default: bc = Ui.extColor(v.ext); break;
        }
        p.setColor(bc);
        Ui.rr(c, b, rad, rad, p);
        String label;
        if (v.kind == K_DIR) label = L.t("目录");
        else if (v.kind == K_AUDIO) label = L.t("音频");
        else if (v.kind == K_APK) label = "APK";
        else label = v.ext.isEmpty() ? L.t("文件") : v.ext.toUpperCase(Locale.ROOT);
        if (label.length() > 4) label = label.substring(0, 4);
        p.setColor(0xFFFFFFFF);
        p.setTypeface(Ui.FB);
        p.setTextSize((label.length() <= 2 ? 19 : 12.5f) * d);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(label, b.centerX(), b.centerY() + (label.length() <= 2 ? 6.6f : 4.4f) * d, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    /* ---------- 文件夹 ---------- */

    /** v1.60：一行小指标 chip（圆点 + 淡色标签 + 加粗数值），替代原来的 4 张大指标卡。 */
    private float statChip(Canvas c, float x, float y, float h, String label, String value, int accent, float d, float maxRight) {
        p.setTypeface(Ui.F);
        p.setTextSize(10.5f * d);
        float lw = p.measureText(label);
        p.setTypeface(Ui.FB);
        p.setTextSize(11.5f * d);
        float vw = p.measureText(value);
        float w = 11 * d + 6 * d + lw + 5 * d + Math.min(vw, 74 * d) + 11 * d;
        if (x + w > maxRight) return x;
        RectF r = new RectF(x, y, x + w, y + h);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        Ui.rr(c, r, 6 * d, 6 * d, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(accent);
        c.drawCircle(x + 11 * d, y + h / 2f, 3.4f * d, p);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.F);
        p.setTextSize(10.5f * d);
        p.setColor(Ui.TXT_FAINT);
        c.drawText(label, x + 18 * d, y + h * 0.66f, p);
        p.setTypeface(Ui.FB);
        p.setTextSize(11.5f * d);
        p.setColor(Ui.TXT);
        c.drawText(Ui.fit(p, value, 74 * d), x + 18 * d + lw + 5 * d, y + h * 0.66f, p);
        p.setTypeface(Ui.F);
        return x + w + 6 * d;
    }

    private void drawDir(Canvas c, Pv v, float pad, float top, float bot, float fullW, float d) {
        // v1.60：去掉「类型分布」「最大项目」右卡与 4 张大指标卡 → 一行小 chip + 整宽目录内容卡
        float chipH = 28 * d;
        float cx = pad;
        for (int i = 0; i < 3 && i < v.tiles.size(); i++) {
            Kt t = v.tiles.get(i);
            cx = statChip(c, cx, top, chipH, t.k, t.v, t.color, d, pad + fullW);
        }
        float by = top + chipH + 8 * d;
        RectF lc = new RectF(pad, by, pad + fullW, bot);
        card(c, lc.left, lc.top, lc.right, lc.bottom, 14 * d, d);

        // 「目录内容」网格支持触摸拖动滚动（3 行可见，超出可拖）
        float gy = lc.top + 34 * d;
        float gBot = lc.bottom - 8 * d;
        int cols = 4;
        float aw = lc.width() - 20 * d, cw = aw / cols;
        float chh = Math.max(1f, (gBot - gy) / 3f);
        int nRows = (v.rows.size() + cols - 1) / cols;
        // v1.47：记录网格几何，供轻点进入子文件夹
        dgX0 = lc.left + 10 * d;
        dgX1 = dgX0 + aw;
        dgY0 = gy;
        dgY1 = gBot;
        dgCellW = cw;
        dgCellH = chh;
        dgRows = nRows;
        maxScrollY = Math.max(0f, nRows * chh - (gBot - gy));
        scrollAreaTop = top;
        scrollAreaBot = bot;
        if (scrollY > maxScrollY) scrollY = maxScrollY;
        if (scrollY < 0f) scrollY = 0f;
        String dirRight = v.total > 0
                ? ((v.rows.size() < v.total ? L.t("前 ") + v.rows.size() + L.t(" 项 · ") : "") + L.t("共 ") + v.total + L.t(" 项")
                    + (maxScrollY > 0.5f ? L.t(" · 可拖动") : ""))
                : "";
        sectionTitle(c, lc.left + 14 * d, lc.top + 22 * d, L.t("目录内容"), dirRight, lc.right - 14 * d, d);
        if (v.total == 0) {
            drawEmptyFolder(c, lc, d);
            return;
        }
        c.save();
        c.clipRect(lc.left + 4 * d, gy, lc.right - 4 * d, gBot);
        int r0 = Math.max(0, (int) (scrollY / chh));
        int r1 = Math.min(nRows - 1, (int) ((scrollY + (gBot - gy)) / chh) + 1);
        for (int row = r0; row <= r1; row++) {
            for (int col = 0; col < cols; col++) {
                int i = row * cols + col;
                if (i >= v.rows.size()) break;
                float x = lc.left + 10 * d + col * cw;
                float y = gy + row * chh - scrollY;
                Row r = v.rows.get(i);
                float isz = 32 * d;
                float iy = y + (chh - isz) / 2f - 2 * d;
                RectF ib = new RectF(x + 2 * d, iy, x + 2 * d + isz, iy + isz);
                String lb = r.dir ? L.t("目录") : shortExt(Ui.ext(r.name));
                float fs = lb.length() <= 2 ? 10.5f * d : (lb.length() == 3 ? 8.5f * d : 7.5f * d);
                iconBox(c, ib, lb, r.color, fs, d);
                float ttx = ib.right + 6 * d, tmax = cw - (ttx - x) - 6 * d;
                p.setTypeface(Ui.FB);
                p.setTextSize(12 * d);
                p.setColor(Ui.TXT);
                c.drawText(Ui.fit(p, r.name, tmax), ttx, iy + 13 * d, p);
                p.setTypeface(Ui.F);
                p.setTextSize(10.5f * d);
                p.setColor(Ui.TXT_FAINT);
                c.drawText(Ui.fit(p, r.sub, tmax), ttx, iy + 28 * d, p);
            }
        }
        c.restore();
        drawVScroll(c, maxScrollY, scrollY, gy + 2 * d, gBot - 2 * d, lc.right - 8 * d, d);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.F);
        p.setTextSize(12 * d);
    }

    private void drawEmptyFolder(Canvas c, RectF lc, float d) {
        float cx = lc.centerX();
        // 图标 + 三行文字作为一组，在卡片内容区（sectionTitle 之下）内居中排布。
        // 内容区高度按比例分给图标与文字行，无论卡片多高都不重叠、不溢出。
        float contentTop = lc.top + 34 * d;
        float contentBot = lc.bottom - 8 * d;
        float contentH = Math.max(48 * d, contentBot - contentTop);

        float iconH = Math.min(78 * d, contentH * 0.36f);
        float iconW = iconH * 1.35f;                        // 与原图标宽高比一致
        float iconTop = contentTop + (contentH - iconH) / 2 - 16 * d;
        if (iconTop < contentTop) iconTop = contentTop;
        float iconBot = iconTop + iconH;

        p.setColor(0xFFE3ECFB);
        Ui.rr(c, new RectF(cx - iconW / 2, iconTop + iconH * 0.15f, cx + iconW / 2, iconBot), 11 * d, 11 * d, p);
        Ui.rr(c, new RectF(cx - iconW / 2, iconTop, cx - iconW * 0.10f, iconTop + iconH * 0.30f), 8 * d, 8 * d, p);
        p.setColor(0xFF9DBBEA);
        Ui.rr(c, new RectF(cx - iconW / 2, iconTop + iconH * 0.30f, cx + iconW / 2, iconBot), 11 * d, 11 * d, p);
        p.setColor(0xFFFFFFFF);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(4 * d);
        p.setStrokeCap(Paint.Cap.ROUND);
        float plusCy = (iconTop + iconH * 0.30f + iconBot) / 2;
        float arm = iconW * 0.10f;
        c.drawLine(cx - arm, plusCy, cx + arm, plusCy, p);
        c.drawLine(cx, plusCy - arm, cx, plusCy + arm, p);
        p.setStyle(Paint.Style.FILL);
        p.setStrokeCap(Paint.Cap.BUTT);

        // 三行文字区 = 图标下沿到内容区底部，等分三行
        float textTop = iconBot + 6 * d;
        float rowH = (contentBot - textTop) / 3f;
        float fs1 = Math.min(15 * d, rowH * 0.62f);
        float fs2 = Math.min(12 * d, rowH * 0.55f);
        float fs3 = Math.min(11 * d, rowH * 0.52f);
        float line1 = textTop + rowH * 0.78f;
        float line2 = line1 + rowH;
        float line3 = line2 + rowH;
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Ui.FB);
        p.setTextSize(fs1);
        p.setColor(Ui.TXT);
        c.drawText(L.t("空文件夹"), cx, line1, p);
        p.setTypeface(Ui.F);
        p.setTextSize(fs2);
        p.setColor(Ui.TXT_SUB);
        c.drawText(L.t("这里还没有任何文件或子目录"), cx, line2, p);
        p.setTextSize(fs3);
        p.setColor(Ui.TXT_FAINT);
        c.drawText(Ui.fit(p, L.t("在下屏进入别的目录，或把文件复制 / 移动到这里"), lc.width() - 28 * d), cx, line3, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    /* ---------- 图片 ---------- */

    private void drawImage(Canvas c, Pv v, float pad, float top, float bot, float fullW, float d) {
        if (narrowSplit(fullW, d)) {
            // v1.60 窄预览：上图下信息（单卡），主色调横排在底部
            RectF ic = new RectF(pad, top, pad + fullW, bot);
            card(c, ic.left, ic.top, ic.right, ic.bottom, 14 * d, d);
            float infoH = 118 * d;
            RectF area = new RectF(ic.left + 12 * d, ic.top + 12 * d, ic.right - 12 * d, ic.bottom - infoH - 4 * d);
            Bitmap b = v.bmp;
            float sc = Math.min(area.width() / b.getWidth(), area.height() / b.getHeight());
            float dw = b.getWidth() * sc, dh = b.getHeight() * sc;
            float dx = area.left + (area.width() - dw) / 2f, dy = area.top + (area.height() - dh) / 2f;
            RectF dst = new RectF(dx, dy, dx + dw, dy + dh);
            imgRect.set(dst);
            imgRectValid = true;
            p.setColor(SOFT);
            Ui.rr(c, new RectF(dst.left - 3 * d, dst.top - 3 * d, dst.right + 3 * d, dst.bottom + 3 * d), 10 * d, 10 * d, p);
            drawBitmapRounded(c, b, dst, 8 * d, false);
            float sy = ic.bottom - infoH;
            p.setColor(Ui.DIVIDER);
            c.drawRect(ic.left + 12 * d, sy, ic.right - 12 * d, sy + 1.5f * d, p);
            kvGrid(c, v.kvs, ic.left + 14 * d, sy + 22 * d, ic.width() - 28 * d, d);
            float py = ic.bottom - 19 * d;
            p.setTypeface(Ui.FB);
            p.setTextSize(10 * d);
            p.setColor(Ui.TXT_FAINT);
            String pal = L.t("主色调");
            c.drawText(pal, ic.left + 14 * d, py, p);
            float sx0 = ic.left + 14 * d + p.measureText(pal) + 10 * d;
            float sz = 16 * d, gapS = 6 * d;
            for (int i = 0; i < v.palette.length; i++) {
                float sx = sx0 + i * (sz + gapS);
                if (sx + sz > ic.right - 12 * d) break;
                RectF sw = new RectF(sx, py - sz + 2 * d, sx + sz, py + 2 * d);
                p.setColor(v.palette[i]);
                Ui.rr(c, sw, 4 * d, 4 * d, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1f * d);
                p.setColor(LINE);
                Ui.rr(c, sw, 4 * d, 4 * d, p);
                p.setStyle(Paint.Style.FILL);
            }
            p.setTextAlign(Paint.Align.RIGHT);
            p.setTypeface(Ui.FB);
            p.setTextSize(10 * d);
            p.setColor(Ui.ACCENT);
            c.drawText(L.t("点图全屏 ⤢"), ic.right - 14 * d, py, p);
            p.setTextAlign(Paint.Align.LEFT);
            p.setTypeface(Ui.F);
            return;
        }
        float leftW = Math.round(fullW * 0.655f);
        RectF lc = new RectF(pad, top, pad + leftW, bot);
        RectF rc = new RectF(lc.right + 12 * d, top, pad + fullW, bot);
        card(c, lc.left, lc.top, lc.right, lc.bottom, 14 * d, d);
        card(c, rc.left, rc.top, rc.right, rc.bottom, 14 * d, d);

        Bitmap b = v.bmp;
        float capH = 22 * d;
        // v1.60：顶部让出 16dp 给「点图全屏 ⤢」提示，不再压在图片上
        float areaW = lc.width() - 24 * d, areaH = lc.height() - 40 * d - capH;
        float sc = Math.min(areaW / b.getWidth(), areaH / b.getHeight());
        float dw = b.getWidth() * sc, dh = b.getHeight() * sc;
        float dx = lc.left + 12 * d + (areaW - dw) / 2f, dy = lc.top + 28 * d + (areaH - dh) / 2f;
        RectF dst = new RectF(dx, dy, dx + dw, dy + dh);
        imgRect.set(dst);
        imgRectValid = true;
        p.setColor(SOFT);
        Ui.rr(c, new RectF(dst.left - 3 * d, dst.top - 3 * d, dst.right + 3 * d, dst.bottom + 3 * d), 10 * d, 10 * d, p);
        drawBitmapRounded(c, b, dst, 8 * d, false);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Ui.F);
        p.setTextSize(11.5f * d);
        p.setColor(Ui.TXT_SUB);
        c.drawText(Ui.fit(p, v.caption, lc.width() - 24 * d), lc.centerX(), lc.bottom - 9 * d, p);
        // v1.47：轻点图片或按 A 进入全屏看图
        p.setTextAlign(Paint.Align.RIGHT);
        p.setTypeface(Ui.FB);
        p.setTextSize(10.5f * d);
        p.setColor(Ui.ACCENT);
        c.drawText(L.t("点图全屏 ⤢"), lc.right - 12 * d, lc.top + 20 * d, p);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.F);

        float rx = rc.left + 14 * d, rw = rc.width() - 28 * d;
        sectionTitle(c, rx, rc.top + 22 * d, L.t("图片信息"), "", rc.right - 14 * d, d);
        drawKvList(c, v.kvs, rx, rc.top + 46 * d, rw, 26 * d, 76 * d, d);

        float py = rc.bottom - 58 * d;
        p.setTypeface(Ui.FB);
        p.setTextSize(11 * d);
        p.setColor(Ui.TXT_FAINT);
        p.setTextAlign(Paint.Align.LEFT);
        c.drawText(L.t("主色调"), rx, py, p);
        if (v.palette.length > 0) {
            p.setTypeface(Ui.F);
            p.setTextSize(10.5f * d);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(String.format(Locale.ROOT, "#%06X", v.palette[0] & 0xFFFFFF), rx + rw, py, p);
            p.setTextAlign(Paint.Align.LEFT);
            float sz = 26 * d, gapS = 8 * d;
            for (int i = 0; i < v.palette.length; i++) {
                float sx = rx + i * (sz + gapS);
                if (sx + sz > rx + rw) break;
                RectF sw = new RectF(sx, py + 7 * d, sx + sz, py + 7 * d + sz);
                p.setColor(v.palette[i]);
                Ui.rr(c, sw, 7 * d, 7 * d, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1f * d);
                p.setColor(LINE);
                Ui.rr(c, sw, 7 * d, 7 * d, p);
                p.setStyle(Paint.Style.FILL);
            }
        }
    }

    /** v1.60：分屏预览（上屏只剩约 56% 宽）时两栏并排会挤成一条缝 → 各类型改单栏上下排。 */
    private boolean narrowSplit(float fullW, float d) { return fullW < 560 * d; }

    /** v1.60：窄预览的两列键值网格（标签淡色左对齐 + 数值加粗右对齐），替代原来的竖排长列表。 */
    private void kvGrid(Canvas c, List<Kt> kvs, float x, float y, float w, float d) {
        float colW = w / 2f, rowH = 25 * d;
        for (int i = 0; i < kvs.size(); i++) {
            Kt k = kvs.get(i);
            float cx = x + (i % 2) * colW;
            float cy = y + (i / 2) * rowH;
            p.setTypeface(Ui.F);
            p.setTextSize(10.2f * d);
            p.setColor(Ui.TXT_FAINT);
            p.setTextAlign(Paint.Align.LEFT);
            c.drawText(k.k, cx, cy, p);
            float lw = p.measureText(k.k);
            p.setTypeface(Ui.FB);
            p.setTextSize(11.2f * d);
            p.setColor(Ui.TXT);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(Ui.fit(p, k.v, colW - lw - 16 * d), cx + colW - 12 * d, cy, p);
            p.setTextAlign(Paint.Align.LEFT);
        }
        p.setTypeface(Ui.F);
    }

    private void drawKvList(Canvas c, List<Kt> kvs, float x, float y, float rw, float rowH, float labelW, float d) {
        for (Kt k : kvs) {
            p.setTypeface(Ui.F);
            p.setTextSize(11 * d);
            p.setColor(Ui.TXT_FAINT);
            p.setTextAlign(Paint.Align.LEFT);
            c.drawText(k.k, x, y, p);
            p.setTypeface(Ui.FB);
            p.setTextSize(11.5f * d);
            p.setColor(Ui.TXT);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(Ui.fit(p, k.v, rw - labelW), x + rw, y, p);
            p.setTextAlign(Paint.Align.LEFT);
            y += rowH;
        }
        p.setTypeface(Ui.F);
    }

    /** v1.47：图片全屏查看——暗底、适配屏幕后放大 1.55 倍，拖动平移，轻点 / A / B 退出。 */
    private void drawImageFull(Canvas c, int w, int h, float d) {
        c.drawColor(0xFF0B0E12);
        Bitmap b = pv.bmp;
        float fit = Math.min(w * 0.92f / b.getWidth(), h * 0.86f / b.getHeight());
        float sc = fit * 1.55f;
        float dw = b.getWidth() * sc, dh = b.getHeight() * sc;
        fullMaxPanX = Math.max(0f, (dw - w) / 2f + 24 * d);
        fullMaxPanY = Math.max(0f, (dh - h) / 2f + 24 * d);
        if (panX > fullMaxPanX) panX = fullMaxPanX; else if (panX < -fullMaxPanX) panX = -fullMaxPanX;
        if (panY > fullMaxPanY) panY = fullMaxPanY; else if (panY < -fullMaxPanY) panY = -fullMaxPanY;
        float left = (w - dw) / 2f + panX, top = (h - dh) / 2f + panY;
        c.drawBitmap(b, null, new RectF(left, top, left + dw, top + dh), bpaint);

        // 底部提示条
        float bh = 34 * d;
        p.setColor(0xCC000000);
        c.drawRect(0, h - bh, w, h, p);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.FB);
        p.setTextSize(13 * d);
        p.setColor(0xFFFFFFFF);
        c.drawText(Ui.fit(p, pv.name, w - 32 * d), 16 * d, h - bh * 0.62f, p);
        p.setTypeface(Ui.F);
        p.setTextSize(11 * d);
        p.setColor(0xFFB9C2CE);
        p.setTextAlign(Paint.Align.RIGHT);
        c.drawText(L.t("全屏 ") + pv.imgW + "×" + pv.imgH + L.t(" · 拖动平移 · 点按 / A / B 退出"), w - 16 * d, h - bh * 0.62f, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    /* ---------- 视频 ---------- */

    private void drawVideo(Canvas c, Pv v, float pad, float top, float bot, float fullW, float d) {
        if (narrowSplit(fullW, d)) {
            // v1.60 窄预览：上缩略图卡 + 下信息卡（两列键值）
            float infoH = 104 * d;
            RectF tc = new RectF(pad, top, pad + fullW, bot - infoH - 10 * d);
            card(c, tc.left, tc.top, tc.right, tc.bottom, 14 * d, d);
            Bitmap b = v.bmp;
            float capH = 24 * d;
            float areaW = tc.width() - 24 * d, areaH = tc.height() - 20 * d - capH;
            float sc = Math.min(areaW / b.getWidth(), areaH / b.getHeight());
            float dw = b.getWidth() * sc, dh = b.getHeight() * sc;
            float dx = tc.left + 12 * d + (areaW - dw) / 2f, dy = tc.top + 10 * d + (areaH - dh) / 2f;
            RectF fr = new RectF(dx, dy, dx + dw, dy + dh);
            p.setColor(0xFF111418);
            Ui.rr(c, fr, 10 * d, 10 * d, p);
            drawBitmapRounded(c, b, fr, 10 * d, false);
            p.setColor(0xD9FFFFFF);
            c.drawCircle(fr.centerX(), fr.centerY(), 15 * d, p);
            Path tri = new Path();
            tri.moveTo(fr.centerX() - 4.5f * d, fr.centerY() - 7.5f * d);
            tri.lineTo(fr.centerX() - 4.5f * d, fr.centerY() + 7.5f * d);
            tri.lineTo(fr.centerX() + 8 * d, fr.centerY());
            tri.close();
            p.setColor(Ui.BTN_PRIMARY);
            c.drawPath(tri, p);
            p.setTypeface(Ui.FB);
            p.setTextSize(9.5f * d);
            float pw = p.measureText(v.durText) + 12 * d;
            RectF dr = new RectF(fr.right - pw - 6 * d, fr.bottom - 23 * d, fr.right - 6 * d, fr.bottom - 6 * d);
            p.setColor(0xCC111418);
            Ui.rr(c, dr, 8 * d, 8 * d, p);
            p.setColor(0xFFFFFFFF);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(v.durText, dr.centerX(), dr.centerY() + 3.4f * d, p);
            p.setTypeface(Ui.F);
            p.setTextSize(10.5f * d);
            p.setColor(Ui.TXT_SUB);
            c.drawText(Ui.fit(p, v.caption + L.t(" · A 播放"), tc.width() - 24 * d), tc.centerX(), tc.bottom - 7 * d, p);
            p.setTextAlign(Paint.Align.LEFT);
            RectF ic = new RectF(pad, tc.bottom + 10 * d, pad + fullW, bot);
            card(c, ic.left, ic.top, ic.right, ic.bottom, 14 * d, d);
            kvGrid(c, v.kvs, ic.left + 14 * d, ic.top + 22 * d, ic.width() - 28 * d, d);
            return;
        }
        float leftW = Math.round(fullW * 0.655f);
        RectF lc = new RectF(pad, top, pad + leftW, bot);
        RectF rc = new RectF(lc.right + 12 * d, top, pad + fullW, bot);
        card(c, lc.left, lc.top, lc.right, lc.bottom, 14 * d, d);
        card(c, rc.left, rc.top, rc.right, rc.bottom, 14 * d, d);

        Bitmap b = v.bmp;
        float capH = 44 * d;
        float areaW = lc.width() - 20 * d, areaH = lc.height() - 20 * d - capH;
        float sc = Math.min(areaW / b.getWidth(), areaH / b.getHeight());
        float dw = b.getWidth() * sc, dh = b.getHeight() * sc;
        float dx = lc.left + 10 * d + (areaW - dw) / 2f, dy = lc.top + 10 * d + (areaH - dh) / 2f;
        RectF fr = new RectF(dx, dy, dx + dw, dy + dh);
        p.setColor(0xFF111418);
        Ui.rr(c, fr, 10 * d, 10 * d, p);
        drawBitmapRounded(c, b, fr, 10 * d, false);
        // 播放角标
        p.setColor(0xD9FFFFFF);
        c.drawCircle(fr.centerX(), fr.centerY(), 21 * d, p);
        Path tri = new Path();
        tri.moveTo(fr.centerX() - 6 * d, fr.centerY() - 10 * d);
        tri.lineTo(fr.centerX() - 6 * d, fr.centerY() + 10 * d);
        tri.lineTo(fr.centerX() + 11 * d, fr.centerY());
        tri.close();
        p.setColor(Ui.BTN_PRIMARY);
        c.drawPath(tri, p);
        // 时长角标
        p.setTypeface(Ui.FB);
        p.setTextSize(11 * d);
        float pw = p.measureText(v.durText) + 14 * d;
        RectF dr = new RectF(fr.right - pw - 8 * d, fr.bottom - 28 * d, fr.right - 8 * d, fr.bottom - 8 * d);
        p.setColor(0xCC111418);
        Ui.rr(c, dr, 10 * d, 10 * d, p);
        p.setColor(0xFFFFFFFF);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(v.durText, dr.centerX(), dr.centerY() + 4 * d, p);
        // 说明行 + 操作提示（v1.12：按 A / 右侧「▶ 播放视频」跳转外部播放器）
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Ui.F);
        p.setTextSize(11.5f * d);
        p.setColor(Ui.TXT_SUB);
        c.drawText(Ui.fit(p, v.caption, lc.width() - 24 * d), lc.centerX(), lc.bottom - 30 * d, p);
        p.setTypeface(Ui.FB);
        p.setTextSize(12.5f * d);
        p.setColor(Ui.ACCENT);
        c.drawText(Ui.fit(p, L.t("▶ 按 A 或右侧「▶ 播放视频」用本机播放器播放"), lc.width() - 24 * d),
                lc.centerX(), lc.bottom - 9 * d, p);
        p.setTextAlign(Paint.Align.LEFT);

        float rx = rc.left + 14 * d, rw = rc.width() - 28 * d;
        sectionTitle(c, rx, rc.top + 22 * d, L.t("视频信息"), "", rc.right - 14 * d, d);
        drawKvList(c, v.kvs, rx, rc.top + 46 * d, rw, 25 * d, 74 * d, d);

        if (!v.frames.isEmpty()) {
            float fy = rc.top + 46 * d + v.kvs.size() * 25 * d + 10 * d;
            if (fy + 64 * d > rc.bottom) fy = rc.bottom - 64 * d;
            p.setTypeface(Ui.FB);
            p.setTextSize(11 * d);
            p.setColor(Ui.TXT_FAINT);
            c.drawText(L.t("关键帧"), rx, fy, p);
            int n = v.frames.size();
            float gap = 6 * d;
            float tw = (rw - gap * (n - 1)) / n;
            float thh = Math.min(48 * d, tw * 9f / 16f);
            for (int i = 0; i < n; i++) {
                float tx = rx + i * (tw + gap);
                RectF r = new RectF(tx, fy + 8 * d, tx + tw, fy + 8 * d + thh);
                p.setColor(SOFT);
                Ui.rr(c, r, 6 * d, 6 * d, p);
                drawBitmapRounded(c, v.frames.get(i), r, 6 * d, true);
            }
        }
    }

    /* ---------- 音频 ---------- */

    private void drawAudio(Canvas c, Pv v, float pad, float top, float bot, float fullW, float d) {
        if (narrowSplit(fullW, d)) {
            // v1.60 窄预览：单卡——左上封面 + 标题，中间两列键值，底部音质条
            RectF lc = new RectF(pad, top, pad + fullW, bot);
            card(c, lc.left, lc.top, lc.right, lc.bottom, 14 * d, d);
            float asz = 66 * d;
            float ax = lc.left + 14 * d, ay = lc.top + 14 * d;
            if (v.bmp != null) {
                p.setColor(SOFT);
                Ui.rr(c, new RectF(ax - 5 * d, ay - 5 * d, ax + asz + 5 * d, ay + asz + 5 * d), 12 * d, 12 * d, p);
                drawBitmapRounded(c, v.bmp, new RectF(ax, ay, ax + asz, ay + asz), 10 * d, true);
            } else {
                float ccx = ax + asz / 2f, ccy = ay + asz / 2f;
                p.setColor(0xFFF8E3EC);
                c.drawCircle(ccx, ccy, asz / 2f, p);
                p.setColor(0xFFF0C3D6);
                c.drawCircle(ccx, ccy, asz / 2f - 8 * d, p);
                p.setColor(CAT_COLORS[2]);
                c.drawCircle(ccx, ccy, asz / 2f - 18 * d, p);
                p.setColor(0xFFFFFFFF);
                c.drawCircle(ccx, ccy, 4.5f * d, p);
            }
            float tx = ax + asz + 12 * d, tw = lc.right - 14 * d - tx;
            p.setTextAlign(Paint.Align.LEFT);
            p.setTypeface(Ui.FB);
            p.setTextSize(15 * d);
            p.setColor(Ui.TXT);
            c.drawText(Ui.fit(p, v.audioTitle, tw), tx, ay + 26 * d, p);
            p.setTypeface(Ui.F);
            p.setTextSize(10.5f * d);
            p.setColor(Ui.TXT_SUB);
            c.drawText(Ui.fit(p, v.audioSub, tw), tx, ay + 46 * d, p);

            float rx = lc.left + 14 * d, rw = lc.width() - 28 * d;
            float pbBot = lc.bottom - 10 * d, pbTop = pbBot - 48 * d;
            RectF pb = new RectF(rx, pbTop, rx + rw, pbBot);
            p.setColor(SOFT);
            Ui.rr(c, pb, 10 * d, 10 * d, p);
            p.setColor(v.aqColor);
            c.drawCircle(pb.left + 14 * d, pbTop + 17 * d, 4.2f * d, p);
            p.setTypeface(Ui.FB);
            p.setTextSize(12 * d);
            p.setColor(Ui.TXT);
            c.drawText(v.aqLabel, pb.left + 25 * d, pbTop + 21 * d, p);
            if (!v.aqBit.isEmpty()) {
                p.setTypeface(Ui.F);
                p.setTextSize(10 * d);
                p.setColor(Ui.TXT_SUB);
                p.setTextAlign(Paint.Align.RIGHT);
                c.drawText(v.aqBit, pb.right - 10 * d, pbTop + 20 * d, p);
                p.setTextAlign(Paint.Align.LEFT);
            }
            p.setTypeface(Ui.F);
            p.setTextSize(9.8f * d);
            p.setColor(Ui.TXT_SUB);
            c.drawText(Ui.fit(p, v.aqDesc, rw - 20 * d), pb.left + 10 * d, pbTop + 38 * d, p);

            float y0 = ay + asz + 18 * d;
            kvGrid(c, v.kvs, lc.left + 14 * d, y0 + 8 * d, lc.width() - 28 * d, d);
            return;
        }
        float leftW = Math.round(fullW * 0.50f);
        RectF lc = new RectF(pad, top, pad + leftW, bot);
        RectF rc = new RectF(lc.right + 12 * d, top, pad + fullW, bot);
        card(c, lc.left, lc.top, lc.right, lc.bottom, 14 * d, d);
        card(c, rc.left, rc.top, rc.right, rc.bottom, 14 * d, d);

        float asz = 124 * d;
        float ax = lc.centerX() - asz / 2, ay = lc.top + 46 * d;
        if (v.bmp != null) {
            p.setColor(SOFT);
            Ui.rr(c, new RectF(ax - 8 * d, ay - 8 * d, ax + asz + 8 * d, ay + asz + 8 * d), 16 * d, 16 * d, p);
            drawBitmapRounded(c, v.bmp, new RectF(ax, ay, ax + asz, ay + asz), 12 * d, true);
        } else {
            float cx = lc.centerX(), cy = ay + asz / 2;
            p.setColor(0xFFF8E3EC);
            c.drawCircle(cx, cy, asz / 2, p);
            p.setColor(0xFFF0C3D6);
            c.drawCircle(cx, cy, asz / 2 - 12 * d, p);
            p.setColor(0xFFF8E3EC);
            c.drawCircle(cx, cy, asz / 2 - 24 * d, p);
            p.setColor(CAT_COLORS[2]);
            c.drawCircle(cx, cy, asz / 2 - 36 * d, p);
            p.setColor(0xFFFFFFFF);
            c.drawCircle(cx, cy, 6 * d, p);
        }
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Ui.FB);
        p.setTextSize(17 * d);
        p.setColor(Ui.TXT);
        c.drawText(Ui.fit(p, v.audioTitle, lc.width() - 28 * d), lc.centerX(), lc.bottom - 62 * d, p);
        p.setTypeface(Ui.F);
        p.setTextSize(11.5f * d);
        p.setColor(Ui.TXT_SUB);
        c.drawText(Ui.fit(p, v.audioSub, lc.width() - 28 * d), lc.centerX(), lc.bottom - 38 * d, p);
        p.setTextAlign(Paint.Align.LEFT);

        float rx = rc.left + 14 * d, rw = rc.width() - 28 * d;
        sectionTitle(c, rx, rc.top + 22 * d, L.t("音频信息"), "", rc.right - 14 * d, d);
        drawKvList(c, v.kvs, rx, rc.top + 48 * d, rw, 28 * d, 74 * d, d);

        // 音质评价条
        float pbBot = rc.bottom - 14 * d, pbTop = pbBot - 56 * d;
        RectF pb = new RectF(rx, pbTop, rx + rw, pbBot);
        p.setColor(SOFT);
        Ui.rr(c, pb, 10 * d, 10 * d, p);
        p.setColor(v.aqColor);
        c.drawCircle(pb.left + 18 * d, pbTop + 21 * d, 5 * d, p);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.FB);
        p.setTextSize(13 * d);
        p.setColor(Ui.TXT);
        c.drawText(v.aqLabel, pb.left + 30 * d, pbTop + 25 * d, p);
        if (!v.aqBit.isEmpty()) {
            p.setTypeface(Ui.F);
            p.setTextSize(11 * d);
            p.setColor(Ui.TXT_SUB);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(v.aqBit, pb.right - 12 * d, pbTop + 24 * d, p);
            p.setTextAlign(Paint.Align.LEFT);
        }
        p.setTypeface(Ui.F);
        p.setTextSize(10.5f * d);
        p.setColor(Ui.TXT_SUB);
        c.drawText(Ui.fit(p, v.aqDesc, rw - 24 * d), pb.left + 14 * d, pbTop + 44 * d, p);
    }

    /* ---------- 文本 ---------- */

    private void drawText(Canvas c, Pv v, float pad, float top, float bot, float fullW, float d) {
        RectF card = new RectF(pad, top, pad + fullW, bot);
        card(c, card.left, card.top, card.right, card.bottom, 14 * d, d);
        float padI = 10 * d;
        float gw = 34 * d;
        RectF gut = new RectF(card.left + padI, card.top + padI, card.left + padI + gw, card.bottom - 22 * d);
        p.setColor(0xFFEEF2F7);
        Ui.rr(c, gut, 8 * d, 8 * d, p);

        float lh = 20.5f * d, ts = 12.5f * d;
        int maxLines = Math.max(1, (int) ((gut.height() - 10 * d - ts) / lh) + 1);
        float tx = gut.right + 10 * d;
        float tmax = card.right - padI - 6 * d - tx;
        int nLines = v.lines.size();
        // v1.42：文本预览支持触摸拖动滚动（行号与正文一起滚，底部固定页码）
        maxScrollY = Math.max(0f, 12 * d + nLines * lh - gut.height());
        scrollAreaTop = card.top;
        scrollAreaBot = card.bottom;
        if (scrollY > maxScrollY) scrollY = maxScrollY;
        if (scrollY < 0f) scrollY = 0f;
        int firstVis = -1, lastVis = -1;
        c.save();
        c.clipRect(card.left + 3 * d, gut.top + 1 * d, card.right - 3 * d, gut.bottom - 1 * d);
        int start = Math.max(0, (int) (scrollY / lh));
        int end = Math.min(nLines, start + maxLines + 2);
        for (int i = start; i < end; i++) {
            float base = gut.top + 6 * d + ts + i * lh - scrollY;
            if (base < gut.top + 2 * d || base > gut.bottom + 4 * d) continue;
            if (firstVis < 0) firstVis = i;
            lastVis = i;
            p.setTypeface(Ui.F);
            p.setTextSize(10.5f * d);
            p.setColor(Ui.TXT_FAINT);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(String.valueOf(i + 1), gut.right - 6 * d, base, p);
            p.setTextAlign(Paint.Align.LEFT);
            p.setTypeface(Ui.FM);
            p.setTextSize(ts);
            p.setColor(Ui.TXT);
            String line = v.lines.get(i);
            if (!line.isEmpty()) c.drawText(Ui.fit(p, line, tmax), tx, base, p);
        }
        c.restore();
        p.setTypeface(Ui.F);
        if (v.lineCount == 0) {
            p.setTextSize(11 * d);
            p.setColor(Ui.TXT_FAINT);
            c.drawText(L.t("（空文件）"), tx, gut.top + 6 * d + ts, p);
        }
        p.setTextSize(10.5f * d);
        p.setColor(Ui.TXT_FAINT);
        p.setTypeface(Ui.F);
        String foot;
        if (v.lineCount == 0) foot = "";
        else if (firstVis < 0) foot = L.t("共 ") + v.lineCount + L.t(" 行");
        else if (v.textMore || v.lines.size() < v.lineCount)
            foot = L.t("显示第 ") + (firstVis + 1) + "–" + (Math.min(lastVis + 1, v.lines.size())) + L.t(" 行 · 已加载 ") + v.lines.size() + L.t(" / 共 ") + v.lineCount + L.t(" 行");
        else foot = L.t("显示第 ") + (firstVis + 1) + "–" + (lastVis + 1) + L.t(" 行 · 共 ") + v.lineCount + L.t(" 行");
        // v1.47：还有未加载内容时，右下角给可点的「继续加载」按钮；否则提示可拖动滚动
        if (v.textMore) {
            String btn = L.t("继续加载 ▸");
            p.setTypeface(Ui.FB);
            p.setTextSize(11 * d);
            float bw2 = p.measureText(btn) + 22 * d, bh2 = 20 * d;
            float br = card.right - padI - 2 * d, bl = br - bw2;
            float bt = card.bottom - bh2 - 6 * d;
            textMoreRect.set(bl, bt, br, bt + bh2);
            textMoreValid = true;
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFE3EEFF);
            Ui.rr(c, textMoreRect, 8 * d, 8 * d, p);
            p.setTypeface(Ui.FB);
            p.setTextSize(11 * d);
            p.setColor(Ui.ACCENT);
            p.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics fm = p.getFontMetrics();
            c.drawText(btn, textMoreRect.centerX(), textMoreRect.centerY() - (fm.ascent + fm.descent) / 2f, p);
            p.setTextAlign(Paint.Align.LEFT);
            p.setTypeface(Ui.F);
            p.setTextSize(10.5f * d);
            p.setColor(Ui.TXT_FAINT);
            c.drawText(Ui.fit(p, foot, Math.max(40 * d, bl - 10 * d - (card.left + padI + 2 * d))),
                    card.left + padI + 2 * d, card.bottom - 9 * d, p);
        } else {
            c.drawText(Ui.fit(p, foot, card.width() - 2 * padI - 6 * d), card.left + padI + 2 * d, card.bottom - 8 * d, p);
            if (maxScrollY > 0.5f) {
                p.setTextAlign(Paint.Align.RIGHT);
                c.drawText(L.t("上下拖动可滚动"), card.right - padI - 2 * d, card.bottom - 8 * d, p);
                p.setTextAlign(Paint.Align.LEFT);
            }
        }
        drawVScroll(c, maxScrollY, scrollY, gut.top + 4 * d, gut.bottom - 4 * d, card.right - 9 * d, d);
    }

    /* ---------- APK ---------- */

    private void drawApk(Canvas c, Pv v, float pad, float top, float bot, float fullW, float d) {
        if (narrowSplit(fullW, d)) {
            // v1.60 窄预览：单卡——左图标 + 右名称/包名/安装状态，下面 3×2 小指标卡
            RectF lc = new RectF(pad, top, pad + fullW, bot);
            card(c, lc.left, lc.top, lc.right, lc.bottom, 14 * d, d);
            float isz = 56 * d, ix = lc.left + 14 * d, iy = lc.top + 14 * d;
            if (v.bmp != null) {
                c.drawBitmap(v.bmp, null, new RectF(ix, iy, ix + isz, iy + isz), null);
            } else {
                p.setColor(Ui.OK_BG);
                Ui.rr(c, new RectF(ix, iy, ix + isz, iy + isz), 12 * d, 12 * d, p);
            }
            float tx = ix + isz + 12 * d, tw = lc.right - 14 * d - tx;
            p.setTextAlign(Paint.Align.LEFT);
            p.setTypeface(Ui.FB);
            p.setTextSize(16 * d);
            p.setColor(Ui.TXT);
            c.drawText(Ui.fit(p, v.appLabel, tw), tx, iy + 18 * d, p);
            p.setTypeface(Ui.F);
            p.setTextSize(10.2f * d);
            p.setColor(Ui.TXT_SUB);
            c.drawText(Ui.fit(p, v.appPkg, tw), tx, iy + 34 * d, p);
            p.setTypeface(Ui.FB);
            p.setTextSize(10.5f * d);
            float pw = p.measureText(v.installState) + 20 * d;
            float ph = 21 * d;
            RectF pr = new RectF(tx, iy + 42 * d, tx + pw, iy + 42 * d + ph);
            p.setColor(v.installBg);
            Ui.rr(c, pr, ph / 2, ph / 2, p);
            p.setColor(v.installFg);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(v.installState, pr.centerX(), pr.centerY() + 3.7f * d, p);
            p.setTextAlign(Paint.Align.LEFT);
            float my = iy + isz + 14 * d;
            float gap = 8 * d;
            float mw = (lc.width() - 28 * d - 2 * gap) / 3f;
            float mh = Math.min(56 * d, (lc.bottom - 12 * d - my - gap) / 2f);
            for (int i = 0; i < 6 && i < v.tiles.size(); i++) {
                int col = i % 3, row = i / 3;
                float x = lc.left + 14 * d + col * (mw + gap);
                float y = my + row * (mh + gap);
                Kt t = v.tiles.get(i);
                tile(c, new RectF(x, y, x + mw, y + mh), t.k, t.v, t.color, d);
            }
            return;
        }
        float leftW = Math.round(fullW * 0.555f);
        RectF lc = new RectF(pad, top, pad + leftW, bot);
        RectF rc = new RectF(lc.right + 12 * d, top, pad + fullW, bot);
        card(c, lc.left, lc.top, lc.right, lc.bottom, 14 * d, d);

        float cx = lc.centerX();
        float isz = 70 * d;
        float iy = lc.top + 26 * d;
        if (v.bmp != null) {
            c.drawBitmap(v.bmp, null, new RectF(cx - isz / 2, iy, cx + isz / 2, iy + isz), null);
        } else {
            p.setColor(Ui.OK_BG);
            Ui.rr(c, new RectF(cx - isz / 2, iy, cx + isz / 2, iy + isz), 18 * d, 18 * d, p);
        }
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Ui.FB);
        p.setTextSize(17 * d);
        p.setColor(Ui.TXT);
        c.drawText(Ui.fit(p, v.appLabel, lc.width() - 24 * d), cx, iy + isz + 26 * d, p);
        p.setTypeface(Ui.F);
        p.setTextSize(10.5f * d);
        p.setColor(Ui.TXT_SUB);
        c.drawText(Ui.fit(p, v.appPkg, lc.width() - 24 * d), cx, iy + isz + 44 * d, p);

        p.setTypeface(Ui.FB);
        p.setTextSize(11 * d);
        float pw = p.measureText(v.installState) + 24 * d;
        float ph = 23 * d;
        float py = iy + isz + 54 * d;
        RectF pr = new RectF(cx - pw / 2, py, cx + pw / 2, py + ph);
        p.setColor(v.installBg);
        Ui.rr(c, pr, ph / 2, ph / 2, p);
        p.setColor(v.installFg);
        c.drawText(v.installState, pr.centerX(), pr.centerY() + 4.3f * d, p);
        p.setTextAlign(Paint.Align.LEFT);

        // 右侧 2×3 大指标卡
        float rw = rc.width(), rh = rc.height();
        float gap = 10 * d;
        float tw = (rw - gap) / 2f, th = (rh - 2 * gap) / 3f;
        for (int i = 0; i < 6 && i < v.tiles.size(); i++) {
            int col = i % 2, row = i / 2;
            float x = rc.left + col * (tw + gap), y = rc.top + row * (th + gap);
            Kt t = v.tiles.get(i);
            bigTile(c, new RectF(x, y, x + tw, y + th), t.k, t.v, t.color, d);
        }
    }

    /* ---------- 压缩包 ---------- */

    private void drawZip(Canvas c, Pv v, float pad, float top, float bot, float fullW, float d) {
        boolean nar = narrowSplit(fullW, d);
        float chipH = 32 * d;
        float leftW = nar ? fullW : Math.round(fullW * 0.615f);
        RectF lc = new RectF(pad, top, pad + leftW, nar ? bot - (2 * chipH + 10 * d) : bot);
        RectF rc = new RectF(lc.right + 12 * d, top, pad + fullW, bot);
        card(c, lc.left, lc.top, lc.right, lc.bottom, 14 * d, d);

        float lx = lc.left + 14 * d, lrw = lc.width() - 28 * d;
        float rowY = lc.top + 38 * d, rowH = 28 * d;
        float listBot = lc.bottom - 26 * d;
        int n = v.rows.size();
        float viewH = Math.max(1f, listBot - rowY);
        // v1.42：压缩包条目列表支持触摸拖动滚动
        maxScrollY = Math.max(0f, n * rowH - viewH);
        scrollAreaTop = top;
        scrollAreaBot = bot;
        if (scrollY > maxScrollY) scrollY = maxScrollY;
        if (scrollY < 0f) scrollY = 0f;
        sectionTitle(c, lx, lc.top + 22 * d, L.t("压缩包内容"),
                L.t("共 ") + v.total + L.t(" 个条目") + (maxScrollY > 0.5f ? L.t(" · 可拖动") : ""), lc.right - 14 * d, d);
        if (n == 0) {
            p.setTypeface(Ui.F);
            p.setTextSize(12 * d);
            p.setColor(Ui.TXT_FAINT);
            p.setTextAlign(Paint.Align.LEFT);
            c.drawText(L.t("压缩包里没有文件条目"), lx, rowY + 20 * d, p);
        } else {
            c.save();
            c.clipRect(lc.left + 4 * d, rowY - 2 * d, lc.right - 4 * d, listBot);
            int r0 = Math.max(0, (int) (scrollY / rowH));
            int r1 = Math.min(n - 1, (int) ((scrollY + viewH) / rowH) + 1);
            for (int i = r0; i <= r1; i++) {
                Row r = v.rows.get(i);
                float y = rowY + i * rowH - scrollY;
                p.setColor(r.color);
                Ui.rr(c, new RectF(lx, y + 7 * d, lx + 14 * d, y + 21 * d), 4 * d, 4 * d, p);
                String ext = Ui.ext(r.name);
                p.setTextAlign(Paint.Align.CENTER);
                p.setTypeface(Ui.FB);
                p.setTextSize(6.5f * d);
                p.setColor(0xFFFFFFFF);
                String sl = ext.isEmpty() ? "·" : ext.substring(0, Math.min(3, ext.length())).toUpperCase(Locale.ROOT);
                c.drawText(sl, lx + 7 * d, y + 16.2f * d, p);
                p.setTextAlign(Paint.Align.LEFT);
                p.setTypeface(Ui.F);
                p.setTextSize(12 * d);
                p.setColor(Ui.TXT);
                c.drawText(Ui.fit(p, r.name, lrw - 90 * d), lx + 22 * d, y + 19 * d, p);
                p.setTextAlign(Paint.Align.RIGHT);
                p.setTextSize(11 * d);
                p.setColor(Ui.TXT_SUB);
                c.drawText(r.sub, lx + lrw, y + 19 * d, p);
                p.setTextAlign(Paint.Align.LEFT);
            }
            c.restore();
            drawVScroll(c, maxScrollY, scrollY, rowY, listBot, lc.right - 8 * d, d);
            p.setTextAlign(Paint.Align.LEFT);
            p.setTypeface(Ui.F);
            p.setTextSize(10.5f * d);
            p.setColor(Ui.TXT_FAINT);
            String foot = v.total > n
                    ? L.t("可拖动查看 · 已列出前 ") + n + L.t(" 个文件，共 ") + v.total + L.t(" 个条目")
                    : (L.t("共 ") + n + L.t(" 个文件条目") + (maxScrollY > 0.5f ? L.t(" · 可拖动查看") : ""));
            c.drawText(Ui.fit(p, foot, lrw), lx, lc.bottom - 9 * d, p);
        }

        if (nar) {
            // v1.60 窄预览：列表卡占满上方，底部 2×2 小指标 chip（条目数 / 压缩后 / 解压后 / 压缩率）
            float half = fullW / 2f;
            for (int i = 0; i < v.tiles.size() && i < 4; i++) {
                Kt t = v.tiles.get(i);
                float x = pad + (i % 2) * half;
                float y = i / 2 == 0 ? bot - 2 * chipH - 4 * d : bot - chipH;
                statChip(c, x, y, chipH, t.k, t.v, t.color, d, x + half - 6 * d);
            }
            return;
        }
        // 右侧：2×2 指标 + 体积对比
        float gap = 10 * d;
        float tw = (rc.width() - gap) / 2f, th = 56 * d;
        for (int i = 0; i < 4 && i < v.tiles.size(); i++) {
            int col = i % 2, row = i / 2;
            float x = rc.left + col * (tw + gap), y = rc.top + row * (th + gap);
            Kt t = v.tiles.get(i);
            tile(c, new RectF(x, y, x + tw, y + th), t.k, t.v, t.color, d);
        }
        float rx = rc.left + 14 * d, rw = rc.width() - 28 * d;
        float y2 = rc.top + 2 * th + gap + 26 * d;
        sectionTitle(c, rx, y2, L.t("体积对比"), "", rc.right - 14 * d, d);
        long maxV = Math.max(1, Math.max(v.zipPacked, v.zipUnpacked));
        drawVolumeBar(c, rx, y2 + 14 * d, rw, L.t("压缩后"), v.zipPacked, maxV, 0xFF2F6FD0, d);
        drawVolumeBar(c, rx, y2 + 48 * d, rw, L.t("解压后"), v.zipUnpacked, maxV, 0xFF00796B, d);
    }

    private void drawVolumeBar(Canvas c, float x, float y, float w, String label, long val, long maxV, int color, float d) {
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.F);
        p.setTextSize(11 * d);
        p.setColor(Ui.TXT_SUB);
        c.drawText(label, x, y + 12 * d, p);
        float bx = x + 46 * d, bw = w - 46 * d - 66 * d;
        p.setColor(SOFT);
        Ui.rr(c, new RectF(bx, y + 2 * d, bx + bw, y + 14 * d), 6 * d, 6 * d, p);
        float f = Math.max(0.03f, Math.min(1f, val / (float) maxV));
        p.setColor(color);
        Ui.rr(c, new RectF(bx, y + 2 * d, bx + Math.max(10 * d, bw * f), y + 14 * d), 6 * d, 6 * d, p);
        p.setTextAlign(Paint.Align.RIGHT);
        p.setColor(Ui.TXT);
        c.drawText(FileOps.sizeText(val), x + w, y + 12 * d, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    /* ---------- 未知文件 ---------- */

    private void drawId(Canvas c, Pv v, float pad, float top, float bot, float fullW, float d) {
        if (narrowSplit(fullW, d)) {
            // v1.60 窄预览：单卡——左上类型徽标 + 名称/大小，下面两列键值 + 文件头
            RectF lc = new RectF(pad, top, pad + fullW, bot);
            card(c, lc.left, lc.top, lc.right, lc.bottom, 14 * d, d);
            float bs = 54 * d;
            RectF badge = new RectF(lc.left + 14 * d, lc.top + 14 * d, lc.left + 14 * d + bs, lc.top + 14 * d + bs);
            drawBadge(c, badge, v, d);
            float tx = badge.right + 12 * d, tw = lc.right - 14 * d - tx;
            String tn = v.ext.isEmpty() ? L.t("未知类型文件") : v.ext.toUpperCase(Locale.ROOT) + L.t(" 文件");
            p.setTextAlign(Paint.Align.LEFT);
            p.setTypeface(Ui.FB);
            p.setTextSize(15 * d);
            p.setColor(Ui.TXT);
            c.drawText(Ui.fit(p, tn, tw), tx, badge.top + 21 * d, p);
            p.setTextSize(19 * d);
            c.drawText(FileOps.sizeText(v.size), tx, badge.top + 44 * d, p);
            p.setTypeface(Ui.F);
            p.setTextSize(10 * d);
            p.setColor(Ui.TXT_FAINT);
            c.drawText(v.size + L.t(" 字节"), tx, badge.top + 59 * d, p);

            float y0 = badge.bottom + 22 * d;
            kvGrid(c, v.kvs, lc.left + 14 * d, y0, lc.width() - 28 * d, d);
            float hy = y0 + ((v.kvs.size() + 1) / 2) * 25 * d + 6 * d;
            p.setTypeface(Ui.FB);
            p.setTextSize(10.5f * d);
            p.setColor(Ui.TXT_FAINT);
            c.drawText(L.t("文件头（前 48 字节）"), lc.left + 14 * d, hy, p);
            if (!v.hex.isEmpty()) {
                RectF hb = new RectF(lc.left + 14 * d, hy + 8 * d, lc.right - 14 * d, lc.bottom - 12 * d);
                p.setColor(SOFT);
                Ui.rr(c, hb, 8 * d, 8 * d, p);
                p.setTypeface(Ui.FM);
                p.setTextSize(10 * d);
                p.setColor(Ui.TXT);
                String[] lines = v.hex.split("\n");
                float lh = 17 * d;
                for (int i = 0; i < lines.length; i++) {
                    float ly = hb.top + 15 * d + i * lh;
                    if (ly > hb.bottom - 4 * d) break;
                    c.drawText(Ui.fit(p, lines[i], hb.width() - 20 * d), hb.left + 10 * d, ly, p);
                }
                p.setTypeface(Ui.F);
            }
            return;
        }
        float leftW = Math.round(fullW * 0.40f);
        RectF lc = new RectF(pad, top, pad + leftW, bot);
        RectF rc = new RectF(lc.right + 12 * d, top, pad + fullW, bot);
        card(c, lc.left, lc.top, lc.right, lc.bottom, 14 * d, d);
        card(c, rc.left, rc.top, rc.right, rc.bottom, 14 * d, d);

        float bs = 72 * d;
        RectF badge = new RectF(lc.centerX() - bs / 2, lc.top + 44 * d, lc.centerX() + bs / 2, lc.top + 44 * d + bs);
        drawBadge(c, badge, v, d);
        String tn = v.ext.isEmpty() ? L.t("未知类型文件") : v.ext.toUpperCase(Locale.ROOT) + L.t(" 文件");
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Ui.FB);
        p.setTextSize(16 * d);
        p.setColor(Ui.TXT);
        c.drawText(Ui.fit(p, tn, lc.width() - 24 * d), lc.centerX(), lc.top + 152 * d, p);
        p.setTextSize(23 * d);
        c.drawText(FileOps.sizeText(v.size), lc.centerX(), lc.top + 190 * d, p);
        p.setTypeface(Ui.F);
        p.setTextSize(10.5f * d);
        p.setColor(Ui.TXT_FAINT);
        c.drawText(v.size + L.t(" 字节"), lc.centerX(), lc.top + 210 * d, p);
        c.drawText(L.t("此类型暂不支持内容预览"), lc.centerX(), lc.bottom - 18 * d, p);
        p.setTextAlign(Paint.Align.LEFT);

        float rx = rc.left + 14 * d, rw = rc.width() - 28 * d;
        sectionTitle(c, rx, rc.top + 22 * d, L.t("文件概览"), "", rc.right - 14 * d, d);
        float y = rc.top + 44 * d;
        for (Kt k : v.kvs) {
            p.setTypeface(Ui.F);
            p.setTextSize(11 * d);
            p.setColor(Ui.TXT_FAINT);
            p.setTextAlign(Paint.Align.LEFT);
            c.drawText(k.k, rx, y, p);
            p.setTypeface(Ui.FB);
            p.setTextSize(11.5f * d);
            p.setColor(Ui.TXT);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(Ui.fit(p, k.v, rw - 58 * d), rx + rw, y, p);
            p.setTextAlign(Paint.Align.LEFT);
            y += 24 * d;
        }
        float hy = y + 10 * d;
        p.setTypeface(Ui.FB);
        p.setTextSize(11 * d);
        p.setColor(Ui.TXT_FAINT);
        c.drawText(L.t("文件头（前 48 字节）"), rx, hy, p);
        if (!v.hex.isEmpty()) {
            RectF hb = new RectF(rx, hy + 8 * d, rx + rw, rc.bottom - 12 * d);
            p.setColor(SOFT);
            Ui.rr(c, hb, 8 * d, 8 * d, p);
            p.setTypeface(Ui.FM);
            p.setTextSize(10.5f * d);
            p.setColor(Ui.TXT);
            String[] lines = v.hex.split("\n");
            float lh = 17.5f * d;
            for (int i = 0; i < lines.length; i++) {
                float ly = hb.top + 14 * d + i * lh;
                if (ly > hb.bottom - 4 * d) break;
                c.drawText(Ui.fit(p, lines[i], hb.width() - 20 * d), hb.left + 10 * d, ly, p);
            }
            p.setTypeface(Ui.F);
        }
    }

    /* ================= 存储概览 ================= */

    private void drawOverview(Canvas c, int w, int h, float d) {
        float pad = 22 * d, top = barH + 14 * d, bot = h - 14 * d, fullW = w - 2 * pad;
        float th = 54 * d, gap = 10 * d, tw = (fullW - 3 * gap) / 4f;
        Ov o = ov;
        boolean ok = o != null && o.ready && o.total > 0;
        float frac = ok ? Math.min(1f, o.used / (float) o.total) : 0f;
        int pct = Math.round(frac * 100);
        String[] labs = {L.t("总容量"), L.t("已用"), L.t("可用"), L.t("使用率")};
        String[] vals = ok
                ? new String[]{FileOps.sizeText(o.total), FileOps.sizeText(o.used), FileOps.sizeText(o.avail), pct + "%"}
                : new String[]{"—", "—", "—", "—"};
        int[] cols = {0xFF37474F, Ui.BTN_PRIMARY, Ui.OK, pct >= 90 ? Ui.BTN_DANGER : (pct >= 75 ? Ui.MARK : 0xFF6A1B9A)};
        for (int i = 0; i < 4; i++) {
            float x = pad + i * (tw + gap);
            tile(c, new RectF(x, top, x + tw, top + th), labs[i], vals[i], cols[i], d);
        }
        float by = top + th + 10 * d;
        if (!ok) {
            card(c, pad, by, w - pad, bot, 14 * d, d);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTypeface(Ui.F);
            p.setTextSize(15 * d);
            p.setColor(Ui.TXT_SUB);
            c.drawText(L.t("正在统计存储占用…"), w / 2f, (by + bot) / 2f, p);
            p.setTextAlign(Paint.Align.LEFT);
            return;
        }
        float leftW = 250 * d;
        RectF lc = new RectF(pad, by, pad + leftW, bot);
        RectF rc = new RectF(lc.right + 12 * d, by, w - pad, bot);
        card(c, lc.left, lc.top, lc.right, lc.bottom, 14 * d, d);
        card(c, rc.left, rc.top, rc.right, rc.bottom, 14 * d, d);

        // 左：环形图
        float cx = lc.centerX(), cy = lc.top + 118 * d, rad = 76 * d, stroke = 18 * d;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(stroke);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setColor(0xFFE7EBF1);
        c.drawCircle(cx, cy, rad, p);
        p.setColor(pct >= 90 ? Ui.BTN_DANGER : (pct >= 75 ? Ui.MARK : Ui.BTN_PRIMARY));
        RectF oval = new RectF(cx - rad, cy - rad, cx + rad, cy + rad);
        c.drawArc(oval, -90, 360 * frac, false, p);
        p.setStyle(Paint.Style.FILL);

        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Ui.FB);
        p.setTextSize(30 * d);
        p.setColor(Ui.TXT);
        c.drawText(pct + "%", cx, cy + 4 * d, p);
        p.setTypeface(Ui.F);
        p.setTextSize(11 * d);
        p.setColor(Ui.TXT_SUB);
        c.drawText(L.t("已使用"), cx, cy + 22 * d, p);
        // 两卷容量迷你条：内部存储 + TF卡 同屏对比（已用填充，阈值配色同圆环）
        float vbw = 170 * d, vbh = 8 * d;
        float vbx = cx - vbw / 2f;
        float yA = lc.bottom - 82 * d;
        p.setColor(0xFFE7EBF1);
        Ui.rr(c, new RectF(vbx, yA, vbx + vbw, yA + vbh), vbh / 2, vbh / 2, p);
        p.setColor(pct >= 90 ? Ui.BTN_DANGER : (pct >= 75 ? Ui.MARK : Ui.BTN_PRIMARY));
        Ui.rr(c, new RectF(vbx, yA, vbx + Math.max(vbh, vbw * frac), yA + vbh), vbh / 2, vbh / 2, p);
        p.setTypeface(Ui.F);
        p.setTextSize(11f * d);
        p.setColor(Ui.TXT_SUB);
        c.drawText(Ui.fit(p, L.t("内部存储 · 已用 ") + FileOps.sizeText(o.used) + L.t(" / 共 ") + FileOps.sizeText(o.total), lc.width() - 24 * d),
                cx, yA + 22 * d, p);
        if (o.hasSd && o.sdTotal > 0) {
            float sdf = Math.max(0f, Math.min(1f, o.sdUsed / (float) o.sdTotal));
            float yB = lc.bottom - 46 * d;
            p.setColor(0xFFE7EBF1);
            Ui.rr(c, new RectF(vbx, yB, vbx + vbw, yB + vbh), vbh / 2, vbh / 2, p);
            p.setColor(sdf >= 0.90f ? Ui.BTN_DANGER : (sdf >= 0.75f ? Ui.MARK : 0xFF00796B));
            Ui.rr(c, new RectF(vbx, yB, vbx + Math.max(vbh, vbw * sdf), yB + vbh), vbh / 2, vbh / 2, p);
            p.setColor(Ui.TXT_SUB);
            c.drawText(Ui.fit(p, o.sdName + L.t(" · 剩 ") + FileOps.sizeText(o.sdTotal - o.sdUsed)
                            + L.t(" / 共 ") + FileOps.sizeText(o.sdTotal), lc.width() - 24 * d),
                    cx, yB + 22 * d, p);
        }
        p.setTextAlign(Paint.Align.LEFT);

        // 右：分类占用
        float rx = rc.left + 16 * d, rw = rc.width() - 32 * d;
        sectionTitle(c, rx, rc.top + 22 * d, L.t("分类占用"), L.t("共 6 类 · 按大小排序"), rc.right - 16 * d, d);
        int n = o.names.length;
        float ry0 = rc.top + 44 * d;
        float rowH = Math.min(40 * d, (rc.bottom - ry0 - 10 * d) / n);
        long maxB = 1;
        for (long b : o.bytes) if (b > maxB) maxB = b;
        for (int i = 0; i < n; i++) {
            float y = ry0 + i * rowH;
            p.setColor(o.colors[i]);
            c.drawCircle(rx + 5 * d, y + rowH / 2f, 4.5f * d, p);
            p.setTypeface(Ui.F);
            p.setTextSize(13 * d);
            p.setColor(Ui.TXT);
            c.drawText(o.names[i], rx + 18 * d, y + rowH / 2f + 4.5f * d, p);
            float bx = rx + 96 * d, bw = rw - 96 * d - 104 * d;
            RectF bgr = new RectF(bx, y + rowH / 2f - 5 * d, bx + bw, y + rowH / 2f + 5 * d);
            p.setColor(SOFT);
            Ui.rr(c, bgr, 5 * d, 5 * d, p);
            float f2 = Math.max(0.02f, Math.min(1f, o.bytes[i] / (float) maxB));
            if (o.bytes[i] > 0) {
                p.setColor(o.colors[i]);
                Ui.rr(c, new RectF(bgr.left, bgr.top, bgr.left + Math.max(8 * d, bgr.width() * f2), bgr.bottom), 5 * d, 5 * d, p);
            }
            p.setTextAlign(Paint.Align.RIGHT);
            p.setTextSize(11.5f * d);
            p.setColor(Ui.TXT_SUB);
            c.drawText(FileOps.sizeText(o.bytes[i]) + " · " + Math.round(o.bytes[i] * 100f / Math.max(1, o.used)) + "%",
                    rx + rw, y + rowH / 2f + 4 * d, p);
            p.setTextAlign(Paint.Align.LEFT);
        }
    }

    /* ================= 搬运确认 ================= */

    private int conflictsIn(File dest) {
        if (dest == null) return 0;
        int n = 0;
        for (File f : tSrc) if (new File(dest, f.getName()).exists()) n++;
        return n;
    }

    private void drawTarget(Canvas c, int w, int h, float d) {
        float pad = 22 * d, top = barH + 14 * d, bot = h - 14 * d, fullW = w - 2 * pad;

        // 标题行
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.FB);
        p.setTextSize(24 * d);
        p.setColor(Ui.TXT);
        String head = (tMove ? L.t("移动  ") : L.t("复制  ")) + tCount + L.t(" 项");
        c.drawText(head, pad, top + 28 * d, p);
        float hw = p.measureText(head);
        p.setTypeface(Ui.F);
        p.setTextSize(12 * d);
        float pw = p.measureText(tSize) + 22 * d, ph = 26 * d;
        RectF pr = new RectF(pad + hw + 12 * d, top + 5 * d, pad + hw + 12 * d + pw, top + 5 * d + ph);
        p.setColor(SOFT_BLUE);
        Ui.rr(c, pr, ph / 2, ph / 2, p);
        p.setColor(Ui.ACCENT);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(tSize, pr.centerX(), pr.centerY() + 4.2f * d, p);
        p.setTextAlign(Paint.Align.LEFT);

        long[] dk = tDest == null ? null : FileOps.disk(tDest);
        if (dk != null && dk[0] > 0 && tBytesReady) {
            boolean enough = dk[2] >= tBytes;
            String st = enough ? L.t("空间充足") : L.t("空间不足");
            p.setTypeface(Ui.FB);
            p.setTextSize(12 * d);
            float sw = p.measureText(st) + 26 * d;
            RectF sr = new RectF(w - pad - sw, top + 5 * d, w - pad, top + 5 * d + ph);
            p.setColor(enough ? Ui.OK_BG : Ui.SOFT_RED);
            Ui.rr(c, sr, ph / 2, ph / 2, p);
            p.setColor(enough ? Ui.OK : Ui.BTN_DANGER);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(st, sr.centerX(), sr.centerY() + 4.2f * d, p);
            p.setTextAlign(Paint.Align.LEFT);
        }

        // 双卡
        float cy0 = top + 44 * d;
        float stripH = 60 * d;
        float stripY = bot - stripH;
        float cy1 = stripY - 12 * d;
        float midGap = 64 * d;
        float cw = (fullW - midGap) / 2f;
        RectF lc = new RectF(pad, cy0, pad + cw, cy1);
        RectF rc = new RectF(w - pad - cw, cy0, w - pad, cy1);

        // 源卡
        card(c, lc.left, lc.top, lc.right, lc.bottom, 14 * d, d);
        float lx = lc.left + 14 * d, lrw = lc.width() - 28 * d;
        sectionTitle(c, lx, lc.top + 22 * d, L.t("源文件 · 来自下屏当前目录"), L.t("共 ") + tCount + L.t(" 项"), lc.right - 14 * d, d);
        float ry = lc.top + 36 * d, rowH = 31 * d;
        int showN = Math.min(6, tSrc.size());
        if (tSrc.size() > 6) showN = 5;
        for (int i = 0; i < showN; i++) {
            File f = tSrc.get(i);
            float y = ry + i * rowH;
            boolean isDir = f.isDirectory();
            int c2 = isDir ? CAT_COLORS[7] : Ui.extColor(Ui.ext(f.getName()));
            RectF ib = new RectF(lx, y + 3 * d, lx + 22 * d, y + 25 * d);
            String lb = isDir ? L.t("目录") : shortExt(Ui.ext(f.getName()));
            float fs = lb.length() <= 2 ? 7.5f * d : (lb.length() == 3 ? 6.4f * d : 5.6f * d);
            iconBox(c, ib, lb, c2, fs, d);
            p.setTypeface(Ui.F);
            p.setTextSize(12.5f * d);
            p.setColor(Ui.TXT);
            c.drawText(Ui.fit(p, f.getName(), lrw - 108 * d), ib.right + 7 * d, y + 19 * d, p);
            p.setTextAlign(Paint.Align.RIGHT);
            p.setTextSize(10.5f * d);
            p.setColor(Ui.TXT_FAINT);
            c.drawText(isDir ? L.t("目录") : FileOps.sizeText(f.length()), lx + lrw, y + 19 * d, p);
            p.setTextAlign(Paint.Align.LEFT);
        }
        if (tSrc.size() > showN) {
            p.setTextSize(11 * d);
            p.setColor(Ui.TXT_FAINT);
            c.drawText(L.t("… 还有 ") + (tSrc.size() - showN) + L.t(" 项"), lx + 29 * d, ry + showN * rowH + 16 * d, p);
        }

        // 中间箭头
        float mx = w / 2f, my = (cy0 + cy1) / 2f;
        p.setColor(SOFT_BLUE);
        c.drawCircle(mx, my, 23 * d, p);
        p.setColor(Ui.ACCENT);
        p.setTypeface(Ui.FB);
        p.setTextSize(24 * d);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText("→", mx, my + 8.5f * d, p);
        p.setTypeface(Ui.F);
        p.setTextSize(9.5f * d);
        p.setColor(Ui.TXT_FAINT);
        c.drawText(tMove ? L.t("确认移动") : L.t("确认复制"), mx, my + 40 * d, p);
        p.setTextAlign(Paint.Align.LEFT);

        // 目标卡
        RectF rrc = new RectF(rc.left, rc.top, rc.right, rc.bottom);
        p.setColor(0xFFF2F8FF);
        Ui.rr(c, rrc, 14 * d, 14 * d, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2f * d);
        p.setColor(Ui.BTN_PRIMARY);
        Ui.rr(c, rrc, 14 * d, 14 * d, p);
        p.setStyle(Paint.Style.FILL);
        float dx = rc.left + 16 * d, drw = rc.width() - 32 * d;
        p.setTypeface(Ui.FB);
        p.setTextSize(12 * d);
        p.setColor(Ui.ACCENT);
        c.drawText(L.t("目标目录 · 下屏实时选择"), dx, rc.top + 22 * d, p);
        p.setTextSize(23 * d);
        p.setColor(Ui.TXT);
        String dname = "-";
        if (tDest != null) {
            boolean isRootDir = false;
            for (File rr : FileOps.roots()) {
                if (rr.getAbsolutePath().equals(tDest.getAbsolutePath())) { isRootDir = true; break; }
            }
            dname = isRootDir ? L.t("存储根目录") : tDest.getName();
            if (dname == null || dname.isEmpty()) dname = L.t("存储根目录");
        }
        c.drawText(Ui.fit(p, dname, drw), dx, rc.top + 54 * d, p);
        p.setTypeface(Ui.F);
        p.setTextSize(11 * d);
        p.setColor(Ui.TXT_SUB);
        c.drawText(Ui.fit(p, tDest == null ? "-" : tDest.getAbsolutePath(), drw), dx, rc.top + 74 * d, p);
        if (dk != null && dk[0] > 0) {
            p.setTextSize(11.5f * d);
            c.drawText(L.t("剩余 ") + FileOps.sizeText(dk[2]) + L.t(" / 共 ") + FileOps.sizeText(dk[0]), dx, rc.top + 98 * d, p);
            if (tBytesReady && tBytes > 0) {
                boolean enough = dk[2] >= tBytes;
                p.setTypeface(Ui.FB);
                p.setColor(enough ? Ui.OK : Ui.BTN_DANGER);
                String after = enough
                        ? (tMove ? L.t("移动后预计剩余 ") : L.t("复制后预计剩余 ")) + FileOps.sizeText(dk[2] - tBytes)
                        : L.t("空间不足，还差 ") + FileOps.sizeText(tBytes - dk[2]);
                c.drawText(Ui.fit(p, after, drw), dx, rc.top + 120 * d, p);
                p.setTypeface(Ui.F);
            }
        }
        int cf = conflictsIn(tDest);
        if (cf > 0) {
            p.setTypeface(Ui.FB);
            p.setTextSize(11.5f * d);
            p.setColor(Ui.MARK);
            c.drawText(Ui.fit(p, L.t("目标已有 ") + cf + L.t(" 项同名，操作时将询问处理方式"), drw), dx, rc.top + 142 * d, p);
            p.setTypeface(Ui.F);
        } else if (tDest != null) {
            p.setTextSize(11 * d);
            p.setColor(Ui.TXT_FAINT);
            c.drawText(L.t("没有同名文件冲突"), dx, rc.top + 142 * d, p);
        }
        p.setTypeface(Ui.FB);
        p.setTextSize(12.5f * d);
        p.setColor(Ui.MARK);
        c.drawText(Ui.fit(p, L.t("下屏选文件夹 · X ") + (tMove ? L.t("移动到这里") : L.t("复制到这里")) + L.t(" · B 取消"), drw), dx, rc.bottom - 16 * d, p);

        // 底部三步指引
        card(c, pad, stripY, w - pad, bot, 14 * d, d);
        String[] steps = {L.t("下屏选目标文件夹"), L.t("X/点按钮 → 摘要确认"), L.t("同名文件再选处理")};
        float sw3 = fullW / 3f;
        for (int i = 0; i < 3; i++) {
            float sx = pad + i * sw3;
            float ccx = sx + 26 * d, ccy = stripY + stripH / 2f;
            p.setColor(i == 1 ? Ui.ACCENT : SOFT_BLUE);
            c.drawCircle(ccx, ccy, 11 * d, p);
            p.setColor(i == 1 ? 0xFFFFFFFF : Ui.ACCENT);
            p.setTypeface(Ui.FB);
            p.setTextSize(11 * d);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(String.valueOf(i + 1), ccx, ccy + 3.9f * d, p);
            p.setTextAlign(Paint.Align.LEFT);
            p.setTypeface(Ui.F);
            p.setTextSize(12 * d);
            p.setColor(i == 1 ? Ui.TXT : Ui.TXT_SUB);
            c.drawText(Ui.fit(p, steps[i], sw3 - 52 * d), ccx + 18 * d, ccy + 4.3f * d, p);
            if (i < 2) {
                p.setColor(LINE);
                c.drawRect(sx + sw3 - 2 * d, stripY + 18 * d, sx + sw3 - 1 * d, stripY + stripH - 18 * d, p);
            }
        }
    }

    /* ================= 进度 ================= */

    private void drawProgress(Canvas c, int w, int h, float d) {
        float pad = 22 * d, top = barH + 14 * d, bot = h - 14 * d, fullW = w - 2 * pad;
        boolean op = prKind >= 2;
        boolean scan = op && prTotal <= 0;
        float frac = op ? (prTotal > 0 ? Math.min(1f, prDone / (float) prTotal) : 0f)
                : (prTotalBytes > 0 ? Math.min(1f, prBytes / (float) prTotalBytes)
                : Math.min(1f, prDone / (float) prTotal));

        String head;
        if (op) head = prKind == 2 ? (scan ? L.t("正在统计…") : L.t("正在删除…")) : L.t("正在撤销…");
        else head = prMove ? L.t("正在移动…") : L.t("正在复制…");
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.FB);
        p.setTextSize(26 * d);
        p.setColor(Ui.TXT);
        c.drawText(head, pad, top + 30 * d, p);
        p.setTextAlign(Paint.Align.RIGHT);
        p.setTextSize(24 * d);
        p.setColor(Ui.ACCENT);
        c.drawText(scan ? L.t("统计中") : Math.round(frac * 100) + "%", w - pad, top + 30 * d, p);
        p.setTextAlign(Paint.Align.LEFT);

        p.setTypeface(Ui.F);
        p.setTextSize(12 * d);
        p.setColor(Ui.TXT_SUB);
        String subName;
        if (!prName.isEmpty()) subName = L.t("当前：") + prName;
        else subName = scan ? L.t("正在统计要处理的项目…") : L.t("准备中…");
        c.drawText(Ui.fit(p, subName, fullW), pad, top + 54 * d, p);

        float barY = top + 66 * d, bh = 34 * d;
        RectF bar = new RectF(pad, barY, w - pad, barY + bh);
        p.setColor(0xFFE3E8EF);
        Ui.rr(c, bar, bh / 2, bh / 2, p);
        if (frac > 0) {
            float fw = Math.max(bh, bar.width() * frac);
            RectF fill = new RectF(bar.left, bar.top, bar.left + fw, bar.bottom);
            p.setColor(Ui.BTN_PRIMARY);
            Ui.rr(c, fill, bh / 2, bh / 2, p);
        }

        // 四项指标（v1.40：删除/撤销为按项统计）
        float ty = barY + bh + 14 * d, th = 62 * d, gap = 10 * d, tw = (fullW - 3 * gap) / 4f;
        String[] labs;
        String[] vals;
        int[] cols = {0xFF1A56C4, 0xFF00796B, 0xFFEF6C00, 0xFF6A1B9A};
        if (op) {
            String doneV = scan ? (prDone + L.t(" 项")) : (prDone + L.t(" 项"));
            String totalV = scan ? L.t("统计中…") : (prTotal + L.t(" 项"));
            String speedV = prSpeed > 0 ? prSpeed + L.t(" 项/秒") : (prDone > 0 ? L.t("计算中…") : L.t("准备中…"));
            String etaV = L.t("计算中…");
            if (scan) {
                etaV = L.t("扫描完成后估算");
            } else if (prSpeed > 0 && prTotal > prDone) {
                long sec = Math.max(1, (prTotal - prDone + prSpeed - 1) / prSpeed);
                etaV = sec < 60 ? L.t("约 ") + sec + L.t(" 秒") : L.t("约 ") + (sec / 60) + L.t(" 分 ") + (sec % 60) + L.t(" 秒");
            } else if (prTotal > 0 && prDone >= prTotal) {
                etaV = L.t("即将完成");
            }
            labs = new String[]{prKind == 2 ? L.t("已删除") : L.t("已完成"), L.t("总数"), L.t("速度"), L.t("预计剩余")};
            vals = new String[]{doneV, totalV, speedV, etaV};
        } else {
            String doneV = prDone + " / " + prTotal;
            String bytesV = prTotalBytes > 0 ? FileOps.sizeText(prBytes) + " / " + FileOps.sizeText(prTotalBytes) : FileOps.sizeText(prBytes);
            String speedV = prSpeed > 0 ? FileOps.sizeText(prSpeed) + "/s" : L.t("计算中…");
            String etaV = L.t("计算中…");
            if (prSpeed > 0 && prTotalBytes > prBytes) {
                long sec = Math.max(1, (prTotalBytes - prBytes + prSpeed - 1) / prSpeed);
                etaV = sec < 60 ? L.t("约 ") + sec + L.t(" 秒") : L.t("约 ") + (sec / 60) + L.t(" 分 ") + (sec % 60) + L.t(" 秒");
            } else if (prTotalBytes > 0 && prBytes >= prTotalBytes) {
                etaV = L.t("即将完成");
            }
            labs = new String[]{L.t("已完成"), L.t("已传输"), L.t("速度"), L.t("预计剩余")};
            vals = new String[]{doneV, bytesV, speedV, etaV};
        }
        for (int i = 0; i < 4; i++) {
            float x = pad + i * (tw + gap);
            bigTile(c, new RectF(x, ty, x + tw, ty + th), labs[i], vals[i], cols[i], d);
        }

        // 底部任务卡
        float cy = ty + th + 12 * d;
        card(c, pad, cy, w - pad, bot, 14 * d, d);
        float cx = pad + 16 * d, cw = fullW - 32 * d;
        float ch = bot - cy;
        // 内容垂直居中：标题 + 4 行
        float y0 = cy + Math.max(14 * d, (ch - 168 * d) / 2f);
        p.setTypeface(Ui.FB);
        p.setTextSize(12 * d);
        p.setColor(Ui.TXT_SUB);
        c.drawText(L.t("本次任务"), cx, y0 + 12 * d, p);
        float ry = y0 + 40 * d, rowH = 32 * d;
        String[][] rows;
        if (op) {
            rows = new String[][]{
                    {L.t("操作类型"), prKind == 2 ? L.t("删除（不可恢复）") : L.t("撤销上次复制/移动")},
                    {prKind == 2 ? L.t("当前删除") : L.t("当前处理"), prName.isEmpty() ? (scan ? L.t("正在统计…") : L.t("准备中…")) : prName},
                    {L.t("所在目录"), prDest == null ? "-" : prDest.getAbsolutePath()},
                    {L.t("完成后"), L.t("上屏显示结果")},
            };
        } else {
            rows = new String[][]{
                    {L.t("操作类型"), prMove ? L.t("移动（源文件会被移除）") : L.t("复制（源文件保留）")},
                    {L.t("当前文件"), prName.isEmpty() ? L.t("准备中…") : prName},
                    {L.t("目标目录"), prDest == null ? "-" : prDest.getAbsolutePath()},
                    {L.t("完成后"), L.t("上屏显示结果 · 可按 SELECT 撤销")},
            };
        }
        for (int i = 0; i < rows.length; i++) {
            float y = ry + i * rowH;
            p.setTypeface(Ui.F);
            p.setTextSize(11 * d);
            p.setColor(Ui.TXT_FAINT);
            p.setTextAlign(Paint.Align.LEFT);
            c.drawText(rows[i][0], cx, y, p);
            p.setTypeface(i == 1 ? Ui.FB : Ui.F);
            p.setTextSize(11.5f * d);
            p.setColor(i == 3 ? Ui.TXT_SUB : Ui.TXT);
            c.drawText(Ui.fit(p, rows[i][1], cw - 70 * d), cx + 68 * d, y, p);
        }
        p.setTypeface(Ui.F);
    }

    /* ================= 结果 / 提示 ================= */

    private void drawResult(Canvas c, int w, int h, float d) {
        float cx = w / 2f;
        float areaTop = barH, areaH = h - barH;
        boolean hasTiles = resValues != null && resValues.length > 0;
        float cy = hasTiles ? areaTop + areaH * 0.24f : areaTop + areaH * 0.34f;
        float r = 42 * d;
        p.setColor(msgOk ? Ui.OK_BG : Ui.SOFT_RED);
        c.drawCircle(cx, cy, r, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(7 * d);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(msgOk ? Ui.OK : Ui.BTN_DANGER);
        if (msgOk) {
            Path path = new Path();
            path.moveTo(cx - 17 * d, cy + 1 * d);
            path.lineTo(cx - 5 * d, cy + 13 * d);
            path.lineTo(cx + 19 * d, cy - 13 * d);
            c.drawPath(path, p);
        } else {
            c.drawLine(cx - 14 * d, cy - 14 * d, cx + 14 * d, cy + 14 * d, p);
            c.drawLine(cx + 14 * d, cy - 14 * d, cx - 14 * d, cy + 14 * d, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setStrokeCap(Paint.Cap.BUTT);

        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Ui.FB);
        p.setTextSize(27 * d);
        p.setColor(Ui.TXT);
        c.drawText(Ui.fit(p, msgTitle, w - 80 * d), cx, cy + r + 44 * d, p);
        p.setTypeface(Ui.F);
        p.setTextSize(14.5f * d);
        p.setColor(Ui.TXT_SUB);
        c.drawText(Ui.fit(p, msgDetail, w - 80 * d), cx, cy + r + 74 * d, p);
        p.setTextSize(12 * d);
        p.setColor(Ui.ACCENT);
        c.drawText(Ui.fit(p, msgHint, w - 80 * d), cx, cy + r + 100 * d, p);
        p.setTextAlign(Paint.Align.LEFT);

        if (hasTiles) {
            int n = resValues.length;
            float gap = 10 * d, tw = 138 * d;
            float total = n * tw + (n - 1) * gap;
            if (total > w - 44 * d) {
                tw = (w - 44 * d - (n - 1) * gap) / n;
                total = n * tw + (n - 1) * gap;
            }
            float x0 = cx - total / 2f;
            float ty = Math.min(h - 14 * d - 72 * d, cy + r + 124 * d);
            for (int i = 0; i < n; i++) {
                float x = x0 + i * (tw + gap);
                int col = (resColors != null && i < resColors.length) ? resColors[i] : Ui.ACCENT;
                kpi(c, new RectF(x, ty, x + tw, ty + 72 * d), resLabels != null && i < resLabels.length ? resLabels[i] : "", resValues[i], col, d);
            }
        }
    }

    /* ================= 局域网共享（v1.24） ================= */

    private void drawShare(Canvas c, int w, int h, float d) {
        boolean on = WebShare.running();
        String err = WebShare.error();
        String url = on ? WebShare.url() : null;

        float pad = 22 * d, top = barH + 14 * d, bot = h - 14 * d;
        card(c, pad, top, w - pad, bot, 16 * d, d);

        float qrSize = Math.max(160 * d, Math.min(300 * d, (bot - top) - 96 * d));
        float qx = w - pad - 28 * d - qrSize;
        float qy = top + ((bot - top) - qrSize) / 2f - 8 * d;
        float lx = pad + 30 * d;
        float tw = Math.max(120 * d, qx - lx - 28 * d);
        // v1.55：左列纵向自适应。上屏窗口若被系统底栏 / 手势条占掉一截（或屏幕比例更矮），可用高度不足，
        // 原来的固定偏移会把最下面「已传 / 速度 / 剩余」一行压在卡框和屏幕下缘上；按可用高度等比压紧。
        float avail = bot - top;
        float vNeed = 380 * d;
        float vk = avail >= vNeed ? 1f : Math.max(0.62f, avail / vNeed);

        // 标题 + 副标题
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.FB);
        p.setTextSize(24 * d);
        p.setColor(Ui.TXT);
        c.drawText(Ui.fit(p, L.t("手机当文件服务器"), tw), lx, top + 62 * d * vk, p);
        p.setTypeface(Ui.F);
        p.setTextSize(12.5f * d);
        p.setColor(Ui.TXT_SUB);
        c.drawText(Ui.fit(p, L.t("双匣内嵌 HTTP 文件服务 · 移植自群友开源项目（MIT）"), tw),
                lx, top + 90 * d * vk, p);

        // 状态胶囊
        String st;
        int bg, fg;
        if (on) {
            st = L.t("● 运行中");
            bg = Ui.OK_BG;
            fg = Ui.OK;
        } else if (err != null && !err.isEmpty()) {
            st = L.t("● 启动失败");
            bg = Ui.SOFT_RED;
            fg = Ui.BTN_DANGER;
        } else {
            st = L.t("● 未启动");
            bg = SOFT;
            fg = Ui.TXT_SUB;
        }
        p.setTypeface(Ui.FB);
        p.setTextSize(12.5f * d);
        String str = Ui.fit(p, st, tw - 30 * d);
        float sw = p.measureText(str) + 30 * d, sh = 31 * d;
        RectF chip = new RectF(lx, top + 112 * d * vk, lx + sw, top + 112 * d * vk + sh);
        p.setStyle(Paint.Style.FILL);
        p.setColor(bg);
        c.drawRect(lx + 4 * d, chip.top + 4 * d, chip.right + 4 * d, chip.bottom + 4 * d, p);
        c.drawRect(chip.left, chip.top, chip.right, chip.bottom, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.5f * d);
        p.setColor(Ui.INK);
        Ui.rr(c, chip, 6 * d, 6 * d, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(fg);
        p.setTextAlign(Paint.Align.CENTER);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(str, chip.centerX(), chip.centerY() - (fm.ascent + fm.descent) / 2f, p);
        p.setTextAlign(Paint.Align.LEFT);

        // 主信息行
        float base = top + 178 * d * vk;
        if (on && url != null) {
            p.setTypeface(Ui.FB);
            p.setColor(Ui.ACCENT);
            autoText(c, url, lx, base, tw, 27, 15, d);

            p.setTypeface(Ui.F);
            p.setTextSize(14 * d);
            p.setColor(Ui.TXT_SUB);
            String pn = WebShare.pin();
            c.drawText(Ui.fit(p, L.t("同一 WiFi：打开地址 → 输入 PIN ") + (pn.isEmpty() ? "" : pn + " ") + L.t("（下屏可见）"), tw), lx, base + 46 * d * vk, p);
            p.setTextSize(12.5f * d);
            p.setColor(Ui.TXT_FAINT);
            c.drawText(Ui.fit(p, L.t("可浏览 / 上传 / 下载 / 打包 ZIP / 搜索；退出应用即停"), tw),
                    lx, base + 74 * d * vk, p);
        } else if (on) {
            p.setTypeface(Ui.FB);
            p.setColor(Ui.BTN_DANGER);
            autoText(c, L.t("已启动，但本机未连接局域网 WiFi"), lx, base, tw, 21, 14, d);
            p.setTypeface(Ui.F);
            p.setTextSize(14 * d);
            p.setColor(Ui.TXT_SUB);
            c.drawText(Ui.fit(p, L.t("请先让本机连上 WiFi；连上后地址会自动出现在这里，无需重启服务"), tw), lx, base + 46 * d * vk, p);
            p.setTextSize(12.5f * d);
            p.setColor(Ui.TXT_FAINT);
            c.drawText(Ui.fit(p, L.t("服务已在端口 ") + WebShare.PORT + L.t(" 等待，连上 WiFi 后即可被局域网访问"), tw), lx, base + 74 * d * vk, p);
        } else if (err != null && !err.isEmpty()) {
            p.setTypeface(Ui.FB);
            p.setColor(Ui.BTN_DANGER);
            autoText(c, L.t("启动失败：") + err, lx, base, tw, 18, 12, d);
            p.setTypeface(Ui.F);
            p.setTextSize(14 * d);
            p.setColor(Ui.TXT_SUB);
            c.drawText(Ui.fit(p, L.t("回到下屏「局域网网页共享」面板重试；常见原因是 8080 端口被占用"), tw), lx, base + 46 * d * vk, p);
            p.setTextSize(12.5f * d);
            p.setColor(Ui.TXT_FAINT);
            c.drawText(Ui.fit(p, L.t("在面板按 A 或点击「重试启动」即可再次尝试"), tw), lx, base + 74 * d * vk, p);
        } else {
            p.setTypeface(Ui.FB);
            p.setColor(Ui.TXT_SUB);
            autoText(c, L.t("服务未启动"), lx, base, tw, 24, 15, d);
            p.setTypeface(Ui.F);
            p.setTextSize(14 * d);
            p.setColor(Ui.TXT_SUB);
            c.drawText(Ui.fit(p, L.t("在下屏「局域网网页共享」面板按 A 或点击「启动服务」"), tw), lx, base + 46 * d * vk, p);
            p.setTextSize(12.5f * d);
            p.setColor(Ui.TXT_FAINT);
            c.drawText(Ui.fit(p, L.t("启动后这里会显示访问地址与二维码，同一 WiFi 下的设备可直接访问"), tw), lx, base + 74 * d * vk, p);
        }

        // 最近日志一行
        List<String> lg = WebShare.logs();
        if (!lg.isEmpty() && (on || (err != null && !err.isEmpty()))) {
            p.setTypeface(Ui.F);
            p.setTextSize(12 * d);
            p.setColor(Ui.TXT_FAINT);
            c.drawText(Ui.fit(p, L.t("最近：") + lg.get(0), tw), lx, base + 112 * d * vk, p);
        }

        // v1.25：浏览器上传时在上屏也显示进度条（下屏面板可暂停 / 继续 / 取消）
        WebServer.Hud hud = on ? WebShare.hud() : null;
        if (hud != null && ("run".equals(hud.state) || "paused".equals(hud.state) || hud.doneAge >= 0)) {
            boolean active = "run".equals(hud.state) || "paused".equals(hud.state);
            boolean paused = active && "paused".equals(hud.state);
            String nm = active ? hud.name : hud.doneName;
            long have = active ? hud.have : hud.doneSize;
            long size = active ? hud.size : hud.doneSize;
            float pct = active ? hud.pct : 100f;
            float py = base + 146 * d * vk;
            // 标题行：状态 + 文件名 + 百分比
            p.setTypeface(Ui.F);
            p.setTextSize(12.5f * d);
            p.setColor(paused ? Ui.MARK : (active ? Ui.ACCENT : Ui.OK));
            String pctS = (pct >= 100f) ? "100%" : (Math.round(pct * 10f) / 10f + "%");
            String head = (active ? (paused ? L.t("已暂停：") : L.t("上传中：")) : L.t("传输完成：")) + (nm == null ? "" : nm) + "  " + pctS;
            c.drawText(Ui.fit(p, head, tw), lx, py, p);
            // 进度条
            float bx0 = lx, bx1 = lx + tw;
            float bTop = py + 10 * d * vk, bH = Math.max(5 * d, 11 * d * vk);
            p.setStyle(Paint.Style.FILL);
            p.setColor(SOFT);
            c.drawRect(bx0, bTop, bx1, bTop + bH, p);
            float ratio = Math.max(0f, Math.min(1f, pct / 100f));
            if (ratio > 0f) {
                p.setColor(paused ? Ui.MARK : (active ? Ui.ACCENT : Ui.OK));
                c.drawRect(bx0, bTop, bx0 + (bx1 - bx0) * ratio, bTop + bH, p);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2.5f * d);
            p.setColor(Ui.INK);
            c.drawRect(bx0, bTop, bx1, bTop + bH, p);
            p.setStyle(Paint.Style.FILL);
            // 元信息行：已传 / 总大小 · 速度 · 剩余时间
            StringBuilder mb = new StringBuilder();
            mb.append(L.t("已传 ")).append(shareBytes(have)).append(" / ").append(shareBytes(size));
            if (active && !paused) {
                if (hud.speed > 0) mb.append("  ·  ").append(shareBytes((long) hud.speed)).append("/s");
                if (hud.eta >= 0) mb.append(L.t("  ·  剩 ")).append(shareEta(hud.eta));
            } else if (paused) {
                mb.append(L.t("  ·  下屏可选「继续传输」或「取消传输并删除」"));
            }
            p.setTypeface(Ui.F);
            p.setTextSize(11.5f * d);
            p.setColor(Ui.TXT_SUB);
            c.drawText(Ui.fit(p, mb.toString(), tw), lx, bTop + bH + 19 * d * vk, p);
        }

        // 右侧二维码
        RectF qrR = new RectF(qx, qy, qx + qrSize, qy + qrSize);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        c.drawRect(qrR, p);
        Bitmap bmp = null;
        if (on && url != null) {
            if (url.equals(shareQrFor) && shareQr != null) {
                bmp = shareQr;
            } else {
                try {
                    byte[] png = WebQr.png(url, 8, 2);
                    Bitmap b = BitmapFactory.decodeByteArray(png, 0, png.length);
                    if (b != null) {
                        shareQr = b;
                        shareQrFor = url;
                        bmp = b;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        if (bmp != null) {
            RectF inner = new RectF(qx + 8 * d, qy + 8 * d, qx + qrSize - 8 * d, qy + qrSize - 8 * d);
            p.setFilterBitmap(false);
            c.drawBitmap(bmp, null, inner, p);
        } else {
            p.setColor(SOFT);
            c.drawRect(qx + 8 * d, qy + 8 * d, qx + qrSize - 8 * d, qy + qrSize - 8 * d, p);
            p.setTypeface(Ui.F);
            p.setTextSize(15 * d);
            p.setColor(Ui.TXT_FAINT);
            p.setTextAlign(Paint.Align.CENTER);
            String tip = on ? L.t("未连接 WiFi") : ((err != null && !err.isEmpty()) ? L.t("启动失败") : L.t("未启动"));
            c.drawText(tip, qx + qrSize / 2f, qy + qrSize / 2f, p);
            p.setTextAlign(Paint.Align.LEFT);
        }
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3f * d);
        p.setColor(Ui.INK);
        Ui.rr(c, qrR, 8 * d, 8 * d, p);
        p.setStyle(Paint.Style.FILL);

        p.setTypeface(Ui.F);
        p.setTextSize(12 * d);
        p.setColor(Ui.TXT_FAINT);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(L.t("扫码打开后输入 PIN"), qx + qrSize / 2f, qrR.bottom + 24 * d, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    private static String shareBytes(long b) {
        if (b < 0) b = 0;
        if (b < 1024) return b + " B";
        double v = b / 1024.0;
        if (v < 1024) return shareNum(v) + " KB";
        v /= 1024.0;
        if (v < 1024) return shareNum(v) + " MB";
        v /= 1024.0;
        return shareNum(v) + " GB";
    }

    private static String shareNum(double v) {
        if (v >= 100) return String.valueOf(Math.round(v));
        return String.valueOf(Math.round(v * 10.0) / 10.0);
    }

    private static String shareEta(double s) {
        int sec = (int) Math.max(1, Math.round(s));
        if (sec < 60) return sec + L.t(" 秒");
        int m = sec / 60, ss = sec % 60;
        if (m < 60) return ss > 0 ? (m + L.t(" 分 ") + ss + L.t(" 秒")) : (m + L.t(" 分"));
        return (m / 60) + L.t(" 小时 ") + (m % 60) + L.t(" 分");
    }

    private void drawMessage(Canvas c, int w, int h, float d) {
        float cw = Math.min(w - 70 * d, 620 * d), chh = 172 * d;
        float cx = w / 2f, cy = (barH + h) / 2f;
        RectF card = new RectF(cx - cw / 2, cy - chh / 2, cx + cw / 2, cy + chh / 2);
        p.setColor(0xFFFFFFFF);
        Ui.rr(c, card, 18 * d, 18 * d, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.2f * d);
        p.setColor(LINE);
        Ui.rr(c, card, 18 * d, 18 * d, p);
        p.setStyle(Paint.Style.FILL);
        // 左侧色条
        p.setColor(msgColor);
        Ui.rr(c, new RectF(card.left, card.top + 22 * d, card.left + 5 * d, card.bottom - 22 * d), 2.5f * d, 2.5f * d, p);

        float icx = card.left + 58 * d, icy = card.centerY();
        boolean danger = msgColor == Ui.BTN_DANGER;
        p.setColor(danger ? Ui.SOFT_RED : (msgColor == Ui.MARK ? SOFT_ORANGE : SOFT_BLUE));
        c.drawCircle(icx, icy, 27 * d, p);
        p.setColor(msgColor);
        p.setTypeface(Ui.FB);
        p.setTextSize(26 * d);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText("!", icx, icy + 9 * d, p);
        p.setTextAlign(Paint.Align.LEFT);

        float tx = card.left + 102 * d, tw = card.width() - 102 * d - 22 * d;
        p.setTextSize(21 * d);
        p.setColor(Ui.TXT);
        c.drawText(Ui.fit(p, msgTitle, tw), tx, cy - 24 * d, p);
        p.setTypeface(Ui.F);
        p.setTextSize(14 * d);
        p.setColor(Ui.TXT_SUB);
        c.drawText(Ui.fit(p, msgDetail, tw), tx, cy + 6 * d, p);
        p.setTypeface(Ui.FB);
        p.setTextSize(12 * d);
        p.setColor(msgColor);
        c.drawText(Ui.fit(p, msgHint, tw), tx, cy + 36 * d, p);
        p.setTypeface(Ui.F);
    }

    private void handleTap(float x, float y) {
        Pv v = pv;
        if (v == null || v.loading || mode != MODE_PREVIEW) return;
        if (v.kind == K_IMG) {
            if (imgRectValid && imgRect.contains(x, y)) toggleImageFull();
            return;
        }
        if (v.kind == K_DIR) {
            if (dgRows > 0 && x >= dgX0 && x <= dgX1 && y >= dgY0 && y <= dgY1) {
                int col = (int) ((x - dgX0) / dgCellW);
                int row = (int) ((y - dgY0 + scrollY) / dgCellH);
                int idx = row * 4 + col;
                if (col >= 0 && col < 4 && row >= 0 && row < dgRows && idx >= 0 && idx < v.files.size()) {
                    File f = v.files.get(idx);
                    if (f != null && f.isDirectory() && tapListener != null) tapListener.onOpenDir(f);
                }
            }
            return;
        }
        if (v.kind == K_TXT && v.textMore && textMoreValid && textMoreRect.contains(x, y)) {
            loadMoreText();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                if (scroller != null) scroller.forceFinished(true);
                removeCallbacks(flingTick);
                downX = e.getX();
                downY = e.getY();
                lastX = downX;
                lastMoveY = downY;
                downAt = System.currentTimeMillis();
                movedBeyondSlop = false;
                activePointer = e.getPointerId(0);
                dragging = false;
                // v1.47：图片全屏——整屏用于拖动平移，轻点退出
                if (mode == MODE_PREVIEW && imgFull) {
                    dragCandidate = false;
                    return true;
                }
                // v1.42：预览正文可滚动时（文本 / 文件夹网格 / 压缩包条目），任意位置按住拖动即可滚动
                dragCandidate = maxScrollY > 0.5f
                        && downY >= scrollAreaTop - 8f * dens && downY <= scrollAreaBot + 8f * dens;
                if (dragCandidate) {
                    if (vt == null) vt = VelocityTracker.obtain();
                    vt.clear();
                    vt.addMovement(e);
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                int pi = e.findPointerIndex(activePointer);
                if (mode == MODE_PREVIEW && imgFull) {
                    if (pi < 0) return true;
                    float px = e.getX(pi), py = e.getY(pi);
                    if (Math.abs(px - downX) > touchSlop || Math.abs(py - downY) > touchSlop) movedBeyondSlop = true;
                    if (movedBeyondSlop) {
                        float dx = px - lastX, dy = py - lastMoveY;
                        panX = Math.max(-fullMaxPanX, Math.min(fullMaxPanX, panX + dx));
                        panY = Math.max(-fullMaxPanY, Math.min(fullMaxPanY, panY + dy));
                        invalidate();
                    }
                    lastX = px;
                    lastMoveY = py;
                    return true;
                }
                if (!dragCandidate || pi < 0) return true;
                float px = e.getX(pi), py = e.getY(pi);
                if (Math.abs(px - downX) > touchSlop || Math.abs(py - downY) > touchSlop) movedBeyondSlop = true;
                if (!dragging && Math.abs(py - downY) > touchSlop) {
                    dragging = true;
                    lastMoveY = py;
                }
                if (dragging) {
                    float dy = py - lastMoveY;
                    lastMoveY = py;
                    if (dy != 0f) {
                        float old = scrollY;
                        applyScroll(scrollY - dy);
                        if (scrollY != old) invalidate();
                    }
                }
                if (vt != null) vt.addMovement(e);
                return true;
            }
            case MotionEvent.ACTION_UP: {
                if (mode == MODE_PREVIEW && imgFull) {
                    activePointer = -1;
                    if (!movedBeyondSlop) exitImageFull();
                    return true;
                }
                if (dragging) {
                    dragging = false;
                    dragCandidate = false;
                    if (vt != null) {
                        vt.computeCurrentVelocity(1000);
                        float vy = vt.getYVelocity(activePointer);
                        vt.clear();
                        if (Math.abs(vy) > 120f && maxScrollY > 0.5f) {
                            scroller.fling(0, Math.round(scrollY), 0, -Math.round(vy),
                                    0, 0, 0, Math.max(0, Math.round(maxScrollY)));
                            postOnAnimation(flingTick);
                        }
                    }
                    activePointer = -1;
                    return true;
                }
                boolean tap = !movedBeyondSlop && activePointer >= 0;
                dragCandidate = false;
                activePointer = -1;
                if (vt != null) vt.clear();
                if (tap) handleTap(e.getX(), e.getY());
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
