package com.chargez.batteryguard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

public class BootAndPowerReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        try {
            Intent svc = new Intent(context, BatteryGuardService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(svc);
            } else {
                context.startService(svc);
            }
        } catch (Exception ignored) {}

        if (Intent.ACTION_POWER_CONNECTED.equals(action)) {
            SharedPreferences sp = context.getSharedPreferences(BatteryGuardService.PREFS, Context.MODE_PRIVATE);
            if (sp.getBoolean("autoOpenOnPlug", true)) {
                try {
                    Intent launch = new Intent(context, MainActivity.class);
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                    context.startActivity(launch);
                } catch (Exception ignored) {}
            }
        }
    }
}
