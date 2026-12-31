package com.desmond.doubowake;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Starts WakeActivity with a high-priority full-screen-intent notification, and falls back to a
 * direct background Activity start when overlay permission allows it. The fallback covers devices
 * where full-screen intents are disabled or the screen is already unlocked.
 */
public final class WakeLauncher {
    public static final String CHANNEL_WAKE = "doubowake_wake_request";
    private static final int ID_WAKE = 7312;
    private static final AtomicLong SEQUENCE = new AtomicLong(100);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile long handledGeneration;
    private static volatile long cancelledThrough;

    private WakeLauncher() {
    }

    public static long nextGeneration() {
        return SEQUENCE.incrementAndGet();
    }

    public static void request(Context context, long generation, int launchMode) {
        final Context app = context.getApplicationContext();
        L.i("WAKE_REQUEST gen=" + generation);
        ensureChannel(app);
        final Intent intent = new Intent(app, WakeActivity.class)
                .setAction(WakeActivity.ACTION_WAKE_CONFIRM)
                .putExtra(WakeActivity.EXTRA_GENERATION, generation)
                .putExtra(WakeActivity.EXTRA_MODE, launchMode)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(app, ID_WAKE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(app, CHANNEL_WAKE)
                .setSmallIcon(R.drawable.ic_stat_mic)
                .setContentTitle("正在唤起豆包")
                .setContentText("豆包语音唤醒")
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(pi)
                .setFullScreenIntent(pi, true)
                .setAutoCancel(true)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setTimeoutAfter(20000)
                .build();
        try {
            NotificationManager nm = app.getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(ID_WAKE, n);
        } catch (Throwable t) {
            L.e("WAKE_FSI_POST_FAIL", t);
        }

        MAIN.postDelayed(() -> {
            if (generation <= handledGeneration || generation <= cancelledThrough) {
                L.i("WAKE_DIRECT_SKIP gen=" + generation + " already_handled");
                return;
            }
            WakeController c = WakeService.controller();
            if (c == null || c.state() != WakeController.State.LAUNCHING) {
                L.i("WAKE_DIRECT_SKIP gen=" + generation + " state="
                        + (c == null ? "null" : c.state()));
                return;
            }
            L.i("WAKE_DIRECT_START gen=" + generation);
            try {
                app.startActivity(intent);
            } catch (Throwable t) {
                L.e("WAKE_DIRECT_START_FAIL", t);
            }
        }, 1300L);
    }

    static void onWakeActivityOpened(Context context, long generation) {
        handledGeneration = Math.max(handledGeneration, generation);
        try {
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (nm != null) nm.cancel(ID_WAKE);
        } catch (Throwable ignored) {
        }
    }

    public static void cancel(Context context, String reason) {
        cancelledThrough = Math.max(cancelledThrough, SEQUENCE.get());
        try {
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (nm != null) nm.cancel(ID_WAKE);
        } catch (Throwable ignored) {
        }
        DoubaoAccessibilityService.disarmAutomation("launcher:" + reason);
    }

    static void ensureChannel(Context c) {
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm == null || nm.getNotificationChannel(CHANNEL_WAKE) != null) return;
            NotificationChannel ch = new NotificationChannel(CHANNEL_WAKE, "唤醒唤起请求",
                    NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("仅在检测到唤醒词时短暂显示，用于点亮屏幕并进入豆包通话");
            ch.setSound(null, null);
            ch.enableVibration(false);
            ch.setShowBadge(false);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        } catch (Throwable t) {
            L.e("WAKE_CHANNEL_FAIL", t);
        }
    }
}
