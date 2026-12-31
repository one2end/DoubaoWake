package com.desmond.doubowake;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.List;
import java.util.Locale;

/**
 * User-authorised accessibility helper, scoped to the official Doubao package only.
 *
 * Continuous mode:
 *   1. during a wake launch, click Doubao's own "打电话" entry with ACTION_CLICK;
 *   2. recognise the realtime-call window and, when "连续问答：语音退出与自动返回" is enabled,
 *      show the call's visible captions and match ONLY user-side caption nodes for
 *      "豆包退出"/"豆包再见"; on a match click Doubao's own hang-up button.
 *
 * One-shot mode (does NOT start a call):
 *   1. after WakeActivity opens Doubao's chat, tap the voice-input icon if needed;
 *   2. play a short audible cue, then hold the "按住说话" area with an accessibility gesture for
 *      about six seconds; releasing it lets Doubao send the spoken question;
 *   3. after a short settle time, ask the wake controller to resume local KWS.
 *      Chat contents and captions are not read in this mode.
 *
 * Call-caption text is read only while the call screen is visible and the feature is enabled; it
 * is matched in memory and never logged, persisted or uploaded. The assistant-side transcript is
 * never read. No keyguard interaction is performed.
 */
public final class DoubaoAccessibilityService extends AccessibilityService implements CallStateMonitor.Listener {
    private static final int ARM_CALL = 1;
    private static final int ARM_ONESHOT_VOICE = 2;

    private static final String EXIT_CONTINUOUS = "豆包退出";
    private static final String EXIT_BYE = "豆包再见";
    private static final long BYE_POLL_MS = 500L;

    private static final long ONESHOT_VOICE_HOLD_MS = 6000L;
    private static final long ONESHOT_VOICE_SETTLE_MS = 2500L;
    private static final long ONESHOT_VOICE_TIMEOUT_MS = 30000L;

    private static volatile DoubaoAccessibilityService instance;
    private static volatile long pendingArmAt;
    private static volatile int pendingArmMode;

    private final Handler main = new Handler(Looper.getMainLooper());

    // Continuous-mode call-entry automation.
    private final Runnable attemptRunnable = this::attemptClick;
    private volatile boolean automationActive;
    private long automationDeadline;
    private boolean attemptScheduled;

    // Continuous-mode call exit caption monitoring.
    private final Runnable byeMonitorRunnable = this::pollByeControl;
    private boolean inCallUi;
    private boolean byeMonitorScheduled;
    private boolean byeHangupDone;
    private boolean subtitleReady;
    private boolean subtitleButtonMissingLogged;
    private int subtitleFailures;
    private long subtitleLastTryAt;
    private long byeLastTryAt;
    private int byeHangupAttempts;
    private String hangupTrigger;

    // One-shot voice-input gesture automation.
    private final Runnable oneShotVoiceRunnable = this::runOneShotVoiceStep;
    private boolean oneShotVoiceActive;
    private long oneShotVoiceDeadline;
    private int oneShotPhase;
    private int oneShotTapAttempts;
    private int oneShotSwitchChecks;
    private int oneShotBackPresses;
    private long oneShotUiMissingSince;
    private float holdX;
    private float holdY;

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        CallStateMonitor.addListener(this);
        L.i("A11Y_CONNECTED");
        CallStateMonitor.setAccessibilityCallScreen(false, "a11y_connected");
        inspectNow("connected");
        long requestedAt = pendingArmAt;
        int armMode = pendingArmMode;
        pendingArmAt = 0;
        pendingArmMode = 0;
        if (requestedAt > 0 && SystemClock.uptimeMillis() - requestedAt <= 8000L) {
            if (armMode == ARM_ONESHOT_VOICE) {
                L.i("A11Y_PENDING_ARM_CONSUMED mode=ONESHOT_VOICE");
                armOneShotOnMain();
            } else if (armMode == ARM_CALL) {
                L.i("A11Y_PENDING_ARM_CONSUMED mode=CALL");
                armOnMain();
            }
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        int type = event.getEventType();
        boolean windowState = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
        if (!windowState && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return;
        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null || !DoubaoConst.PACKAGE.contentEquals(pkgCs)) return;
        CharSequence clsCs = event.getClassName();
        String cls = clsCs == null ? "" : clsCs.toString();

        if (windowState) {
            AccessibilityNodeInfo root = safeRoot();
            boolean callWindow = cls.contains("RealtimeCallActivity");
            boolean callControls = root != null && hasCallControls(root);
            if (callWindow || callControls) {
                CallStateMonitor.setAccessibilityCallScreen(true, "a11y_call_window");
                enterCallUi();
            } else if (root != null && (cls.contains("MainActivity") || cls.contains("home")
                    || cls.contains("alias"))) {
                CallStateMonitor.setAccessibilityCallScreen(false, "a11y_main_window");
                leaveCallUi();
            }
        }
        if (automationActive) scheduleAttempt(windowState ? 180 : 420);
    }

    @Override
    public void onCallStateChanged(boolean active, String why) {
        main.post(() -> {
            if (instance != this || active) return;
            if (inCallUi) L.i("CALL_UI_RESET_CALL_ENDED");
            inCallUi = false;
            resetByeSession();
        });
    }

    @Override
    public void onInterrupt() {
        L.i("A11Y_INTERRUPT");
    }

    @Override
    public void onDestroy() {
        L.i("A11Y_DESTROY");
        stopAutomation("destroyed");
        stopByeMonitor();
        inCallUi = false;
        stopOneShotVoice("destroyed");
        CallStateMonitor.removeListener(this);
        CallStateMonitor.setAccessibilityCallScreen(false, "a11y_destroyed");
        if (instance == this) instance = null;
        super.onDestroy();
    }

    // ---------------- arming / cancellation ----------------

    /** Continuous mode: click Doubao's own call entry after WakeActivity opens Doubao. */
    public static boolean armAutomation() {
        return requestArm(ARM_CALL);
    }

    /**
     * One-shot mode: after WakeActivity opens Doubao, switch to voice input, hold the talk button
     * for a bounded window and release it. Does not open a realtime call.
     */
    public static boolean armOneShotVoiceInput() {
        return requestArm(ARM_ONESHOT_VOICE);
    }

    private static boolean requestArm(int mode) {
        DoubaoAccessibilityService s = instance;
        if (s == null) {
            pendingArmAt = SystemClock.uptimeMillis();
            pendingArmMode = mode;
            L.i("A11Y_ARM_PENDING mode="
                    + (mode == ARM_ONESHOT_VOICE ? "ONESHOT_VOICE" : "CALL"));
            return true;
        }
        s.main.post(() -> {
            if (mode == ARM_ONESHOT_VOICE) s.armOneShotOnMain();
            else s.armOnMain();
        });
        return true;
    }

    /** Cancels both call-entry automation and any in-flight one-shot voice gesture. */
    public static void disarmAutomation(String reason) {
        pendingArmAt = 0;
        pendingArmMode = 0;
        DoubaoAccessibilityService s = instance;
        if (s != null) {
            s.main.post(() -> {
                s.stopAutomation(reason);
                s.stopOneShotVoice("disarmed:" + reason);
            });
        }
    }

    public static boolean isConnected() {
        return instance != null;
    }

    // ---------------- continuous mode: call entry ----------------

    private void armOnMain() {
        stopOneShotVoice("replaced_by_call_automation");
        automationActive = true;
        automationDeadline = SystemClock.uptimeMillis() + 16000L;
        attemptScheduled = false;
        main.removeCallbacks(attemptRunnable);
        L.i("A11Y_AUTOMATION_ARMED");
        attemptClick();
    }

    private void stopAutomation(String reason) {
        boolean was = automationActive;
        automationActive = false;
        attemptScheduled = false;
        main.removeCallbacks(attemptRunnable);
        if (was) L.i("A11Y_AUTOMATION_STOPPED reason=" + reason);
    }

    private void scheduleAttempt(long delayMs) {
        if (!automationActive || attemptScheduled) return;
        attemptScheduled = true;
        main.postDelayed(attemptRunnable, delayMs);
    }

    private void attemptClick() {
        attemptScheduled = false;
        if (!automationActive) return;
        if (SystemClock.uptimeMillis() > automationDeadline) {
            stopAutomation("timeout");
            return;
        }
        if (CallStateMonitor.isCallActive()) {
            stopAutomation("call_active");
            return;
        }
        AccessibilityNodeInfo root = safeRoot();
        if (root == null) {
            scheduleAttempt(350);
            return;
        }
        if (!DoubaoConst.PACKAGE.contentEquals(root.getPackageName())) {
            scheduleAttempt(400);
            return;
        }
        if (hasCallControls(root)) {
            CallStateMonitor.setAccessibilityCallScreen(true, "a11y_call_ui");
            enterCallUi();
            stopAutomation("call_ui_visible");
            return;
        }
        AccessibilityNodeInfo target = findCallEntry(root);
        if (target == null) {
            scheduleAttempt(400);
            return;
        }
        boolean clicked = clickWithAncestors(target);
        L.i("A11Y_CALL_CLICK result=" + clicked);
        if (clicked) {
            stopAutomation("click_sent");
        } else {
            scheduleAttempt(500);
        }
    }

    private AccessibilityNodeInfo findCallEntry(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> top = null;
        try {
            top = root.findAccessibilityNodeInfosByViewId(DoubaoConst.ID_CALL_BUTTON);
        } catch (Throwable t) {
            L.e("A11Y_FIND_ID_FAIL", t);
        }
        AccessibilityNodeInfo fromId = firstVisible(top);
        if (fromId != null) {
            L.i("A11Y_ENTRY_FOUND source=view_id");
            return fromId;
        }
        List<AccessibilityNodeInfo> nodes = null;
        try {
            nodes = root.findAccessibilityNodeInfosByText("打电话");
        } catch (Throwable t) {
            L.e("A11Y_FIND_TEXT_FAIL", t);
        }
        if (nodes != null) {
            for (AccessibilityNodeInfo n : nodes) {
                if (n == null || !n.isVisibleToUser()) continue;
                CharSequence text = n.getText();
                CharSequence desc = n.getContentDescription();
                String id = safeViewId(n);
                boolean exact = (text != null && "打电话".contentEquals(text))
                        || (desc != null && "打电话".contentEquals(desc));
                boolean knownId = id != null && (id.endsWith("real_time_call")
                        || id.endsWith("real_time_call_ic_container"));
                if (exact || knownId) {
                    L.i("A11Y_ENTRY_FOUND source=label");
                    return n;
                }
            }
        }
        return null;
    }

    // ---------------- continuous mode: caption-based voice exit ----------------

    private void enterCallUi() {
        if (inCallUi) return;
        inCallUi = true;
        resetByeSession();
        L.i("CALL_UI_ENTERED byeEnabled=" + WakeStore.byeHangupEnabled(this));
        scheduleByeMonitor(400L);
    }

    private void leaveCallUi() {
        if (!inCallUi) return;
        inCallUi = false;
        resetByeSession();
        L.i("CALL_UI_LEFT");
    }

    private void scheduleByeMonitor(long delayMs) {
        if (!inCallUi || byeMonitorScheduled) return;
        byeMonitorScheduled = true;
        main.postDelayed(byeMonitorRunnable, delayMs);
    }

    private void stopByeMonitor() {
        byeMonitorScheduled = false;
        main.removeCallbacks(byeMonitorRunnable);
    }

    private void resetByeSession() {
        stopByeMonitor();
        byeHangupDone = false;
        subtitleReady = false;
        subtitleButtonMissingLogged = false;
        subtitleFailures = 0;
        subtitleLastTryAt = 0;
        byeLastTryAt = 0;
        byeHangupAttempts = 0;
        hangupTrigger = null;
    }

    private void pollByeControl() {
        byeMonitorScheduled = false;
        if (!inCallUi || byeHangupDone) return;
        if (!WakeStore.byeHangupEnabled(this)) {
            // Feature is off: do not inspect the call UI or captions at all. Keep polling cheaply
            // so turning the switch on during an active call still takes effect.
            scheduleByeMonitor(1000L);
            return;
        }
        processByeControl();
        if (inCallUi && !byeHangupDone && !byeMonitorScheduled) {
            scheduleByeMonitor(BYE_POLL_MS);
        }
    }

    /** Reads ONLY visible user-side caption nodes for exit phrases, in memory. */
    private void processByeControl() {
        AccessibilityNodeInfo root = safeRoot();
        if (root == null || !DoubaoConst.PACKAGE.contentEquals(root.getPackageName())) return;
        if (!hasCallControls(root)) return;

        if (!subtitleReady) {
            AccessibilityNodeInfo subtitleButton = firstVisibleById(root, DoubaoConst.ID_SUBTITLE_BUTTON);
            if (subtitleButton == null) {
                if (!subtitleButtonMissingLogged) {
                    subtitleButtonMissingLogged = true;
                    L.i("CALL_BYE_SUBTITLE_BUTTON_MISSING");
                }
            } else {
                CharSequence descCs = subtitleButton.getContentDescription();
                String desc = descCs == null ? "" : descCs.toString().toLowerCase(Locale.ROOT);
                boolean captionsAlreadyOn = desc.contains("关闭字幕")
                        || desc.contains("hide subtitle");
                if (captionsAlreadyOn) {
                    subtitleReady = true;
                    L.i("CALL_BYE_SUBTITLE_ALREADY_ON");
                } else {
                    long now = SystemClock.uptimeMillis();
                    if (now - subtitleLastTryAt >= 1200L) {
                        subtitleLastTryAt = now;
                        boolean clicked = clickWithAncestors(subtitleButton);
                        if (clicked) {
                            subtitleReady = true;
                            L.i("CALL_BYE_SUBTITLE_ON_SENT");
                        } else {
                            subtitleFailures++;
                            if (subtitleFailures >= 3) {
                                subtitleReady = true;
                                L.i("CALL_BYE_SUBTITLE_UNAVAILABLE");
                            }
                        }
                    }
                }
            }
            if (!subtitleReady) return;
        }

        if (hangupTrigger == null) {
            String userNorm = readUserCaptionsNormalized(root);
            if (containsExitPhrase(userNorm)) {
                hangupTrigger = "EXIT";
                L.i("BYE_PHRASE_MATCHED");
            }
        }
        if (hangupTrigger != null) attemptHangup(root);
    }

    private static boolean containsExitPhrase(String userNorm) {
        return userNorm.indexOf(EXIT_CONTINUOUS) >= 0 || userNorm.indexOf(EXIT_BYE) >= 0;
    }

    private static String readUserCaptionsNormalized(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> captions;
        try {
            captions = root.findAccessibilityNodeInfosByViewId(DoubaoConst.ID_USER_CAPTION);
        } catch (Throwable t) {
            return "";
        }
        if (captions == null) return "";
        StringBuilder normalized = new StringBuilder();
        for (AccessibilityNodeInfo node : captions) {
            if (node == null) continue;
            try {
                if (!node.isVisibleToUser()) continue;
                CharSequence text = node.getText();
                if (text != null) appendNormalized(normalized, text);
            } catch (Throwable ignored) {
            }
        }
        return normalized.toString();
    }

    private static void appendNormalized(StringBuilder out, CharSequence text) {
        for (int i = 0; i < text.length(); ) {
            int cp = Character.codePointAt(text, i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp)) {
                out.appendCodePoint(Character.toLowerCase(cp));
            }
        }
    }

    private void attemptHangup(AccessibilityNodeInfo root) {
        if (byeHangupAttempts >= 5) {
            if (!byeHangupDone) {
                byeHangupDone = true;
                stopByeMonitor();
                L.i("BYE_HANGUP_GAVE_UP trigger=" + hangupTrigger);
            }
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (byeLastTryAt != 0 && now - byeLastTryAt < 700L) return;
        byeLastTryAt = now;
        byeHangupAttempts++;
        AccessibilityNodeInfo hangup = firstVisibleById(root, DoubaoConst.ID_CALL_HANGUP);
        boolean clicked = hangup != null && clickWithAncestors(hangup);
        if (clicked) {
            byeHangupDone = true;
            stopByeMonitor();
            L.i("BYE_HANGUP_CLICKED");
        } else {
            L.i("BYE_HANGUP_RETRY attempts=" + byeHangupAttempts + " trigger=" + hangupTrigger);
        }
    }

    // ---------------- one-shot mode: direct Doubao voice-input gesture ----------------

    private void armOneShotOnMain() {
        stopAutomation("oneshot_voice_start");
        if (CallStateMonitor.isCallActive()) {
            L.i("ONESHOT_VOICE_ABORT call_active");
            notifyOneShotFinished("call_active");
            return;
        }
        oneShotVoiceActive = true;
        oneShotVoiceDeadline = SystemClock.uptimeMillis() + ONESHOT_VOICE_TIMEOUT_MS;
        oneShotPhase = 0;
        oneShotTapAttempts = 0;
        oneShotSwitchChecks = 0;
        oneShotBackPresses = 0;
        oneShotUiMissingSince = 0;
        main.removeCallbacks(oneShotVoiceRunnable);
        L.i("ONESHOT_VOICE_ARMED");
        main.postDelayed(oneShotVoiceRunnable, 300L);
    }

    private void runOneShotVoiceStep() {
        if (!oneShotVoiceActive) return;
        long now = SystemClock.uptimeMillis();
        if (now > oneShotVoiceDeadline) {
            finishOneShotVoice("timeout");
            return;
        }
        if (CallStateMonitor.isCallActive()) {
            finishOneShotVoice("call_active_detected");
            return;
        }
        AccessibilityNodeInfo root = safeRoot();
        if (root == null || !DoubaoConst.PACKAGE.contentEquals(root.getPackageName())) {
            rescheduleOneShot(300L);
            return;
        }
        if (oneShotPhase == 0) {
            AccessibilityNodeInfo speakArea = firstVisibleById(root, "com.larus.nova:id/speak_area");
            if (speakArea != null) {
                L.i("ONESHOT_VOICE_ALREADY_HOLD_MODE");
                beginBeepAndHold(speakArea);
                return;
            }
            AccessibilityNodeInfo voiceButton = firstVisibleById(root, "com.larus.nova:id/action_speak_group");
            if (voiceButton == null) {
                voiceButton = firstVisibleById(root, "com.larus.nova:id/action_speak");
            }
            if (voiceButton == null) {
                if (oneShotUiMissingSince == 0) oneShotUiMissingSince = now;
                if (now - oneShotUiMissingSince >= 1800L && oneShotBackPresses < 1) {
                    oneShotBackPresses++;
                    boolean backed = performGlobalAction(GLOBAL_ACTION_BACK);
                    L.i("ONESHOT_VOICE_BACK fallback=" + backed);
                }
                rescheduleOneShot(300L);
                return;
            }
            if (oneShotTapAttempts >= 3) {
                finishOneShotVoice("voice_button_unavailable");
                return;
            }
            oneShotTapAttempts++;
            boolean sent = dispatchTapAt(centerX(voiceButton), centerY(voiceButton), 70L);
            L.i("ONESHOT_VOICE_SWITCH_TAP attempt=" + oneShotTapAttempts + " sent=" + sent);
            oneShotPhase = 1;
            oneShotSwitchChecks = 0;
            rescheduleOneShot(420L);
            return;
        }
        if (oneShotPhase == 1) {
            AccessibilityNodeInfo speakArea = firstVisibleById(root, "com.larus.nova:id/speak_area");
            if (speakArea != null) {
                L.i("ONESHOT_VOICE_MODE_READY");
                beginBeepAndHold(speakArea);
                return;
            }
            oneShotSwitchChecks++;
            if (oneShotSwitchChecks >= 4) {
                oneShotPhase = 0;
            }
            rescheduleOneShot(350L);
            return;
        }
        if (oneShotPhase == 2) {
            startHoldGesture();
        }
    }

    private void beginBeepAndHold(AccessibilityNodeInfo speakArea) {
        Rect r = new Rect();
        try {
            speakArea.getBoundsInScreen(r);
        } catch (Throwable t) {
            finishOneShotVoice("voice_area_bounds_failed");
            return;
        }
        if (r.width() <= 0 || r.height() <= 0) {
            finishOneShotVoice("voice_area_bounds_invalid");
            return;
        }
        holdX = r.exactCenterX();
        holdY = r.exactCenterY();
        oneShotPhase = 2;
        try {
            final ToneGenerator tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 80);
            tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 180);
            main.postDelayed(() -> {
                try {
                    tone.release();
                } catch (Throwable ignored) {
                }
            }, 450L);
            L.i("ONESHOT_VOICE_READY beep=true holdMs=" + ONESHOT_VOICE_HOLD_MS);
        } catch (Throwable t) {
            L.i("ONESHOT_VOICE_READY beep=false holdMs=" + ONESHOT_VOICE_HOLD_MS);
        }
        rescheduleOneShot(280L);
    }

    private void startHoldGesture() {
        oneShotPhase = 3;
        Path path = new Path();
        path.moveTo(holdX, holdY);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0L, ONESHOT_VOICE_HOLD_MS);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
        boolean sent = dispatchGesture(gesture, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gestureDescription) {
                main.post(() -> onOneShotHoldFinished(true));
            }

            @Override
            public void onCancelled(GestureDescription gestureDescription) {
                main.post(() -> onOneShotHoldFinished(false));
            }
        }, main);
        if (!sent) {
            finishOneShotVoice("hold_gesture_rejected");
            return;
        }
        L.i("ONESHOT_VOICE_HOLD_BEGIN durationMs=" + ONESHOT_VOICE_HOLD_MS);
        main.postDelayed(() -> {
            if (oneShotVoiceActive && oneShotPhase == 3) {
                finishOneShotVoice("hold_callback_timeout");
            }
        }, ONESHOT_VOICE_HOLD_MS + 4000L);
    }

    private void onOneShotHoldFinished(boolean completed) {
        if (!oneShotVoiceActive || oneShotPhase != 3) return;
        if (!completed) {
            finishOneShotVoice("hold_cancelled");
            return;
        }
        oneShotPhase = 4;
        L.i("ONESHOT_VOICE_HOLD_RELEASED settleMs=" + ONESHOT_VOICE_SETTLE_MS);
        main.postDelayed(() -> finishOneShotVoice("voice_input_done"), ONESHOT_VOICE_SETTLE_MS);
    }

    private void rescheduleOneShot(long delayMs) {
        if (!oneShotVoiceActive) return;
        main.removeCallbacks(oneShotVoiceRunnable);
        main.postDelayed(oneShotVoiceRunnable, delayMs);
    }

    private void finishOneShotVoice(String reason) {
        if (!oneShotVoiceActive) return;
        oneShotVoiceActive = false;
        oneShotPhase = 0;
        main.removeCallbacks(oneShotVoiceRunnable);
        L.i("ONESHOT_VOICE_END reason=" + reason);
        notifyOneShotFinished(reason);
    }

    private void notifyOneShotFinished(String reason) {
        WakeController c = WakeService.controller();
        if (c != null) c.onOneShotVoiceFinished(reason);
    }

    private void stopOneShotVoice(String reason) {
        if (!oneShotVoiceActive) return;
        oneShotVoiceActive = false;
        oneShotPhase = 0;
        main.removeCallbacks(oneShotVoiceRunnable);
        L.i("ONESHOT_VOICE_STOPPED reason=" + reason);
    }

    private boolean dispatchTapAt(float x, float y, long durationMs) {
        try {
            Path path = new Path();
            path.moveTo(x, y);
            GestureDescription gesture = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(path, 0L, durationMs))
                    .build();
            return dispatchGesture(gesture, null, null);
        } catch (Throwable t) {
            L.e("ONESHOT_VOICE_TAP_FAIL", t);
            return false;
        }
    }

    // ---------------- shared helpers ----------------

    private static AccessibilityNodeInfo firstVisible(List<AccessibilityNodeInfo> nodes) {
        if (nodes == null) return null;
        for (AccessibilityNodeInfo n : nodes) {
            if (n != null && n.isVisibleToUser()) return n;
        }
        return null;
    }

    private static AccessibilityNodeInfo firstVisibleById(AccessibilityNodeInfo root, String id) {
        try {
            return firstVisible(root.findAccessibilityNodeInfosByViewId(id));
        } catch (Throwable t) {
            return null;
        }
    }

    private static float centerX(AccessibilityNodeInfo node) {
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        return r.exactCenterX();
    }

    private static float centerY(AccessibilityNodeInfo node) {
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        return r.exactCenterY();
    }

    private static boolean clickWithAncestors(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = node;
        for (int depth = 0; cur != null && depth < 6; depth++) {
            try {
                if (cur.isVisibleToUser() && cur.isEnabled() && cur.isClickable()) {
                    boolean ok = cur.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    L.i("A11Y_CLICK_ACTION depth=" + depth + " ok=" + ok);
                    return ok;
                }
                cur = cur.getParent();
            } catch (Throwable t) {
                L.e("A11Y_CLICK_FAIL", t);
                return false;
            }
        }
        return false;
    }

    private AccessibilityNodeInfo safeRoot() {
        try {
            return getRootInActiveWindow();
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean hasCallControls(AccessibilityNodeInfo root) {
        if (root == null) return false;
        try {
            List<AccessibilityNodeInfo> hang = root.findAccessibilityNodeInfosByViewId(
                    DoubaoConst.ID_CALL_HANGUP);
            if (hang != null && !hang.isEmpty()) return true;
            List<AccessibilityNodeInfo> all = root.findAccessibilityNodeInfosByViewId(
                    DoubaoConst.ID_CALL_ROOT);
            return all != null && !all.isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    private static String safeViewId(AccessibilityNodeInfo n) {
        try {
            return n.getViewIdResourceName();
        } catch (Throwable t) {
            return null;
        }
    }

    private void inspectNow(String why) {
        main.postDelayed(() -> {
            if (instance != this) return;
            AccessibilityNodeInfo root = safeRoot();
            if (root != null && DoubaoConst.PACKAGE.contentEquals(root.getPackageName())) {
                boolean call = hasCallControls(root);
                CallStateMonitor.setAccessibilityCallScreen(call, "a11y_inspect_" + why);
                if (call) enterCallUi();
            }
        }, 350);
    }
}
