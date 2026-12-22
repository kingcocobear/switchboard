package org.switchboard.launcher;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.lang.ref.WeakReference;

/**
 * The character with the giant alarm clock. It can show over the lock screen, so it is kept apart from
 * MainActivity: its page gets only the two buttons, with no way to reach apps, chats, keys or models.
 */
public class WakeActivity extends Activity {
    private static WeakReference<WakeActivity> open = new WeakReference<>(null);
    private WebView web;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (!RingService.ringing) { // opened from an old notification
            finish();
            return;
        }
        open = new WeakReference<>(this);
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        web = new WebView(this);
        web.setBackgroundColor(0xFFFFD23F);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true); // to read which character is in use
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return true;
            }
        });
        web.addJavascriptInterface(new Buttons(), "Alarm");
        setContentView(web);
        web.loadUrl(MainActivity.PAGE);
    }

    static void close() {
        WakeActivity a = open.get();
        if (a != null) a.runOnUiThread(a::finish);
    }

    @Override
    public void onBackPressed() {
        // only the buttons stop the ringing
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }

    private class Buttons {
        @JavascriptInterface
        public void stop() {
            send(RingService.STOP);
        }

        @JavascriptInterface
        public void snooze() {
            send(RingService.SNOOZE);
        }

        private void send(String what) {
            runOnUiThread(() -> {
                if (RingService.ringing) startService(new Intent(WakeActivity.this, RingService.class).setAction(what));
                finish();
            });
        }
    }
}
