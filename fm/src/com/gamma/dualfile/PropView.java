package com.gamma.dualfile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

import java.io.File;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * 文件属性覆盖层（下屏，v1.48）：
 * 名称 / 类型 / 大小 / 修改时间 / 权限 / 完整路径 + MD5 / SHA-1 校验值。
 * 校验值在后台线程流式计算（带进度百分比，大文件不卡界面，关闭即取消）；
 * B / 点击面板外关闭，关闭后由上屏恢复预览。
 */
final class PropView extends View {

    interface Listener {
        void onClose();
    }

    private static final String[] LABELS = {L.t("名称"), L.t("类型"), L.t("大小"), L.t("修改时间"), L.t("权限"), L.t("位置"), "MD5", "SHA-1"};

    private final Pix px = new Pix();
    private Listener listener;
    private File file;
    private String[] values = new String[LABELS.length];
    private volatile boolean cancelled;
    private volatile String md5Text = "";
    private volatile String sha1Text = "";
    private volatile int hashPct = -1;
    private int gen;

    private float gTopH, gFootH, gPadV, gGap, gRowH, gBW, gBH, gX0, gY0, gKeyW;

    PropView(Context c) {
        super(c);
        setFocusable(true);
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setup(File f) {
        gen++;
        cancelled = true;
        file = f;
        md5Text = "";
        sha1Text = "";
        hashPct = -1;
        values = new String[LABELS.length];
        if (f != null && f.exists()) {
            values[0] = f.getName();
            values[1] = typeOf(f);
            values[2] = f.isDirectory()
                    ? L.t("—（文件夹）")
                    : (FileOps.sizeText(f.length()) + "（" + f.length() + L.t(" 字节）"));
            values[3] = FileOps.timeText(f.lastModified());
            values[4] = perms(f) + (f.canRead() ? L.t(" 可读") : L.t(" 不可读")) + (f.canWrite() ? L.t(" · 可写") : L.t(" · 只读"));
            values[5] = f.getAbsolutePath();
        }
        if (f != null && f.isFile()) {
            md5Text = L.t("计算中…");
            sha1Text = L.t("计算中…");
            cancelled = false;
            startHash(f, gen);
        } else {
            md5Text = L.t("—（文件夹不计算）");
            sha1Text = "—";
        }
        invalidate();
    }

    private void startHash(final File f, final int myGen) {
        final long total = Math.max(1, f.length());
        Thread t = new Thread(new Runnable() {
            public void run() {
                FileInputStream in = null;
                try {
                    MessageDigest m5 = MessageDigest.getInstance("MD5");
                    MessageDigest s1 = MessageDigest.getInstance("SHA-1");
                    in = new FileInputStream(f);
                    byte[] buf = new byte[262144];
                    long done = 0;
                    while (!cancelled && myGen == gen) {
                        int n = in.read(buf);
                        if (n <= 0) break;
                        m5.update(buf, 0, n);
                        s1.update(buf, 0, n);
                        done += n;
                        int pct = (int) Math.min(100, done * 100 / total);
                        if (pct / 5 != hashPct / 5) {
                            hashPct = pct;
                            postInvalidate();
                        }
                    }
                    if (!cancelled && myGen == gen) {
                        md5Text = hex(m5.digest());
                        sha1Text = hex(s1.digest());
                        hashPct = 100;
                    }
                } catch (Throwable ex) {
                    if (myGen == gen) {
                        md5Text = L.t("计算失败");
                        sha1Text = L.t("计算失败");
                    }
                } finally {
                    if (in != null) try { in.close(); } catch (Throwable ignored) {}
                }
                postInvalidate();
            }
        }, "fm-hash");
        t.setDaemon(true);
        t.start();
    }

    private static String hex(byte[] d) {
        char[] map = "0123456789abcdef".toCharArray();
        char[] out = new char[d.length * 2];
        for (int i = 0; i < d.length; i++) {
            int v = d[i] & 0xFF;
            out[i * 2] = map[v >> 4];
            out[i * 2 + 1] = map[v & 15];
        }
        return new String(out);
    }

    private static String typeOf(File f) {
        if (f.isDirectory()) return L.t("文件夹");
        String n = f.getName();
        int i = n.lastIndexOf('.');
        if (i <= 0 || i == n.length() - 1) return L.t("文件");
        return L.t("文件 · ") + n.substring(i + 1).toUpperCase(Locale.ROOT);
    }

    private static String perms(File f) {
        return (f.canRead() ? "r" : "-") + (f.canWrite() ? "w" : "-") + (f.canExecute() ? "x" : "-");
    }

    void close() {
        if (listener != null) listener.onClose();
    }

    private void layoutBox(int w, int h) {
        px.d = Ui.densPx(w, h);
        float d = px.d;
        gTopH = 44 * d;
        gFootH = 28 * d;
        gPadV = 8 * d;
        gGap = 4 * d;
        gRowH = (h - 12 * d - gTopH - gFootH - 2 * gPadV - (LABELS.length - 1) * gGap) / LABELS.length;
        if (gRowH > 48 * d) gRowH = 48 * d;
        if (gRowH < 26 * d) gRowH = 26 * d;
        gBH = gTopH + gPadV + LABELS.length * gRowH + (LABELS.length - 1) * gGap + gPadV + gFootH;
        gBW = Math.round(w * 0.86f);
        gX0 = (w - gBW) / 2f;
        gY0 = Math.max(4 * d, (h - gBH) / 2f);
        gKeyW = 84 * d;
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        layoutBox(w, h);
        float d = px.d;
        c.drawColor(0x99000000);
        px.panel(c, gX0, gY0, gBW, gBH);
        px.header(c, gX0, gY0, gBW, gTopH, 0xFFFFFFFF, Ui.ACCENT, "i",
                file == null ? L.t("文件属性") : L.t("属性 · ") + file.getName());

        float cx0 = gX0 + 14 * d, cx1 = gX0 + gBW - 14 * d;
        float ty = gY0 + gTopH + gPadV;
        boolean hashing = md5Text != null && md5Text.startsWith(L.t("计算中"));
        for (int i = 0; i < LABELS.length; i++) {
            px.fillBox(c, cx0, ty, cx1, ty + gRowH, 0xFFFFFFFF, Ui.INK, 2.5f);
            float cy = ty + gRowH * 0.5f;
            px.p.setTypeface(Ui.FB);
            px.p.setTextSize(12.5f * d);
            px.text(c, LABELS[i], cx0 + 14 * d, cy, 12.5f * d,
                    (i == 6 || i == 7) ? Ui.ACCENT : Ui.TXT_SUB, Paint.Align.LEFT, true);
            String v;
            if (i == 6) {
                v = hashing && hashPct >= 0 ? (L.t("计算中 ") + hashPct + "%…") : md5Text;
            } else if (i == 7) {
                v = hashing && hashPct >= 0 ? (L.t("计算中 ") + hashPct + "%…") : sha1Text;
            } else {
                v = values[i] == null ? "" : values[i];
            }
            float vx = cx0 + gKeyW;
            float maxW = Math.max(60 * d, cx1 - 14 * d - vx);
            px.autoText(c, v, vx, cy, maxW, 13f * d, 9f * d,
                    (i == 6 || i == 7) ? Ui.TXT : Ui.TXT, Paint.Align.LEFT);
            ty += gRowH + gGap;
        }
        px.footer(c, gX0, gY0, gBW, gBH, gFootH,
                L.t("B / 点击面板外：关闭"), L.t("校验值只读计算，不改动文件"));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_UP) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return true;
            layoutBox(w, h);
            float x = e.getX(), y = e.getY();
            if (x < gX0 || x > gX0 + gBW || y < gY0 || y > gY0 + gBH) close();
            return true;
        }
        return true;
    }
}
