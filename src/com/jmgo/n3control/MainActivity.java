package com.jmgo.n3control;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * On-projector Android TV UI rendering the embedded dashboard at http://127.0.0.1:8788
 * with D-pad remote control optimizations and modal Back-key interception.
 */
public final class MainActivity extends Activity {
    private WebView webView;
    private volatile boolean jsModalOpen = false;

    public final class TvBridge {
        @JavascriptInterface
        public void setModalOpen(boolean open) {
            jsModalOpen = open;
        }
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocaleHelper.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        ControlService.ensureStarted(this);

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#0b1120"));
        webView.setFocusable(true);
        webView.setFocusableInTouchMode(true);

        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        webView.addJavascriptInterface(new TvBridge(), "TvBridge");
        webView.setWebViewClient(new WebViewClient());
        setContentView(webView);
        webView.requestFocus();

        webView.postDelayed(() -> {
            if (webView != null) {
                webView.loadUrl("http://127.0.0.1:" + WebServer.PORT + "/");
            }
        }, 250L);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && webView != null && jsModalOpen) {
            if (event.getAction() == KeyEvent.ACTION_UP) {
                jsModalOpen = false;
                webView.evaluateJavascript("window.closeNumModal && window.closeNumModal()", null);
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && webView != null) {
            if (jsModalOpen) {
                jsModalOpen = false;
                webView.evaluateJavascript("window.closeNumModal && window.closeNumModal()", null);
                return true;
            }
            if (webView.canGoBack()) {
                webView.goBack();
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
