package com.chargez.batteryguard;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

public class ChargeZTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        refreshTile();
    }

    @Override
    public void onTileAdded() {
        super.onTileAdded();
        refreshTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        SharedPreferences sp = getSharedPreferences(BatteryGuardService.PREFS, MODE_PRIVATE);
        boolean nextState = !sp.getBoolean("fullAlarm", true);
        sp.edit().putBoolean("fullAlarm", nextState).apply();

        Intent svc = new Intent(this, BatteryGuardService.class);
        if (nextState) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(svc);
                } else {
                    startService(svc);
                }
            } catch (Exception ignored) {}
        } else {
            try {
                BatteryGuardService.stopAlarm();
                stopService(svc);
            } catch (Exception ignored) {}
        }
        refreshTile();
    }

    private void refreshTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        SharedPreferences sp = getSharedPreferences(BatteryGuardService.PREFS, MODE_PRIVATE);
        boolean enabled = sp.getBoolean("fullAlarm", true);
        int targetPct = sp.getInt("targetPct", 80);

        tile.setState(enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel("ChargeZ");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.setSubtitle(enabled ? ("ON · " + targetPct + "%") : "OFF");
        }
        tile.updateTile();
    }
}
