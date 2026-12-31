package com.desmond.doubowake;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Combines two call signals:
 *  - the official Doubao ongoing notification (authoritative when the listener is connected);
 *  - the visible RealtimeCallActivity / call controls observed by our accessibility service.
 *
 * When the notification listener proves the call is gone, any stale accessibility flag is cleared
 * as well, so leaving a call from another app or with the screen off can never leave KWS paused.
 */
public final class CallStateMonitor {
    public interface Listener {
        void onCallStateChanged(boolean active, String why);
    }

    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile boolean notificationActive;
    private static volatile boolean accessibilityActive;
    private static volatile String lastWhy = "init";

    private CallStateMonitor() {
    }

    public static void addListener(Listener l) {
        if (l != null) LISTENERS.addIfAbsent(l);
    }

    public static void removeListener(Listener l) {
        if (l != null) LISTENERS.remove(l);
    }

    public static boolean isCallActive() {
        return notificationActive || accessibilityActive;
    }

    public static boolean isNotificationActive() {
        return notificationActive;
    }

    public static boolean isAccessibilityActive() {
        return accessibilityActive;
    }

    public static String describe() {
        return "notification=" + notificationActive + ", accessibility=" + accessibilityActive
                + ", why=" + lastWhy;
    }

    public static void setNotificationActive(boolean active, String why) {
        boolean changed = notificationActive != active;
        boolean before = isCallActive();
        notificationActive = active;
        if (changed) {
            lastWhy = why == null ? "notification" : why;
            L.i("CALL_SIGNAL notification=" + active + " why=" + lastWhy);
        }
        if (!active && accessibilityActive) {
            // The notification listener re-scanned Doubao's active notifications and found no call.
            // Accessibility has no events from other apps (privacy), so clear its stale state here.
            accessibilityActive = false;
            L.i("CALL_SIGNAL accessibility_cleared_by_notification_end");
        }
        notifyIfChanged(before, why);
    }

    public static void setAccessibilityCallScreen(boolean active, String why) {
        boolean changed = accessibilityActive != active;
        boolean before = isCallActive();
        accessibilityActive = active;
        if (changed) {
            lastWhy = why == null ? "accessibility" : why;
            L.i("CALL_SIGNAL accessibility=" + active + " why=" + lastWhy);
        }
        notifyIfChanged(before, why);
    }

    private static void notifyIfChanged(boolean before, String why) {
        boolean now = isCallActive();
        if (before == now) return;
        L.i("CALL_STATE active=" + now + " " + describe());
        for (Listener l : LISTENERS) {
            try {
                l.onCallStateChanged(now, why == null ? "signal" : why);
            } catch (Throwable t) {
                L.e("CALL_LISTENER_FAIL", t);
            }
        }
    }
}
