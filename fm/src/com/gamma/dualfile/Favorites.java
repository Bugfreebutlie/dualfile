package com.gamma.dualfile;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 底部「快捷跳转」收藏夹（SharedPreferences 持久化，最多 MAX 个）+ 最近访问记录。
 * 首次使用给一组默认项（根目录 / DCIM / 下载 / 文档 [/SD卡]），
 * 之后完全由用户增删：下屏 L2 操作面板 / R2 设置 →「收藏当前目录」或「管理快捷跳转」。
 *
 * v1.49：支持自定义别名（fav_alias:路径 → 名字）、上下调整顺序（move）、
 * 以及最近访问目录列表（recent_dirs，最新在前，最多 RECENT_MAX 条）。
 */
final class Favorites {

    static final int MAX = 6;
    static final int RECENT_MAX = 10;
    static final int OK = 0, EXISTS = 1, FULL = 2, INVALID = 3;

    private static final int ALIAS_MAX = 24;
    private static final String PREF = "dualfile";
    private static final String KEY = "quick_favs";
    private static final String KEY_ALIAS_PREFIX = "fav_alias:";
    private static final String KEY_RECENT = "recent_dirs";

    private Favorites() {}

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static String encode(List<File> fs) {
        StringBuilder sb = new StringBuilder();
        for (File f : fs) {
            if (sb.length() > 0) sb.append('|');
            sb.append(f.getAbsolutePath());
        }
        return sb.toString();
    }

    private static List<File> decode(String raw, int limit) {
        List<File> out = new ArrayList<>();
        if (raw != null && !raw.isEmpty()) {
            for (String s : raw.split("\\|")) {
                if (s.isEmpty()) continue;
                out.add(new File(s));
                if (out.size() >= limit) break;
            }
        }
        return out;
    }

    /** 首次使用时的默认收藏（保持原来那组预设）。 */
    private static List<File> defaults() {
        List<File> out = new ArrayList<>();
        List<File> roots = FileOps.roots();
        if (roots.isEmpty()) return out;
        File root = roots.get(0);
        out.add(root);
        File dcim = new File(root, "DCIM");
        if (dcim.isDirectory()) out.add(dcim);
        File dl = new File(root, "Download");
        if (dl.isDirectory()) out.add(dl);
        File doc = new File(root, "Documents");
        if (doc.isDirectory()) out.add(doc);
        if (roots.size() > 1) out.add(roots.get(1));
        return out;
    }

    /** 收藏的目录（按顺序；可能含当前不存在的路径，展示时自行判断 exists）。 */
    static List<File> list(Context c) {
        SharedPreferences p = sp(c);
        String raw;
        if (!p.contains(KEY)) {
            List<File> def = defaults();
            raw = encode(def);
            p.edit().putString(KEY, raw).apply();
        } else {
            raw = p.getString(KEY, "");
        }
        return decode(raw, MAX);
    }

    private static void save(Context c, List<File> fs) {
        sp(c).edit().putString(KEY, encode(fs)).apply();
    }

    static boolean contains(Context c, File dir) {
        if (dir == null) return false;
        String p = dir.getAbsolutePath();
        for (File f : list(c)) if (f.getAbsolutePath().equals(p)) return true;
        return false;
    }

    static int add(Context c, File dir) {
        if (dir == null || !dir.isDirectory()) return INVALID;
        List<File> cur = list(c);
        String p = dir.getAbsolutePath();
        for (File f : cur) if (f.getAbsolutePath().equals(p)) return EXISTS;
        if (cur.size() >= MAX) return FULL;
        cur.add(dir);
        save(c, cur);
        return OK;
    }

    static boolean remove(Context c, int index) {
        List<File> cur = list(c);
        if (index < 0 || index >= cur.size()) return false;
        File gone = cur.remove(index);
        sp(c).edit()
                .putString(KEY, encode(cur))
                .remove(KEY_ALIAS_PREFIX + gone.getAbsolutePath())
                .apply();
        return true;
    }

    /** v1.49：交换相邻两项（delta = -1 上移 / +1 下移），越界返回 false。 */
    static boolean move(Context c, int index, int delta) {
        if (delta == 0) return false;
        List<File> cur = list(c);
        int ni = index + delta;
        if (index < 0 || index >= cur.size() || ni < 0 || ni >= cur.size()) return false;
        File f = cur.remove(index);
        cur.add(ni, f);
        save(c, cur);
        return true;
    }

    /** 恢复成首次使用时的默认那组（同时清掉自定义别名）。 */
    static void resetDefaults(Context c) {
        SharedPreferences p = sp(c);
        SharedPreferences.Editor ed = p.edit();
        ed.putString(KEY, encode(defaults()));
        for (String k : new ArrayList<>(p.getAll().keySet())) {
            if (k.startsWith(KEY_ALIAS_PREFIX)) ed.remove(k);
        }
        ed.apply();
    }

    /* ---------- v1.49：自定义别名 ---------- */

    /** 自定义别名（空串 = 没用别名）。 */
    static String alias(Context c, File f) {
        if (c == null || f == null) return "";
        String a = sp(c).getString(KEY_ALIAS_PREFIX + f.getAbsolutePath(), "");
        return a == null ? "" : a;
    }

    /** 设置别名：空 / 与默认名相同 → 清除别名恢复默认名。 */
    static void setAlias(Context c, File f, String alias) {
        if (c == null || f == null) return;
        String a = alias == null ? "" : alias.trim();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length() && sb.length() < ALIAS_MAX; i++) {
            char ch = a.charAt(i);
            if (ch >= 32 && ch != '|') sb.append(ch);
        }
        a = sb.toString().trim();
        SharedPreferences.Editor ed = sp(c).edit();
        if (a.isEmpty() || a.equals(defaultName(f))) ed.remove(KEY_ALIAS_PREFIX + f.getAbsolutePath());
        else ed.putString(KEY_ALIAS_PREFIX + f.getAbsolutePath(), a);
        ed.apply();
    }

    /** 目录的默认显示名（根目录/TF卡/下载/文档这类给中文别名，其余用目录名）。 */
    static String defaultName(File f) {
        if (f == null) return "?";
        List<File> roots = FileOps.roots();
        if (!roots.isEmpty() && same(f, roots.get(0))) return L.t("根目录");
        // 外置存储根（/storage 下除 emulated/self 之外的挂载点，通常是 UUID 目录）叫「TF卡」；
        // 它下面的子目录用目录名（如 Roms），不再统统显示成 SD卡。
        for (int i = 1; i < roots.size(); i++) {
            if (same(f, roots.get(i))) return i == 1 ? L.t("TF卡") : L.t("TF卡") + (i + 1);
        }
        String n = f.getName();
        File parent = f.getParentFile();
        if (!roots.isEmpty() && parent != null && same(parent, roots.get(0))) {
            if ("Download".equals(n)) return L.t("下载");
            if ("Documents".equals(n)) return L.t("文档");
            if ("Pictures".equals(n)) return L.t("相册");
            if ("Movies".equals(n)) return L.t("视频");
            if ("Music".equals(n)) return L.t("音乐");
            if ("DCIM".equals(n)) return "DCIM";
        }
        if (n.isEmpty()) return f.getAbsolutePath();
        return n;
    }

    /** 快捷跳转按钮 / 卡片上显示的名字：有自定义别名用别名，否则用默认名。 */
    static String name(Context c, File f) {
        if (f == null) return "?";
        String a = alias(c, f);
        if (!a.isEmpty()) return a;
        return defaultName(f);
    }

    private static boolean same(File a, File b) {
        return a.getAbsolutePath().equals(b.getAbsolutePath());
    }

    /* ---------- v1.49：最近访问 ---------- */

    /** 最近访问过的目录（最新在前，最多 RECENT_MAX 条；可能含已不存在的路径）。 */
    static List<File> recent(Context c) {
        if (c == null) return new ArrayList<>();
        return decode(sp(c).getString(KEY_RECENT, ""), RECENT_MAX);
    }

    /** 记一次访问：已在最前则不动，否则提到最前并裁到上限。 */
    static void noteVisit(Context c, File dir) {
        if (c == null || dir == null || !dir.isDirectory()) return;
        String p = dir.getAbsolutePath();
        List<File> cur = recent(c);
        if (!cur.isEmpty() && cur.get(0).getAbsolutePath().equals(p)) return;
        List<String> out = new ArrayList<>();
        out.add(p);
        for (File f : cur) {
            String q = f.getAbsolutePath();
            if (q.equals(p) || out.contains(q)) continue;
            out.add(q);
            if (out.size() >= RECENT_MAX) break;
        }
        StringBuilder sb = new StringBuilder();
        for (String q : out) {
            if (sb.length() > 0) sb.append('|');
            sb.append(q);
        }
        sp(c).edit().putString(KEY_RECENT, sb.toString()).apply();
    }

    static void clearRecent(Context c) {
        if (c == null) return;
        sp(c).edit().remove(KEY_RECENT).apply();
    }
}
