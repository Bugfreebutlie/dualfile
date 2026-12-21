package com.gamma.dualfile;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.SystemClock;

/**
 * v1.44：系统电量读取（全屏下系统状态栏被隐藏，应用自己在界面里显示电量）。
 * 优先 BatteryManager（CAPACITY 0..100 / isCharging），取不到再用 ACTION_BATTERY_CHANGED 粘性广播兜底；
 * 结果缓存 1.2 秒，onDraw / 定时轮询里可放心调用；读不到时 pct 返回 -1（界面不占位）。
 */
final class Batt {
    private static int pct = -1;
    private static boolean charging;
    private static long at;

    private Batt() {
    }

    static synchronized void refresh(Context c) {
        long now = SystemClock.uptimeMillis();
        if (at != 0 && now - at < 1200) return;
        at = now;
        if (c == null) return;
        int p = -1;
        boolean ch = false;
        try {
            BatteryManager bm = (BatteryManager) c.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                int v = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if (v >= 0 && v <= 100) p = v;
                ch = bm.isCharging();
            }
        } catch (Throwable ignored) {
        }
        if (p < 0) {
            try {
                Intent i = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (i != null) {
                    int lv = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                    int sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                    int st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                    if (lv >= 0 && sc > 0) p = Math.max(0, Math.min(100, Math.round(lv * 100f / sc)));
                    ch = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
                }
            } catch (Throwable ignored) {
            }
        }
        if (p >= 0) {
            pct = p;
            charging = ch;
        }
    }

    static int pct(Context c) {
        refresh(c);
        return pct;
    }

    static boolean charging(Context c) {
        refresh(c);
        return charging;
    }
}
