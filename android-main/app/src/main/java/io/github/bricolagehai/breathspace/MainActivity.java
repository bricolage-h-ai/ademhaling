package io.github.bricolagehai.breathspace;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.SystemClock;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ArrayAdapter;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Breathspace: the web app runs inside the APK (assets/index.html), offline,
 * with a fixed https origin so settings and sessions are kept.
 * A small bridge gives the page vibration, screen-on and heart rate from a
 * Bluetooth watch (standard Heart Rate service, e.g. Garmin "Broadcast heart rate").
 */
public class MainActivity extends Activity {

    private static final String BASE = "https://appassets.androidplatform.net/";
    private static final UUID HRS = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb");
    private static final UUID HRM = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final int REQ_PERM = 41;
    private static final int REQ_BT_ON = 42;
    private static final int REQ_NOTIF = 43;
    private String pendingMoment;
    private String pendingShortcut; // V90: app shortcut (long press on the icon)
    private long pageReadyAt;
    private boolean pageReady;

    private WebView web;
    private Vibrator vibrator;
    private String html;
    private final Handler ui = new Handler(Looper.getMainLooper());

    // Bluetooth state
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private boolean scanAll;
    private boolean scanning;
    private int scanToken;
    private boolean connecting;
    private AlertDialog picker;
    private final List<BluetoothDevice> found = new ArrayList<>();
    private ArrayAdapter<String> foundNames;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#0B0D10"));
        web.setOverScrollMode(View.OVER_SCROLL_NEVER); // V87: the title bar and tab bar never stretch
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setSupportZoom(false);
        s.setTextZoom(100); // following the phone text size moves to a later round (title bar must stay fixed)
        web.addJavascriptInterface(new Bridge(), "BreathspaceNative");
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
                pageReadyAt = SystemClock.uptimeMillis();
                deliverMoment();
                deliverShortcut();
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                try { startActivity(new Intent(Intent.ACTION_VIEW, request.getUrl())); } catch (Exception ignored) { }
                return true;
            }
        });
        setContentView(web);
        pendingMoment = getIntent() != null ? getIntent().getStringExtra("moment") : null;
        pendingShortcut = getIntent() != null ? getIntent().getStringExtra("shortcut") : null;
        loadApp();
    }

    // ---------- page ----------

    private void loadApp() {
        if (html == null) {
            String page = readAsset("index.html");
            // Offline: drop the Google Fonts links, inject the bundled font and the bridge first in <head>.
            page = page.replaceAll("<link[^>]+fonts\\.(googleapis|gstatic)\\.com[^>]*>", "");
            String inject = "<script>window.__bsFontScale=" + Float.toString(getResources().getConfiguration().fontScale) + ";</script>" // V82: phone text size for the page (content zoom, frame fixed)
                + "<style>" + readAsset("fonts.css") + "</style><script>" + readAsset("bridge.js") + "</script>";
            int h = page.indexOf("<head>");
            html = h >= 0 ? page.substring(0, h + 6) + inject + page.substring(h + 6) : inject + page;
        }
        web.loadDataWithBaseURL(BASE, html, "text/html", "utf-8", null);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String m = intent != null ? intent.getStringExtra("moment") : null;
        if (m != null) { pendingMoment = m; deliverMoment(); }
        String sc = intent != null ? intent.getStringExtra("shortcut") : null;
        if (sc != null) { pendingShortcut = sc; deliverShortcut(); }
    }

    /** V90: hand an app shortcut to the page once its own opening animation is done. */
    private void deliverShortcut() {
        if (!pageReady || pendingShortcut == null || web == null) return;
        final String k = pendingShortcut.replaceAll("[^a-z]", "");
        pendingShortcut = null;
        long wait = Math.max(250, 2600 - (SystemClock.uptimeMillis() - pageReadyAt));
        ui.postDelayed(new Runnable() {
            @Override
            public void run() { if (web != null) web.evaluateJavascript("window.__bsShortcut && window.__bsShortcut('" + k + "')", null); }
        }, wait);
    }

    private void deliverMoment() {
        if (!pageReady || pendingMoment == null || web == null) return;
        final String m = pendingMoment.replaceAll("[^a-z]", "");
        pendingMoment = null;
        // give the page a moment to finish its own start-up (splash)
        ui.postDelayed(new Runnable() {
            @Override
            public void run() { if (web != null) web.evaluateJavascript("window.__bsMoment && window.__bsMoment('" + m + "')", null); }
        }, 2600);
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
            return "";
        }
    }

    private void js(final String type, final String a, final String b) {
        final String code = "window.__bsBt && window.__bsBt(" + JSONObject.quote(type) + ","
                + JSONObject.quote(a == null ? "" : a) + "," + JSONObject.quote(b == null ? "" : b) + ")";
        ui.post(new Runnable() {
            @Override
            public void run() { if (web != null) web.evaluateJavascript(code, null); }
        });
    }

    private void jsError(String name, String msg) { js("error", name, msg); }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("(window.__bsBack && window.__bsBack()) ? 'yes' : 'no'", new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                if (value == null || !value.contains("yes")) MainActivity.super.onBackPressed();
            }
        });
    }

    @Override
    protected void onDestroy() {
        stopScan();
        try { if (gatt != null) { gatt.disconnect(); gatt.close(); } } catch (Exception ignored) { }
        gatt = null;
        try { if (vibrator != null) vibrator.cancel(); } catch (Exception ignored) { }
        if (web != null) web.destroy();
        web = null;
        super.onDestroy();
    }

    // ---------- Bluetooth: permissions ----------

    private String[] btPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            return new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT};
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    private boolean hasBtPermissions() {
        if (Build.VERSION.SDK_INT < 23) return true;
        for (String p : btPermissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    private void startRequest() {
        if (adapter == null) { jsError("NotFoundError", "This phone has no Bluetooth."); return; }
        if (!hasBtPermissions()) { requestPermissions(btPermissions(), REQ_PERM); return; }
        if (!adapter.isEnabled()) {
            try {
                startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_BT_ON);
            } catch (Exception e) {
                jsError("NetworkError", "Bluetooth is off. Turn it on and try again.");
            }
            return;
        }
        showPicker();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQ_NOTIF) { notifRefresh(); return; }
        if (requestCode != REQ_PERM) return;
        if (hasBtPermissions()) startRequest();
        else jsError("NotAllowedError", "Bluetooth permission refused. Allow Nearby devices for Breathspace in Android settings.");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_BT_ON) return;
        if (adapter != null && adapter.isEnabled()) showPicker();
        else jsError("NetworkError", "Bluetooth is off. Turn it on and try again.");
    }

    // ---------- Bluetooth: choose a device ----------

    private void showPicker() {
        found.clear();
        foundNames = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<String>());
        picker = new AlertDialog.Builder(this, R.style.AppDialog) // V90: app colours, gold buttons
                .setTitle("Searching… choose your watch")
                .setAdapter(foundNames, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        stopScan();
                        picker = null;
                        if (which < 0 || which >= found.size()) { jsError("NotFoundError", "User cancelled the requestDevice() chooser."); return; }
                        BluetoothDevice dev = found.get(which);
                        js("picked", dev.getAddress(), nameOf(dev, null));
                    }
                })
                .setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) { d.cancel(); }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(DialogInterface d) {
                        stopScan();
                        picker = null;
                        jsError("NotFoundError", "User cancelled the requestDevice() chooser.");
                    }
                })
                .create();
        picker.show();
        startScan();
    }

    private String nameOf(BluetoothDevice dev, ScanRecord rec) {
        String n = null;
        if (rec != null) n = rec.getDeviceName();
        if (n == null) { try { n = dev.getName(); } catch (SecurityException ignored) { } }
        return (n == null || n.isEmpty()) ? "Unknown device" : n;
    }

    private final ScanCallback scanCb = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, final ScanResult r) {
            ui.post(new Runnable() {
                @Override
                public void run() { addFound(r); }
            });
        }

        @Override
        public void onBatchScanResults(final List<ScanResult> results) {
            ui.post(new Runnable() {
                @Override
                public void run() { for (ScanResult r : results) addFound(r); }
            });
        }

        @Override
        public void onScanFailed(int errorCode) {
            ui.post(new Runnable() {
                @Override
                public void run() { if (picker != null) picker.setTitle("Search failed · try again"); }
            });
        }
    };

    private void addFound(ScanResult r) {
        if (picker == null || foundNames == null) return;
        BluetoothDevice dev = r.getDevice();
        for (BluetoothDevice d : found) if (d.getAddress().equals(dev.getAddress())) return;
        found.add(dev);
        foundNames.add(nameOf(dev, r.getScanRecord()));
        foundNames.notifyDataSetChanged();
        picker.setTitle("Choose your watch");
    }

    private void startScan() {
        try {
            scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) { if (picker != null) picker.setTitle("Bluetooth is off"); return; }
            List<ScanFilter> filters = scanAll ? null
                    : Collections.singletonList(new ScanFilter.Builder().setServiceUuid(new ParcelUuid(HRS)).build());
            ScanSettings settings = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
            scanner.startScan(filters, settings, scanCb);
            scanning = true;
            final int token = ++scanToken;
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (token != scanToken) return;
                    stopScan();
                    if (picker != null && found.isEmpty()) {
                        picker.setTitle("No watch found · is Broadcast heart rate on?");
                    }
                }
            }, 30000);
        } catch (SecurityException e) {
            jsError("NotAllowedError", "Bluetooth permission refused.");
        } catch (Exception e) {
            if (picker != null) picker.setTitle("Search failed · try again");
        }
    }

    private void stopScan() {
        if (!scanning) return;
        scanning = false;
        try { if (scanner != null) scanner.stopScan(scanCb); } catch (Exception ignored) { }
    }

    // ---------- Bluetooth: connect and heart rate ----------

    private void connect(String address) {
        try {
            if (gatt != null) { gatt.disconnect(); gatt.close(); gatt = null; }
            BluetoothDevice dev = adapter.getRemoteDevice(address);
            connecting = true;
            gatt = dev.connectGatt(this, false, gattCb, BluetoothDevice.TRANSPORT_LE);
        } catch (SecurityException e) {
            jsError("NotAllowedError", "Bluetooth permission refused.");
        } catch (Exception e) {
            jsError("NetworkError", "Could not connect: " + e.getMessage());
        }
    }

    private void startNotify() {
        try {
            BluetoothGattService s = gatt == null ? null : gatt.getService(HRS);
            BluetoothGattCharacteristic c = s == null ? null : s.getCharacteristic(HRM);
            if (c == null) { jsError("NotFoundError", "No heart rate on this device."); return; }
            gatt.setCharacteristicNotification(c, true);
            BluetoothGattDescriptor d = c.getDescriptor(CCCD);
            if (d == null) { js("notifying", null, null); return; }
            d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            if (!gatt.writeDescriptor(d)) jsError("NetworkError", "Could not start heart rate.");
        } catch (SecurityException e) {
            jsError("NotAllowedError", "Bluetooth permission refused.");
        } catch (Exception e) {
            jsError("NetworkError", "Could not start heart rate: " + e.getMessage());
        }
    }

    private static String hex(byte[] v) {
        if (v == null) return "";
        StringBuilder sb = new StringBuilder(v.length * 2);
        for (byte b : v) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    private final BluetoothGattCallback gattCb = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            try {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    g.discoverServices();
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    if (connecting) jsError("NetworkError", "Could not connect to the watch (code " + status + "). Try again.");
                    connecting = false;
                    js("disconnected", null, null);
                    g.close();
                    if (g == gatt) gatt = null;
                }
            } catch (SecurityException e) {
                jsError("NotAllowedError", "Bluetooth permission refused.");
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            connecting = false;
            if (g.getService(HRS) == null) {
                jsError("NotFoundError", "This device sends no heart rate. Turn on Broadcast heart rate on the watch.");
                try { g.disconnect(); } catch (SecurityException ignored) { }
                return;
            }
            js("connected", null, null);
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (status == BluetoothGatt.GATT_SUCCESS) js("notifying", null, null);
            else jsError("NetworkError", "Could not start heart rate (code " + status + ").");
        }

        // Android 12 and older
        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            if (HRM.equals(c.getUuid())) js("value", hex(c.getValue()), null);
        }

        // Android 13 and newer
        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            if (HRM.equals(c.getUuid())) js("value", hex(value), null);
        }
    };

    // ---------- page -> app ----------

    private class Bridge {

        /** V74: [{id:'m'|'a'|'e', t:'08:00', title, text}, ...] — empty list = no reminders */
        @JavascriptInterface
        public void setReminders(String json) {
            ReminderReceiver.save(MainActivity.this, json == null ? "[]" : json);
            ReminderReceiver.scheduleAll(MainActivity.this);
        }

        @JavascriptInterface
        public void requestNotifications() {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
                    }
                }
            });
        }

        /** V86: {"notif":true,"exact":true,"battery":false,"sdk":34} for Settings → Notifications */
        @JavascriptInterface
        public String notifStatus() {
            boolean notif = ReminderReceiver.notificationsAllowed(MainActivity.this);
            boolean exact = ReminderReceiver.exactAllowed(MainActivity.this);
            boolean battery = true;
            try {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) battery = pm.isIgnoringBatteryOptimizations(getPackageName());
            } catch (Exception ignored) { }
            return "{\"notif\":" + notif + ",\"exact\":" + exact + ",\"battery\":" + battery + ",\"sdk\":" + Build.VERSION.SDK_INT + "}";
        }

        /** V87: Android's own touch feedback (follows the phone's haptics setting); "confirm" for main actions. */
        @JavascriptInterface
        public void haptic(final String kind) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (web == null) return;
                    int c = HapticFeedbackConstants.VIRTUAL_KEY;
                    if ("confirm".equals(kind) && Build.VERSION.SDK_INT >= 30) c = HapticFeedbackConstants.CONFIRM;
                    web.performHapticFeedback(c);
                }
            });
        }

        /** V86: test notification one minute from now; returns the due time in ms. */
        @JavascriptInterface
        public String testReminder(String title, String text) {
            return Long.toString(ReminderReceiver.scheduleTest(MainActivity.this, title, text));
        }

        /** V86: the app's notification page in Android settings (switch "Allow notifications"). */
        @JavascriptInterface
        public void openNotifSettings() {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (Build.VERSION.SDK_INT >= 26) {
                        try {
                            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
                            return;
                        } catch (Exception ignored) { }
                    }
                    openAppDetails();
                }
            });
        }

        /** V86: Android's "Alarms & reminders" page for Breathspace (Android 12 and newer). */
        @JavascriptInterface
        public void openExactSettings() {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (Build.VERSION.SDK_INT >= 31) {
                        try {
                            startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + getPackageName())));
                            return;
                        } catch (Exception ignored) { }
                    }
                    openAppDetails();
                }
            });
        }

        /** V86: the app info page; Battery → Unrestricted lives there. */
        @JavascriptInterface
        public void openBatterySettings() {
            ui.post(new Runnable() {
                @Override
                public void run() { openAppDetails(); }
            });
        }

        @JavascriptInterface
        public void keepScreenOn(final boolean on) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                }
            });
        }

        @JavascriptInterface
        public void reload() {
            ui.post(new Runnable() {
                @Override
                public void run() { loadApp(); }
            });
        }

        @JavascriptInterface
        public void btRequest(final boolean all) {
            ui.post(new Runnable() {
                @Override
                public void run() { scanAll = all; startRequest(); }
            });
        }

        @JavascriptInterface
        public void btConnect(final String address) {
            ui.post(new Runnable() {
                @Override
                public void run() { connect(address); }
            });
        }

        @JavascriptInterface
        public void btNotify() {
            ui.post(new Runnable() {
                @Override
                public void run() { startNotify(); }
            });
        }

        @JavascriptInterface
        public void btDisconnect() {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    try { if (gatt != null) gatt.disconnect(); } catch (SecurityException ignored) { }
                }
            });
        }

        /** Same input as navigator.vibrate: ms, or [on, off, on, ...]. 0 or [] stops. */
        @JavascriptInterface
        public void vibrate(String json) {
            try {
                if (vibrator == null || !vibrator.hasVibrator()) return;
                Object v = new JSONTokener(json).nextValue();
                long[] t;
                if (v instanceof Number) {
                    long ms = ((Number) v).longValue();
                    if (ms <= 0) { vibrator.cancel(); return; }
                    t = new long[]{0, ms};
                } else if (v instanceof JSONArray) {
                    JSONArray a = (JSONArray) v;
                    t = new long[a.length() + 1];
                    boolean any = false;
                    for (int i = 0; i < a.length(); i++) {
                        t[i + 1] = Math.max(0, a.optLong(i));
                        if (i % 2 == 0 && t[i + 1] > 0) any = true;
                    }
                    if (!any) { vibrator.cancel(); return; }
                } else {
                    return;
                }
                if (Build.VERSION.SDK_INT >= 26) {
                    vibrator.vibrate(t.length == 2
                            ? VibrationEffect.createOneShot(t[1], VibrationEffect.DEFAULT_AMPLITUDE)
                            : VibrationEffect.createWaveform(t, -1));
                } else {
                    vibrator.vibrate(t, -1);
                }
            } catch (Exception ignored) { }
        }
    }

    private void openAppDetails() {
        try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); } catch (Exception ignored) { }
    }

    private void notifRefresh() {
        if (web != null) web.evaluateJavascript("window.__bsNotifRefresh && window.__bsNotifRefresh()", null);
    }

    // V86: back from Android settings: set the alarms again (on the minute if now allowed) and refresh the checks
    @Override
    protected void onResume() {
        super.onResume();
        ReminderReceiver.scheduleAll(this);
        notifRefresh();
    }

    // V81: an interruption (call, app switch, screen off) pauses a running exercise
    @Override
    protected void onPause() {
        super.onPause();
        if (web != null) web.evaluateJavascript("window.__bsPause && window.__bsPause()", null);
    }
}
