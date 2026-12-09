package com.chargez.batteryguard;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.service.quicksettings.TileService;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.app.ActivityManager;
import android.os.PowerManager;
import android.view.Display;
import android.view.View;
import android.view.WindowManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import org.json.JSONObject;

public class MainActivity extends AppCompatActivity {
    private WebView webView;
    private boolean pageReady = false;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Intent lastBatteryIntent = null;
    private int pollIntervalMs = 2000;
    private String pendingToneSlot = "full";

    private final ActivityResultLauncher<Intent> audioPickerLauncher =
        registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                Uri uri = result.getData().getData();
                if (uri != null) {
                    try {
                        getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (Exception ignored) {}
                    String displayName = getFileDisplayName(uri);
                    SharedPreferences.Editor ed = getSharedPreferences(BatteryGuardService.PREFS, MODE_PRIVATE).edit();
                    String slot = ("heat".equals(pendingToneSlot) || "low".equals(pendingToneSlot)) ? pendingToneSlot : "full";
                    ed.putString("toneUri_" + slot, uri.toString());
                    ed.putString("toneName_" + slot, displayName);
                    ed.apply();
                    final String js = "window.onCustomToneSelected && window.onCustomToneSelected(" + JSONObject.quote(slot) + ", " + JSONObject.quote(displayName) + ");";
                    runOnUiThread(() -> { if (webView != null) webView.evaluateJavascript(js, null); });
                }
            }
        });

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            lastBatteryIntent = intent;
            pushBatteryUpdate(intent);
        }
    };

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (lastBatteryIntent != null) {
                pushBatteryUpdate(lastBatteryIntent);
            }
            handler.postDelayed(this, pollIntervalMs);
        }
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, R.anim.origin_open_enter, R.anim.origin_open_exit);
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, R.anim.origin_close_enter, R.anim.origin_close_exit);
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            handler.postDelayed(() -> {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.POST_NOTIFICATIONS}, 201);
                }
            }, 250);
        }

        webView = new WebView(this);
        setContentView(webView);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);
        webView.setOverScrollMode(WebView.OVER_SCROLL_NEVER);
        webView.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        s.setCacheMode(WebSettings.LOAD_CACHE_ELSE_NETWORK);
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        }
        requestMaxRefreshRate();

        webView.addJavascriptInterface(new AndroidBatteryBridge(), "AndroidBatteryBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                pageReady = true;
                pushHardwareProfile();
                Intent sticky = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (sticky != null) {
                    lastBatteryIntent = sticky;
                    pushBatteryUpdate(sticky);
                }
            }
        });

        webView.loadUrl("file:///android_asset/index.html");
        startGuardService();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Intent sticky = registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (sticky != null) {
            lastBatteryIntent = sticky;
            pushBatteryUpdate(sticky);
        }
        handler.postDelayed(pollRunnable, pollIntervalMs);
    }

    @Override
    protected void onPause() {
        super.onPause();
        try { unregisterReceiver(batteryReceiver); } catch (Exception ignored) {}
        handler.removeCallbacks(pollRunnable);
    }

    private String getFileDisplayName(Uri uri) {
        String name = "Custom Storage Audio";
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String found = cursor.getString(idx);
                    if (found != null && !found.trim().isEmpty()) name = found;
                }
            }
        } catch (Exception ignored) {}
        return name;
    }


    private void requestMaxRefreshRate() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Display display = getWindowManager().getDefaultDisplay();
                if (display != null) {
                    Display.Mode[] modes = display.getSupportedModes();
                    float maxHz = display.getRefreshRate();
                    for (Display.Mode m : modes) {
                        if (m.getRefreshRate() > maxHz) maxHz = m.getRefreshRate();
                    }
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.preferredRefreshRate = maxHz;
                    getWindow().setAttributes(lp);
                }
            }
        } catch (Exception ignored) {}
    }

    private void pushHardwareProfile() {
        if (!pageReady || webView == null) return;
        try {
            String mfg = Build.MANUFACTURER != null ? Build.MANUFACTURER.trim() : "";
            String mdl = Build.MODEL != null ? Build.MODEL.trim() : "Android";
            String fullModel = mdl.toLowerCase().startsWith(mfg.toLowerCase()) ? mdl : (mfg + " " + mdl).trim();

            double ramGb = 4.0;
            try {
                ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
                if (am != null) {
                    ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                    am.getMemoryInfo(mi);
                    ramGb = mi.totalMem / (1024.0 * 1024.0 * 1024.0);
                }
            } catch (Exception ignored) {}

            int cores = Runtime.getRuntime().availableProcessors();
            float hz = 60f;
            try {
                Display d = getWindowManager().getDefaultDisplay();
                if (d != null) hz = d.getRefreshRate();
            } catch (Exception ignored) {}

            boolean ignoringOpt = true;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null) ignoringOpt = pm.isIgnoringBatteryOptimizations(getPackageName());
            }

            JSONObject obj = new JSONObject();
            obj.put("model", fullModel);
            obj.put("ramGb", Math.round(ramGb * 10.0) / 10.0);
            obj.put("cpuCores", cores);
            obj.put("refreshHz", Math.round(hz));
            obj.put("androidVer", "Android " + Build.VERSION.RELEASE);
            obj.put("ignoringBatteryOpt", ignoringOpt);

            final String js = "window.onNativeHardwareProfile && window.onNativeHardwareProfile(" + JSONObject.quote(obj.toString()) + ");";
            runOnUiThread(() -> webView.evaluateJavascript(js, null));
        } catch (Exception ignored) {}
    }

    private void startGuardService() {
        try {
            Intent svc = new Intent(this, BatteryGuardService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svc);
            } else {
                startService(svc);
            }
        } catch (Exception ignored) {}
    }

    private void pushBatteryUpdate(Intent intent) {
        if (!pageReady || webView == null || intent == null) return;
        try {
            int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0);
            int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int pct = (scale > 0) ? Math.round((level * 100f) / scale) : 0;
            float tempC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) / 10f;
            int voltageMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 4000);
            int statusInt = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            int pluggedInt = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            int healthInt = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_GOOD);
            String tech = intent.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY);
            if (tech == null || tech.isEmpty()) tech = "Li-ion";

            boolean isCharging = statusInt == BatteryManager.BATTERY_STATUS_CHARGING || statusInt == BatteryManager.BATTERY_STATUS_FULL;
            String statusStr = "Discharging";
            if (statusInt == BatteryManager.BATTERY_STATUS_CHARGING) statusStr = "Charging";
            else if (statusInt == BatteryManager.BATTERY_STATUS_FULL) statusStr = "Full";
            else if (statusInt == BatteryManager.BATTERY_STATUS_NOT_CHARGING) statusStr = "Not Charging";

            String pluggedStr = "On Battery";
            if (pluggedInt == BatteryManager.BATTERY_PLUGGED_AC) pluggedStr = "AC Fast Charge";
            else if (pluggedInt == BatteryManager.BATTERY_PLUGGED_USB) pluggedStr = "USB Charge";
            else if (pluggedInt == BatteryManager.BATTERY_PLUGGED_WIRELESS) pluggedStr = "Wireless";

            String healthStr = "Good";
            switch (healthInt) {
                case BatteryManager.BATTERY_HEALTH_OVERHEAT: healthStr = "Overheat"; break;
                case BatteryManager.BATTERY_HEALTH_DEAD: healthStr = "Dead"; break;
                case BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE: healthStr = "Over Voltage"; break;
                case BatteryManager.BATTERY_HEALTH_COLD: healthStr = "Cold"; break;
                case BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE: healthStr = "Failure"; break;
            }

            int currentMa = 0;
            try {
                BatteryManager bm = (BatteryManager) getSystemService(BATTERY_SERVICE);
                if (bm != null) {
                    int microAmps = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                    currentMa = Math.abs(microAmps) > 10000 ? (microAmps / 1000) : microAmps;
                    if (isCharging && currentMa < 0) currentMa = Math.abs(currentMa);
                }
            } catch (Exception ignored) {}

            JSONObject obj = new JSONObject();
            obj.put("level", pct);
            obj.put("temperature", tempC);
            obj.put("voltageMv", voltageMv);
            obj.put("currentMa", currentMa);
            obj.put("isCharging", isCharging);
            obj.put("status", statusStr);
            obj.put("plugged", pluggedStr);
            obj.put("health", healthStr);
            obj.put("technology", tech);

            final String js = "window.onNativeBatteryUpdate && window.onNativeBatteryUpdate(" + JSONObject.quote(obj.toString()) + ");";
            runOnUiThread(() -> webView.evaluateJavascript(js, null));
        } catch (Exception ignored) {}
    }

    private class AndroidBatteryBridge {
        @JavascriptInterface
        public void updateAlarmSettings(
            int targetPct, boolean fullAlarm, boolean heatAlarm, int heatLimit,
            boolean lowAlarm, int lowLimit, String alertMode, int alarmVolume,
            boolean voiceAlert, boolean autoStopUnplug, boolean autoOpenOnPlug
        ) {
            SharedPreferences.Editor ed = getSharedPreferences(BatteryGuardService.PREFS, MODE_PRIVATE).edit();
            ed.putInt("targetPct", targetPct);
            ed.putBoolean("fullAlarm", fullAlarm);
            ed.putBoolean("heatAlarm", heatAlarm);
            ed.putInt("heatLimit", heatLimit);
            ed.putBoolean("lowAlarm", lowAlarm);
            ed.putInt("lowLimit", lowLimit);
            ed.putString("alertMode", alertMode != null ? alertMode : "sound_vibrate");
            ed.putInt("alarmVolume", alarmVolume);
            ed.putBoolean("voiceAlert", voiceAlert);
            ed.putBoolean("autoStopUnplug", autoStopUnplug);
            ed.putBoolean("autoOpenOnPlug", autoOpenOnPlug);
            ed.apply();
            syncQuickTileState();
        }

        @JavascriptInterface
        public void setPollIntervalMs(int ms) {
            pollIntervalMs = Math.max(1200, Math.min(8000, ms));
        }

        @JavascriptInterface
        public void requestIgnoreBatteryOptimization() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    try {
                        Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                        intent.setData(Uri.parse("package:" + getPackageName()));
                        startActivity(intent);
                    } catch (Exception ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void ensureAutoLaunchPermission() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(MainActivity.this)) {
                    try {
                        Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()));
                        startActivity(intent);
                    } catch (Exception ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void pickCustomToneFor(String slot) {
            pendingToneSlot = ("heat".equals(slot) || "low".equals(slot)) ? slot : "full";
            runOnUiThread(() -> {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("audio/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/mpeg", "audio/wav", "audio/x-wav", "audio/mp4", "audio/ogg", "audio/aac", "audio/flac", "audio/*"});
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                audioPickerLauncher.launch(intent);
            });
        }

        @JavascriptInterface
        public void clearCustomToneFor(String slot) {
            String s = ("heat".equals(slot) || "low".equals(slot)) ? slot : "full";
            SharedPreferences.Editor ed = getSharedPreferences(BatteryGuardService.PREFS, MODE_PRIVATE).edit();
            ed.remove("toneUri_" + s);
            ed.remove("toneName_" + s);
            ed.apply();
        }

        @JavascriptInterface
        public void startNativeAlarm(String title, String subtitle, String alarmType) {
            String msg = (title != null ? title : "") + ". " + (subtitle != null ? subtitle : "");
            BatteryGuardService.playAlarm(MainActivity.this, msg, alarmType != null ? alarmType : "full");
        }

        @JavascriptInterface
        public void stopNativeAlarm() {
            BatteryGuardService.stopAlarm();
        }

        @JavascriptInterface
        public void setBackgroundGuard(boolean enabled) {
            getSharedPreferences(BatteryGuardService.PREFS, MODE_PRIVATE).edit().putBoolean("fullAlarm", enabled).apply();
            syncQuickTileState();
            runOnUiThread(() -> {
                if (enabled) startGuardService();
                else try { stopService(new Intent(MainActivity.this, BatteryGuardService.class)); } catch (Exception ignored) {}
            });
        }
    }

    @Override
    public void finish() {
        super.finish();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overridePendingTransition(R.anim.origin_close_enter, R.anim.origin_close_exit);
        }
    }

    private void syncQuickTileState() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                TileService.requestListeningState(this, new ComponentName(this, ChargeZTileService.class));
            }
        } catch (Exception ignored) {}
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pageReady && webView != null) {
            boolean enabled = getSharedPreferences(BatteryGuardService.PREFS, MODE_PRIVATE).getBoolean("fullAlarm", true);
            webView.evaluateJavascript("window.onNativeTileSync && window.onNativeTileSync(" + enabled + ");", null);
        }
    }
}
