package com.desmond.doubowake;

import android.content.Context;
import android.os.PowerManager;
import android.os.SystemClock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Serial wake/call state machine derived from GPTWake's WakeController (Apache-2.0), retargeted
 * from ChatGPT to Doubao:
 *   LISTENING -> wake -> release microphone -> Launch Doubao (FSI + accessibility click)
 *   -> call notification / call UI confirms IN_CALL -> call end -> debounce -> rebuild KWS.
 * All transitions run on one executor so capture, callbacks and delayed checks cannot race.
 */
public final class WakeController implements AudioProbe.WakeListener,
        AudioStateMonitor.Listener, CallStateMonitor.Listener {
    public enum State {
        STARTING, LOADING, LISTENING, MIC_RELEASING, LAUNCHING, IN_CALL, WAITING_RESUME,
        REACQUIRING, CHARGING_PAUSED, EXTERNAL_COMMUNICATION, ERROR, MIC_BLOCKED, STOPPED
    }

    private static final long CALL_END_DEBOUNCE_MS = 1500;
    private static final long EXTERNAL_END_DEBOUNCE_MS = 800;
    private static final long LAUNCH_TIMEOUT_MS = 16000;
    private static final long ONESHOT_VOICE_TIMEOUT_MS = 30000;
    private static final long CAPTURE_START_TIMEOUT_MS = 5000;
    private static final long FAIL_RETRY_MS = 5000;
    private static final long MIC_RELEASE_WAIT_MS = 600;

    private static final ScheduledExecutorService EXEC =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "wake-state");
                t.setDaemon(true);
                return t;
            });

    private final Context ctx;
    private final KwsEngine kws = new KwsEngine();
    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicBoolean stopped = new AtomicBoolean(false);
    private volatile State state = State.STOPPED;
    private long launchStartedAt;
    private long lastAcceptedHitMs;
    private volatile long rawHits;
    private volatile long acceptedHits;
    private volatile long suppressedHits;
    private volatile long lastWakeAt;
    private volatile int launchMode = WakeStore.MODE_CONTINUOUS;
    private PowerManager.WakeLock launchWakeLock;

    public WakeController(Context context) {
        this.ctx = context.getApplicationContext();
    }

    public State state() {
        return state;
    }

    public long rawHits() {
        return rawHits;
    }

    public long acceptedHits() {
        return acceptedHits;
    }

    public long suppressedHits() {
        return suppressedHits;
    }

    public long lastWakeAt() {
        return lastWakeAt;
    }

    /** The flow selected by the accepted wake hit: realtime call vs direct voice input. */
    public int launchMode() {
        return launchMode;
    }

    private void set(State next) {
        if (stopped.get() && next != State.STOPPED) return;
        if (state != next) {
            State old = state;
            state = next;
            L.i("STATE " + old + " -> " + next);
            WakeService.refreshNotification(ctx);
            if (next == State.LISTENING) later(this::checkMicHealth, 8000);
        }
    }

    public void start() {
        if (!started.compareAndSet(false, true)) return;
        post(() -> {
            if (stopped.get()) return;
            set(State.STARTING);
            L.i("CONTROLLER_START");
            AudioStateMonitor.install(ctx);
            AudioStateMonitor.setListener(this);
            CallStateMonitor.addListener(this);
            KwsEngine.keywordsThreshold = WakeStore.threshold(ctx);
            kws.configure(WakeStore.combinedLine(ctx));
            startCapture(State.LOADING);
        });
    }

    public void stop() {
        if (!stopped.compareAndSet(false, true)) return;
        EXEC.execute(() -> {
            try {
                AudioProbe.setFeeding(false);
                AudioProbe.stop();
                AudioProbe.bind(null, null);
                kws.release();
                releaseLaunchWakeLock();
                WakeLauncher.cancel(ctx, "controller_stop");
            } finally {
                AudioStateMonitor.clearListener(this);
                CallStateMonitor.removeListener(this);
                state = State.STOPPED;
                L.i("CONTROLLER_STOPPED");
                WakeService.refreshNotification(ctx);
            }
        });
    }

    private boolean pauseForCharging(String why) {
        if (!WakeStore.chargingOnly(ctx) || PowerState.isCharging(ctx)) return false;
        stopCapture();
        releaseLaunchWakeLock();
        set(State.CHARGING_PAUSED);
        L.i("PAUSE_CHARGING reason=" + why);
        return true;
    }

    private boolean pauseForExternal(String why) {
        if (!AudioStateMonitor.isExternalCommunication()) return false;
        stopCapture();
        releaseLaunchWakeLock();
        set(State.EXTERNAL_COMMUNICATION);
        L.i("PAUSE_EXTERNAL reason=" + why);
        return true;
    }

    /** Loads the model if needed, starts AudioRecord and waits for the first real frame. */
    private void startCapture(State captureState) {
        if (stopped.get()) return;
        if (!PermissionState.hasMic(ctx)) {
            L.e("MIC_PERMISSION_MISSING");
            stopCapture();
            set(State.MIC_BLOCKED);
            later(this::retryMicBlocked, 10000);
            return;
        }
        if (CallStateMonitor.isCallActive()) {
            enterInCall("capture_guard");
            return;
        }
        if (pauseForCharging("capture")) return;
        if (pauseForExternal("capture")) return;
        try {
            KwsEngine.keywordsThreshold = WakeStore.threshold(ctx);
            kws.configure(WakeStore.combinedLine(ctx));
            if (!kws.isLoaded()) kws.load(ctx.getAssets());
            AudioProbe.bind(kws, this);
            AudioProbe.setFeeding(false);
            set(captureState);
            AudioProbe.start(captureState == State.LOADING ? "FGS" : "REACQUIRE");
            final State expected = captureState;
            later(() -> {
                if (state == expected && !AudioProbe.isRunning()) {
                    fail("MIC_START_TIMEOUT_" + expected, null);
                }
            }, CAPTURE_START_TIMEOUT_MS);
        } catch (Throwable t) {
            fail("CAPTURE_START_FAIL", t);
        }
    }

    private void stopCapture() {
        AudioProbe.setFeeding(false);
        AudioProbe.stop();
        kws.releaseStream();
    }

    /**
     * MIUI (and some other ROMs) can revoke RECORD_AUDIO while the FGS keeps running. AudioRecord
     * then yields zeros and reports no error. Check both permission and the non-silenced capture
     * config so the UI/log can never claim LISTENING while the microphone is actually muted.
     */
    private void checkMicHealth() {
        if (state != State.LISTENING) return;
        if (!PermissionState.hasMic(ctx)) {
            L.e("MIC_PERMISSION_REVOKED");
            stopCapture();
            set(State.MIC_BLOCKED);
            later(this::retryMicBlocked, 8000);
            return;
        }
        if (!AudioProbe.isRunning() || !AudioStateMonitor.hasOwnLiveCapture()) {
            L.e("MIC_SILENCED_OR_MISSING own=" + AudioStateMonitor.ownCaptureState());
            stopCapture();
            set(State.MIC_BLOCKED);
            later(this::retryMicBlocked, 8000);
            return;
        }
        later(this::checkMicHealth, 10000);
    }

    private void retryMicBlocked() {
        if (state != State.MIC_BLOCKED || stopped.get()) return;
        if (!PermissionState.hasMic(ctx)) {
            later(this::retryMicBlocked, 10000);
            return;
        }
        L.i("MIC_BLOCKED_RETRY permission_restored");
        if (CallStateMonitor.isCallActive()) {
            enterInCall("mic_retry");
            return;
        }
        startCapture(State.LOADING);
    }

    // ---------------- capture callbacks ----------------

    @Override
    public void onFirstFrame() {
        post(() -> {
            if (state != State.LOADING && state != State.REACQUIRING) return;
            if (!AudioProbe.isRunning()) return;
            if (CallStateMonitor.isCallActive()) {
                enterInCall("first_frame_guard");
                return;
            }
            if (pauseForCharging("first_frame")) return;
            if (pauseForExternal("first_frame")) return;
            try {
                kws.configure(WakeStore.combinedLine(ctx));
                KwsEngine.keywordsThreshold = WakeStore.threshold(ctx);
                kws.newStream();
                AudioProbe.setFeeding(true);
                set(State.LISTENING);
                L.i("KWS_READY raw=" + rawHits + " accepted=" + acceptedHits
                        + " suppressed=" + suppressedHits);
            } catch (Throwable t) {
                fail("KWS_STREAM_FAIL", t);
            }
        });
    }

    @Override
    public void onCaptureError(String reason) {
        post(() -> {
            if (state == State.LOADING || state == State.REACQUIRING || state == State.LISTENING) {
                fail("MIC_CAPTURE_FAIL " + reason, null);
            }
        });
    }

    @Override
    public void onKeyword(String keyword) {
        post(() -> {
            if (state != State.LISTENING) {
                L.i("KWS_HIT_IGNORED state=" + state);
                return;
            }
            rawHits++;
            long now = SystemClock.elapsedRealtime();
            if (lastAcceptedHitMs > 0 && now - lastAcceptedHitMs < Cfg.refractoryMs) {
                suppressedHits++;
                L.i("WAKE_SUPPRESSED keyword=" + keyword
                        + " sinceLastMs=" + (now - lastAcceptedHitMs)
                        + " raw=" + rawHits + " accepted=" + acceptedHits
                        + " suppressed=" + suppressedHits);
                AudioProbe.setFeeding(false);
                later(this::rebuildAfterSuppressed, 260);
                return;
            }
            acceptedHits++;
            lastAcceptedHitMs = now;
            L.i("WAKE_ACCEPTED keyword=" + keyword + " raw=" + rawHits
                    + " accepted=" + acceptedHits + " suppressed=" + suppressedHits);
            acceptWake(keyword, now);
        });
    }

    private void rebuildAfterSuppressed() {
        if (state != State.LISTENING) return;
        AudioProbe.setFeeding(false);
        if (CallStateMonitor.isCallActive()) {
            enterInCall("suppressed_guard");
            return;
        }
        if (pauseForCharging("suppressed")) return;
        if (pauseForExternal("suppressed")) return;
        try {
            kws.configure(WakeStore.combinedLine(ctx));
            KwsEngine.keywordsThreshold = WakeStore.threshold(ctx);
            kws.newStream();
            AudioProbe.setFeeding(true);
            L.i("KWS_READY_AFTER_SUPPRESSED");
        } catch (Throwable t) {
            fail("KWS_SUPPRESS_RESUME_FAIL", t);
        }
    }

    /**
     * UI/debug test hook: runs the exact wake hand-off for the selected flow while bypassing the
     * acoustic hit. TEST_CALL/TEST_VOICE_INPUT can never be confused with a real KWS detection.
     */
    public void triggerTestWake(boolean voiceInput) {
        post(() -> {
            if (state != State.LISTENING || !AudioProbe.isRunning()) {
                L.i("TEST_WAKE_IGNORED state=" + state);
                return;
            }
            AudioProbe.setFeeding(false);
            long now = SystemClock.elapsedRealtime();
            rawHits++;
            acceptedHits++;
            lastAcceptedHitMs = now;
            String label = voiceInput ? "TEST_VOICE_INPUT" : "TEST_CALL";
            L.i("WAKE_ACCEPTED keyword=" + label + " raw=" + rawHits
                    + " accepted=" + acceptedHits + " suppressed=" + suppressedHits);
            acceptWake(label, now);
        });
    }

    private void acceptWake(String label, long now) {
        boolean voiceInput = WakeStore.LABEL_VOICE_INPUT.equals(label)
                || "TEST_VOICE_INPUT".equals(label);
        launchMode = voiceInput ? WakeStore.MODE_ONESHOT : WakeStore.MODE_CONTINUOUS;
        lastWakeAt = now;
        WakeStore.incrementWakeCount(ctx);
        if (CallStateMonitor.isCallActive()) {
            enterInCall("wake_guard");
            return;
        }
        if (pauseForCharging("wake_guard")) return;
        if (pauseForExternal("wake_guard")) return;

        set(State.MIC_RELEASING);
        acquireLaunchWakeLock();
        long t0 = SystemClock.elapsedRealtime();
        L.i("MIC_RELEASE_BEGIN");
        AudioProbe.setFeeding(false);
        AudioProbe.stop();
        kws.releaseStream();
        long deadline = t0 + MIC_RELEASE_WAIT_MS;
        while (AudioStateMonitor.hasOwnCaptureConfig()
                && SystemClock.elapsedRealtime() < deadline && !stopped.get()) {
            try {
                Thread.sleep(25);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        L.i("MIC_RELEASE_DONE elapsedMs=" + (SystemClock.elapsedRealtime() - t0)
                + " ownConfigPresent=" + AudioStateMonitor.hasOwnCaptureConfig());
        if (CallStateMonitor.isCallActive()) {
            enterInCall("released_guard");
            return;
        }
        if (pauseForCharging("released_guard")) return;
        if (pauseForExternal("released_guard")) return;

        set(State.LAUNCHING);
        launchStartedAt = SystemClock.elapsedRealtime();
        long generation = WakeLauncher.nextGeneration();
        int mode = launchMode;
        if (mode == WakeStore.MODE_ONESHOT) {
            L.i("ONESHOT_VOICE_LAUNCH_BEGIN gen=" + generation + " keyword=" + label);
        } else {
            L.i("CALL_LAUNCH_BEGIN gen=" + generation + " keyword=" + label);
        }
        WakeLauncher.request(ctx, generation, mode);
        if (mode == WakeStore.MODE_ONESHOT) pollOneShotLaunch();
        else pollLaunch();
    }

    private void pollLaunch() {
        if (state != State.LAUNCHING) return;
        if (CallStateMonitor.isCallActive()) {
            enterInCall("launch_poll");
            return;
        }
        long elapsed = SystemClock.elapsedRealtime() - launchStartedAt;
        if (elapsed >= LAUNCH_TIMEOUT_MS) {
            L.i("CALL_LAUNCH_TIMEOUT elapsedMs=" + elapsed);
            abortLaunchInternal("LAUNCH_TIMEOUT");
            return;
        }
        later(this::pollLaunch, 400);
    }

    /**
     * One-shot mode does not start a Doubao call. The accessibility helper opens Doubao's own
     * voice-input UI, holds the talk button and returns here via onOneShotVoiceFinished(). This
     * poll is only the bounded safety net (permission change, UI change, accessibility loss).
     */
    private void pollOneShotLaunch() {
        if (state != State.LAUNCHING) return;
        if (CallStateMonitor.isCallActive()) {
            enterInCall("oneshot_voice_launch");
            return;
        }
        long elapsed = SystemClock.elapsedRealtime() - launchStartedAt;
        if (elapsed >= ONESHOT_VOICE_TIMEOUT_MS) {
            L.i("ONESHOT_VOICE_TIMEOUT elapsedMs=" + elapsed);
            abortLaunchInternal("ONESHOT_VOICE_TIMEOUT");
            return;
        }
        later(this::pollOneShotLaunch, 1000);
    }

    /** Called by the accessibility helper after voice input is sent (or the gesture failed). */
    public void onOneShotVoiceFinished(String reason) {
        post(() -> {
            if (state != State.LAUNCHING) return;
            L.i("ONESHOT_VOICE_END reason=" + reason);
            WakeLauncher.cancel(ctx, "oneshot_" + reason);
            releaseLaunchWakeLock();
            launchStartedAt = 0;
            if (CallStateMonitor.isCallActive()) {
                enterInCall("oneshot_voice_call_active");
                return;
            }
            if (pauseForCharging("oneshot_voice")) return;
            if (pauseForExternal("oneshot_voice")) return;
            startCapture(State.REACQUIRING);
        });
    }

    /** Called by WakeActivity when the user cancels the keyguard prompt or launch fails. */
    public void abortLaunch(String reason) {
        post(() -> abortLaunchInternal(reason));
    }

    private void abortLaunchInternal(String reason) {
        if (state != State.LAUNCHING) return;
        L.i("CALL_LAUNCH_ABORT reason=" + reason);
        WakeLauncher.cancel(ctx, reason);
        releaseLaunchWakeLock();
        launchStartedAt = 0;
        if (CallStateMonitor.isCallActive()) {
            enterInCall("abort_but_call_active");
            return;
        }
        if (pauseForCharging("abort")) return;
        if (pauseForExternal("abort")) return;
        startCapture(State.REACQUIRING);
    }

    private void enterInCall(String why) {
        if (state == State.IN_CALL) return;
        long latency = launchStartedAt > 0
                ? SystemClock.elapsedRealtime() - launchStartedAt : -1;
        stopCapture();
        WakeLauncher.cancel(ctx, "call_active");
        releaseLaunchWakeLock();
        launchStartedAt = 0;
        set(State.IN_CALL);
        L.i("CALL_ACTIVE why=" + why + " launchLatencyMs=" + latency
                + " wakeCount=" + WakeStore.wakeCount(ctx));
    }

    // ---------------- call / external communication callbacks ----------------

    @Override
    public void onCallStateChanged(boolean active, String why) {
        post(() -> {
            L.i("CALL_MONITOR active=" + active + " why=" + why + " state=" + state);
            if (active) {
                if (state == State.STOPPED || state == State.IN_CALL) return;
                enterInCall("monitor:" + why);
                return;
            }
            if (state == State.IN_CALL) {
                L.i("CALL_ENDED_DEBOUNCE ms=" + CALL_END_DEBOUNCE_MS);
                set(State.WAITING_RESUME);
                later(this::resumeAfterPause, CALL_END_DEBOUNCE_MS);
            }
        });
    }

    @Override
    public void onAudioStateChanged(String why) {
        post(() -> handleExternal(why));
    }

    private void handleExternal(String why) {
        boolean external = AudioStateMonitor.isExternalCommunication();
        if (external) {
            if (state == State.IN_CALL || state == State.EXTERNAL_COMMUNICATION
                    || state == State.STOPPED || state == State.CHARGING_PAUSED) return;
            if (state == State.LAUNCHING) {
                WakeLauncher.cancel(ctx, "external_call");
                releaseLaunchWakeLock();
            }
            stopCapture();
            set(State.EXTERNAL_COMMUNICATION);
            L.i("PAUSE_EXTERNAL reason=" + why);
        } else if (state == State.EXTERNAL_COMMUNICATION) {
            L.i("EXTERNAL_ENDED_DEBOUNCE ms=" + EXTERNAL_END_DEBOUNCE_MS);
            set(State.WAITING_RESUME);
            later(this::resumeAfterPause, EXTERNAL_END_DEBOUNCE_MS);
        }
    }

    private void resumeAfterPause() {
        if (state != State.WAITING_RESUME || stopped.get()) return;
        if (CallStateMonitor.isCallActive()) {
            enterInCall("resume_recheck");
            return;
        }
        if (WakeStore.chargingOnly(ctx) && !PowerState.isCharging(ctx)) {
            set(State.CHARGING_PAUSED);
            L.i("PAUSE_CHARGING resume_recheck");
            return;
        }
        if (AudioStateMonitor.isExternalCommunication()) {
            set(State.EXTERNAL_COMMUNICATION);
            L.i("PAUSE_EXTERNAL resume_recheck");
            return;
        }
        startCapture(State.REACQUIRING);
    }

    public void onPowerChanged() {
        post(() -> {
            boolean needPause = WakeStore.chargingOnly(ctx) && !PowerState.isCharging(ctx);
            if (needPause) {
                if (state == State.LISTENING || state == State.LOADING || state == State.REACQUIRING
                        || state == State.WAITING_RESUME) {
                    pauseForCharging("battery_changed");
                }
            } else if (state == State.CHARGING_PAUSED) {
                L.i("RESUME_CHARGING charging=" + PowerState.isCharging(ctx));
                startCapture(State.REACQUIRING);
            }
        });
    }

    public void onSettingsChanged() {
        post(() -> {
            L.i("SETTINGS_CHANGED threshold=" + WakeStore.threshold(ctx)
                    + " chargingOnly=" + WakeStore.chargingOnly(ctx)
                    + " charging=" + PowerState.isCharging(ctx));
            boolean needPause = WakeStore.chargingOnly(ctx) && !PowerState.isCharging(ctx);
            if (needPause) {
                if (state == State.LISTENING || state == State.LOADING || state == State.REACQUIRING
                        || state == State.WAITING_RESUME) {
                    pauseForCharging("settings");
                }
                WakeService.refreshNotification(ctx);
                return;
            }
            if (state == State.CHARGING_PAUSED) {
                startCapture(State.REACQUIRING);
                return;
            }
            if (state == State.LISTENING) {
                AudioProbe.setFeeding(false);
                if (CallStateMonitor.isCallActive()) {
                    enterInCall("settings_guard");
                    return;
                }
                if (pauseForExternal("settings")) return;
                try {
                    kws.configure(WakeStore.combinedLine(ctx));
                    KwsEngine.keywordsThreshold = WakeStore.threshold(ctx);
                    kws.newStream();
                    AudioProbe.setFeeding(true);
                    L.i("STREAM_REBUILT_ON_SETTINGS");
                } catch (Throwable t) {
                    fail("STREAM_REBUILD_FAIL", t);
                }
            }
            WakeService.refreshNotification(ctx);
        });
    }

    private void acquireLaunchWakeLock() {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            launchWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DoubaoWake:launch");
            launchWakeLock.setReferenceCounted(false);
            launchWakeLock.acquire(25000L);
            L.i("LAUNCH_WAKELOCK_ACQUIRED");
        } catch (Throwable t) {
            launchWakeLock = null;
            L.e("LAUNCH_WAKELOCK_FAIL", t);
        }
    }

    private void releaseLaunchWakeLock() {
        PowerManager.WakeLock lock = launchWakeLock;
        launchWakeLock = null;
        if (lock != null) {
            try {
                if (lock.isHeld()) lock.release();
                L.i("LAUNCH_WAKELOCK_RELEASED");
            } catch (Throwable ignored) {
            }
        }
    }

    private void fail(String reason, Throwable error) {
        L.e(reason, error);
        stopCapture();
        releaseLaunchWakeLock();
        set(State.ERROR);
        later(() -> {
            if (state == State.ERROR && !stopped.get()) {
                L.i("RETRY_AFTER_ERROR");
                startCapture(State.LOADING);
            }
        }, FAIL_RETRY_MS);
    }

    private void post(Runnable task) {
        if (stopped.get()) return;
        EXEC.execute(() -> runGuarded(task));
    }

    private void later(Runnable task, long delayMs) {
        if (stopped.get()) return;
        EXEC.schedule(() -> runGuarded(task), delayMs, TimeUnit.MILLISECONDS);
    }

    private void runGuarded(Runnable task) {
        if (stopped.get()) return;
        try {
            task.run();
        } catch (Throwable error) {
            fail("WAKE_CONTROLLER_FAIL", error);
        }
    }
}
