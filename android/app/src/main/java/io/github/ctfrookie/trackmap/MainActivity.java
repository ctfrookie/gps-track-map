package io.github.ctfrookie.trackmap;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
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

/**
 * 轨迹地图 Android 壳：一个 WebView 装仓库里的静态站点。
 *
 * 关键点：
 * 1) 站点通过 WebViewAssetLoader 以 https://appassets.androidplatform.net 提供，
 *    这是「安全上下文」，浏览器才肯给定位权限（file:// 永远不行）。
 * 2) geolocation 弹窗由 WebChromeClient 接管，先向系统申请运行时权限，再回填 callback。
 * 3) 站点里 localStorage 存轨迹，domStorageEnabled 必须开，否则每次启动轨迹全丢。
 */
public class MainActivity extends Activity {

    /** appassets.androidplatform.net 是 WebViewAssetLoader 的保留域名，恒为 https */
    private static final String START_URL =
            "https://appassets.androidplatform.net/assets/index.html";
    private static final int REQ_LOCATION = 4001;

    private WebView web;
    private GeolocationPermissions.Callback pendingCallback;
    private String pendingOrigin;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);          // localStorage：轨迹、配置、标点都靠它
        s.setDatabaseEnabled(true);
        s.setGeolocationEnabled(true);         // 老 API 仍然有效，别漏
        s.setAllowFileAccess(false);           // 不需要读本地文件，关掉更安全
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);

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
                // WebView 不处理 target="_blank"，把它摘掉，点击后走上面的 shouldOverrideUrlLoading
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
                // 系统权限还没给：先记下 callback，等用户点完系统弹窗再回填
                pendingCallback = callback;
                pendingOrigin = origin;
                requestPermissions(new String[]{
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                }, REQ_LOCATION);
            }
        });

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
        } else {
            web.loadUrl(START_URL);
        }
    }

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_LOCATION) return;

        boolean granted = false;
        for (int r : grantResults) {
            if (r == PackageManager.PERMISSION_GRANTED) {
                granted = true;
                break;
            }
        }
        if (pendingCallback != null) {
            // retain=true：让 WebView 记住这个 origin 的决定，避免每次定位都再问一遍
            pendingCallback.invoke(pendingOrigin, granted, true);
            pendingCallback = null;
            pendingOrigin = null;
        }
        if (!granted) {
            Toast.makeText(this, R.string.need_location, Toast.LENGTH_LONG).show();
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
        if (web != null) {
            web.setWebChromeClient(null);
            web.setWebViewClient(null);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
