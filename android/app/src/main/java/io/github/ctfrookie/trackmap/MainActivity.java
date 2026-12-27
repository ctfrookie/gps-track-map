package io.github.ctfrookie.trackmap;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.webkit.GeolocationPermissions;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.webkit.WebViewAssetLoader;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Locale;

/**
 * 轨迹地图 Android 壳：一个 WebView 装仓库里的静态站点。
 *
 * 关键点：
 * 1) 站点通过 WebViewAssetLoader 以 https://appassets.androidplatform.net 提供，
 *    这是「安全上下文」，浏览器才肯给定位权限（file:// 永远不行）。
 * 2) 页面加载完后注入 assets/inject.js：接管导出下载（blob: → 原生落盘）和 geolocation
 *    （改为前台服务供点，锁屏也能记录）。
 * 3) 页面里 localStorage 存轨迹，domStorageEnabled 必须开。
 * 4) 权限与系统定位开关都可能在「页面已经开录」之后才被打开：onResume 里补一次自动重试，
 *    服务内部还有 5 秒一轮的 provider 巡检，见 LocationService.ensureUpdates()。
 */
public class MainActivity extends Activity implements LocationBus.Listener {

    private static final String START_URL =
            "https://appassets.androidplatform.net/assets/index.html";
    private static final int REQ_PERM = 4001;

    private WebView web;
    private SaveBridge bridge;
    private String injectJs;
    private boolean pendingNativeStart;
    /** 页面是否想要定位（点了开始记录）。用来在回到前台时决定要不要自动补启动。 */
    private volatile boolean wantTracking;
    private long lastPermAsk;
    private GeolocationPermissions.Callback pendingGeo;
    private String pendingGeoOrigin;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setGeolocationEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);

        bridge = new SaveBridge(this);
        web.addJavascriptInterface(bridge, "AndroidBridge");

        injectJs = readAsset("inject.js");

        final WebViewAssetLoader assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri == null) return false;
                if ("appassets.androidplatform.net".equals(uri.getHost())) return false;
                openExternal(uri);
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (injectJs != null && !injectJs.isEmpty()) {
                    view.evaluateJavascript(injectJs, null);
                }
                // WebView 不处理 target="_blank"，摘掉后点击会走 shouldOverrideUrlLoading
                view.evaluateJavascript(
                        "(function(){var a=document.querySelectorAll('a[target=_blank]');" +
                        "for(var i=0;i<a.length;i++)a[i].removeAttribute('target');})()", null);
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin,
                                                           GeolocationPermissions.Callback callback) {
                if (hasLocationPermission()) {
                    callback.invoke(origin, true, true);
                    return;
                }
                pendingGeo = callback;
                pendingGeoOrigin = origin;
                requestAppPermissions();
            }
        });

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
        } else {
            web.loadUrl(START_URL);
        }
    }

    /* ==================== 注入 / 权限 ==================== */

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toString("UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestAppPermissions() {
        lastPermAsk = System.currentTimeMillis();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                    Manifest.permission.POST_NOTIFICATIONS
            }, REQ_PERM);
        } else {
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
            }, REQ_PERM);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERM) return;

        boolean granted = false;
        for (int r : grantResults) {
            if (r == PackageManager.PERMISSION_GRANTED) {
                granted = true;
                break;
            }
        }

        if (pendingGeo != null) {
            // 拒绝时不要 retain，否则 WebView 会把这个来源永久记住为「拒绝」
            pendingGeo.invoke(pendingGeoOrigin, granted, granted);
            pendingGeo = null;
            pendingGeoOrigin = null;
        }

        if (granted) {
            if (wantTracking || pendingNativeStart) startLocationService();
            pendingNativeStart = false;
            notifyPage("window.__trackmapRetry && window.__trackmapRetry()");
        } else {
            pendingNativeStart = false;
            Toast.makeText(this, R.string.need_location, Toast.LENGTH_LONG).show();
            notifyPage("window.__trackmapErr && window.__trackmapErr(1,'定位权限被拒绝')");
        }
    }

    /* ==================== 原生定位（前台服务） ==================== */

    /** 由 inject.js 调用；返回 true 表示页面走原生定位 */
    boolean startNativeTracking(String optsJson) {
        wantTracking = true;
        if (!hasLocationPermission()) {
            pendingNativeStart = true;
            runOnUiThread(this::requestAppPermissions);
            return true;   // 权限给完就有点，页面不需要退回 WebView 定位
        }
        runOnUiThread(this::startLocationService);
        return true;
    }

    void stopNativeTracking() {
        wantTracking = false;
        runOnUiThread(() -> {
            try {
                stopService(LocationService.startIntent(this));
            } catch (Exception ignored) {
            }
        });
    }

    private void startLocationService() {
        if (!hasLocationPermission()) return;
        Intent i = LocationService.startIntent(this);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(i);
            } else {
                startService(i);
            }
        } catch (Exception e) {
            Toast.makeText(this, "启动后台定位失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onLocation(Location loc) {
        if (web == null || loc == null) return;
        String alt = loc.hasAltitude() ? String.format(Locale.US, "%.2f", loc.getAltitude()) : "null";
        String speed = loc.hasSpeed() ? String.format(Locale.US, "%.3f", loc.getSpeed()) : "null";
        String heading = loc.hasBearing() ? String.format(Locale.US, "%.1f", loc.getBearing()) : "null";
        String src = loc.getProvider() == null ? "?" : loc.getProvider();
        String js = String.format(Locale.US,
                "window.__trackmapPos && window.__trackmapPos(JSON.stringify({" +
                        "lat:%.7f,lng:%.7f,acc:%.1f,alt:%s,speed:%s,heading:%s,ts:%d,src:\"%s\"}))",
                loc.getLatitude(), loc.getLongitude(), (double) loc.getAccuracy(),
                alt, speed, heading, loc.getTime(), src);
        web.evaluateJavascript(js, null);
    }

    void notifyPage(String js) {
        if (web == null) return;
        runOnUiThread(() -> {
            if (web != null) web.evaluateJavascript(js, null);
        });
    }

    /* ==================== 生命周期 ==================== */

    @Override
    protected void onStart() {
        super.onStart();
        LocationBus.set(this);
    }

    /**
     * 用户去系统设置里打开定位 / 授权后回到应用：页面可能还在等点，这里自动补一次，
     * 不必重启应用。刚弹过权限框（1.5 s 内）就不重复弹，避免来回切界面刷弹窗。
     */
    @Override
    protected void onResume() {
        super.onResume();
        if (!wantTracking) return;
        if (hasLocationPermission()) {
            startLocationService();
            notifyPage("window.__trackmapRetry && window.__trackmapRetry()");
        } else if (System.currentTimeMillis() - lastPermAsk > 1500) {
            requestAppPermissions();
        }
    }

    private void openExternal(Uri uri) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (Exception e) {
            Toast.makeText(this, R.string.open_failed, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && web != null && web.canGoBack()) {
            web.goBack();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (web != null) web.saveState(outState);
    }

    @Override
    protected void onDestroy() {
        LocationBus.clear(this);
        try {
            stopService(LocationService.startIntent(this));
        } catch (Exception ignored) {
        }
        if (web != null) {
            web.removeJavascriptInterface("AndroidBridge");
            web.setWebChromeClient(null);
            web.setWebViewClient(null);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
