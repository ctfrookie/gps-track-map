package io.github.ctfrookie.trackmap;

import android.annotation.SuppressLint;
import android.content.ContentValues;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * JS 桥：导出文件落盘 + 前台定位服务开关。
 * 所有方法都在 WebView 的 JS 线程上被调用，涉及 UI 的自己 post 到主线程。
 */
public class SaveBridge {

    private final MainActivity act;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private OutputStream out;
    private File temp;
    private String saveName;
    private String saveMime;

    SaveBridge(MainActivity act) {
        this.act = act;
    }

    /* ==================== 导出：分片写临时文件，最后统一发布 ==================== */

    @JavascriptInterface
    public synchronized void beginSave(String name, String mime, int totalChunks) {
        try {
            closeQuietly();
            File dir = new File(act.getCacheDir(), "exports");
            if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("mkdir failed");
            saveName = name;
            saveMime = mime == null || mime.isEmpty() ? "application/octet-stream" : mime;
            temp = new File(dir, saveName + ".part");
            out = new FileOutputStream(temp, false);
        } catch (Exception e) {
            out = null;
            temp = null;
            toast("导出初始化失败：" + e.getMessage());
        }
    }

    @JavascriptInterface
    public synchronized void writeChunk(String base64) {
        if (out == null) return;
        try {
            out.write(Base64.decode(base64, Base64.DEFAULT));
        } catch (Exception e) {
            closeQuietly();
            toast("写入失败：" + e.getMessage());
        }
    }

    @JavascriptInterface
    public synchronized void finishSave() {
        if (out == null || temp == null) return;
        try {
            out.flush();
            out.close();
            out = null;
            final File src = temp;
            final String name = saveName;
            final String mime = saveMime;
            temp = null;
            ui.post(() -> publish(src, name, mime));
        } catch (Exception e) {
            closeQuietly();
            toast("保存失败：" + e.getMessage());
        }
    }

    /** 保存到公共下载目录（Q+ 走 MediaStore，免权限），失败则退到 App 专属目录 */
    private void publish(File src, String name, String mime) {
        String where = null;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
                cv.put(MediaStore.Downloads.MIME_TYPE, mime);
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                cv.put(MediaStore.Downloads.IS_PENDING, 1);
                Uri uri = act.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    try (OutputStream dst = act.getContentResolver().openOutputStream(uri)) {
                        if (dst != null) {
                            copy(src, dst);
                            cv.clear();
                            cv.put(MediaStore.Downloads.IS_PENDING, 0);
                            act.getContentResolver().update(uri, cv, null, null);
                            where = "下载/" + name;
                        }
                    } catch (Exception e) {
                        act.getContentResolver().delete(uri, null, null);
                        where = null;
                    }
                }
            }
        } catch (Exception ignored) {
            where = null;
        }

        if (where == null) {
            File dir = act.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) dir = new File(act.getFilesDir(), "downloads");
            if (!dir.exists()) dir.mkdirs();
            File dst = new File(dir, name);
            try (OutputStream os = new FileOutputStream(dst)) {
                copy(src, os);
                where = dst.getAbsolutePath();
            } catch (Exception e) {
                toast("保存失败：" + e.getMessage());
            }
        }

        // 清掉临时文件
        //noinspection ResultOfMethodCallIgnored
        src.delete();

        if (where != null) {
            toast("已保存：" + where);
            // 顺手让页面知道导出成功（页面本身没有回调，这里只给控制台留个记号）
            act.notifyPage("window.__trackmapExported && window.__trackmapExported(" + jsStr(name) + ")");
        }
    }

    private static void copy(File src, OutputStream dst) throws Exception {
        try (java.io.FileInputStream in = new java.io.FileInputStream(src)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) dst.write(buf, 0, n);
        }
    }

    @JavascriptInterface
    public void toast(String msg) {
        ui.post(() -> Toast.makeText(act, msg, Toast.LENGTH_LONG).show());
    }

    /* ==================== 定位服务开关 ==================== */

    /** @return true 表示走原生定位（含「刚申请权限、马上会启动」） */
    @JavascriptInterface
    public boolean startTracking(String optsJson) {
        return act.startNativeTracking(optsJson);
    }

    @JavascriptInterface
    public void stopTracking() {
        act.stopNativeTracking();
    }

    @JavascriptInterface
    public void requestOnce(String optsJson) {
        act.startNativeTracking(optsJson);
    }

    /* ==================== 工具 ==================== */

    private static String jsStr(String s) {
        return "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    private synchronized void closeQuietly() {
        if (out != null) {
            try { out.close(); } catch (Exception ignored) {}
            out = null;
        }
        if (temp != null) {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
            temp = null;
        }
    }
}
