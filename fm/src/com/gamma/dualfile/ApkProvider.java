package com.gamma.dualfile;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * 把应用可读的 APK 文件通过 content:// Uri 暴露给系统安装器（v1.22）。
 * 目标 SDK 34 下 file:// Uri 会被 PackageInstaller 拒绝（FileUriExposedException），
 * 必须走 content:// + FLAG_GRANT_READ_URI_PERMISSION，这是 MT 管理器装 APK 的正统方式。
 *
 * Uri 形如：content://com.gamma.dualfile.apkprovider/<base64url 编码的绝对路径>
 * 用编码路径而不是直接拼绝对路径，是为了避开 Uri 里 ':'、'#'、'%' 等字符被截断/转义的问题。
 */
public class ApkProvider extends ContentProvider {

    private static final String TAG = "DualFile";
    static final String AUTHORITY = "com.gamma.dualfile.apkprovider";

    @Override
    public boolean onCreate() {
        return true;
    }

    /** 供外部构造 Uri：把绝对路径编码进 URI path 段。 */
    static Uri uriFor(File file) {
        String enc = android.util.Base64.encodeToString(
                file.getAbsolutePath().getBytes(java.nio.charset.StandardCharsets.UTF_8),
                android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
        return new Uri.Builder().scheme("content").authority(AUTHORITY).path(enc).build();
    }

    private File fileFromUri(Uri uri) throws FileNotFoundException {
        String seg = uri.getLastPathSegment();
        if (seg == null) throw new FileNotFoundException("no path segment");
        try {
            byte[] raw = android.util.Base64.decode(seg,
                    android.util.Base64.URL_SAFE | android.util.Base64.NO_PADDING);
            String path = new String(raw, java.nio.charset.StandardCharsets.UTF_8);
            File f = new File(path);
            if (!f.exists()) throw new FileNotFoundException("file gone: " + path);
            return f;
        } catch (IllegalArgumentException e) {
            throw new FileNotFoundException("bad encoded path");
        }
    }

    /** v1.49 复检：只放行公共存储下的 .apk（本 provider 只给系统安装器提供安装包，不该能读任意文件）。 */
    private static boolean allowed(File f) {
        if (f == null || !f.isFile()) return false;
        String n = f.getName().toLowerCase(java.util.Locale.ROOT);
        if (!n.endsWith(".apk")) return false;
        try {
            String c = f.getCanonicalPath();
            return c.startsWith("/storage/") || c.startsWith("/mnt/media_rw/");
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = fileFromUri(uri);
        if (!allowed(f)) throw new FileNotFoundException("only shared-storage apk is allowed");
        Log.i(TAG, "apk provider openFile " + f.getAbsolutePath());
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}
