package com.desmond.doubowake;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * Microphone foreground service. It owns the KWS controller, keeps the listening notification up
 * to date, and reacts to charger state for the optional charging-only low-power mode.
 */
public final class WakeService extends Service {
    public static final String ACTION_START = "com.desmond.doubowake.action.START";
    public static final String ACTION_STOP = "com.desmond.doubowake.action.STOP";
    private static final String CHANNEL = "doubowake_listening";
    private static final int NOTIFICATION_ID = 7311;

    private static volatile WakeService instance;
    private static volatile boolean FOREGROUND;
    private static volatile WakeController controller;
    private Handler main;
    private BroadcastReceiver powerReceiver;
    private boolean powerRegistered;

    public static WakeController controller() {
        return controller;
    }

    public static boolean isForegroundNow() {
        return FOREGROUND;
    }

    public static void refreshNotification(Context context) {
        WakeService s = instance;
        if (s == null || !FOREGROUND) return;
        Handler h = s.main;
        if (h != null) h.post(s::refreshInternal);
    }

    public static void applySettings() {
        WakeController c = controller;
        if (c != null) c.onSettingsChanged();
        WakeService s = instance;
        if (s != null) refreshNotification(s);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        L.init(this);
        instance = this;
        main = new Handler(Looper.getMainLooper());
        ensureChannel();
        WakeLauncher.ensureChannel(this);
        powerReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                WakeController c = controller;
                if (c != null) c.onPowerChanged();
            }
        };
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_BATTERY_CHANGED);
            filter.addAction(Intent.ACTION_POWER_CONNECTED);
            filter.addAction(Intent.ACTION_POWER_DISCONNECTED);
            registerReceiver(powerReceiver, filter);
            powerRegistered = true;
        } catch (Throwable t) {
            L.e("POWER_RECEIVER_REGISTER_FAIL", t);
        }
        L.i("SERVICE_CREATE");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopByUser();
            return START_NOT_STICKY;
        }
        if (intent == null && !WakeStore.listeningEnabled(this)) {
            L.i("FGS_STICKY_SKIP disabled");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!FOREGROUND) {
            try {
                ensureChannel();
                startForeground(NOTIFICATION_ID, buildNotification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
                FOREGROUND = true;
                WakeStore.setListeningEnabled(this, true);
                L.i("FGS_START_OK action=" + action);
            } catch (Throwable t) {
                L.e("FGS_START_FAIL", t);
                stopSelf();
                return START_NOT_STICKY;
            }
        } else {
            refreshInternal();
            L.i("FGS_ALREADY_RUNNING action=" + action);
        }

        if (controller == null) {
            WakeController c = new WakeController(getApplicationContext());
            controller = c;
            c.start();
        } else if (ACTION_START.equals(action)) {
            controller.onSettingsChanged();
        }
        refreshNotification(this);
        return START_STICKY;
    }

    public static boolean requestStart(Context context) {
        try {
            context.startForegroundService(new Intent(context, WakeService.class)
                    .setAction(ACTION_START));
            return true;
        } catch (Throwable t) {
            L.e("FGS_REQUEST_FAIL", t);
            return false;
        }
    }

    private void stopByUser() {
        L.i("FGS_STOP_FROM_ACTION");
        WakeStore.setListeningEnabled(this, false);
        WakeController c = controller;
        controller = null;
        if (c != null) c.stop();
        WakeLauncher.cancel(this, "user_stop");
        FOREGROUND = false;
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        stopSelf();
    }

    private void ensureChannel() {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null || nm.getNotificationChannel(CHANNEL) != null) return;
            NotificationChannel ch = new NotificationChannel(CHANNEL, "唤醒监听",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("显示豆包唤醒的监听、通话和暂停状态");
            ch.setShowBadge(false);
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        } catch (Throwable t) {
            L.e("LISTEN_CHANNEL_FAIL", t);
        }
    }

    private Notification buildNotification() {
        WakeController c = controller;
        WakeController.State s = c == null ? null : c.state();
        String status;
        if (s == null || s == WakeController.State.STARTING
                || s == WakeController.State.LOADING) {
            status = "正在加载本地模型…";
        } else if (s == WakeController.State.LISTENING) {
            status = "正在监听";
        } else if (s == WakeController.State.MIC_RELEASING) {
            status = "已唤醒，正在释放麦克风…";
        } else if (s == WakeController.State.LAUNCHING) {
            status = c != null && c.launchMode() == WakeStore.MODE_ONESHOT
                    ? "正在打开豆包语音输入…" : "正在进入豆包实时通话…";
        } else if (s == WakeController.State.IN_CALL) {
            status = "通话中 · 已释放麦克风";
        } else if (s == WakeController.State.WAITING_RESUME
                || s == WakeController.State.REACQUIRING) {
            status = "通话结束，正在恢复监听…";
        } else if (s == WakeController.State.CHARGING_PAUSED) {
            status = "等待充电 · 已暂停监听";
        } else if (s == WakeController.State.EXTERNAL_COMMUNICATION) {
            status = "系统通话中 · 已释放麦克风";
        } else if (s == WakeController.State.ERROR) {
            status = "监听异常，正在重试…";
        } else if (s == WakeController.State.MIC_BLOCKED) {
            status = "麦克风被禁用 · 点击打开应用授权";
        } else {
            status = "已停止";
        }
        String title = "豆包唤醒 · " + status;
        String text = "“" + WakeStore.callPhrase(this) + "”连续问答 · “"
                + WakeStore.voicePhrase(this) + "”一问一答 · " + PowerState.describe(this);
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, WakeService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Action stopAction = new Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "停止监听", stop).build();
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_mic)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text
                        + "\n本地离线识别 · 不保存、不上传录音"))
                .setContentIntent(open)
                .addAction(stopAction)
                .setOngoing(true)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setLocalOnly(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .build();
    }

    private void refreshInternal() {
        if (!FOREGROUND || instance != this) return;
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification());
        } catch (Throwable t) {
            L.e("NOTIFICATION_REFRESH_FAIL", t);
        }
    }

    @Override
    public void onDestroy() {
        L.i("SERVICE_DESTROY foreground=" + FOREGROUND);
        FOREGROUND = false;
        if (powerRegistered) {
            try {
                unregisterReceiver(powerReceiver);
            } catch (Throwable ignored) {
            }
            powerRegistered = false;
        }
        WakeController c = controller;
        controller = null;
        if (c != null) c.stop();
        if (instance == this) instance = null;
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
