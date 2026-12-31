package com.desmond.doubowake;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

public final class PowerState {
    private PowerState() {
    }

    private static Intent battery(Context c) {
        try {
            return c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean isCharging(Context c) {
        Intent i = battery(c);
        if (i == null) return false;
        int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        int plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        return plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL;
    }

    public static int percent(Context c) {
        Intent i = battery(c);
        if (i == null) return -1;
        int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        if (level < 0 || scale <= 0) return -1;
        return Math.max(0, Math.min(100, Math.round(level * 100f / scale)));
    }

    public static String describe(Context c) {
        int p = percent(c);
        return (p >= 0 ? p + "%" : "未知电量") + " · " + (isCharging(c) ? "充电中" : "电源供电");
    }
}
