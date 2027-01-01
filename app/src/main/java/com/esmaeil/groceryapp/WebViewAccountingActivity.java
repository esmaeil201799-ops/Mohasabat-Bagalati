package com.esmaeil.groceryapp;

import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.view.Gravity;
import android.widget.TextView;
import android.widget.Toast;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.appcompat.app.AppCompatActivity;
import androidx.webkit.WebViewAssetLoader;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class WebViewAccountingActivity extends AppCompatActivity {
    private static final String ASSET_HOST = "appassets.androidplatform.net";
    private final Object databaseLock = new Object();
    private AppDatabase database;
    private ExecutorService bridgeExecutor;
    private WebView webView;
    private boolean destroyed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!SessionManager.hasSession()) {
            Toast.makeText(this, "انتهت الجلسة؛ سجّل الدخول مجددًا", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        TextView loading = new TextView(this);
        loading.setText("جارٍ تجهيز شاشة الوردية والتحقق من الصلاحيات…");
        loading.setGravity(Gravity.CENTER);
        loading.setLayoutDirection(android.view.View.LAYOUT_DIRECTION_RTL);
        loading.setPadding(24, 24, 24, 24);
        setContentView(loading);

        bridgeExecutor = Executors.newSingleThreadExecutor();
        bridgeExecutor.execute(() -> {
            AppDatabase opened = null;
            try {
                opened = AppDatabase.open(getApplicationContext());
                SessionManager.require(opened, SessionManager.Permission.MANAGE_WORK_SHIFT);
                synchronized (databaseLock) {
                    if (destroyed) {
                        opened.close();
                        return;
                    }
                    database = opened;
                }
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed() && database != null) {
                        createWorkShiftWebView();
                    }
                });
            } catch (RuntimeException exception) {
                if (opened != null) {
                    try { opened.close(); } catch (RuntimeException ignored) { }
                }
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(this, exception instanceof SecurityException
                                ? "لا تملك صلاحية إدارة الوردية"
                                : "تعذر فتح قاعدة البيانات المحلية؛ لم تُحذف أي بيانات",
                                Toast.LENGTH_LONG).show();
                        finish();
                    }
                });
            }
        });
    }

    private void createWorkShiftWebView() {
        WebViewAssetLoader assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        webView = new WebView(this);
        webView.setLayoutDirection(android.view.View.LAYOUT_DIRECTION_RTL);
        setContentView(webView);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setDatabaseEnabled(false);
        settings.setGeolocationEnabled(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            settings.setSafeBrowsingEnabled(true);
        }

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(
                    WebView view, WebResourceRequest request) {
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                return !"https".equalsIgnoreCase(uri.getScheme())
                        || !ASSET_HOST.equalsIgnoreCase(uri.getHost())
                        || uri.getPath() == null || !uri.getPath().startsWith("/assets/");
            }
        });

        webView.addJavascriptInterface(
                new AccountingWebViewBridge(database, bridgeExecutor, webView), "MohasabatAndroid");
        webView.loadUrl("https://" + ASSET_HOST + "/assets/index.html");
    }

    @Override
    protected void onDestroy() {
        synchronized (databaseLock) {
            destroyed = true;
            if (webView != null) {
                webView.removeJavascriptInterface("MohasabatAndroid");
                webView.stopLoading();
                webView.destroy();
                webView = null;
            }
            if (database != null) {
                AppDatabase databaseToClose = database;
                database = null;
                if (bridgeExecutor != null) {
                    bridgeExecutor.execute(databaseToClose::close);
                } else {
                    databaseToClose.close();
                }
            }
        }
        if (bridgeExecutor != null) bridgeExecutor.shutdown();
        super.onDestroy();
    }
}
