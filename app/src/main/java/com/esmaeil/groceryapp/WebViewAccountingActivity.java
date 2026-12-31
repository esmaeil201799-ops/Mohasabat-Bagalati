package com.esmaeil.groceryapp;

import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.webkit.WebViewAssetLoader;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class WebViewAccountingActivity extends AppCompatActivity {
    private static final String ASSET_HOST = "appassets.androidplatform.net";
    private AppDatabase database;
    private ExecutorService bridgeExecutor;
    private WebView webView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!SessionManager.hasSession()) {
            Toast.makeText(this, "انتهت الجلسة؛ سجّل الدخول مجددًا", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        try {
            database = AppDatabase.open(getApplicationContext());
        } catch (RuntimeException openFailure) {
            Toast.makeText(this,
                    "تعذر فتح قاعدة البيانات المحلية. لم يتم تنفيذ أي عملية.",
                    Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        bridgeExecutor = Executors.newSingleThreadExecutor();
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
                        || !uri.getPath().startsWith("/assets/");
            }
        });

        webView.addJavascriptInterface(
                new AccountingWebViewBridge(database, bridgeExecutor, webView), "MohasabatAndroid");
        webView.loadUrl("https://" + ASSET_HOST + "/assets/index.html");
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.removeJavascriptInterface("MohasabatAndroid");
            webView.stopLoading();
            webView.destroy();
            webView = null;
        }
        if (bridgeExecutor != null) {
            if (database != null) {
                AppDatabase databaseToClose = database;
                bridgeExecutor.execute(databaseToClose::close);
                database = null;
            }
            bridgeExecutor.shutdown();
        } else if (database != null) {
            database.close();
            database = null;
        }
        super.onDestroy();
    }
}
