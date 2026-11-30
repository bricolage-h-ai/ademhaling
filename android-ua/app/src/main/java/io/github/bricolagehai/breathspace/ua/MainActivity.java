package io.github.bricolagehai.breathspace.ua;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * Breathspace UA: the web app runs fully inside the APK (assets/index.html).
 * No internet permission. The page gets a fixed https origin, so settings
 * (role, language, vibration) are kept between launches.
 */
public class MainActivity extends Activity {

    private static final String BASE = "https://appassets.androidplatform.net/";
    private WebView web;
    private Vibrator vibrator;
    private String html;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#0B0D10"));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setSupportZoom(false);
        s.setTextZoom(100);
        web.addJavascriptInterface(new Bridge(), "BreathspaceNative");
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                // Anything that leaves the app opens outside it (the app itself has no internet).
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, request.getUrl()));
                } catch (Exception ignored) { }
                return true;
            }
        });
        setContentView(web);
        loadApp();
    }

    private void loadApp() {
        if (html == null) html = readAsset("index.html");
        web.loadDataWithBaseURL(BASE, html, "text/html", "utf-8", null);
    }

    private String readAsset(String name) {
        try {
            InputStream in = getAssets().open(name);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return out.toString("UTF-8");
        } catch (Exception e) {
            return "<html><body style='background:#0b0d10;color:#fff;font-family:sans-serif'>App file missing</body></html>";
        }
    }

    @Override
    public void onBackPressed() {
        // During an exercise the back button asks to stop instead of closing the app.
        web.evaluateJavascript("(window.__bsBack && window.__bsBack()) ? 'yes' : 'no'", new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                if (value == null || !value.contains("yes")) MainActivity.super.onBackPressed();
            }
        });
    }

    @Override
    protected void onDestroy() {
        try { if (vibrator != null) vibrator.cancel(); } catch (Exception ignored) { }
        if (web != null) web.destroy();
        super.onDestroy();
    }

    /** Called from the page as window.BreathspaceNative.* */
    private class Bridge {

        @JavascriptInterface
        public void keepScreenOn(final boolean on) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                }
            });
        }

        @JavascriptInterface
        public void reload() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() { loadApp(); }
            });
        }

        /** Same input as navigator.vibrate: a number of ms, or [on, off, on, ...]. 0 or [] stops. */
        @JavascriptInterface
        public void vibrate(String json) {
            try {
                if (vibrator == null || !vibrator.hasVibrator()) return;
                Object v = new JSONTokener(json).nextValue();
                long[] timings;
                if (v instanceof Number) {
                    long ms = ((Number) v).longValue();
                    if (ms <= 0) { vibrator.cancel(); return; }
                    timings = new long[]{0, ms};
                } else if (v instanceof JSONArray) {
                    JSONArray a = (JSONArray) v;
                    timings = new long[a.length() + 1];
                    timings[0] = 0; // Android starts with an "off" time
                    boolean any = false;
                    for (int i = 0; i < a.length(); i++) {
                        timings[i + 1] = Math.max(0, a.optLong(i));
                        if (i % 2 == 0 && timings[i + 1] > 0) any = true;
                    }
                    if (!any) { vibrator.cancel(); return; }
                } else {
                    return;
                }
                // Alarm usage: the rhythm is something the user switched on and asked for.
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build();
                if (Build.VERSION.SDK_INT >= 26) {
                    VibrationEffect effect = timings.length == 2
                            ? VibrationEffect.createOneShot(timings[1], VibrationEffect.DEFAULT_AMPLITUDE)
                            : VibrationEffect.createWaveform(timings, -1);
                    vibrator.vibrate(effect, attrs);
                } else {
                    vibrator.vibrate(timings, -1, attrs);
                }
            } catch (Exception ignored) { }
        }
    }
}
