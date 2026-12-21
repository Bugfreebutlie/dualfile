package com.gamma.dualfile;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * GammaOS Nano 在下屏画的 XMB／控制中心是一层由 SurfaceFlinger 直接合成的覆盖层，
 * 不属于本应用，WindowManager 里也看不到它；它只认 sys.gammaos.nano.show_overlay 这个开关。
 * 从桌面图标启动、或者下屏闲置一会儿再被摸亮时，nano 都会把这层重新抬起来压住我们的界面。
 *
 * 这里在应用处于前台时持续盯着这个开关（设备是 permissive，普通应用也能 setprop），
 * 一旦发现覆盖层立起来就关掉。界面短暂 onPause（切 Activity 时会连着触发好几次）
 * 不会立刻停手，要等 3 秒确实没人再前台才收工，避免来回抖动。
 */
final class Nano {

    private static final String TAG = "DualFile";
    private static final String PROP = "sys.gammaos.nano.show_overlay";
    /** GammaOS 记录的「允许占用下屏的双屏应用」白名单。 */
    private static final String PROP_PKGS = "persist.gammaos.nano.primary_pkgs";

    /** 轮询间隔：够快能让覆盖层一闪就消失，又不至于太耗电。 */
    private static final int POLL_MS = 800;
    /** 界面都退场后，再等这么久才真正停手。 */
    private static final int STOP_DELAY_MS = 800;

    private static final Handler H = new Handler(Looper.getMainLooper());

    private static Runnable watchTask;
    private static Runnable stopTask;
    /** 最后一次确认「我们的界面还在前台」的时刻；0 = 主界面已经明确退场。 */
    private static long lastFrontAt;
    /** 兜底看门狗：即使 LIVE 集合没清干净，也能把覆盖层还回去。 */
    private static Runnable guardTask;
    /** 当前处于 onResume 的界面数（上屏主界面 + 下屏面板）。这是唯一可靠的「我们还在前台」信号。 */
    private static int visibleCount;
    /** 连续观察到「没有可见界面」的次数。 */
    private static int zeroTicks;
    /** dualstack 隔离只做一次。 */
    private static boolean dsChecked;
    /** 现在活着的界面（上屏主界面 / 下屏操作面板），用对象本身当身份，避免重复实例把计数带歪。 */
    private static final java.util.HashSet<Object> LIVE = new java.util.HashSet<>();

    /** GammaOS 下屏桌面的「空闲时自动休眠下屏」超时（毫秒）；未设置时 secondaryhome 默认 30 秒。 */
    private static final String PROP_CC_SLEEP = "persist.gammaos.nano.cc.sleeptimeout";

    /** GammaOS 在按 BACK 时记下的「待清理」标记；为 1 时切回桌面会被强制停止并弹「Suspended software」。 */
    private static final String PROP_PENDING_EXIT = "sys.gammaos.nano.pending_exit";
    /** 记录「GAM 控制中心正盖在哪个应用上」；残留成本包名会让长按返回变成「召唤控制中心」而不是退出。 */
    private static final String PROP_CC_BOTTOMAPP = "sys.gammaos.nano.cc.bottomapp";
    private static final String PKG = "com.gamma.dualfile";
    /** GammaOS 记录的「当前有应用从桌面启动、占着前台」。overlay 收到 show_overlay=1 时靠它区分「挂起应用」还是「回桌面」。 */
    private static final String PROP_APP_LAUNCHED = "sys.gammaos.nano.app_launched";

    /**
     * 清掉 GammaOS 的 pending_exit 标记。
     *
     * 2026-12-14 22:17 死机的真凶（反汇编 services.jar 找到的）：
     * 这台机器 sys.gammaos.minimal_boot=1，系统 PhoneWindowManager.interceptKeyBeforeQueueing 里
     * 只要收到 BACK(4) 按下（且 app_launched=1、bootanim 已完成），就把 sys.gammaos.nano.pending_exit
     * 写成 1。手柄 B 每次同时发 BUTTON_B(97) + BACK(4)，所以应用里每按一次 B 都会被系统打上这个标记。
     * 等我们退出、把 show_overlay 写回 1 时，Gamma 的 startHomeOnTaskDisplayArea 看到 pending_exit=1
     * 会 Force stopping 我们、弹「Suspended software 双览」，随后覆盖层收起 → 两屏无窗口全黑（卡机）。
     * 所以：只要按过 B，在交还覆盖层之前必须把这个标记清掉；应用在前台时也随手清掉残留值。
     */
    static void clearPendingExit() {
        String cur = getProp(PROP_PENDING_EXIT);
        if (cur.isEmpty() || "0".equals(cur)) return;
        setProp(PROP_PENDING_EXIT, "");
        Log.i(TAG, "clear gamma pending_exit (" + cur + " -> " + getProp(PROP_PENDING_EXIT) + ")");
    }

    /**
     * v1.12：清掉残留的 sys.gammaos.nano.cc.bottomapp（GAM 控制中心「盖在哪个应用上」的标记）。
     *
     * 2026-12-17 反汇编 services.jar 找到的长按返回 bug（PhoneWindowManager.backLongPress）：
     * 当 minimal_boot=1、app_launched=1 时，系统先读 cc.bottomapp；若它非空且 == 前台包名，
     * 就只写 cc.summon=1「把控制中心盖到下屏上」然后 return —— 应用既不退出、也收不到长按，
     * 下屏还被 GAM 控制中心占住。只有 cc.bottomapp 为空/不是前台包时，才走正常分支：
     * 清 app_launched、收起覆盖层、强制停止本应用并回到 nano 桌面（= 长按返回退出）。
     * 这个属性是之前按过 MODE 键（persist.gammaos.nano.cc.keycode=316）时由 nano 写进来的，
     * 控制中心关掉后它没有跟着清，就残留成了本包名。
     * 所以：只要发现它等于本包名就立刻清空（应用在前台时每 800ms 兜一次，按键时也清）。
     * 清空后 MODE 键也能恢复正常（该属性非空时 MODE 会被 PhoneWindowManager 直接吞掉）。
     */
    static void sanitizeControlCenter() {
        String ba = getProp(PROP_CC_BOTTOMAPP);
        if (PKG.equals(ba)) {
            setProp(PROP_CC_BOTTOMAPP, "");
            Log.i(TAG, "clear stale cc.bottomapp (" + ba + " -> '" + getProp(PROP_CC_BOTTOMAPP) + "')");
        }
    }

    /**
     * 关掉下屏桌面的「空闲自动休眠下屏」。
     *
     * 退出我们的应用后，下屏回到 GammaOS 的下屏桌面（com.gammaos.secondaryhome）。
     * 它自带一个「屏幕超时 · 空闲时自动休眠下屏」，默认 30 秒 —— 到点就把下屏背光写成 0。
     * 表现就是「退出软件后下屏黑了，但画面和触摸都还在」（用户 2026-12-14 报的第二次黑屏）。
     * 这里把超时设成 0（永不），等同于在桌面「屏幕选项 → 屏幕超时」里选「永不」。
     */
    static void disableBottomIdleSleep() {
        String cur = getProp(PROP_CC_SLEEP);
        if ("0".equals(cur)) return;
        setProp(PROP_CC_SLEEP, "0");
        Log.i(TAG, "bottom cc sleep timeout " + cur + " -> " + getProp(PROP_CC_SLEEP));
    }

    /** GammaOS 的「双屏叠加/Dual-Stack」开关：会把同一份画面同时铺到两块屏上，必须按包名排除我们。 */
    private static final String PROP_DS_ENABLED = "persist.gammaos.dualstack.enabled";
    private static final String PROP_DS_PKGS = "persist.gammaos.dualstack.pkgs";

    private Nano() {
    }

    /* ---- 系统属性：优先反射（不 fork、不阻塞），命令行只作兜底 ---- */
    private static java.lang.reflect.Method SP_GET;
    private static java.lang.reflect.Method SP_SET;

    static {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            SP_GET = c.getMethod("get", String.class);
            SP_SET = c.getMethod("set", String.class, String.class);
            Log.i(TAG, "nano props via SystemProperties");
        } catch (Throwable t) {
            Log.w(TAG, "nano props fallback to shell: " + t);
        }
    }

    /** 读任意系统属性（不 fork）。 */
    static String getProp(String key) {
        if (SP_GET != null) {
            try {
                Object v = SP_GET.invoke(null, key);
                return v == null ? "" : String.valueOf(v).trim();
            } catch (Throwable ignored) {
            }
        }
        return exec("getprop", key);
    }

    /** 写任意系统属性（不 fork）。 */
    static void setProp(String key, String val) {
        if (SP_SET != null) {
            try {
                SP_SET.invoke(null, key, val);
                return;
            } catch (Throwable ignored) {
            }
        }
        exec("setprop", key, val);
    }

    /**
     * 读属性。**绝对不要在 UI 线程 fork 子进程**。
     *
     * 2026-12-14 两次「死机」的真凶就在这里：旧实现用 `exec("getprop", ...)`，
     * 它 fork 一个 getprop 再读它的管道。看守循环每 800ms 跑一次，某一发里子进程没退出、
     * 管道不关，主线程就卡在 FileInputStream.read() 上 —— ANR trace 里看得一清二楚
     * （Nano.exec -> value -> showing -> dismiss -> Nano$1.run -> Looper.loop）。
     * 主线程一卡：按键没反应、onStop/onDestroy 不执行、覆盖层再也还不回去 → 整机像死机。
     *
     * 现在优先走 android.os.SystemProperties 反射（纯内存，微秒级，不 fork），
     * 只有反射不可用时才退回旧命令行，且带超时。
     */
    static String value() {
        return getProp(PROP);
    }

    static boolean showing() {
        return "1".equals(value());
    }

    /** 写属性：同样优先反射，失败才 fork。 */
    private static boolean set(String v) {
        setProp(PROP, v);
        return true;
    }

    /** 关掉覆盖层；本来就没显示就什么都不做。 */
    static boolean dismiss() {
        // 铁律：只有「主界面还活着且没在退出」时才允许压住桌面。
        // 否则退出/被杀的路上会再把 show_overlay 压回 0，然后被下屏桌面 force-stop，全黑。
        FileMainActivity m = FileMainActivity.inst;
        if (m == null || m.isFinishing()) return false;
        if (!showing()) return false;
        set("0");
        boolean ok = !showing();
        Log.i(TAG, "nano overlay dismiss -> " + ok);
        return ok;
    }

    /** 界面回到前台：立刻关一次覆盖层，并开始持续看守。 */
    static void watch(Object who) {
        FileMainActivity m = FileMainActivity.inst;
        if (m == null || m.isFinishing()) return;   // 退出中：别再抢桌面
        if (holdRelease) return;                    // 彻底退出流程中：覆盖层由 finishQuitRelease 统一交还
        LIVE.add(who);
        clearPendingExit();
        sanitizeControlCenter();
        markForeground();
        startGuard();
        if (stopTask != null) {
            H.removeCallbacks(stopTask);
            stopTask = null;
        }
        if (watchTask != null) return;
        watchTask = new Runnable() {
            @Override
            public void run() {
                if (watchTask != this) return;
                FileMainActivity m = FileMainActivity.inst;
                if (m == null || m.isFinishing()) {
                    // 主界面已经没了/正在退出：立刻收手并还桌面，绝不再续命（续命会让看门狗永远不触发）
                    releaseAsync();
                    return;
                }
                markForeground();
                clearPendingExit();
                sanitizeControlCenter();
                dismiss();
                H.postDelayed(this, POLL_MS);
            }
        };
        dismiss();
        H.postDelayed(watchTask, POLL_MS);
        Log.i(TAG, "nano overlay watch on");
    }

    /** 界面退场：等一小会儿，确实没人再前台才停手。 */
    static void watchStop(Object who) {
        if (holdRelease) return;
        LIVE.remove(who);
        if (!LIVE.isEmpty()) return;
        if (watchTask == null) return;
        if (stopTask != null) H.removeCallbacks(stopTask);
        stopTask = new Runnable() {
            @Override
            public void run() {
                stopTask = null;
                if (!LIVE.isEmpty()) return;
                if (watchTask != null) {
                    H.removeCallbacks(watchTask);
                    watchTask = null;
                }
                Log.i(TAG, "nano overlay watch off");
                // 关键：看守收工必须把覆盖层还给 Gamma。
                // 以前只停看守不恢复，应用一旦被切走/被杀，show_overlay 就永远停在 0；
                // 而这台机器的 Android 桌面（Launcher3）因为缺 wallpaper service 必崩，
                // nano 覆盖层就是唯一的桌面 —— 关掉它就等于整屏全黑，看起来就是「死机」。
                releaseAsync();
            }
        };
        H.postDelayed(stopTask, STOP_DELAY_MS);
    }

    /** 应用真正退出：停看守并把覆盖层交还 Gamma，免得下屏一直空着。 */
    static void shutdown() {
        releaseAsync();
    }

    /**
     * 立刻把覆盖层还回去，而且**不让主线程等**。
     *
     * 2026-12-14 的死机复盘：按返回退出时，GammaOS 会把下屏的桌面
     * （com.gammaos.secondaryhome.SecondaryHomeActivity）顶上来，它上来第一件事就是
     * force-stop 我们。force-stop 会取消我们所有回调、连 onStop/onDestroy 都不给机会。
     * 旧实现在退出路径里先 `getprop` 判断再 `setprop`，两个 fork/exec 都在主线程，
     * 一旦被打断（或者属性服务慢），show_overlay 就永远停在 0 —— 而这台机器唯一的桌面
     * 就是 nano 覆盖层，于是两块屏全黑，看起来就是「死机」。
     *
     * 所以：主线程只做「摘掉所有定时任务」，真正的 setprop 丢给后台线程，
     * 而且**不先查再写**，直接写 1（写错也没关系，nano 只要看到 1 就会画桌面）。
     */
    /**
     * 「彻底退出」期间先扣住覆盖层交还，等界面真的退场后再由 finishQuitRelease() 统一放行。
     *
     * 2026-12-14 22:29 的挂起卡片：quitApp 在界面还看得见的时候就写了 show_overlay=1，
     * Gamma 看到「app_launched=1、前台还是我们的应用、却有人要它回桌面」，判定成用户按了 HOME，
     * 于是把退出当成「挂起」——截标题、画半透明挂起卡片（Suspended software · 双览）。
     * 半秒后我们把进程杀掉，卡片后面没有可恢复的应用，两屏就永远停在挂起界面（假死）。
     *
     * 所以退出时先扣住（onPause/onStop/onDestroy 里的 release 调用全部忽略），
     * 等 Activity 全退掉、Gamma 眼里没有前台应用了，再写 show_overlay=1，
     * 这时覆盖层按「launcher 模式」直接画正常桌面 XMB，不会弹挂起卡片。
     */
    private static boolean holdRelease;

    static void holdForQuit() {
        holdRelease = true;
        cancelWatch();
        LIVE.clear();
        visibleCount = 0;
        zeroTicks = 0;
        Log.i(TAG, "nano release held (quit in progress)");
    }

    /** 界面已经退干净了：放行并立刻把覆盖层交还 Gamma（正常桌面，不是挂起卡片）。 */
    static void finishQuitRelease() {
        holdRelease = false;
        cancelWatch();
        LIVE.clear();
        visibleCount = 0;
        zeroTicks = 0;
        // 反汇编 gammaos-nano 确认：overlay 收到 show_overlay=1 时，只有 app_launched != 0
        // 才会调用 capture_title 走「挂起应用」分支（Suspended software 卡片）；
        // 写成 0 就走 launcher 模式直接画正常 XMB（和它自己 init rc 里重启覆盖层时的做法一致）。
        setProp(PROP_APP_LAUNCHED, "0");
        Log.i(TAG, "quit: app_launched -> " + getProp(PROP_APP_LAUNCHED));
        doRelease();
    }

    private static void cancelWatch() {
        if (stopTask != null) {
            H.removeCallbacks(stopTask);
            stopTask = null;
        }
        if (watchTask != null) {
            H.removeCallbacks(watchTask);
            watchTask = null;
        }
        if (guardTask != null) {
            H.removeCallbacks(guardTask);
            guardTask = null;
        }
    }

    static void releaseAsync() {
        if (holdRelease) {
            Log.i(TAG, "nano release held, ignored");
            return;
        }
        doRelease();
    }

    private static void doRelease() {
        cancelWatch();
        LIVE.clear();
        visibleCount = 0;
        zeroTicks = 0;
        // 交还覆盖层前先清掉 Gamma 记的 pending_exit，否则 startHome 会强制停止我们并弹挂起卡片
        clearPendingExit();
        // 属性写入不 fork，主线程直接写也没有卡死风险；放到线程里只是为了不让
        // 退出流程依赖它的返回值。
        set("1");
        Log.i(TAG, "nano overlay release -> " + value());
    }

    /** 界面 onResume：算作可见，给看门狗续命。 */
    static void uiVisible(Object who) {
        visibleCount++;
        markForeground();
        startGuard();
    }

    /** 界面 onPause：可见计数减一；减到 0 就等看门狗收尾。 */
    static void uiHidden(Object who) {
        visibleCount = Math.max(0, visibleCount - 1);
        startGuard();
    }

    /** 界面确实在前台（拿到焦点/被触摸）时调一下，给看门狗续命。 */
    static void markForeground() {
        lastFrontAt = android.os.SystemClock.uptimeMillis();
    }

    /**
     * 主界面已经退场（onStop）。这里不直接 setprop，而是把时间戳归零，
     * 交给看门狗在 2 秒后统一处理 —— 避免「返回播放→切屏」这种瞬间 onStop/onResume 抖动。
     */
    static void markBackground() {
        lastFrontAt = 0;
        startGuard();
    }

    /**
     * 兜底看门狗。
     *
     * 之前的实现只靠 LIVE 集合判断「还有没有界面前台」，只要有一个实例漏调 watchStop
     * （比如下屏 Activity 被系统直接销毁），条件永远不成立，覆盖层就一直停在 0 ——
     * 这台机器唯一的桌面就是 nano 覆盖层，于是整屏全黑，看起来就是死机。
     * 这里改成只看「多久没有界面报告前台」，跟集合无关。
     */
    private static void startGuard() {
        if (holdRelease) return;
        if (guardTask != null) return;
        guardTask = new Runnable() {
            @Override
            public void run() {
                // 判据用本进程的 oom_score_adj：系统把我们降到后台/cached 时立刻变成 700+，
                // 比 Activity 生命周期可靠得多（Launcher3 崩溃时我们的 Activity 会一直停在
                // RESUMED，onPause/onStop 都不来，可见计数永远是 2，覆盖层就再也还不回去）。
                int adj = selfOomAdj();
                boolean gone;
                if (adj >= 0) {
                    gone = adj > 200;
                } else {
                    gone = visibleCount <= 0;   // 读不到就退回可见计数
                }
                if (gone) zeroTicks++;
                else zeroTicks = 0;
                if (zeroTicks >= 3) {      // 3 × 700ms ≈ 2.1 秒
                    zeroTicks = 0;
                    guardTask = null;
                    LIVE.clear();
                    if (watchTask != null) {
                        H.removeCallbacks(watchTask);
                        watchTask = null;
                    }
                    if (stopTask != null) {
                        H.removeCallbacks(stopTask);
                        stopTask = null;
                    }
                    Log.i(TAG, "nano overlay guard -> release");
                    releaseAsync();
                    return;
                }
                H.postDelayed(this, 700);
            }
        };
        H.postDelayed(guardTask, 700);
    }

    /** 读自己进程的 oom_score_adj：0 = 前台，700+ = 缓存/后台。读不到返回 -1。 */
    private static int selfOomAdj() {
        java.io.BufferedReader r = null;
        try {
            r = new java.io.BufferedReader(new java.io.FileReader("/proc/self/oom_score_adj"));
            String line = r.readLine();
            return line == null ? -1 : Integer.parseInt(line.trim());
        } catch (Throwable t) {
            return -1;
        } finally {
            if (r != null) try { r.close(); } catch (Throwable ignored) {}
        }
    }

    /** 把覆盖层交还给 Gamma（还有界面在看守时不做）。 */
    static void restore() {
        if (watchTask != null) return;
        if (showing()) return;
        set("1");
        Log.i(TAG, "nano overlay restored -> " + showing());
    }

    /**
     * 关键一步：把自己登记进 GammaOS 的「双屏应用」白名单。
     *
     * 不在这个名单里的应用，nano 会认为下屏不归它用：于是用一层
     * GammaOSNanoWallpaper（SurfaceFlinger 里叫 bbq-wrapper）把下屏整块盖住，
     * 同时把下屏的触摸屏抓过去当「上屏的触控板」——表现就是下屏显示 Gamma 的画面，
     * 点下屏却是在操作上屏。登记之后 nano 会撤掉这层遮盖、cc.active 归 0，
     * 下屏才真正交给我们自己的 BottomActivity。
     */
    static void claimBottom(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        if (!dsChecked) {          // 每次进程只查一次，别在启动路径上反复 fork
            dsChecked = true;
            quarantineDualstack(pkg);
        }
        String cur = getProp(PROP_PKGS);
        for (String tok : cur.split("[,\\s]+")) {
            if (pkg.equals(tok.trim())) {
                Log.i(TAG, "primary_pkgs ok: " + cur);
                return;
            }
        }
        String next = cur.trim().isEmpty() ? pkg : cur.trim() + "," + pkg;
        setProp(PROP_PKGS, next);
        String now = getProp(PROP_PKGS);
        if (!now.contains(pkg)) {   // 第一次没写进去就再试一次
            setProp(PROP_PKGS, next);
            now = getProp(PROP_PKGS);
        }
        Log.i(TAG, "primary_pkgs += " + pkg + " -> " + now);
    }

    /**
     * 把本包从 GammaOS 的「双屏叠加(Dual-Stack)」里摘出去。
     *
     * nano 的控制中心有个 Dual Screen Mode，会把前台应用登记进 dualstack.pkgs，
     * 之后同一份画面会被铺到两块屏上——正好就是「上下屏显示一模一样、点下屏在操作上屏」。
     * 我们本来就是自己管两块屏，绝不能被它接管，这里每次启动顺手清一遍。
     */
    private static void quarantineDualstack(String pkg) {
        String pkgs = getProp(PROP_DS_PKGS);
        if (pkgs.contains(pkg)) {
            java.util.List<String> keep = new java.util.ArrayList<>();
            for (String tok : pkgs.split("[,\\s]+")) {
                String t = tok.trim();
                if (!t.isEmpty() && !pkg.equals(t)) keep.add(t);
            }
            String next = android.text.TextUtils.join(",", keep);
            setProp(PROP_DS_PKGS, next);
            Log.i(TAG, "dualstack pkgs -= " + pkg + " -> " + getProp(PROP_DS_PKGS));
        }
        if ("1".equals(getProp(PROP_DS_ENABLED))) {
            setProp(PROP_DS_ENABLED, "0");
            Log.i(TAG, "dualstack disabled");
        }
    }

    /**
     * 兜底的命令行通道（只有反射拿不到 SystemProperties 时才会走到）。
     * 加了 1.5 秒超时：子进程不退出就强杀，避免主线程卡在管道读取上。
     */
    private static String exec(String... cmd) {
        Process p = null;
        try {
            p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            final Process fp = p;
            Thread killer = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(1500);
                    } catch (InterruptedException ignored) {
                    }
                    try {
                        fp.destroyForcibly();
                    } catch (Throwable ignored) {
                    }
                }
            }, "nano-exec-timeout");
            killer.setDaemon(true);
            killer.start();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[128];
            int n;
            while ((n = p.getInputStream().read(buf)) > 0) bo.write(buf, 0, n);
            p.waitFor();
            return bo.toString().trim();
        } catch (Throwable t) {
            Log.w(TAG, "nano exec " + cmd[0] + " failed: " + t);
            return "";
        } finally {
            if (p != null) p.destroy();
        }
    }
}
