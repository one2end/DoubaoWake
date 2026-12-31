package com.desmond.doubowake;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Boot recovery. BOOT_COMPLETED runs after the user has unlocked at least once, so this path never
 * tries to get around a secure keyguard. The overlay-permission-exempt WakeActivity supplies the
 * visible moment Android 12+ requires for starting a microphone foreground service.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        L.init(context);
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)) return;
        if (!WakeStore.listeningEnabled(context)) {
            L.i("BOOT_SKIP listening_disabled action=" + action);
            return;
        }
        if (!PermissionState.hasMic(context) || !PermissionState.hasOverlay(context)) {
            L.i("BOOT_SKIP missing_permission action=" + action);
            return;
        }
        try {
            context.startActivity(new Intent(context, WakeActivity.class)
                    .setAction(WakeActivity.ACTION_START_SERVICE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS));
            L.i("BOOT_BOOTSTRAP_STARTED action=" + action);
        } catch (Throwable t) {
            L.e("BOOT_BOOTSTRAP_FAIL", t);
        }
    }
}
