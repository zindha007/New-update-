package com.chargez.batteryguard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.IBinder;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.tts.TextToSpeech;

import androidx.core.app.NotificationCompat;

import java.util.Locale;

public class BatteryGuardService extends Service {
    public static final String CHANNEL_ID = "chargez_guard_channel";
    public static final String PREFS = "chargez_prefs";
    private static Ringtone activeRingtone;
    private static MediaPlayer activeMediaPlayer;
    private static Vibrator activeVibrator;
    private static TextToSpeech activeTts;
    private int lastTriggeredTarget = -1;
    private boolean wasCharging = false;

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);

            if (Intent.ACTION_POWER_CONNECTED.equals(action)) {
                if (sp.getBoolean("autoOpenOnPlug", true)) {
                    openMainActivity(context);
                }
                return;
            }

            int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int pct = (scale > 0) ? Math.round((level * 100f) / scale) : 0;
            float tempC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) / 10f;
            int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL;

            int targetPct = sp.getInt("targetPct", 80);
            boolean fullAlarm = sp.getBoolean("fullAlarm", true);
            boolean heatAlarm = sp.getBoolean("heatAlarm", true);
            int heatLimit = sp.getInt("heatLimit", 42);
            boolean autoStopUnplug = sp.getBoolean("autoStopUnplug", true);
            boolean autoOpenOnPlug = sp.getBoolean("autoOpenOnPlug", true);

            if (charging && !wasCharging && autoOpenOnPlug) {
                openMainActivity(context);
            }
            wasCharging = charging;

            updateNotification(pct, tempC, targetPct, charging);

            if (!charging && autoStopUnplug) {
                stopAlarm();
            }

            if (!charging || pct < targetPct) {
                lastTriggeredTarget = -1;
            }
            if (fullAlarm && charging && pct >= targetPct && lastTriggeredTarget != targetPct) {
                lastTriggeredTarget = targetPct;
                playAlarm(context, "Battery reached " + pct + " percent. Please unplug your charger.", "full");
            } else if (heatAlarm && tempC >= heatLimit) {
                playAlarm(context, "Warning. Battery temperature reached " + String.format(Locale.US, "%.1f", tempC) + " degrees.", "heat");
            }
        }
    };

    private void openMainActivity(Context context) {
        try {
            Intent launch = new Intent(context, MainActivity.class);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            context.startActivity(launch);
        } catch (Exception ignored) {}
    }

    public static void playAlarm(Context ctx, String voiceMessage, String alarmType) {
        try {
            stopAlarm();
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, MODE_PRIVATE);
            String alertMode = sp.getString("alertMode", "sound_vibrate");
            int volumePct = sp.getInt("alarmVolume", 90);
            boolean voiceAlert = sp.getBoolean("voiceAlert", true);
            String slot = ("heat".equals(alarmType) || "low".equals(alarmType)) ? alarmType : "full";
            String customUriStr = sp.getString("toneUri_" + slot, "");
            float vol = Math.max(0.2f, Math.min(1.0f, volumePct / 100f));

            if (!"vibrate_only".equals(alertMode)) {
                boolean startedCustom = false;
                if (customUriStr != null && !customUriStr.isEmpty()) {
                    try {
                        Uri customUri = Uri.parse(customUriStr);
                        activeMediaPlayer = new MediaPlayer();
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                            activeMediaPlayer.setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ALARM)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build());
                        }
                        activeMediaPlayer.setDataSource(ctx.getApplicationContext(), customUri);
                        activeMediaPlayer.setLooping(true);
                        activeMediaPlayer.setVolume(vol, vol);
                        activeMediaPlayer.prepare();
                        activeMediaPlayer.start();
                        startedCustom = true;
                    } catch (Exception ignored) {
                        startedCustom = false;
                    }
                }
                if (!startedCustom) {
                    Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
                    if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
                    activeRingtone = RingtoneManager.getRingtone(ctx.getApplicationContext(), uri);
                    if (activeRingtone != null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                            activeRingtone.setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ALARM)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build());
                        }
                        activeRingtone.play();
                    }
                }
            }

            if (!"sound_only".equals(alertMode)) {
                activeVibrator = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
                if (activeVibrator != null && activeVibrator.hasVibrator()) {
                    long[] pattern = {0, 500, 300, 500, 300};
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        activeVibrator.vibrate(VibrationEffect.createWaveform(pattern, 0));
                    } else {
                        activeVibrator.vibrate(pattern, 0);
                    }
                }
            }

            if (voiceAlert && voiceMessage != null && !voiceMessage.isEmpty()) {
                activeTts = new TextToSpeech(ctx.getApplicationContext(), status -> {
                    if (status == TextToSpeech.SUCCESS && activeTts != null) {
                        activeTts.setLanguage(Locale.US);
                        activeTts.speak(voiceMessage, TextToSpeech.QUEUE_FLUSH, null, "chargez_tts");
                    }
                });
            }
        } catch (Exception ignored) {}
    }

    public static void stopAlarm() {
        try {
            if (activeMediaPlayer != null) {
                if (activeMediaPlayer.isPlaying()) activeMediaPlayer.stop();
                activeMediaPlayer.release();
                activeMediaPlayer = null;
            }
            if (activeRingtone != null && activeRingtone.isPlaying()) activeRingtone.stop();
            activeRingtone = null;
            if (activeVibrator != null) activeVibrator.cancel();
            activeVibrator = null;
            if (activeTts != null) {
                activeTts.stop();
                activeTts.shutdown();
                activeTts = null;
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        startForeground(101, buildNotification("Monitoring battery & heat..."));
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(Intent.ACTION_POWER_CONNECTED);
        registerReceiver(batteryReceiver, filter);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        try { unregisterReceiver(batteryReceiver); } catch (Exception ignored) {}
        stopAlarm();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "ChargeZ Battery Monitor", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ChargeZ Guard Active")
            .setContentText(text)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pi)
            .setOngoing(true)
            .build();
    }

    private void updateNotification(int pct, float tempC, int targetPct, boolean charging) {
        try {
            String msg = pct + "% · " + String.format(Locale.US, "%.1f", tempC) + "°C · " + (charging ? "Alarm at " + targetPct + "%" : "On Battery");
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(101, buildNotification(msg));
        } catch (Exception ignored) {}
    }
}
