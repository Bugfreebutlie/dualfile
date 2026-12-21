package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.DisplayMetrics;

import java.util.Locale;

/**
 * 全局外观：白底黑字浅色主题（用户明确要求，不要暗色调）。
 * 另附几个跨视图复用的小工具：文字截断、扩展名、按类型取色。
 */
final class Ui {

    /* ---- 配色（v1.14 像素扁平 · 复古暖纸浅色） ---- */
    static final int BG = 0xFFFBF5E6;          // 页面底色：暖纸白
    static final int BAR = 0xFFFFFFFF;         // 顶栏 / 底栏：白
    static final int CARD = 0xFFFFFFFF;        // 卡片：白
    static final int CARD_DIM = 0xFFF8F1E1;    // 隔行浅色 / 浅面板
    static final int CARD_SEL = 0xFFD7E4FF;    // 选中：浅蓝
    static final int BTN = 0xFFEFE7D3;         // 普通按钮：浅牛皮
    static final int BTN_SOFT = 0xFFF3ECDB;    // 更淡的按钮
    static final int BTN_PRIMARY = 0xFF3B6FE0; // 主按钮：蓝
    static final int BTN_DANGER = 0xFFE5484D;  // 危险按钮：红
    static final int SOFT_RED = 0xFFFFD9D2;    // 危险按钮底：浅红
    static final int TXT = 0xFF1B1B2F;         // 主文字：墨黑
    static final int TXT_SUB = 0xFF5B5A70;     // 次要文字：深灰紫
    static final int TXT_FAINT = 0xFF8E8BA0;   // 提示文字：灰紫
    static final int ACCENT = 0xFF3B6FE0;      // 强调：蓝
    static final int MARK = 0xFFF08C00;        // 标记 / 搬运：橙
    static final int DIVIDER = 0xFFCDBF9F;     // 分隔线：浅棕
    static final int ON_ACCENT = 0xFFFFFFFF;   // 强调底上的文字
    static final int OK = 0xFF2FBF71;          // 成功：绿
    static final int OK_BG = 0xFFE3F7EC;       // 成功底：浅绿
    static final int INK = 0xFF1B1B2F;         // 墨线（像素描边）
    static final int SHADOW = 0xFFC4B79A;      // 实心硬投影
    static final int FOCUS = 0xFFFFD43B;       // 选中框亮黄（v1.34 统一焦点配色）

    /* ---- 像素字体（assets/pix.ttf = Fusion Pixel 12px，OFL） ---- */
    static Typeface F = Typeface.DEFAULT;
    static Typeface FB = Typeface.DEFAULT_BOLD;
    static Typeface FM = Typeface.MONOSPACE;
    private static boolean fontTried;

    private Ui() {
    }

    /** 应用启动时调用一次：载入像素字体。 */
    static void init(Context ctx) {
        if (fontTried || ctx == null) return;
        fontTried = true;
        try {
            Typeface t = Typeface.createFromAsset(ctx.getApplicationContext().getAssets(), "pix.ttf");
            F = t;
            FB = t;
            // 编辑区（FM）保持系统等宽字体：光标 / 软换行按等宽格子计算，不换像素比例字体
        } catch (Throwable ignored) {
        }
    }

    static final float PX_LINE = 3.5f;   // 墨线粗（真机 px）
    static final float PX_SHADOW = 5f;   // 硬投影偏移（真机 px）

    /**
     * 分辨率自适应缩放系数（v1.19，彻底重写）。
     *
     * 唯一可靠基准 = View 自身拿到的真实像素宽高（所有 View 都 MATCH_PARENT 铺满所在屏）。
     * 完全不读系统 density，也不靠"长边>=1500"这类分辨率阈值猜——不同双屏机器的分辨率、
     * density 都可能不同，靠系统参数必然出错（v1.17 就是踩了这个坑）。
     *
     * 设计基准（当初调好版的尺寸就是按这套画的）：
     *   上屏 16:9：基准宽 1920 → 系数 2.30625
     *   下屏 4:3 ：基准宽 1280 → 系数 1.78
     * 由 View 宽高比自动判断是哪块屏（16:9≈1.78 / 4:3≈1.33），再按"真实宽/基准宽"等比缩放：
     *   任意分辨率、任意 density → 界面元素相对屏幕的比例恒定 → 绝不重叠/溢出。
     *
     * @param w View 实际像素宽  @param h View 实际像素高
     */
    static float densPx(int w, int h) {
        if (w <= 0 || h <= 0) return 1.78f;
        float aspect = (float) w / h;
        // 16:9 上屏（含接近的宽屏）用 1920 基准；其余（4:3 下屏等）用 1280 基准
        if (aspect >= 1.6f) return 2.30625f * w / 1920f;
        return 1.78f * w / 1280f;
    }

    /** 旧接口保留：构造期还没有真实宽高时的兜底，用窗口实际像素（不是 density）。 */
    static float dens(Context c) {
        try {
            android.view.WindowManager wm = (android.view.WindowManager)
                    c.getSystemService(Context.WINDOW_SERVICE);
            android.graphics.Point pt = new android.graphics.Point();
            wm.getDefaultDisplay().getRealSize(pt);
            return densPx(Math.max(pt.x, pt.y), Math.min(pt.x, pt.y));
        } catch (Throwable ignored) {
            return 1.78f;
        }
    }

    /** 像素扁平方框：直角填充 + 墨线描边 + 大块向右下硬投影（全局替换原 drawRoundRect）。 */
    static void rr(android.graphics.Canvas c, android.graphics.RectF r, float rx, float ry, Paint p) {
        if (c == null || r == null) return;
        rr(c, r.left, r.top, r.right, r.bottom, p);
    }

    static void rr(android.graphics.Canvas c, float l, float t, float r, float b,
                   float rx, float ry, Paint p) {
        rr(c, l, t, r, b, p);
    }

    private static void frame(android.graphics.Canvas c, float l, float t, float r, float b,
                              int col, float w, Paint p) {
        int oc = p.getColor();
        Paint.Style os = p.getStyle();
        p.setStyle(Paint.Style.FILL);
        p.setColor(col);
        c.drawRect(l, t, r, t + w, p);
        c.drawRect(l, b - w, r, b, p);
        c.drawRect(l, t, l + w, b, p);
        c.drawRect(r - w, t, r, b, p);
        p.setColor(oc);
        p.setStyle(os);
    }

    static void rr(android.graphics.Canvas c, float l, float t, float r, float b, Paint p) {
        if (c == null || r <= l || b <= t) return;
        int col = p.getColor();
        if ((col >>> 24) != 0xFF) {           // 半透明填充：原样直角
            p.setStyle(Paint.Style.FILL);
            c.drawRect(l, t, r, b, p);
            return;
        }
        float h = b - t;
        if (p.getStyle() == Paint.Style.STROKE) {
            int lum = ((col >> 16) & 0xFF) + ((col >> 8) & 0xFF) + (col & 0xFF);
            int sc = lum >= 600 ? INK : col;  // 浅灰描边统一换成墨线
            float w = Math.max(p.getStrokeWidth(), PX_LINE);
            frame(c, l + w / 2f, t + w / 2f, r - w / 2f, b - w / 2f, sc, w, p);
            return;
        }
        if (h < 22f) {                        // 细条（进度条 / 下划线）：只画实心直角
            c.drawRect(l, t, r, b, p);
            return;
        }
        if (h >= 54f && col != SHADOW && col != INK && col != DIVIDER) {
            p.setColor(SHADOW);               // 大块：先画右下硬投影
            c.drawRect(l + PX_SHADOW, t + PX_SHADOW, r + PX_SHADOW, b + PX_SHADOW, p);
            p.setColor(col);
        }
        c.drawRect(l, t, r, b, p);
        frame(c, l, t, r, b, INK, PX_LINE, p);
    }

    /** 按可用宽度截断文字，超出加省略号。 */
    static String fit(Paint p, String s, float maxW) {
        if (s == null) return "";
        if (maxW <= 0) return "";
        if (p.measureText(s) <= maxW) return s;
        int lo = 0, hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (p.measureText(s.substring(0, mid) + "…") <= maxW) lo = mid; else hi = mid - 1;
        }
        return s.substring(0, lo) + "…";
    }

    /** 小写扩展名（不带点）；没有则空串。 */
    static String ext(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot >= name.length() - 1) return "";
        String e = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return e.length() > 6 ? e.substring(0, 6) : e;
    }

    /** 扩展名 → 分类标签色。 */
    static int extColor(String ext) {
        if (ext == null) return 0xFF5A6572;
        switch (ext) {
            case "jpg": case "jpeg": case "png": case "webp": case "gif": case "bmp":
                return 0xFF00796B;
            case "mp4": case "mkv": case "avi": case "mov": case "3gp": case "webm": case "ts": case "m4v":
                return 0xFF6A1B9A;
            case "apk": return 0xFF2E7D32;
            case "zip": case "rar": case "7z": case "tar": case "gz": case "bz2":
                return 0xFFEF6C00;
            case "txt": case "log": case "md": case "json": case "xml": case "csv":
            case "ini": case "conf": case "cfg": case "prop": case "yml": case "yaml":
                return 0xFF37474F;
            case "mp3": case "flac": case "wav": case "ogg": case "m4a": case "aac":
                return 0xFFAD1457;
            default: return 0xFF5A6572;
        }
    }

    static boolean isImage(String ext) {
        switch (ext) {
            case "jpg": case "jpeg": case "png": case "webp": case "gif": case "bmp":
                return true;
            default: return false;
        }
    }

    static boolean isVideo(String ext) {
        switch (ext) {
            case "mp4": case "mkv": case "avi": case "mov": case "3gp": case "webm": case "ts": case "m4v":
                return true;
            default: return false;
        }
    }

    static boolean isAudio(String ext) {
        switch (ext) {
            case "mp3": case "flac": case "wav": case "ogg": case "m4a": case "aac": case "amr": case "mid":
            case "opus": case "wma":
                return true;
            default: return false;
        }
    }

    /** 文本类扩展名（内容检测还会兜底判断）。 */
    static boolean isText(String ext) {
        switch (ext) {
            case "txt": case "log": case "md": case "json": case "xml": case "csv": case "ini":
            case "conf": case "cfg": case "prop": case "yml": case "yaml": case "sh": case "js":
            case "css": case "html": case "htm": case "java": case "smali": case "rc": case "lst":
                return true;
            default: return false;
        }
    }

    /** 可进入编辑的文本文件判定：不可编辑时返回给用户看的原因，可编辑返回 null。 */
    static String editBlockReason(java.io.File f) {
        if (f == null) return L.t("没有选中文件");
        if (f.isDirectory()) return L.t("文件夹不能编辑");
        long len = f.length();
        if (len > TextEditor.MAX_BYTES) {
            return L.t("文件过大（") + FileOps.sizeText(len) + L.t(" > 512KB），仅支持预览");
        }
        String ext = ext(f.getName());
        if (isText(ext)) return null;
        if (len > 0 && len <= 256 * 1024 && sniffText(f)) return null;
        return L.t("不是文本文件，无法编辑");
    }

    static boolean isEditableText(java.io.File f) {
        return editBlockReason(f) == null;
    }

    /* ---------- 外部打开（v1.12：视频/音频/图片等跳转其它应用） ---------- */

    /** 扩展名 → 外部打开用的 MIME；不认识的类型返回 null。 */
    static String openMime(String name) {
        String e = ext(name);
        switch (e) {
            case "mp4": case "m4v": return "video/mp4";
            case "mkv": return "video/x-matroska";
            case "avi": return "video/x-msvideo";
            case "mov": return "video/quicktime";
            case "3gp": return "video/3gpp";
            case "webm": return "video/webm";
            case "ts": return "video/mp2t";
            case "flv": return "video/x-flv";
            case "wmv": return "video/x-ms-wmv";
            case "mpg": case "mpeg": return "video/mpeg";
            case "rmvb": case "rm": return "video/vnd.rn-realvideo";
            case "mp3": return "audio/mpeg";
            case "flac": return "audio/flac";
            case "wav": return "audio/x-wav";
            case "ogg": return "audio/ogg";
            case "m4a": return "audio/mp4";
            case "aac": return "audio/aac";
            case "amr": return "audio/amr";
            case "opus": return "audio/opus";
            case "mid": return "audio/midi";
            case "wma": return "audio/x-ms-wma";
            case "jpg": case "jpeg": return "image/jpeg";
            case "png": return "image/png";
            case "webp": return "image/webp";
            case "gif": return "image/gif";
            case "bmp": return "image/bmp";
            case "pdf": return "application/pdf";
            case "apk": return "application/vnd.android.package-archive";
            case "zip": return "application/zip";
            default: return null;
        }
    }

    static boolean isPlayable(String name) {
        String m = openMime(name);
        return m != null && (m.startsWith("video/") || m.startsWith("audio/"));
    }

    static boolean canOpenExternal(java.io.File f) {
        return f != null && f.isFile() && openMime(f.getName()) != null;
    }

    /** 右侧面板整行按钮的文案；不能外部打开返回 null。 */
    static String openActionLabel(java.io.File f) {
        if (f == null || !f.isFile()) return null;
        String m = openMime(f.getName());
        if (m == null) return null;
        if (m.startsWith("video/")) return L.t("▶  播放视频（跳转播放器）");
        if (m.startsWith("audio/")) return L.t("▶  播放音频（跳转播放器）");
        if ("application/vnd.android.package-archive".equals(m)) return L.t("⬆  安装 APK");
        if ("application/zip".equals(m)) return L.t("▤  解压 ZIP…");
        return L.t("↗  用其它应用打开");
    }

    /** 读前 4KB 粗略判断是否文本（与上屏文本预览同一套规则）。 */
    private static boolean sniffText(java.io.File f) {
        java.io.FileInputStream in = null;
        try {
            in = new java.io.FileInputStream(f);
            byte[] buf = new byte[4096];
            int n = in.read(buf);
            if (n <= 0) return false;
            int bad = 0;
            for (int i = 0; i < n; i++) {
                int ch = buf[i] & 0xFF;
                if (ch == 0) return false;
                if (ch < 9 || (ch > 13 && ch < 32)) bad++;
            }
            return bad <= n / 20;
        } catch (Throwable t) {
            return false;
        } finally {
            if (in != null) try { in.close(); } catch (java.io.IOException ignored) {}
        }
    }

    /** 圆角矩形（Shapes 兼容 api 29+）。 */
    static void roundRect(android.graphics.Canvas c, android.graphics.RectF r, float rad, int color, android.graphics.Paint p) {
        p.setColor(color);
        p.setStyle(Paint.Style.FILL);
        rr(c, r, 0, 0, p);
    }

    static Drawable keep(Drawable d) { return d; }

    /**
     * 选中焦点框（v1.34，全应用统一配色）：不改元素底色，沿矩形内侧叠「墨线 → 亮黄带 → 墨线」，
     * 与下屏右栏焦点按钮同一套颜色（亮黄 #FFD43B + 墨黑）。
     */
    static void focusInside(android.graphics.Canvas c, Paint p, float l, float t, float r, float b, float d) {
        focusInside(c, p, l, t, r, b, d, FOCUS);
    }

    static void focusInside(android.graphics.Canvas c, Paint p, float l, float t, float r, float b, float d, int band) {
        // 小卡片/窄键自动收细，避免压到图标和文字（2 倍厚度 = 13.6u，小行 22d 时 u≈0.69d）
        float u = Math.min(d, Math.min(b - t, r - l) / 32f);
        float edge = Math.max(1.5f, 2.0f * u);
        float w = Math.max(2.5f, 3.2f * u);
        float line = Math.max(1.2f, 1.6f * u);
        p.setStyle(Paint.Style.FILL);
        p.setColor(INK);
        ringRect(c, p, l, t, r, b, edge);
        p.setColor(band);
        ringRect(c, p, l + edge, t + edge, r - edge, b - edge, w);
        p.setColor(INK);
        ringRect(c, p, l + edge + w, t + edge + w, r - edge - w, b - edge - w, line);
    }

    private static void ringRect(android.graphics.Canvas c, Paint p, float l, float t, float r, float b, float th) {
        if (r - l <= th * 2 || b - t <= th * 2) return;
        c.drawRect(l, t, r, t + th, p);
        c.drawRect(l, b - th, r, b, p);
        c.drawRect(l, t, l + th, b, p);
        c.drawRect(r - th, t, r, b, p);
    }
}
