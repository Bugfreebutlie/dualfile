package com.gamma.dualfile;

import android.os.StatFs;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.HashSet;
import java.util.Set;

/**
 * 文件操作引擎：复制 / 移动 / 删除 / 撤销 / 重命名 / 新建 / 搜索 / 大文件 / 磁盘统计。
 * 带进度回调（项 + 字节）、同名冲突策略（自动改名 / 跳过 / 覆盖）。
 */
final class FileOps {
    private static final String TAG = "DualFile";

    static final int POLICY_RENAME = 0;
    static final int POLICY_SKIP = 1;
    static final int POLICY_OVERWRITE = 2;

    /** v1.50：多文件并行复制线程数（与 v1.40 删除一致）。 */
    static final int COPY_THREADS = 4;

    interface Progress {
        void onStart(int totalItems, long totalBytes);
        void onProgress(int doneItems, int totalItems, long doneBytes, long totalBytes, String currentName);
        void onDone(int ok, int skipped, int fail);
    }

    /** 一次搬运的结果；pairs 记录 {源, 实际目标}，供撤销用。 */
    static class Result {
        int ok, skipped, fail;
        final List<File[]> pairs = new ArrayList<>();
    }

    private FileOps() {
    }

    /** 目标目录下若同名已存在，生成一个不冲突的名字：name (2).ext */
    static File uniqueDest(File dir, String name) {
        return uniqueDest(dir, name, null);
    }

    /** v1.50：并行复制时额外避开本次已分配的名字（磁盘上还没生成，exists 查不到）。 */
    private static File uniqueDest(File dir, String name, Set<String> used) {
        File f = new File(dir, name);
        if (!f.exists() && (used == null || !used.contains(name))) return f;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; i < 10000; i++) {
            String cand = base + " (" + i + ")" + ext;
            f = new File(dir, cand);
            if (!f.exists() && (used == null || !used.contains(cand))) return f;
        }
        return f;
    }

    private static boolean sameFile(File a, File b) {
        try {
            return a.getCanonicalPath().equals(b.getCanonicalPath());
        } catch (Throwable t) {
            return false;
        }
    }

    private static long treeSize(File dir, int[] budget) {
        if (budget[0] <= 0) return 0;
        File[] kids = dir.listFiles();
        if (kids == null) return 0;
        long s = 0;
        for (File k : kids) {
            if (--budget[0] <= 0) break;
            if (k.isDirectory()) s += treeSize(k, budget);
            else s += k.length();
        }
        return s;
    }

    /** 递归统计目录大小（限 1.5 万个文件节点，防卡死）。 */
    static long dirSize(File dir) {
        if (dir == null) return 0;
        if (dir.isFile()) return dir.length();
        return treeSize(dir, new int[]{15000});
    }

    static long totalSize(List<File> files) {
        long s = 0;
        for (File f : files) {
            if (f == null || !f.exists()) continue;
            if (f.isDirectory()) s += treeSize(f, new int[]{60000});
            else s += f.length();
        }
        return s;
    }

    /** 搬运后按实际目标路径统计成果大小（结果页显示用）。 */
    static long totalSizeOfPairs(List<File[]> pairs) {
        long s = 0;
        if (pairs == null) return 0;
        for (File[] pr : pairs) {
            File d = pr.length > 1 ? pr[1] : null;
            if (d == null || !d.exists()) continue;
            if (d.isDirectory()) s += treeSize(d, new int[]{60000});
            else s += d.length();
        }
        return s;
    }

    static int conflicts(List<File> src, File toDir) {
        int n = 0;
        for (File f : src) if (new File(toDir, f.getName()).exists()) n++;
        return n;
    }

    private static boolean copyFile(File src, File dst, AtomicLong done, Progress p,
                                    int doneItems, int total, long totalBytes) {
        FileInputStream in = null;
        FileOutputStream out = null;
        try {
            in = new FileInputStream(src);
            out = new FileOutputStream(dst);
            // v1.50：大文件用 512KB 缓冲减少系统调用，小文件仍用 128KB 避免分配浪费
            byte[] buf = new byte[src.length() > 4L * 1024 * 1024 ? 512 * 1024 : 128 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done.addAndGet(n);
                if (p != null) p.onProgress(doneItems, total, done.get(), totalBytes, src.getName());
            }
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "copy fail " + src + " -> " + dst + " : " + t);
            return false;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
            if (out != null) try { out.close(); } catch (IOException ignored) {}
        }
    }

    private static boolean copyTree(File src, File dst, AtomicLong done, Progress p,
                                    int doneItems, int total, long totalBytes) {
        if (src.isDirectory()) {
            if (!dst.exists() && !dst.mkdirs()) return false;
            File[] kids = src.listFiles();
            if (kids == null) return true;
            boolean all = true;
            for (File k : kids) all &= copyTree(k, new File(dst, k.getName()), done, p, doneItems, total, totalBytes);
            return all;
        }
        return copyFile(src, dst, done, p, doneItems, total, totalBytes);
    }

    private static boolean deleteTree(File f) {
        if (f == null) return false;
        return delete(Collections.singletonList(f), null) > 0;
    }

    /** v1.40：文件删除并发数（MediaProvider/FUSE 每次 unlink 有固定开销，并发可重叠等待；小批量仍用单线程）。 */
    static final int DELETE_THREADS = 4;

    /** 展平待删目录：普通文件进 files，目录按「子目录先于父目录」进 dirs（后序）。 */
    private static void flattenDelete(File f, List<File> files, List<File> dirs, Progress p, int[] scanned) {
        if (f == null) return;
        File[] kids = f.listFiles();   // 普通文件返回 null；目录（含空目录）返回数组
        if (kids == null) {
            files.add(f);
        } else {
            for (File k : kids) flattenDelete(k, files, dirs, p, scanned);
            dirs.add(f);
        }
        scanned[0]++;
        if (p != null && (scanned[0] & 31) == 0) p.onProgress(scanned[0], 0, 0, 0, f.getName());
    }

    /** v1.50：展平一个顶层项到文件级任务；目录按父先子后收集，供并行创建。 */
    private static void flattenCopy(File src, File dst, int top,
                                    List<File[]> tasks, List<Integer> tops, List<File> dirs) {
        if (src.isDirectory()) {
            dirs.add(dst);
            File[] kids = src.listFiles();
            if (kids != null) {
                for (File k : kids) flattenCopy(k, new File(dst, k.getName()), top, tasks, tops, dirs);
            }
        } else {
            tasks.add(new File[]{src, dst});
            tops.add(top);
        }
    }

    /** 复制到 toDir；同名按 policy 处理。v1.50：展平到文件级 + 4 线程并行写。 */
    static Result copy(List<File> srcFiles, File toDir, int policy, Progress p) {
        Result r = new Result();
        int total = srcFiles.size();
        long totalBytes = totalSize(srcFiles);
        if (p != null) p.onStart(total, totalBytes);
        if (total == 0) { if (p != null) p.onDone(0, 0, 0); return r; }

        // 阶段1（主线程）：串行确定每个顶层项目标名，避免并行 uniqueDest 撞名
        final List<File[]> tasks = new ArrayList<>();   // {源文件, 目标文件}
        final List<Integer> tops = new ArrayList<>();   // 所属顶层项下标
        final List<File> dirs = new ArrayList<>();
        final Set<String> used = new HashSet<>();
        final int[] topState = new int[total];          // 0=待定 1=成功 2=跳过 3=失败
        final File[] topDst = new File[total];
        for (int i = 0; i < total; i++) {
            File f = srcFiles.get(i);
            if (!f.exists()) { topState[i] = 3; continue; }
            File target = new File(toDir, f.getName());
            boolean exists = target.exists() && !sameFile(target, f);
            if (exists && policy == POLICY_SKIP) { topState[i] = 2; continue; }
            File dst;
            if (exists && policy == POLICY_OVERWRITE) {
                deleteTree(target);
                dst = target;
            } else {
                dst = uniqueDest(toDir, f.getName(), used);
            }
            used.add(dst.getName());
            topDst[i] = dst;
            flattenCopy(f, dst, i, tasks, tops, dirs);
            topState[i] = 1;
        }
        for (File d : dirs) if (!d.exists()) d.mkdirs();

        // 阶段2：并行写文件（FUSE/MediaProvider 每次建文件固定开销可重叠）
        final AtomicLong bytes = new AtomicLong();
        final AtomicInteger doneItems = new AtomicInteger();
        final int[] topFail = new int[total];
        final int nThreads = tasks.size() >= 2 ? Math.min(COPY_THREADS, tasks.size()) : 1;
        if (nThreads <= 1) {
            for (int k = 0; k < tasks.size(); k++) {
                File[] job = tasks.get(k);
                if (!copyFile(job[0], job[1], bytes, p,
                        Math.min(total, doneItems.get()), total, totalBytes)) {
                    topFail[tops.get(k)]++;
                }
                doneItems.incrementAndGet();
            }
        } else {
            final AtomicInteger next = new AtomicInteger();
            Thread[] ws = new Thread[nThreads];
            for (int t = 0; t < nThreads; t++) {
                ws[t] = new Thread(new Runnable() {
                    public void run() {
                        for (;;) {
                            int k = next.getAndIncrement();
                            if (k >= tasks.size()) break;
                            File[] job = tasks.get(k);
                            int di = Math.min(total, doneItems.get());
                            if (!copyFile(job[0], job[1], bytes, p, di, total, totalBytes)) {
                                synchronized (topFail) { topFail[tops.get(k)]++; }
                            }
                            doneItems.incrementAndGet();
                        }
                    }
                }, "fm-copy-" + t);
                ws[t].start();
            }
            for (Thread w : ws) {
                try { w.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        }

        // 阶段3：按顶层项顺序汇总（撤销 pairs 与输入一一对应）
        for (int i = 0; i < total; i++) {
            if (topState[i] == 2) r.skipped++;
            else if (topState[i] == 3 || topFail[i] > 0) r.fail++;
            else {
                r.ok++;
                r.pairs.add(new File[]{srcFiles.get(i), topDst[i]});
            }
            if (p != null) p.onProgress(Math.min(total, doneItems.get()), total,
                    bytes.get(), totalBytes, srcFiles.get(i).getName());
        }
        if (p != null) p.onDone(r.ok, r.skipped, r.fail);
        return r;
    }

    /** 移动到 toDir：同分区 rename 优先（快且保留属性），失败再走复制+删源。 */
    static Result move(List<File> srcFiles, File toDir, int policy, Progress p) {
        Result r = new Result();
        int total = srcFiles.size();
        long totalBytes = totalSize(srcFiles);
        if (p != null) p.onStart(total, totalBytes);
        AtomicLong done = new AtomicLong();
        int doneItems = 0;
        for (File f : srcFiles) {
            if (!f.exists()) { r.fail++; doneItems++; continue; }
            if (p != null) p.onProgress(doneItems, total, done.get(), totalBytes, f.getName());
            File target = new File(toDir, f.getName());
            if (sameFile(target, f)) {
                r.skipped++; doneItems++;
                if (p != null) p.onProgress(doneItems, total, done.get(), totalBytes, f.getName());
                continue;
            }
            boolean exists = target.exists();
            if (exists && policy == POLICY_SKIP) {
                r.skipped++; doneItems++;
                if (p != null) p.onProgress(doneItems, total, done.get(), totalBytes, f.getName());
                continue;
            }
            File dst;
            if (exists && policy == POLICY_OVERWRITE) {
                deleteTree(target);
                dst = target;
            } else {
                dst = uniqueDest(toDir, f.getName());
            }
            long sz = f.isDirectory() ? treeSize(f, new int[]{60000}) : f.length();
            boolean ok;
            if (f.renameTo(dst)) {
                done.addAndGet(sz);
                ok = true;
            } else if (copyTree(f, dst, done, p, doneItems, total, totalBytes) && deleteTree(f)) {
                ok = true;
            } else {
                ok = false;
            }
            if (ok) {
                r.ok++;
                r.pairs.add(new File[]{f, dst});
            } else {
                r.fail++;
            }
            doneItems++;
            if (p != null) p.onProgress(doneItems, total, done.get(), totalBytes, f.getName());
        }
        if (p != null) p.onDone(r.ok, r.skipped, r.fail);
        return r;
    }

    /**
     * v1.40：删除增强——先展平统计总数（进度条可显示百分比/剩余），再并发删文件（空闲等待重叠），
     * 最后按后序删目录。进度回调：total==0 表示仍在展平统计（done=已扫描项数）；返回成功删掉的顶层项数。
     */
    static int delete(final List<File> roots, final Progress p) {
        if (roots == null || roots.isEmpty()) {
            if (p != null) p.onDone(0, 0, 0);
            return 0;
        }
        final List<File> files = new ArrayList<>();
        final List<File> dirs = new ArrayList<>();
        final boolean[] existed = new boolean[roots.size()];
        final int[] scanned = {0};
        for (int i = 0; i < roots.size(); i++) {
            File r = roots.get(i);
            if (r == null) continue;
            existed[i] = r.exists();
            if (existed[i]) flattenDelete(r, files, dirs, p, scanned);
        }
        final int total = files.size() + dirs.size();
        if (p != null) p.onStart(total, 0);
        final AtomicInteger next = new AtomicInteger(0);
        final AtomicInteger doneC = new AtomicInteger(0);
        int nThreads = files.size() >= 64 ? DELETE_THREADS : 1;
        if (nThreads > files.size()) nThreads = Math.max(1, files.size());
        if (nThreads <= 1 || files.size() < 64) {
            for (int i = 0; i < files.size(); i++) {
                File f = files.get(i);
                f.delete();
                int d = doneC.incrementAndGet();
                if (p != null) p.onProgress(d, total, 0, 0, f.getName());
            }
        } else {
            final Thread[] ws = new Thread[nThreads];
            for (int t = 0; t < nThreads; t++) {
                Thread w = new Thread(new Runnable() {
                    public void run() {
                        for (;;) {
                            int i = next.getAndIncrement();
                            if (i >= files.size()) break;
                            File f = files.get(i);
                            f.delete();
                            int d = doneC.incrementAndGet();
                            if (p != null) p.onProgress(d, total, 0, 0, f.getName());
                        }
                    }
                }, "fm-del-" + t);
                ws[t] = w;
                w.start();
            }
            for (Thread w : ws) {
                try { w.join(); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            }
        }
        for (int i = 0; i < dirs.size(); i++) {
            File d = dirs.get(i);
            d.delete();
            int dn = doneC.incrementAndGet();
            if (p != null) p.onProgress(dn, total, 0, 0, d.getName());
        }
        int ok = 0;
        for (int i = 0; i < roots.size(); i++) {
            if (!existed[i]) continue;
            File r = roots.get(i);
            if (r != null && !r.exists()) ok++;
        }
        if (p != null) p.onDone(ok, 0, roots.size() - ok);
        return ok;
    }

    /** 撤销上次搬运：复制 → 批量删除复制出来的目标（带进度）；移动 → 把目标搬回源路径。 */
    static int undo(List<File[]> pairs, boolean wasMove, Progress p) {
        if (pairs == null || pairs.isEmpty()) {
            if (p != null) p.onDone(0, 0, 0);
            return 0;
        }
        if (!wasMove) {
            List<File> dsts = new ArrayList<>();
            for (int i = 0; i < pairs.size(); i++) {
                File[] pr = pairs.get(i);
                if (pr != null && pr.length > 1 && pr[1] != null && pr[1].exists()) dsts.add(pr[1]);
            }
            return delete(dsts, p);
        }
        int ok = 0;
        if (p != null) p.onStart(pairs.size(), 0);
        for (int i = 0; i < pairs.size(); i++) {
            File src = pairs.get(i)[0], dst = pairs.get(i)[1];
            if (p != null) p.onProgress(i, pairs.size(), 0, 0, dst.getName());
            if (!dst.exists()) continue;
            File parent = src.getParentFile();
            if (parent == null || !parent.isDirectory()) continue;
            File back = new File(parent, src.getName());
            if (back.exists()) back = uniqueDest(parent, src.getName());
            boolean done = dst.renameTo(back);
            if (!done) done = copyTree(dst, back, new AtomicLong(), null, 0, 1, 0) && deleteTree(dst);
            if (done) ok++;
        }
        if (p != null) p.onDone(ok, 0, pairs.size() - ok);
        return ok;
    }

    /** v1.48：按确切路径复制（src 文件/目录 → dst，要求 dst 不存在）；供「重做」使用。 */
    static boolean copyTo(File src, File dst) {
        if (src == null || dst == null || !src.exists() || dst.exists()) return false;
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) return false;
        return copyTree(src, dst, new AtomicLong(), null, 0, 0, 0);
    }

    static boolean rename(File from, String newName) {
        if (from == null || newName == null || newName.trim().isEmpty() || newName.equals(from.getName())) return false;
        if (newName.contains("/") || newName.contains("\\")) return false;
        File to = new File(from.getParentFile(), newName);
        if (to.exists()) {
            // v1.49 复检：仅改大小写（abc.txt → ABC.txt）时，大小写不敏感卷上 to 会被判成已存在；
            // canonical 相同说明是同一个文件，放行；真正不同的同名文件仍拒绝覆盖。
            boolean same;
            try {
                same = to.getCanonicalPath().equals(from.getCanonicalPath());
            } catch (Throwable t) {
                same = false;
            }
            if (!same) return false;   // v1.47：不覆盖已有同名文件
        }
        return from.renameTo(to);
    }

    static boolean mkdir(File dir, String name) {
        if (dir == null || name == null || name.trim().isEmpty()) return false;
        if (name.contains("/") || name.contains("\\")) return false;
        File d = new File(dir, name);
        if (d.exists()) return false;    // v1.47：同名已存在时明确失败，不当作成功
        return d.mkdirs() || d.isDirectory();
    }

    /** v1.47：新建空文本文件；名字为空 / 非法 / 已存在返回 null。没有扩展名时自动补 .txt。 */
    static File createText(File dir, String name) {
        if (dir == null || !dir.isDirectory()) return null;
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.contains("/") || n.contains("\\") || n.startsWith(".")) return null;
        if (n.indexOf('.') < 0) n = n + ".txt";
        File f = new File(dir, n);
        if (f.exists()) return null;
        FileOutputStream fo = null;
        try {
            fo = new FileOutputStream(f);
            fo.flush();
            return f;
        } catch (Throwable t) {
            return null;
        } finally {
            if (fo != null) try { fo.close(); } catch (Throwable ignored) {}
        }
    }

    /** v1.47：批量重命名模板展开。支持 {n} 序号（按总数位数补零）、{name} 原名（不含扩展名）；原扩展名保留。 */
    static String expandRename(String template, String origName, int index, int count) {
        String base = origName, ext = "";
        int dot = origName.lastIndexOf('.');
        if (dot > 0) { base = origName.substring(0, dot); ext = origName.substring(dot); }
        String t = template == null ? "" : template.trim();
        if (t.isEmpty()) return null;
        if (!t.contains("{n}") && !t.contains("{name}")) {
            // 只写了前缀：自动追加 _序号
            t = t + "_{n}";
        }
        int width = String.valueOf(Math.max(1, count)).length();
        String idx = String.valueOf(index);
        while (idx.length() < width) idx = "0" + idx;
        String out = t.replace("{n}", idx).replace("{name}", base) + ext;
        if (out.contains("/") || out.contains("\\") || out.startsWith(".")) return null;
        return out;
    }

    /**
     * v1.47：批量重命名。返回 {成功数, 失败数}，pairsOut 记录 {旧, 新} 供撤销。
     * 两阶段改名（先全部改成临时名，再改成目标名），避免批量换序时相互覆盖；目标同名时自动追加 (2)。
     */
    static int[] batchRename(List<File> files, String template, List<File[]> pairsOut) {
        int ok = 0, fail = 0;
        if (files == null || files.isEmpty()) return new int[]{0, 0};
        int n = files.size();
        File[] from = new File[n];
        File[] mid = new File[n];
        File[] to = new File[n];
        for (int i = 0; i < n; i++) {
            File f = files.get(i);
            String nm = f == null ? null : expandRename(template, f.getName(), i + 1, n);
            if (nm == null || nm.equals(f.getName())) { fail++; continue; }
            from[i] = f;
            mid[i] = new File(f.getParentFile(), ".fm_rn_" + i + "_" + System.nanoTime());
            to[i] = new File(f.getParentFile(), nm);
        }
        // 阶段 1：挪到临时名
        boolean[] moved = new boolean[n];
        for (int i = 0; i < n; i++) {
            if (from[i] == null) continue;
            if (from[i].renameTo(mid[i])) moved[i] = true;
            else { fail++; from[i] = null; }
        }
        // 计算最终目标：批内互不相同；与目录已有文件冲突时自动加 (2)
        java.util.Set<String> used = new java.util.HashSet<>();
        for (int i = 0; i < n; i++) {
            if (!moved[i]) continue;
            File t = to[i];
            String nm = t.getName();
            if (!used.add(nm) || t.exists()) {
                int dot = nm.lastIndexOf('.');
                String bs = dot > 0 ? nm.substring(0, dot) : nm;
                String ex = dot > 0 ? nm.substring(dot) : "";
                for (int k = 2; k < 10000; k++) {
                    String cand = bs + " (" + k + ")" + ex;
                    if (used.add(cand) && !new File(t.getParentFile(), cand).exists()) {
                        t = new File(t.getParentFile(), cand);
                        nm = cand;
                        break;
                    }
                }
            }
            to[i] = t;
        }
        // 阶段 2：临时名 → 目标名
        for (int i = 0; i < n; i++) {
            if (!moved[i]) continue;
            if (mid[i].renameTo(to[i])) {
                ok++;
                if (pairsOut != null) pairsOut.add(new File[]{from[i], to[i]});
            } else {
                mid[i].renameTo(from[i]);
                fail++;
            }
        }
        return new int[]{ok, fail};
    }

    private static List<File> rootsCache;
    private static long rootsCacheAt;

    /** 可访问的根目录列表（内部存储 + 可能的 SD 卡）。2 秒缓存，避免 onDraw 里反复 listFiles。 */
    static synchronized List<File> roots() {
        long now = android.os.SystemClock.uptimeMillis();
        if (rootsCache != null && now - rootsCacheAt < 2000) return rootsCache;
        List<File> out = new ArrayList<>();
        out.add(new File("/storage/emulated/0"));
        File sd = new File("/storage/sdcard1");
        if (sd.exists() && sd.isDirectory()) out.add(sd);
        File[] st = new File("/storage").listFiles();
        if (st != null) for (File f : st) {
            if (!f.getName().equals("emulated") && !f.getName().equals("self") && f.isDirectory()
                    && !out.contains(f)) out.add(f);
        }
        rootsCache = out;
        rootsCacheAt = now;
        return out;
    }

    /** 磁盘用量：{总, 已用, 可用}。 */
    static long[] disk(File dir) {
        try {
            StatFs s = new StatFs(dir.getAbsolutePath());
            long total = s.getTotalBytes(), avail = s.getAvailableBytes();
            return new long[]{total, Math.max(0, total - avail), avail};
        } catch (Throwable t) {
            return new long[]{0, 0, 0};
        }
    }

    /** v1.47：根目录显示名（内部存储 / TF卡 / TF卡2）。 */
    static String volLabel(List<File> roots, File r) {
        if (roots == null || r == null) return L.t("存储");
        int i = roots.indexOf(r);
        if (i <= 0) return L.t("内部存储");
        return i == 1 ? L.t("TF卡") : L.t("TF卡") + (i + 1);
    }

    /** 一个存储卷的容量快照（内部存储 + TF 卡，用于顶栏/概览的剩余容量可视化）。 */
    static final class Vol {
        final File root;
        final String name;      // 内部存储 / TF卡
        final long total, used, avail;

        Vol(File root, String name, long[] dk) {
            this.root = root;
            this.name = name;
            this.total = dk[0];
            this.used = dk[1];
            this.avail = dk[2];
        }

        /** 已用比例 0..1。 */
        float usedFrac() {
            return total > 0 ? Math.max(0f, Math.min(1f, used / (float) total)) : 0f;
        }

        /** 使用率配色：<75% 蓝、≥75% 橙、≥90% 红（与概览页阈值一致）。 */
        int color() {
            float f = usedFrac();
            return f >= 0.90f ? Ui.BTN_DANGER : (f >= 0.75f ? Ui.MARK : Ui.BTN_PRIMARY);
        }
    }

    private static List<Vol> volCache;
    private static long volCacheAt;

    /** 存储卷列表：内部存储在前、TF 卡在后（未挂载/读不到容量的跳过）。1.5 秒缓存，可放心在 onDraw 里调。 */
    static synchronized List<Vol> volumes() {
        long now = android.os.SystemClock.uptimeMillis();
        if (volCache != null && now - volCacheAt < 1500) return volCache;
        List<Vol> out = new ArrayList<>();
        List<File> rs = roots();
        for (int i = 0; i < rs.size(); i++) {
            File r = rs.get(i);
            long[] dk = disk(r);
            if (dk[0] <= 0) continue;
            out.add(new Vol(r, i == 0 ? L.t("内部存储") : (i == 1 ? L.t("TF卡") : L.t("TF卡") + (i + 1)), dk));
            if (i >= 1) break;   // 只展示 内部存储 + 第一张外置卡
        }
        volCache = out;
        volCacheAt = now;
        return out;
    }

    /** dir 所在的存储卷下标；不在任何卷内返回 -1。 */
    static int volIndex(List<Vol> vols, File dir) {
        if (vols == null || dir == null) return -1;
        String ap = dir.getAbsolutePath();
        for (int i = 0; i < vols.size(); i++) {
            String rp = vols.get(i).root.getAbsolutePath();
            if (ap.equals(rp) || ap.startsWith(rp + "/")) return i;
        }
        return -1;
    }

    /** 紧凑容量文本：12.4G / 860M / 512K（顶栏空间小，不带 B 和多余小数）。 */
    static String capText(long n) {
        if (n >= 1024L * 1024 * 1024) {
            double g = n / (1024.0 * 1024 * 1024);
            return g >= 100 ? String.format(Locale.ROOT, "%.0fG", g) : String.format(Locale.ROOT, "%.1fG", g);
        }
        if (n >= 1024L * 1024) return String.format(Locale.ROOT, "%.0fM", n / (1024.0 * 1024));
        return String.format(Locale.ROOT, "%.0fK", n / 1024.0);
    }

    /** 顶栏容量文案（剩余 + 总容量）：0 =「剩 21.4G / 共 116G」 1 =「剩21.4G/116G」 2 =「21.4G/116G」。 */
    static String capPair(long avail, long total, int mode) {
        String a = capText(avail), t = capText(total);
        if (mode == 0) return L.t("剩 ") + a + L.t(" / 共 ") + t;
        if (mode == 1) return L.t("剩") + a + "/" + t;
        return a + "/" + t;
    }

    /** 当前目录内递归搜索文件名（深度 ≤ 8 层，最多 2.5 万节点 / 300 结果）。 */
    static List<File> search(File root, String q, boolean includeHidden, int maxResults) {
        return search(root, q, includeHidden, maxResults, null);
    }

    /** v1.47：带边界标记的搜索。flags[0]=1 结果达到上限 / 遍历预算用尽（结果可能不全）。 */
    static List<File> search(File root, String q, boolean includeHidden, int maxResults, int[] flags) {
        List<File> out = new ArrayList<>();
        if (root == null || q == null) return out;
        final String needle = q.toLowerCase(Locale.ROOT);
        int[] budget = {25000};
        walkSearch(root, needle, includeHidden, out, maxResults, 8, budget);
        if (flags != null && flags.length > 0 && (out.size() >= maxResults || budget[0] <= 0)) flags[0] = 1;
        return out;
    }

    private static void walkSearch(File dir, String needle, boolean includeHidden,
                                   List<File> out, int max, int depth, int[] budget) {
        if (depth < 0 || out.size() >= max || budget[0] <= 0) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (out.size() >= max || --budget[0] <= 0) return;
            String n = k.getName();
            if (!includeHidden && n.startsWith(".")) continue;
            if (n.toLowerCase(Locale.ROOT).contains(needle)) out.add(k);
            if (k.isDirectory()) walkSearch(k, needle, includeHidden, out, max, depth - 1, budget);
        }
    }

    /** 全盘找大文件（> minBytes），按大小降序，最多 maxResults 个，限时 budgetMs。 */
    static List<File> findLarge(File root, long minBytes, int maxResults, long budgetMs) {
        List<File> roots = new ArrayList<>();
        if (root != null) roots.add(root);
        return findLarge(roots, minBytes, maxResults, budgetMs, null);
    }

    /** v1.47：可指定多个扫描根（内部存储 / TF卡 / 全部）。flags[0]=1 达到结果上限，flags[1]=1 超时提前结束。 */
    static List<File> findLarge(List<File> roots, long minBytes, int maxResults, long budgetMs, int[] flags) {
        List<File> out = new ArrayList<>();
        if (roots == null || roots.isEmpty()) return out;
        long deadline = System.currentTimeMillis() + budgetMs;
        int[] budget = {40000};
        for (int i = 0; i < roots.size() && budget[0] > 0 && System.currentTimeMillis() <= deadline; i++) {
            File r = roots.get(i);
            if (r != null && r.isDirectory()) walkLarge(r, minBytes, out, 8, budget, deadline);
        }
        boolean timeout = System.currentTimeMillis() > deadline || budget[0] <= 0;
        Collections.sort(out, new Comparator<File>() {
            public int compare(File a, File b) {
                return Long.compare(b.length(), a.length());
            }
        });
        if (flags != null && flags.length > 0) {
            if (out.size() >= maxResults) flags[0] = 1;
            if (flags.length > 1 && timeout) flags[1] = 1;
        }
        if (out.size() > maxResults) return new ArrayList<>(out.subList(0, maxResults));
        return out;
    }

    private static void walkLarge(File dir, long min, List<File> out, int depth, int[] budget, long deadline) {
        if (depth < 0 || budget[0] <= 0 || System.currentTimeMillis() > deadline) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (--budget[0] <= 0 || System.currentTimeMillis() > deadline) return;
            if (k.isDirectory()) walkLarge(k, min, out, depth - 1, budget, deadline);
            else if (k.length() >= min) out.add(k);
        }
    }

    static final Comparator<File> SORT_NAME = new Comparator<File>() {
        public int compare(File a, File b) {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            return a.getName().compareToIgnoreCase(b.getName());
        }
    };
    static final Comparator<File> SORT_SIZE = new Comparator<File>() {
        public int compare(File a, File b) {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            return Long.compare(b.length(), a.length());
        }
    };
    static final Comparator<File> SORT_TIME = new Comparator<File>() {
        public int compare(File a, File b) {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            return Long.compare(b.lastModified(), a.lastModified());
        }
    };

    static String sizeText(long n) {
        if (n < 1024) return n + "B";
        if (n < 1024 * 1024) return (n / 1024) + "KB";
        if (n < 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1fMB", n / (1024.0 * 1024));
        return String.format(Locale.ROOT, "%.2fGB", n / (1024.0 * 1024 * 1024));
    }

    static String sizeText(File f) {
        if (f.isDirectory()) return L.t("<目录>");
        return sizeText(f.length());
    }

    static String timeText(long ms) {
        try {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(new Date(ms));
        } catch (Throwable t) {
            return "-";
        }
    }


    /** v1.46：顶栏位置面包屑（上下屏共用同一格式）：“内部存储 > AAA_Test  ·  12 项” / “TF卡 · 共 8 项”。 */
    static String crumb(File dir, int count) {
        if (dir == null) return "";
        String ap = dir.getAbsolutePath();
        List<File> roots = roots();
        String rootName = null, rel = null;
        if (!roots.isEmpty()) {
            String r0 = roots.get(0).getAbsolutePath();
            if (ap.equals(r0)) {
                rootName = L.t("内部存储");
                rel = "";
            } else if (ap.startsWith(r0 + "/")) {
                rootName = L.t("内部存储");
                rel = ap.substring(r0.length() + 1);
            }
        }
        if (rootName == null) {
            for (int i = 1; i < roots.size(); i++) {
                String rp = roots.get(i).getAbsolutePath();
                if (ap.equals(rp) || ap.startsWith(rp + "/")) {
                    rootName = i == 1 ? L.t("TF卡") : L.t("TF卡") + (i + 1);
                    rel = ap.substring(rp.length());
                    break;
                }
            }
        }
        if (rootName == null) return ap;
        if (rel.isEmpty()) return rootName + L.t(" · 共 ") + count + L.t(" 项");
        String[] seg = rel.split("/");
        StringBuilder sb = new StringBuilder(rootName);
        int start = Math.max(0, seg.length - 3);
        if (start > 0) sb.append(" > …");
        for (int i = start; i < seg.length; i++) {
            if (!seg[i].isEmpty()) sb.append(" > ").append(seg[i]);
        }
        sb.append("  ·  ").append(count).append(L.t(" 项"));
        return sb.toString();
    }
}
