package com.desmond.doubowake;

import android.app.Notification;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * Reads only Doubao's call notification metadata (channel/group/id, never content) to know when a
 * realtime call is active or has ended. Based on the mechanism validated on Doubao 16.3.0:
 * channel "call_channel", group "realtime_call_group", notification id 101.
 */
public final class DoubaoNotificationListener extends NotificationListenerService {
    private static volatile boolean CONNECTED;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable recheck = () -> refreshActive("after_remove");

    public static boolean isConnected() {
        return CONNECTED;
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        CONNECTED = true;
        L.i("NLS_CONNECTED");
        main.removeCallbacks(recheck);
        refreshActive("connected");
    }

    @Override
    public void onListenerDisconnected() {
        CONNECTED = false;
        L.i("NLS_DISCONNECTED");
        super.onListenerDisconnected();
    }

    @Override
    public void onDestroy() {
        CONNECTED = false;
        main.removeCallbacks(recheck);
        super.onDestroy();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (!isCallNotification(sbn)) return;
        main.removeCallbacks(recheck);
        CallStateMonitor.setNotificationActive(true, "nls_posted");
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (!isCallNotification(sbn)) return;
        main.removeCallbacks(recheck);
        main.postDelayed(recheck, 1300);
    }

    private static boolean isCallNotification(StatusBarNotification sbn) {
        if (sbn == null || !DoubaoConst.PACKAGE.equals(sbn.getPackageName())) return false;
        Notification n = sbn.getNotification();
        if (n == null) return false;
        String channel = n.getChannelId();
        String group = n.getGroup();
        String groupKey = sbn.getGroupKey();
        return "call_channel".equals(channel)
                || (group != null && group.contains("realtime_call_group"))
                || (groupKey != null && groupKey.contains("realtime_call_group"));
    }

    private void refreshActive(String why) {
        StatusBarNotification[] active;
        try {
            active = getActiveNotifications();
        } catch (Throwable t) {
            L.e("NLS_SCAN_FAIL", t);
            return;
        }
        if (active == null) {
            L.i("NLS_SCAN_NULL why=" + why);
            return;
        }
        boolean found = false;
        for (StatusBarNotification sbn : active) {
            if (isCallNotification(sbn)) {
                found = true;
                break;
            }
        }
        CallStateMonitor.setNotificationActive(found, "nls_" + why);
    }
}
