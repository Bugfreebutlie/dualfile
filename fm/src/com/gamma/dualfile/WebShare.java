package com.gamma.dualfile;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;

/**
 * v1.24 局域网网页共享（移植自群友开源项目 acggxx/BananaFileManager-android-host，MIT）：
 * 把本机变成 HTTP 文件服务器，同一 WiFi 下的电脑 / 平板 / 另一台手机用浏览器
 * 浏览、上传、下载本机文件（内部存储 + TF卡）。
 *
 * 只做进程内服务管理：跟随应用存活，退出应用即停，不需要前台服务与通知权限。
 * 服务端实现见 WebServer / WebPage / WebQr，网页模板在 assets/page-zh.html、page-en.html（原样冻结）。
 */
final class WebShare {

    private static final String TAG = "DualFile";
    static final int PORT = 8080;
    private static final int LOG_MAX = 40;

    private static volatile WebServer server;
    private static volatile String error;
    private static volatile Context app;
    private static final List<String> logs =
            Collections.synchronizedList(new LinkedList<String>());

    private WebShare() {
    }

    static boolean running() {
        WebServer s = server;
        return s != null && s.running();
    }

    static String error() {
        return error;
    }

    /** v1.48：访问 PIN（4 位，每次启动随机生成）；未启动时返回空串。 */
    static String pin() {
        WebServer s = server;
        return s == null || !s.running() ? "" : s.pin();
    }

    /** 当前浏览器上传进度快照；服务没起时返回 null。 */
    static WebServer.Hud hud() {
        WebServer s = server;
        if (s == null || !s.running()) return null;
        return s.hud();
    }

    /** 下屏 HUD 操作：pause / resume / cancel。返回结果码（queued/done/idle/...）。 */
    static String hudControl(String act) {
        WebServer s = server;
        if (s == null || !s.running()) return "idle";
        return s.hudControl(act);
    }

    /** 第一个可用访问地址（WiFi 优先）；未连局域网返回 null。 */
    static String url() {
        List<String> ips = WebNet.ipv4();
        if (ips.isEmpty()) return null;
        return "http://" + ips.get(0) + ":" + PORT + "/";
    }

    static List<String> urls() {
        List<String> out = new ArrayList<String>();
        for (String ip : WebNet.ipv4()) out.add("http://" + ip + ":" + PORT + "/");
        return out;
    }

    /** 最新日志在前。 */
    static List<String> logs() {
        synchronized (logs) {
            return new ArrayList<String>(logs);
        }
    }

    static synchronized boolean start(Context ctx) {
        if (running()) return true;
        error = null;
        try {
            if (ctx == null) throw new IOException("no context");
            app = ctx.getApplicationContext();
            loadPages(app);
            WebPage.setLang(L.isEn() ? "en" : "zh");
            List<WebRoot> roots = WebRoots.list(app);
            if (roots.isEmpty()) {
                WebRoot fb = WebRoots.fallback(app);
                if (fb != null) roots.add(fb);
            }
            if (roots.isEmpty()) {
                error = L.t("没有可共享的存储目录");
                note(L.t("启动失败：") + error);
                return false;
            }
            final String pin = String.format(java.util.Locale.ROOT, "%04d",
                    new java.util.Random().nextInt(10000));
            final WebServer s = new WebServer(roots, PORT, new WebServer.Log() {
                public void line(String msg) {
                    note(msg);
                }
            });
            s.setPin(pin);
            s.addrs(new WebServer.AddrSource() {
                public List<String> get() {
                    return WebNet.ipv4();
                }
            });
            s.awake(new WebServer.AwakeHost() {
                public boolean set(boolean on) {
                    Context c = app;
                    return c != null && WebAwake.set(c, on);
                }

                public boolean enabled() {
                    return WebAwake.enabled();
                }
            });
            s.start();
            server = s;
            note(L.t("服务已启动，端口 ") + PORT);
            Log.i(TAG, "webshare started on port " + PORT);
            return true;
        } catch (Throwable t) {
            error = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            server = null;
            note(L.t("启动失败：") + error);
            Log.e(TAG, "webshare start failed", t);
            return false;
        }
    }

    static synchronized void stop() {
        WebServer s = server;
        server = null;
        if (s != null) {
            try {
                s.stop();
            } catch (Throwable ignored) {
            }
            note(L.t("服务已停止"));
            Log.i(TAG, "webshare stopped");
        }
        try {
            WebAwake.release();
        } catch (Throwable ignored) {
        }
    }

    /** 两套页面模板都在 APK 里；启动前装载一次。 */
    private static void loadPages(Context ctx) throws IOException {
        if (WebPage.ready()) return;
        WebPage.setTemplates(readAsset(ctx, "page-zh.html"), readAsset(ctx, "page-en.html"));
    }

    private static String readAsset(Context ctx, String name) throws IOException {
        InputStream in = ctx.getAssets().open(name);
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream(72 * 1024);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                b.write(buf, 0, n);
            }
            return new String(b.toByteArray(), "UTF-8");
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    static void note(String s) {
        if (s == null) return;
        // 浏览器 / 下载器中途断开连接属正常噪音，不往界面日志里塞
        if (s.indexOf("请求出错") >= 0 || s.indexOf("request failed") >= 0 || s.indexOf("Broken pipe") >= 0) return;
        synchronized (logs) {
            logs.add(0, s);
            while (logs.size() > LOG_MAX) logs.remove(logs.size() - 1);
        }
    }
}
