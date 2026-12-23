package com.gamma.dualfile;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * v1.66：自定义按钮偏好——右栏 12 项与 L2 操作面板 22 项可隐藏 / 调整顺序，持久化到 dualfile 偏好。
 * 顺序与隐藏集合按 id 以英文逗号分隔存储；读取时自动补齐新增项、忽略已不存在项。
 */
final class BtnPrefs {

    static final String PREF = "dualfile";
    static final String SCOPE_PANEL = "panel";
    static final String SCOPE_ACT = "act";

    /** 右栏默认顺序（与 ConsoleView 原 PANEL_IDS 一致）。 */
    static final String[] PANEL_ALL = {
            "copy", "move", "delete", "rename", "mkdir", "search", "sort", "hidden",
            "refresh", "webshare_toggle", "zip", "quit"
    };

    /** L2 操作面板默认顺序（与 ActionView.IDS 一致）。 */
    static final String[] ACT_ALL = {
            "edit", "newtxt", "mkdir", "rename",
            "search", "large", "batchname", "delete",
            "sort", "sortdir", "hidden", "overview",
            "unzip", "zip", "undo", "redo",
            "attr", "fav_add", "webshare", "open",
            "settings", "close"
    };

    private BtnPrefs() {}

    static String[] allOf(String scope) {
        return SCOPE_PANEL.equals(scope) ? PANEL_ALL : ACT_ALL;
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static String orderKey(String scope) { return "btn_order_" + scope; }
    private static String hideKey(String scope) { return "btn_hide_" + scope; }

    private static boolean contains(String[] arr, String id) {
        for (String s : arr) if (s.equals(id)) return true;
        return false;
    }

    /** 完整顺序：用户顺序里仍存在的项 + 未出现的新项按默认顺序补在末尾。 */
    static List<String> order(Context c, String scope) {
        String[] all = allOf(scope);
        List<String> out = new ArrayList<>();
        String raw = "";
        try {
            raw = sp(c).getString(orderKey(scope), "");
        } catch (Throwable ignored) {
        }
        if (raw != null && !raw.isEmpty()) {
            for (String s : raw.split(",")) {
                if (s.isEmpty() || !contains(all, s) || out.contains(s)) continue;
                out.add(s);
            }
        }
        for (String s : all) if (!out.contains(s)) out.add(s);
        return out;
    }

    static Set<String> hidden(Context c, String scope) {
        Set<String> out = new HashSet<>();
        String raw = "";
        try {
            raw = sp(c).getString(hideKey(scope), "");
        } catch (Throwable ignored) {
        }
        if (raw != null && !raw.isEmpty()) {
            for (String s : raw.split(",")) if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    static boolean isHidden(Context c, String scope, String id) {
        return hidden(c, scope).contains(id);
    }

    /** 固定项（不可隐藏）：L2 面板的「设置」「关闭面板」。 */
    static boolean isLocked(String scope, String id) {
        return SCOPE_ACT.equals(scope) && ("settings".equals(id) || "close".equals(id));
    }

    /** 当前实际显示的顺序（隐藏项过滤；固定项即使误入隐藏集合也始终保留）。 */
    static String[] visibleAll(Context c, String scope) {
        List<String> ord = order(c, scope);
        Set<String> hid = hidden(c, scope);
        List<String> out = new ArrayList<>();
        for (String id : ord) {
            if (isLocked(scope, id) || !hid.contains(id)) out.add(id);
        }
        return out.toArray(new String[0]);
    }

    static int visibleCount(Context c, String scope) {
        return visibleAll(c, scope).length;
    }

    private static void saveOrder(Context c, String scope, List<String> ord) {
        StringBuilder sb = new StringBuilder();
        for (String id : ord) {
            if (sb.length() > 0) sb.append(',');
            sb.append(id);
        }
        sp(c).edit().putString(orderKey(scope), sb.toString()).apply();
    }

    private static void saveHidden(Context c, String scope, Set<String> hid) {
        StringBuilder sb = new StringBuilder();
        for (String id : hid) {
            if (sb.length() > 0) sb.append(',');
            sb.append(id);
        }
        sp(c).edit().putString(hideKey(scope), sb.toString()).apply();
    }

    /**
     * 切换隐藏/显示。返回 0=成功，1=固定项不可隐藏，2=至少保留一个按钮。
     */
    static int toggle(Context c, String scope, String id) {
        if (isLocked(scope, id)) return 1;
        Set<String> hid = hidden(c, scope);
        if (hid.contains(id)) {
            hid.remove(id);
        } else {
            if (visibleCount(c, scope) <= 1) return 2;
            hid.add(id);
        }
        saveHidden(c, scope, hid);
        return 0;
    }

    /**
     * 移动一项：与相邻的「可见项」交换顺序（跳过隐藏项，隐藏项位置不动）。
     * dir = -1 上移 / +1 下移。返回是否移动成功。
     */
    static boolean move(Context c, String scope, String id, int dir) {
        List<String> ord = order(c, scope);
        int pos = ord.indexOf(id);
        if (pos < 0) return false;
        Set<String> hid = hidden(c, scope);
        int step = dir < 0 ? -1 : 1;
        int j = pos + step;
        while (j >= 0 && j < ord.size()) {
            String other = ord.get(j);
            if (!hid.contains(other) || isLocked(scope, other)) {
                ord.set(pos, other);
                ord.set(j, id);
                saveOrder(c, scope, ord);
                return true;
            }
            j += step;
        }
        return false;
    }

    static void reset(Context c, String scope) {
        sp(c).edit().remove(orderKey(scope)).remove(hideKey(scope)).apply();
    }

    /** 两个面板合计隐藏了多少项（设置卡片摘要用）。 */
    static int totalHidden(Context c) {
        int n = 0;
        for (String scope : new String[]{SCOPE_PANEL, SCOPE_ACT}) {
            String[] all = allOf(scope);
            Set<String> hid = hidden(c, scope);
            for (String id : all) {
                if (hid.contains(id) && !isLocked(scope, id)) n++;
            }
        }
        return n;
    }

    /** 当前面板显示顺序或隐藏项与默认不同（设置卡片摘要用）。 */
    static boolean isCustomized(Context c, String scope) {
        if (totalHidden(c) > 0) return true;
        String[] vis = visibleAll(c, scope);
        String[] all = allOf(scope);
        if (scope.equals(SCOPE_PANEL)) return !sameOrder(vis, all);
        // L2 面板：默认顺序里去掉隐藏项后应与当前可见顺序一致（固定项也在其中）
        Set<String> hid = hidden(c, scope);
        List<String> def = new ArrayList<>();
        for (String id : all) if (isLocked(scope, id) || !hid.contains(id)) def.add(id);
        if (def.size() != vis.length) return true;
        for (int i = 0; i < vis.length; i++) if (!def.get(i).equals(vis[i])) return true;
        return false;
    }

    private static boolean sameOrder(String[] a, String[] b) {
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) if (!a[i].equals(b[i])) return false;
        return true;
    }
}
