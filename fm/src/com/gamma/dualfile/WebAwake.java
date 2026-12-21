package com.gamma.dualfile;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;

import java.util.Timer;
import java.util.TimerTask;

/**
 * 网页上那个「☕ 防休眠」在这台手机上真正落地：CPU 不睡、WiFi 不掉。
 *
 * 明文 http 地址不是安全上下文，浏览器不给页面 Wake Lock，所以主线页面在
 * http 下点开关只能显示「受限」—— 但真正怕睡的是主机：手机一睡，服务就断、
 * 上传就停。这里用 PARTIAL_WAKE_LOCK 顶住 CPU（屏幕照常关），再挂一个
 * WifiLock 防止省电把 Wi-Fi 掐了。
 *
 * 页面每 60 秒续一次（心跳），超过 {@link #IDLE} 没有任何动静就自动放掉，
 * 免得用户忘了关一直耗电；WakeLock 自身也带 {@link #HOLD} 超时兜底，
 * 进程被系统杀掉时最多撑这么久。
 */
final class WebAwake {

    private static final String TAG = "DualFileWeb";
    /** 页面上的自动关是 10 分钟，这里多留 2 分钟等它把「关」发过来。 */
    private static final long IDLE = 12 * 60 * 1000L;
    /** WakeLock 自带超时（心跳会续）。 */
    private static final long HOLD = 30 * 60 * 1000L;

    private static PowerManager.WakeLock cpu;
    private static WifiManager.WifiLock wifi;
    private static long last;
    private static boolean on;
    private static Timer watchdog;

    private WebAwake() {
    }

    static synchronized boolean enabled() {
        return on;
    }

    /**
     * 开 / 关 / 续期。want=true 时返回是否真的拿到了锁；没有系统服务就返回 false。
     */
    static synchronized boolean set(Context ctx, boolean want) {
        if (!want) {
            release();
            return false;
        }
        if (ctx == null) {
            return false;
        }
        last = System.currentTimeMillis();
        if (cpu == null) {
            try {
                PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                if (pm == null) {
                    return false;
                }
                cpu = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DualFileWeb:cpu");
                cpu.setReferenceCounted(false);
            } catch (Throwable t) {
                cpu = null;
                return false;
            }
        }
        try {
            cpu.acquire(HOLD);
            on = true;
        } catch (Throwable t) {
            on = false;
            return false;
        }
        if (wifi == null) {
            try {
                WifiManager wm = (WifiManager) ctx.getApplicationContext()
                        .getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    int mode = Build.VERSION.SDK_INT >= 29
                            ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                            : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                    wifi = wm.createWifiLock(mode, "DualFileWeb:wifi");
                    wifi.setReferenceCounted(false);
                }
            } catch (Throwable t) {
                wifi = null;
            }
        }
        if (wifi != null) {
            try {
                if (!wifi.isHeld()) {
                    wifi.acquire();
                }
            } catch (Throwable ignored) {
            }
        }
        startWatchdog();
        Log.i(TAG, "awake on (wifi=" + (wifi != null && wifi.isHeld()) + ")");
        return true;
    }

    /** 放掉所有锁（关开关、服务停止、空闲超时都走这里）。 */
    static synchronized void release() {
        boolean was = on;
        on = false;
        if (watchdog != null) {
            watchdog.cancel();
            watchdog = null;
        }
        if (wifi != null) {
            try {
                if (wifi.isHeld()) {
                    wifi.release();
                }
            } catch (Throwable ignored) {
            }
            wifi = null;
        }
        if (cpu != null) {
            try {
                if (cpu.isHeld()) {
                    cpu.release();
                }
            } catch (Throwable ignored) {
            }
            cpu = null;
        }
        if (was) {
            Log.i(TAG, "awake off");
        }
    }

    private static void startWatchdog() {
        if (watchdog != null) {
            return;
        }
        watchdog = new Timer("dualweb-awake", true);
        watchdog.scheduleAtFixedRate(new TimerTask() {
            @Override
            public void run() {
                synchronized (WebAwake.class) {
                    if (on && System.currentTimeMillis() - last > IDLE) {
                        Log.i(TAG, "awake idle for 12 min, releasing");
                        release();
                    }
                }
            }
        }, 30000L, 30000L);
    }
}
