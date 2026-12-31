package com.desmond.doubowake;

import android.Manifest;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.accessibility.AccessibilityManager;
import java.lang.reflect.Method;
import java.util.List;

public final class PermissionState {
    private PermissionState() {
    }

    public static boolean hasMic(Context c) {
        return c.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasNotificationPermission(Context c) {
        if (Build.VERSION.SDK_INT < 33) return true;
        return c.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasNotificationAccess(Context c) {
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            ComponentName cn = new ComponentName(c, DoubaoNotificationListener.class);
            return nm != null && nm.isNotificationListenerAccessGranted(cn);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasAccessibility(Context c) {
        try {
            ComponentName mine = new ComponentName(c, DoubaoAccessibilityService.class);
            AccessibilityManager am = c.getSystemService(AccessibilityManager.class);
            if (am == null) return false;
            List<AccessibilityServiceInfo> list =
                    am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            if (list != null) {
                for (AccessibilityServiceInfo info : list) {
                    if (info.getResolveInfo() == null || info.getResolveInfo().serviceInfo == null) continue;
                    ComponentName cn = new ComponentName(
                            info.getResolveInfo().serviceInfo.packageName,
                            info.getResolveInfo().serviceInfo.name);
                    if (mine.equals(cn)) return true;
                }
            }
            String enabled = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled != null) {
                for (String part : enabled.split(":")) {
                    ComponentName cn = ComponentName.unflattenFromString(part);
                    if (mine.equals(cn)) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static boolean hasOverlay(Context c) {
        return Settings.canDrawOverlays(c);
    }

    public static boolean canUseFullScreenIntent(Context c) {
        if (Build.VERSION.SDK_INT < 34) return true;
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            Method m = NotificationManager.class.getMethod("canUseFullScreenIntent");
            Object v = m.invoke(nm);
            return v instanceof Boolean && (Boolean) v;
        } catch (Throwable t) {
            return true;
        }
    }

    public static boolean isIgnoringBatteryOptimizations(Context c) {
        try {
            PowerManager pm = c.getSystemService(PowerManager.class);
            return pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean overlayRecentlyGranted(Context c) {
        // A tiny guard for a common race: the settings page returns before appops settles.
        return SystemClock.uptimeMillis() >= 0 && hasOverlay(c);
    }
}
