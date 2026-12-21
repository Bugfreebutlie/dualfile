package com.gamma.dualfile;

import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * 这个 App 能对外暴露的几个根。
 *
 * 内部存储是绝大多数人想看的那个（/storage/emulated/0）；插了 TF 卡就多一个
 * （/storage/XXXX-XXXX）。App 自己的外部目录不上列表（沙箱对用户没意义），
 * 只在完全没有可读的根时兜底。
 *
 * 注意：/storage 本身是 drwx--x---（everybody 组只有进入权限），普通 app 直接
 * listFiles() 往往拿到 null —— 所以 TF 卡不能靠遍历 /storage 找，得从系统要：
 * 先按 getExternalFilesDirs() 里每个卷的 app 目录退到卷根，再问 StorageManager
 * 的 StorageVolume.getDirectory()（API 30+），最后才用遍历兜底老设备。
 */
final class WebRoots {

    private WebRoots() {
    }

    static List<WebRoot> list(Context ctx) {
        List<WebRoot> out = new ArrayList<WebRoot>();
        File internal = Environment.getExternalStorageDirectory();
        if (internal != null) {
            out.add(new WebRoot("internal", L.t("内部存储"), internal));
        }

        LinkedHashMap<String, File> vols = new LinkedHashMap<String, File>();
        File[] appDirs = ctx.getExternalFilesDirs(null);
        if (appDirs != null) {
            for (File d : appDirs) {
                File root = volumeRoot(d);
                if (root != null) {
                    vols.put(root.getAbsolutePath(), root);
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                StorageManager sm = (StorageManager) ctx.getSystemService(Context.STORAGE_SERVICE);
                if (sm != null) {
                    for (StorageVolume v : sm.getStorageVolumes()) {
                        File d = v.getDirectory();
                        if (d != null) {
                            vols.put(d.getAbsolutePath(), d);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        File[] kids = new File("/storage").listFiles();
        if (kids != null) {
            for (File f : kids) {
                String n = f.getName();
                if ("emulated".equals(n) || "self".equals(n) || !f.isDirectory()) {
                    continue;
                }
                vols.put(f.getAbsolutePath(), f);
            }
        }

        String self = internal == null ? "" : internal.getAbsolutePath();
        for (File f : vols.values()) {
            String path = f.getAbsolutePath();
            if (path.equals(self)) {
                continue;
            }
            String n = f.getName();
            if (n.length() == 0) {
                continue;
            }
            out.add(new WebRoot("sd_" + n.replace('-', '_'),
                    L.t("TF卡"), f));
        }

        File app = ctx.getExternalFilesDir(null);
        if (app != null && out.isEmpty()) {
            out.add(new WebRoot("app", L.t("应用目录"), app));
        }
        return out;
    }

    /**
     * 外部卷的 app 目录 → 卷根：/storage/XXXX-XXXX/Android/data/pkg/files → /storage/XXXX-XXXX。
     * 内部存储（emulated / self）返回 null，因为它已经作为「内部存储」加过了。
     */
    private static File volumeRoot(File dir) {
        if (dir == null) {
            return null;
        }
        String p = dir.getAbsolutePath();
        String[] parts = p.split("/");
        if (parts.length < 3 || !"storage".equals(parts[1])) {
            return null;
        }
        String vol = parts[2];
        if ("emulated".equals(vol) || "self".equals(vol)) {
            return null;
        }
        File root = new File("/storage/" + vol);
        return root.isDirectory() ? root : null;
    }

    /** 没有可读的根时的兜底（同样会出现在列表里，因为它是唯一一个）。 */
    static WebRoot fallback(Context ctx) {
        File app = ctx.getExternalFilesDir(null);
        return app == null ? null : new WebRoot("app", L.t("应用目录"), app);
    }

    static WebRoot find(Context ctx, String key) {
        for (WebRoot r : list(ctx)) {
            if (r.key.equals(key)) {
                return r;
            }
        }
        return null;
    }
}
