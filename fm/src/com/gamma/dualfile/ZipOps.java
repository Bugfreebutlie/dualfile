package com.gamma.dualfile;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * ZIP 解压 / 压缩（v1.36）：只用系统自带 java.util.zip，无第三方库。
 * 解压：自动探测文件名编码（UTF-8 失败回退 GBK）、防 zip-slip 路径穿越、同名策略（改名/跳过/覆盖）、
 *   写 .part 临时文件成功后再改名、取消/失败时清理 .part 与本次新建的空目录。
 * 压缩：流式写 <名>.zip.part 后改名，空目录也写入目录项；取消/失败删除 .part。
 */
final class ZipOps {

    interface Progress { void onProgress(int done, int total, long doneBytes, long totalBytes, String name); }
    interface Cancel { boolean cancelled(); }

    static final class Info { int entries; long unpacked; String charset = "UTF-8"; String error; boolean cancelled; }
    static final class Result {
        int ok, skipped, fail;
        long bytes;
        boolean cancelled;
        String error;
        // v1.47：供撤销使用——本次新建的文件 / 新建的目录；overwrote 表示覆盖过已有文件（不可完整撤销）
        final List<File> created = new ArrayList<>();
        final List<File> madeDirs = new ArrayList<>();
        boolean overwrote;
    }

    private ZipOps() {}

    /** 去掉 .zip 后缀得到的同名文件夹名（空/非法时回落 "解压"）。 */
    static String folderNameOf(String zipName) {
        String s = zipName == null ? "" : zipName.trim();
        if (s.toLowerCase(Locale.ROOT).endsWith(".zip")) s = s.substring(0, s.length() - 4);
        s = s.trim();
        while (s.endsWith(".")) s = s.substring(0, s.length() - 1).trim();
        if (s.isEmpty()) s = L.t("解压");
        return s;
    }

    /** 探测压缩包文件名编码：先 UTF-8，出现替换符或异常则回退 GBK。 */
    private static Charset detect(File zip) {
        Charset utf = StandardCharsets.UTF_8;
        ZipFile zf = null;
        try {
            zf = new ZipFile(zip, utf);
            Enumeration<? extends ZipEntry> en = zf.entries();
            int n = 0;
            boolean bad = false;
            while (en.hasMoreElements() && n < 400) {
                ZipEntry ze = en.nextElement();
                String nm = ze.getName();
                if (nm == null || nm.indexOf('\uFFFD') >= 0) { bad = true; break; }
                n++;
            }
            if (!bad) return utf;
        } catch (Throwable ignored) {
        } finally {
            if (zf != null) try { zf.close(); } catch (Throwable ignored) {}
        }
        try { return Charset.forName("GBK"); } catch (Throwable t) { return utf; }
    }

    /** 读取压缩包概况：条目数、解压后总大小、编码。 */
    static Info inspect(File zip) { return inspect(zip, null); }

    /** v1.39：可取消的概况读取（大包 / TF 卡上在后台线程调用，避免主线程卡死）。 */
    static Info inspect(File zip, Cancel cancel) {
        Info in = new Info();
        ZipFile zf = null;
        try {
            Charset cs = detect(zip);
            in.charset = cs.name();
            zf = new ZipFile(zip, cs);
            Enumeration<? extends ZipEntry> en = zf.entries();
            int n = 0;
            while (en.hasMoreElements()) {
                if ((++n & 255) == 0 && isCancelled(cancel)) { in.cancelled = true; break; }
                ZipEntry ze = en.nextElement();
                in.entries++;
                if (!ze.isDirectory()) in.unpacked += Math.max(0, ze.getSize());
            }
        } catch (Throwable t) {
            in.error = msgOf(t);
        } finally {
            if (zf != null) try { zf.close(); } catch (Throwable ignored) {}
        }
        return in;
    }

    /** 解压前预检：目标目录里已存在的同名文件数（只数文件），sampleOut[0] 带回第一个样例名。 */
    static int countConflicts(File zip, File destDir, String charsetName, String[] sampleOut) {
        return countConflicts(zip, destDir, charsetName, sampleOut, null);
    }

    /** v1.39：优化预检——目标目录不存在直接 0；按父目录缓存 list 结果，避免 20 万次逐条 stat（TF 卡上不再卡死）。 */
    static int countConflicts(File zip, File destDir, String charsetName, String[] sampleOut, Cancel cancel) {
        int n = 0;
        if (zip == null || destDir == null || !destDir.isDirectory()) return 0;
        ZipFile zf = null;
        try {
            zf = new ZipFile(zip, charsetOf(charsetName));
            Map<String, Set<String>> cache = new HashMap<>();
            int seen = 0;
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                if ((++seen & 255) == 0 && isCancelled(cancel)) break;
                ZipEntry ze = en.nextElement();
                if (ze.isDirectory()) continue;
                String name = cleanName(ze.getName());
                if (name == null || name.endsWith("/")) continue;
                int slash = name.lastIndexOf('/');
                String prel = slash < 0 ? "" : name.substring(0, slash);
                String base = slash < 0 ? name : name.substring(slash + 1);
                if (base.isEmpty()) continue;
                Set<String> names = cache.get(prel);
                if (names == null) {
                    names = new HashSet<>();
                    File pd = prel.isEmpty() ? destDir : new File(destDir, prel);
                    if (pd.isDirectory()) {
                        File[] kids = pd.listFiles();
                        if (kids != null) for (File k : kids) names.add(k.getName());
                    }
                    cache.put(prel, names);
                }
                if (names.contains(base)) {
                    File t = prel.isEmpty() ? new File(destDir, base) : new File(new File(destDir, prel), base);
                    if (t.exists() && !t.isDirectory()) {
                        n++;
                        if (sampleOut != null && sampleOut.length > 0
                                && (sampleOut[0] == null || sampleOut[0].isEmpty())) {
                            sampleOut[0] = t.getName();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (zf != null) try { zf.close(); } catch (Throwable ignored) {}
        }
        return n;
    }

    /** 解压到 destDir；policy 为 FileOps.POLICY_RENAME / POLICY_SKIP / POLICY_OVERWRITE。 */
    static Result extract(File zip, File destDir, int policy, String charsetName, long totalBytesHint,
                          Progress pg, Cancel cancel) {
        Result r = new Result();
        ZipFile zf = null;
        List<File> madeDirs = r.madeDirs;
        boolean completed = false;
        try {
            zf = new ZipFile(zip, charsetOf(charsetName));
            boolean freshDest = false;   // v1.40：目标目录是本次新建的 → 内部无旧文件，免逐条 exists 查询
            if (destDir.exists()) {
                if (!destDir.isDirectory()) { r.error = L.t("目标位置已有同名文件"); r.fail = 1; return r; }
            } else if (!mkdirsTracked(destDir, madeDirs)) {
                r.error = L.t("无法创建目标目录"); r.fail = 1; return r;
            } else {
                freshDest = true;
            }
            Set<String> ensuredParents = new HashSet<>();
            int totalEntries = zf.size();
            if (totalEntries <= 0) totalEntries = 1;
            if (freshDest && totalEntries >= 64) {   // v1.40：新目录 + 多条目 → 并行写快路径
                try { zf.close(); } catch (Throwable ignored) {}
                zf = null;
                return extractParallel(zip, destDir, charsetName, totalEntries, totalBytesHint, pg, cancel, madeDirs);
            }
            byte[] buf = new byte[262144];   // v1.40：256KB 缓冲，减少大文件写系统调用
            int done = 0;
            long written = 0;
            if (pg != null) pg.onProgress(0, totalEntries, 0, Math.max(0, totalBytesHint), "");
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                if (isCancelled(cancel)) { r.cancelled = true; break; }
                ZipEntry ze = en.nextElement();
                String raw = ze.getName();
                String name = cleanName(raw);
                if (name == null) { r.fail++; done++; continue; }
                boolean dirEntry = ze.isDirectory() || (raw != null && raw.endsWith("/")) || name.endsWith("/");
                String rel = name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
                if (rel.isEmpty()) { done++; continue; }
                // cleanName 已剔除 .. 与开头 /，直接拼在 destDir 下不会越界（v1.39：去掉逐条 getCanonicalPath，TF 卡上快很多）
                File target = new File(destDir, rel);
                if (dirEntry) {
                    if (!target.exists()) mkdirsTracked(target, madeDirs);
                    done++;
                    continue;
                }
                File parent = target.getParentFile();
                if (parent != null) {
                    String pa = parent.getAbsolutePath();
                    if (!ensuredParents.contains(pa)) {
                        if (!parent.exists()) mkdirsTracked(parent, madeDirs);
                        ensuredParents.add(pa);
                    }
                }
                File out = target;
                boolean exists = !freshDest && target.exists();
                if (exists && target.isDirectory()) { r.fail++; done++; continue; }
                if (exists) {
                    if (policy == FileOps.POLICY_SKIP) {
                        r.skipped++;
                        done++;
                        if (pg != null) pg.onProgress(done, totalEntries, written, Math.max(0, totalBytesHint), rel);
                        continue;
                    }
                    if (policy == FileOps.POLICY_RENAME) {
                        out = uniqueName(parent, target.getName());
                        exists = false;   // uniqueName 保证新名字不存在
                    }
                }
                // v1.40：新文件直接写目标，省掉 .part + rename 两次元数据操作（TF/exFAT 上每文件都是同步开销）；
                // 覆盖已有文件才走 .part 写完再替换，避免中途取消把原文件弄坏。
                boolean useTemp = exists;
                File part = useTemp ? new File(parent, out.getName() + ".part") : out;
                InputStream in = null;
                FileOutputStream fos = null;
                boolean copied = false;
                boolean stopped = false;
                long got = 0;
                try {
                    in = zf.getInputStream(ze);
                    fos = new FileOutputStream(part);
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (isCancelled(cancel)) { stopped = true; break; }
                        fos.write(buf, 0, n);
                        got += n;
                        written += n;
                        if (pg != null) pg.onProgress(done, totalEntries, written, Math.max(0, totalBytesHint), rel);
                    }
                    if (!stopped) { fos.flush(); fos.close(); fos = null; copied = true; }
                } catch (Throwable t) {
                    r.fail++;
                    if (r.error == null) r.error = msgOf(t);
                } finally {
                    if (in != null) try { in.close(); } catch (Throwable ignored) {}
                    if (fos != null) try { fos.close(); } catch (Throwable ignored) {}
                }
                if (stopped) { part.delete(); r.cancelled = true; break; }
                if (!copied) { part.delete(); done++; continue; }
                if (useTemp) {
                    if (out.exists()) out.delete();
                    if (!part.renameTo(out)) {
                        part.delete();
                        r.fail++;
                        done++;
                        continue;
                    }
                }
                r.ok++;
                r.bytes += got;
                if (useTemp) r.overwrote = true; else r.created.add(out);
                // 不再逐个 setLastModified：FUSE 上每次改时间戳都是额外同步/媒体库更新，大包解压很拖速度
                done++;
                if (pg != null) pg.onProgress(done, totalEntries, written, Math.max(0, totalBytesHint), rel);
            }
            completed = true;
        } catch (Throwable t) {
            r.error = msgOf(t);
            r.fail = Math.max(1, r.fail);
        } finally {
            if (zf != null) try { zf.close(); } catch (Throwable ignored) {}
        }
        if (!completed || r.cancelled) pruneEmpty(madeDirs);
        return r;
    }

    /**
     * v1.40：并行解压快路径（仅用于本次新建的目标目录）：主线程顺序读 ZIP 并把小文件解到内存，
     * 落盘交给 4 个后台线程并发 create/write/close——FUSE/MediaProvider 每次建文件都有固定延迟，
     * 并发可把等待重叠；大文件仍在主线程流式写。队列 48、单项 ≤256KB，内存占用有界。
     */
    private static Result extractParallel(final File zip, final File destDir, final String charsetName,
                                          final int totalEntries, final long totalBytesHint,
                                          final Progress pg, final Cancel cancel, final List<File> madeDirs) {
        final Result r = new Result();
        final int THREADS = 4;
        final int SMALL_MAX = 256 * 1024;
        final Charset cs = charsetOf(charsetName);
        final Object lock = new Object();
        final Set<String> pending = new HashSet<>();
        final AtomicInteger doneC = new AtomicInteger(0), okC = new AtomicInteger(0), failC = new AtomicInteger(0);
        final AtomicLong bytesC = new AtomicLong(0);
        final String[] lastErr = {null};
        final byte[] buf = new byte[262144];
        final ThreadPoolExecutor pool = new ThreadPoolExecutor(THREADS, THREADS, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(48), new ThreadFactory() {
                    public Thread newThread(Runnable run) {
                        Thread t = new Thread(run, "fm-unzip-w");
                        t.setDaemon(true);
                        return t;
                    }
                }, new ThreadPoolExecutor.CallerRunsPolicy());
        ZipFile zf = null;
        long lastPg = 0;
        try {
            zf = new ZipFile(zip, cs);
            if (pg != null) pg.onProgress(0, totalEntries, 0, Math.max(0, totalBytesHint), "");
            Set<String> ensuredParents = new HashSet<>();
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                if (isCancelled(cancel)) { r.cancelled = true; break; }
                ZipEntry ze = en.nextElement();
                String raw = ze.getName();
                String name = cleanName(raw);
                if (name == null) { failC.incrementAndGet(); doneC.incrementAndGet(); continue; }
                boolean dirEntry = ze.isDirectory() || (raw != null && raw.endsWith("/")) || name.endsWith("/");
                String rel = name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
                if (rel.isEmpty()) { doneC.incrementAndGet(); continue; }
                File target = new File(destDir, rel);
                if (dirEntry) {
                    if (!target.exists()) mkdirsTracked(target, madeDirs);
                    doneC.incrementAndGet();
                    continue;
                }
                File parent = target.getParentFile();
                if (parent != null) {
                    String pa = parent.getAbsolutePath();
                    if (!ensuredParents.contains(pa)) {
                        if (!parent.exists()) mkdirsTracked(parent, madeDirs);
                        ensuredParents.add(pa);
                    }
                }
                long sz = ze.getSize();
                // 等前一个同名条目的写入结束（防止 zip 内重名条目并发写同一路径）
                boolean waitDup = false;
                synchronized (lock) { waitDup = pending.contains(rel); }
                if (waitDup) {
                    synchronized (lock) {
                        while (pending.contains(rel) && !isCancelled(cancel)) {
                            try { lock.wait(30); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                        }
                    }
                }
                if (isCancelled(cancel)) { r.cancelled = true; break; }
                if (sz >= 0 && sz <= SMALL_MAX) {
                    final byte[] data = new byte[(int) sz];
                    InputStream in = null;
                    int got = 0;
                    boolean stopped = false;
                    try {
                        in = zf.getInputStream(ze);
                        int n;
                        while (got < data.length && (n = in.read(data, got, data.length - got)) > 0) {
                            got += n;
                            if (isCancelled(cancel)) { stopped = true; break; }
                        }
                    } catch (Throwable t) {
                        failC.incrementAndGet();
                        doneC.incrementAndGet();
                        synchronized (lastErr) {
                            if (lastErr[0] == null) lastErr[0] = L.t("读取失败：") + rel + "（" + msgOf(t) + "）";
                        }
                        continue;
                    } finally {
                        if (in != null) try { in.close(); } catch (Throwable ignored) {}
                    }
                    if (stopped || isCancelled(cancel)) { r.cancelled = true; break; }
                    if (got != data.length) {
                        failC.incrementAndGet();
                        doneC.incrementAndGet();
                        synchronized (lastErr) {
                            if (lastErr[0] == null) lastErr[0] = L.t("读取失败：") + rel + L.t("（数据不完整）");
                        }
                        continue;
                    }
                    final String frel = rel;
                    synchronized (lock) { pending.add(frel); }
                    pool.execute(new Runnable() {
                        public void run() {
                            boolean ok = false;
                            String err = null;
                            File out = null;
                            if (!isCancelled(cancel)) {
                                out = new File(destDir, frel);
                                FileOutputStream fos = null;
                                try {
                                    fos = new FileOutputStream(out);
                                    int off = 0;
                                    boolean cut = false;
                                    while (off < data.length) {
                                        if (isCancelled(cancel)) { cut = true; break; }
                                        int n = Math.min(65536, data.length - off);
                                        fos.write(data, off, n);
                                        off += n;
                                    }
                                    fos.flush();
                                    fos.close();
                                    fos = null;
                                    if (cut) out.delete(); else ok = true;
                                } catch (Throwable t) {
                                    err = msgOf(t);
                                    if (fos != null) try { fos.close(); } catch (Throwable ignored) {}
                                    out.delete();
                                }
                            }
                            synchronized (lock) { pending.remove(frel); lock.notifyAll(); }
                            if (ok) {
                                okC.incrementAndGet();
                                bytesC.addAndGet(data.length);
                                synchronized (lock) { r.created.add(out); }
                            } else if (err != null) {
                                failC.incrementAndGet();
                                synchronized (lastErr) {
                                    if (lastErr[0] == null) lastErr[0] = L.t("写入失败：") + frel + "（" + err + "）";
                                }
                            }
                            doneC.incrementAndGet();
                        }
                    });
                    long now = android.os.SystemClock.uptimeMillis();
                    if (pg != null && now - lastPg >= 120) {
                        lastPg = now;
                        pg.onProgress(doneC.get(), totalEntries, bytesC.get(), Math.max(0, totalBytesHint), rel);
                    }
                } else {
                    // 大文件 / 未知大小：主线程流式直接写（其他小文件仍在后台并行写）
                    synchronized (lock) { pending.add(rel); }
                    InputStream in = null;
                    FileOutputStream fos = null;
                    boolean copied = false, stopped = false;
                    long got = 0;
                    try {
                        in = zf.getInputStream(ze);
                        fos = new FileOutputStream(target);
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            if (isCancelled(cancel)) { stopped = true; break; }
                            fos.write(buf, 0, n);
                            got += n;
                            long now = android.os.SystemClock.uptimeMillis();
                            if (pg != null && now - lastPg >= 120) {
                                lastPg = now;
                                pg.onProgress(doneC.get(), totalEntries, bytesC.get() + got,
                                        Math.max(0, totalBytesHint), rel);
                            }
                        }
                        if (!stopped) { fos.flush(); fos.close(); fos = null; copied = true; }
                    } catch (Throwable t) {
                        failC.incrementAndGet();
                        synchronized (lastErr) {
                            if (lastErr[0] == null) lastErr[0] = L.t("写入失败：") + rel + "（" + msgOf(t) + "）";
                        }
                    } finally {
                        if (in != null) try { in.close(); } catch (Throwable ignored) {}
                        if (fos != null) try { fos.close(); } catch (Throwable ignored) {}
                    }
                    synchronized (lock) { pending.remove(rel); lock.notifyAll(); }
                    if (stopped) { target.delete(); doneC.incrementAndGet(); r.cancelled = true; break; }
                    if (copied) {
                        okC.incrementAndGet();
                        bytesC.addAndGet(got);
                        r.created.add(target);
                    } else {
                        target.delete();
                    }
                    doneC.incrementAndGet();
                }
            }
        } catch (Throwable t) {
            synchronized (lastErr) {
                if (lastErr[0] == null) lastErr[0] = msgOf(t);
            }
        } finally {
            if (zf != null) try { zf.close(); } catch (Throwable ignored) {}
            pool.shutdown();
            try {
                if (!pool.awaitTermination(300, TimeUnit.SECONDS)) pool.shutdownNow();
            } catch (InterruptedException e) {
                pool.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        r.ok = okC.get();
        r.fail = failC.get();
        r.bytes = bytesC.get();
        synchronized (lastErr) { r.error = lastErr[0]; }
        if (pg != null) pg.onProgress(doneC.get(), totalEntries, bytesC.get(), Math.max(0, totalBytesHint), "");
        if (r.cancelled || r.error != null) pruneEmpty(madeDirs);
        return r;
    }

    /** v1.47：撤销解压——删除本次新建的文件并清理新建的空目录，返回删掉的文件数。覆盖过旧文件的无法恢复。 */
    static int removeCreated(Result r) {
        int ok = 0;
        if (r == null) return 0;
        for (int i = r.created.size() - 1; i >= 0; i--) {
            File f = r.created.get(i);
            try {
                if (f != null && f.isFile() && f.delete()) ok++;
            } catch (Throwable ignored) {
            }
        }
        try { pruneEmpty(r.madeDirs); } catch (Throwable ignored) {}
        return ok;
    }

    private static final class Ctx {
        ZipOutputStream zos;
        byte[] buf;
        Progress pg;
        Cancel cancel;
        String outAbs, partAbs;
        int totalFiles, done;
        long totalBytes, written;
        Result r;
        boolean cancelled, failed;
    }

    /** 把 src 列表（文件 / 文件夹）压缩成 outZip（UTF-8 文件名）。 */
    static Result compress(List<File> src, File outZip, Progress pg, Cancel cancel) {
        Result r = new Result();
        if (src == null || src.isEmpty() || outZip == null) { r.error = L.t("没有选中项"); r.fail = 1; return r; }
        File parent = outZip.getParentFile();
        if (parent == null) { r.error = L.t("输出位置无效"); r.fail = 1; return r; }
        if (!parent.exists() && !parent.mkdirs()) { r.error = L.t("无法写入目标目录"); r.fail = 1; return r; }
        File part = new File(parent, outZip.getName() + ".part");
        final int[] cnt = {0};
        final long[] bytes = {0};
        for (File s : src) countTree(s, cnt, bytes);
        int totalFiles = Math.max(1, cnt[0]);
        long totalBytes = bytes[0];
        ZipOutputStream zos = null;
        boolean ok = false;
        try {
            FileOutputStream fos = new FileOutputStream(part);
            zos = new ZipOutputStream(new BufferedOutputStream(fos, 1 << 16), StandardCharsets.UTF_8);
            zos.setLevel(Deflater.DEFAULT_COMPRESSION);
            Ctx ctx = new Ctx();
            ctx.zos = zos;
            ctx.buf = new byte[65536];
            ctx.pg = pg;
            ctx.cancel = cancel;
            ctx.outAbs = outZip.getAbsolutePath();
            ctx.partAbs = part.getAbsolutePath();
            ctx.totalFiles = totalFiles;
            ctx.totalBytes = totalBytes;
            ctx.r = r;
            if (pg != null) pg.onProgress(0, totalFiles, 0, totalBytes, "");
            for (File s : src) {
                if (ctx.cancelled || ctx.failed) break;
                if (s == null || !s.exists()) continue;
                if (s.getAbsolutePath().equals(ctx.outAbs) || s.getAbsolutePath().equals(ctx.partAbs)) continue;
                String rel = s.getName();
                if (s.isDirectory()) addTree(ctx, s, rel);
                else addFile(ctx, s, rel);
            }
            if (!ctx.cancelled && !ctx.failed) {
                zos.finish();
                zos.close();
                zos = null;
                if (outZip.exists()) outZip.delete();
                if (part.renameTo(outZip)) {
                    ok = true;
                    r.bytes = outZip.length();
                } else {
                    r.error = L.t("无法生成压缩包");
                    r.fail = Math.max(1, r.fail);
                }
            }
            if (ctx.cancelled) r.cancelled = true;
        } catch (Throwable t) {
            r.error = msgOf(t);
            r.fail = Math.max(1, r.fail);
        } finally {
            if (zos != null) try { zos.close(); } catch (Throwable ignored) {}
            if (!ok) part.delete();
        }
        return r;
    }

    private static void addFile(Ctx ctx, File f, String rel) {
        if (ctx.cancelled || ctx.failed) return;
        if (isCancelled(ctx.cancel)) { ctx.cancelled = true; return; }
        FileInputStream in = null;
        try {
            ctx.zos.putNextEntry(new ZipEntry(rel));
            in = new FileInputStream(f);
            int n;
            while ((n = in.read(ctx.buf)) > 0) {
                if (isCancelled(ctx.cancel)) { ctx.cancelled = true; break; }
                ctx.zos.write(ctx.buf, 0, n);
                ctx.written += n;
                if (ctx.pg != null) ctx.pg.onProgress(ctx.done, ctx.totalFiles, ctx.written, ctx.totalBytes, rel);
            }
            if (!ctx.cancelled) ctx.zos.closeEntry();
        } catch (Throwable t) {
            ctx.failed = true;
            ctx.r.error = L.t("读取失败：") + f.getName() + "（" + msgOf(t) + "）";
            ctx.r.fail = Math.max(1, ctx.r.fail);
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
        if (!ctx.cancelled && !ctx.failed) {
            ctx.done++;
            ctx.r.ok++;
            if (ctx.pg != null) ctx.pg.onProgress(ctx.done, ctx.totalFiles, ctx.written, ctx.totalBytes, rel);
        }
    }

    private static void addTree(Ctx ctx, File dir, String rel) {
        if (ctx.cancelled || ctx.failed) return;
        if (isCancelled(ctx.cancel)) { ctx.cancelled = true; return; }
        File[] kids = dir.listFiles();
        if (kids == null || kids.length == 0) {
            try {
                ctx.zos.putNextEntry(new ZipEntry(rel + "/"));
                ctx.zos.closeEntry();
            } catch (Throwable t) {
                ctx.failed = true;
                ctx.r.error = L.t("写入失败：") + rel + "（" + msgOf(t) + "）";
                ctx.r.fail = Math.max(1, ctx.r.fail);
            }
            return;
        }
        for (File k : kids) {
            if (ctx.cancelled || ctx.failed) return;
            String abs = k.getAbsolutePath();
            if (abs.equals(ctx.outAbs) || abs.equals(ctx.partAbs)) continue;
            String cr = rel + "/" + k.getName();
            if (k.isDirectory()) addTree(ctx, k, cr);
            else addFile(ctx, k, cr);
        }
    }

    /** 压缩冲突自动改名：name.zip → name (2).zip。 */
    static File uniqueName(File parent, String name) {
        String base = name, ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) { base = name.substring(0, dot); ext = name.substring(dot); }
        for (int k = 2; k < 10000; k++) {
            File f = new File(parent, base + " (" + k + ")" + ext);
            if (!f.exists()) return f;
        }
        return new File(parent, base + " (" + System.nanoTime() + ")" + ext);
    }

    /** 压缩输入层默认文件名：单个项目用其名（文件去后缀）；多个用当前目录名。 */
    static String defaultZipName(List<File> picks, File dir) {
        String base;
        if (picks != null && picks.size() == 1) {
            String n = picks.get(0).getName();
            if (!picks.get(0).isDirectory()) {
                int dot = n.lastIndexOf('.');
                if (dot > 0) n = n.substring(0, dot);
            }
            base = n;
        } else {
            base = dir == null ? "" : dir.getName();
            if (base.isEmpty() || "0".equals(base)) base = L.t("压缩包");
        }
        base = base == null ? "" : base.trim();
        if (base.isEmpty()) base = L.t("压缩包");
        return base + ".zip";
    }

    /* ---------- 内部小工具 ---------- */

    private static void countTree(File f, int[] cnt, long[] bytes) {
        if (f == null) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids == null) return;
            for (File k : kids) countTree(k, cnt, bytes);
        } else {
            cnt[0]++;
            bytes[0] += Math.max(0, f.length());
        }
    }

    /** 清洗压缩包内条目名：反斜杠转 /，去掉开头 /；空名或含 .. 的非法路径返回 null。 */
    private static String cleanName(String raw) {
        if (raw == null) return null;
        String s = raw.replace('\\', '/');
        while (s.startsWith("/")) s = s.substring(1);
        if (s.isEmpty()) return null;
        for (String seg : s.split("/")) {
            if (seg.equals("..")) return null;
        }
        return s;
    }

    private static boolean isCancelled(Cancel c) {
        try { return c != null && c.cancelled(); } catch (Throwable t) { return false; }
    }

    private static Charset charsetOf(String name) {
        try { return Charset.forName(name == null || name.isEmpty() ? "UTF-8" : name); }
        catch (Throwable t) { return StandardCharsets.UTF_8; }
    }

    private static boolean mkdirsTracked(File dir, List<File> made) {
        if (dir == null) return false;
        if (dir.exists()) return dir.isDirectory();
        File p = dir.getParentFile();
        if (p != null && !p.exists()) mkdirsTracked(p, made);
        boolean ok = dir.mkdir() || dir.isDirectory();
        if (ok && !made.contains(dir)) made.add(dir);
        return ok;
    }

    private static void pruneEmpty(List<File> dirs) {
        for (int i = dirs.size() - 1; i >= 0; i--) {
            File d = dirs.get(i);
            String[] kids = d.list();
            if (kids != null && kids.length == 0) d.delete();
        }
    }

    private static String msgOf(Throwable t) {
        if (t == null) return L.t("未知错误");
        String m = t.getMessage();
        return (m == null || m.isEmpty()) ? t.getClass().getSimpleName() : m;
    }
}
