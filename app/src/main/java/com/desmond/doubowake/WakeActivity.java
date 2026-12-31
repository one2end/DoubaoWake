package com.desmond.doubowake;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Short-lived trampoline for wake and reboot. It turns the screen on when needed, asks the system
 * keyguard to authenticate the user, opens Doubao's official launcher once unlocked, and arms the
 * accessibility click. It never supplies credentials and never dismisses a secure keyguard itself.
 */
public final class WakeActivity extends Activity {
    public static final String ACTION_WAKE_CONFIRM = "com.desmond.doubowake.action.WAKE_CONFIRM";
    public static final String ACTION_START_SERVICE = "com.desmond.doubowake.action.START_SERVICE";
    public static final String EXTRA_GENERATION = "generation";
    public static final String EXTRA_MODE = "launch_mode";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView message;
    private boolean resumed;
    private boolean bootHandled;
    private boolean flowStarted;
    private boolean proceeding;
    private long generation;
    private int launchMode;
    private long lastHandledGeneration;
    private boolean bootAction;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        L.init(this);
        String action = getIntent() == null ? null : getIntent().getAction();
        bootAction = ACTION_START_SERVICE.equals(action);
        if (bootAction) {
            setShowWhenLocked(true);
            setTurnScreenOn(false);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            setShowWhenLocked(true);
            setTurnScreenOn(true);
            setContentView(buildUi());
        }
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
        if (resumed) {
            if (bootAction) maybeStartServiceForBoot();
            else maybeStartWakeFlow();
        }
    }

    private LinearLayout buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.parseColor("#081116"));
        int pad = dp(28);
        root.setPadding(pad, pad, pad, pad);
        message = new TextView(this);
        message.setTextColor(Color.parseColor("#F2F8F7"));
        message.setTextSize(22f);
        message.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        message.setGravity(Gravity.CENTER);
        message.setText("正在唤起豆包…");
        root.addView(message, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView hintText = new TextView(this);
        hintText.setText("豆包唤醒");
        hintText.setTextColor(Color.parseColor("#38E2B3"));
        hintText.setTextSize(13f);
        hintText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hintLp.topMargin = dp(12);
        root.addView(hintText, hintLp);
        return root;
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (bootAction) maybeStartServiceForBoot();
        else maybeStartWakeFlow();
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        if (ACTION_START_SERVICE.equals(intent.getAction())) {
            bootAction = true;
            return;
        }
        if (ACTION_WAKE_CONFIRM.equals(intent.getAction())) {
            long gen = intent.getLongExtra(EXTRA_GENERATION, 0L);
            if (gen <= lastHandledGeneration) return;
            lastHandledGeneration = gen;
            generation = gen;
            launchMode = intent.getIntExtra(EXTRA_MODE, WakeStore.MODE_CONTINUOUS);
            flowStarted = false;
            proceeding = false;
            WakeLauncher.onWakeActivityOpened(this, gen);
            L.i("WAKE_ACTIVITY_OPENED gen=" + gen);
        }
    }

    private void maybeStartWakeFlow() {
        if (bootAction || flowStarted || generation <= 0 || isFinishing()) return;
        flowStarted = true;
        WakeController c = WakeService.controller();
        if (c == null || c.state() != WakeController.State.LAUNCHING) {
            L.i("WAKE_ACTIVITY_IGNORED state=" + (c == null ? "null" : c.state()));
            finish();
            return;
        }
        proceeding = true;
        KeyguardManager km = getSystemService(KeyguardManager.class);
        if (km != null && km.isKeyguardLocked()) {
            L.i("KEYGUARD_LOCKED secure=" + km.isDeviceSecure());
            if (message != null) message.setText("请先解锁手机\n解锁后将自动进入豆包实时通话");
            km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                @Override
                public void onDismissSucceeded() {
                    L.i("KEYGUARD_DISMISSED");
                    proceedAfterUnlock();
                }

                @Override
                public void onDismissCancelled() {
                    abort("UNLOCK_CANCELLED");
                }

                @Override
                public void onDismissError() {
                    KeyguardManager now = getSystemService(KeyguardManager.class);
                    if (now != null && !now.isKeyguardLocked()) {
                        proceedAfterUnlock();
                    } else {
                        abort("UNLOCK_ERROR");
                    }
                }
            });
        } else {
            proceedAfterUnlock();
        }
    }

    private void proceedAfterUnlock() {
        if (isFinishing() || isDestroyed() || !proceeding) return;
        KeyguardManager km = getSystemService(KeyguardManager.class);
        if (km != null && km.isKeyguardLocked()) {
            abort("STILL_LOCKED");
            return;
        }
        WakeController c = WakeService.controller();
        if (c == null || c.state() != WakeController.State.LAUNCHING) {
            L.i("WAKE_ACTIVITY_ABORT controller_not_launching");
            finish();
            return;
        }
        Intent launch;
        try {
            launch = getPackageManager().getLaunchIntentForPackage(DoubaoConst.PACKAGE);
        } catch (Throwable t) {
            launch = null;
        }
        if (launch == null) {
            abort("DOUBAO_NOT_INSTALLED");
            return;
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            startActivity(launch);
            L.i("DOUBAO_LAUNCHED_FROM_WAKE");
        } catch (Throwable t) {
            L.e("DOUBAO_LAUNCH_FAIL", t);
            abort("DOUBAO_LAUNCH_FAIL");
            return;
        }
        boolean armed;
        if (launchMode == WakeStore.MODE_ONESHOT) {
            armed = DoubaoAccessibilityService.armOneShotVoiceInput();
            L.i("WAKE_ACTIVITY_ARM mode=ONESHOT gen=" + generation);
        } else {
            armed = DoubaoAccessibilityService.armAutomation();
            L.i("WAKE_ACTIVITY_ARM mode=CONTINUOUS gen=" + generation);
        }
        if (!armed) {
            L.e("A11Y_NOT_ARMED", null);
            try {
                Toast.makeText(getApplicationContext(),
                        "无障碍服务未连接，无法自动继续", Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
            abort("A11Y_NOT_ARMED");
            return;
        }
        L.i("WAKE_ACTIVITY_DONE gen=" + generation);
        finish();
        overridePendingTransition(0, 0);
    }

    private void abort(String reason) {
        L.i("WAKE_ACTIVITY_ABORT reason=" + reason);
        WakeController c = WakeService.controller();
        if (c != null) c.abortLaunch(reason);
        if (!isFinishing()) {
            finish();
            overridePendingTransition(0, 0);
        }
    }

    private void maybeStartServiceForBoot() {
        if (!bootAction || bootHandled || !resumed || isFinishing()) return;
        bootHandled = true;
        if (!WakeStore.listeningEnabled(this) || WakeService.isForegroundNow()) {
            finish();
            return;
        }
        if (!PermissionState.hasMic(this) || !PermissionState.hasOverlay(this)) {
            L.i("BOOT_START_SKIPPED mic=" + PermissionState.hasMic(this)
                    + " overlay=" + PermissionState.hasOverlay(this));
            finish();
            return;
        }
        ui.postDelayed(() -> {
            try {
                startForegroundService(new Intent(this, WakeService.class)
                        .setAction(WakeService.ACTION_START));
                L.i("BOOT_FGS_REQUEST_OK");
            } catch (Throwable t) {
                L.e("BOOT_FGS_REQUEST_FAIL", t);
            }
            finish();
            overridePendingTransition(0, 0);
        }, 220L);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
