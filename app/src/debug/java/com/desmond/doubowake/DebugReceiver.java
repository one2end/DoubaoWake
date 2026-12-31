package com.desmond.doubowake;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.os.Handler;
import android.os.Looper;
import android.os.Environment;
import java.io.File;
import java.util.Locale;

/** Debug-only ADB test control. This class is never compiled into the release APK. */
public final class DebugReceiver extends BroadcastReceiver {
    private static MediaPlayer player;
    private static int remaining;
    private static int originalVolume = Integer.MIN_VALUE;
    private static TextToSpeech tts;
    private static int ttsOriginalVolume = Integer.MIN_VALUE;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable WATCHDOG = new Runnable() {
        @Override
        public void run() {
            WakeController c = WakeService.controller();
            if (player != null && (c == null || c.state() != WakeController.State.LISTENING)) {
                stopPlayback("controller_left_listening");
                return;
            }
            if (player != null) MAIN.postDelayed(this, 200L);
        }
    };

    @Override
    public void onReceive(Context context, Intent intent) {
        L.init(context);
        String cmd = intent == null ? null : intent.getStringExtra("cmd");
        if (cmd == null) cmd = "state";
        L.i("DEBUG_CMD " + cmd);
        WakeController c = WakeService.controller();
        switch (cmd) {
            case "start":
                WakeStore.setListeningEnabled(context, true);
                try {
                    context.startActivity(new Intent(context, WakeActivity.class)
                            .setAction(WakeActivity.ACTION_START_SERVICE)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                    | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                    L.i("DEBUG_START_ACTIVITY_REQUESTED");
                } catch (Throwable t) {
                    L.e("DEBUG_START_ACTIVITY_FAIL", t);
                }
                break;
            case "stop":
                WakeStore.setListeningEnabled(context, false);
                if (c != null) c.stop();
                context.stopService(new Intent(context, WakeService.class));
                L.i("DEBUG_STOP_REQUESTED");
                break;
            case "wake":
                if (c == null) L.i("DEBUG_WAKE_NO_CONTROLLER");
                else c.triggerTestWake(false);
                break;
            case "wake_voice":
                if (c == null) L.i("DEBUG_WAKE_NO_CONTROLLER");
                else c.triggerTestWake(true);
                break;
            case "play":
                startPlayback(context.getApplicationContext());
                break;
            case "stop_audio":
                stopPlayback("debug_stop");
                break;
            case "selftest":
                new Thread(() -> KwsSelfTest.run(context.getApplicationContext()),
                        "kws-selftest").start();
                break;
            case "speak":
                speakBye(context.getApplicationContext(), false);
                break;
            case "synth":
                speakBye(context.getApplicationContext(), true);
                break;
            case "bye_on":
                WakeStore.setByeHangupEnabled(context, true);
                break;
            case "bye_off":
                WakeStore.setByeHangupEnabled(context, false);
                break;
            case "state":
            default:
                L.i("DEBUG_STATE service=" + WakeService.isForegroundNow()
                        + " controller=" + (c == null ? "null" : c.state())
                        + " call=" + CallStateMonitor.describe()
                        + " own=" + AudioStateMonitor.ownCaptureState()
                        + " access=" + PermissionState.hasAccessibility(context)
                        + " a11yConnected=" + DoubaoAccessibilityService.isConnected()
                        + " nls=" + PermissionState.hasNotificationAccess(context)
                        + " nlsConnected=" + DoubaoNotificationListener.isConnected()
                        + " overlay=" + PermissionState.hasOverlay(context)
                        + " fsi=" + PermissionState.canUseFullScreenIntent(context)
                        + " charging=" + PowerState.isCharging(context)
                        + " byeEnabled=" + WakeStore.byeHangupEnabled(context)
                        + " launchMode=" + (c == null ? "none"
                        : c.launchMode() == WakeStore.MODE_ONESHOT ? "VOICE_INPUT" : "CALL"));
                break;
        }
    }

    private static void startPlayback(Context context) {
        stopPlayback("restart");
        try {
            AudioManager am = context.getSystemService(AudioManager.class);
            if (am != null) {
                originalVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                am.setStreamVolume(AudioManager.STREAM_MUSIC,
                        am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0);
            }
            player = MediaPlayer.create(context, R.raw.wake_test);
            if (player == null) {
                L.e("DEBUG_PLAY_CREATE_FAIL", null);
                restoreVolume(context);
                return;
            }
            remaining = 1; // two passes through the 4-phrase test file unless a wake stops it
            player.setVolume(1f, 1f);
            player.setOnCompletionListener(mp -> {
                if (remaining-- > 0) {
                    mp.seekTo(0);
                    mp.start();
                } else {
                    stopPlayback("completed");
                }
            });
            player.start();
            L.i("DEBUG_PLAY_START durationMs=" + player.getDuration());
            MAIN.removeCallbacks(WATCHDOG);
            MAIN.postDelayed(WATCHDOG, 250L);
        } catch (Throwable t) {
            L.e("DEBUG_PLAY_FAIL", t);
            stopPlayback("error");
        }
    }

    private static void stopPlayback(String why) {
        MAIN.removeCallbacks(WATCHDOG);
        MediaPlayer p = player;
        player = null;
        if (p != null) {
            try {
                if (p.isPlaying()) p.stop();
                p.release();
                L.i("DEBUG_PLAY_STOP reason=" + why);
            } catch (Throwable ignored) {
            }
        }
        Context c = DoubaoApp.getContext();
        if (c != null) restoreVolume(c);
    }

    private static void restoreVolume(Context context) {
        if (originalVolume == Integer.MIN_VALUE) return;
        try {
            AudioManager am = context.getSystemService(AudioManager.class);
            if (am != null) am.setStreamVolume(AudioManager.STREAM_MUSIC, originalVolume, 0);
        } catch (Throwable ignored) {
        }
        originalVolume = Integer.MIN_VALUE;
    }

    private static void speakBye(Context context, boolean synthesizeToFile) {
        if (tts != null) {
            try {
                tts.stop();
                tts.shutdown();
            } catch (Throwable ignored) {
            }
            tts = null;
        }
        final Context app = context;
        tts = new TextToSpeech(app, status -> {
            TextToSpeech t = tts;
            if (status != TextToSpeech.SUCCESS || t == null) {
                L.e("DEBUG_TTS_INIT_FAIL status=" + status, null);
                return;
            }
            int lang = t.setLanguage(Locale.CHINA);
            t.setSpeechRate(0.95f);
            try {
                t.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build());
            } catch (Throwable ignored) {
            }
            if (synthesizeToFile) {
                File base = app.getExternalFilesDir(Environment.DIRECTORY_MUSIC);
                if (base == null) base = app.getFilesDir();
                File dir = new File(base, "test");
                dir.mkdirs();
                final File out = new File(dir, "goodbye_test.wav");
                t.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override
                    public void onStart(String utteranceId) {
                        L.i("DEBUG_TTS_SYNTH_START");
                    }

                    @Override
                    public void onDone(String utteranceId) {
                        L.i("DEBUG_TTS_SYNTH_DONE path=" + out.getAbsolutePath()
                                + " size=" + out.length());
                        finishTts(t, app, false);
                    }

                    @Override
                    public void onError(String utteranceId) {
                        L.e("DEBUG_TTS_SYNTH_ERROR", null);
                        finishTts(t, app, false);
                    }
                });
                int r = t.synthesizeToFile("豆包，再见", null, out, "bye-synth");
                L.i("DEBUG_TTS_SYNTH_REQUEST result=" + r + " lang=" + lang);
            } else {
                AudioManager am = app.getSystemService(AudioManager.class);
                if (am != null) {
                    ttsOriginalVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                    am.setStreamVolume(AudioManager.STREAM_MUSIC,
                            am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0);
                }
                t.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override
                    public void onStart(String utteranceId) {
                        L.i("DEBUG_TTS_STARTED");
                    }

                    @Override
                    public void onDone(String utteranceId) {
                        L.i("DEBUG_TTS_DONE");
                        finishTts(t, app, true);
                    }

                    @Override
                    public void onError(String utteranceId) {
                        L.e("DEBUG_TTS_ERROR", null);
                        finishTts(t, app, true);
                    }
                });
                int r = t.speak("豆包，再见", TextToSpeech.QUEUE_FLUSH, null, "bye-speak");
                L.i("DEBUG_TTS_SPEAK_REQUEST result=" + r + " lang=" + lang);
            }
        });
    }

    private static void finishTts(TextToSpeech t, Context app, boolean restore) {
        if (restore && ttsOriginalVolume != Integer.MIN_VALUE) {
            try {
                AudioManager am = app.getSystemService(AudioManager.class);
                if (am != null) am.setStreamVolume(AudioManager.STREAM_MUSIC, ttsOriginalVolume, 0);
            } catch (Throwable ignored) {
            }
            ttsOriginalVolume = Integer.MIN_VALUE;
        }
        try {
            t.shutdown();
        } catch (Throwable ignored) {
        }
        if (tts == t) tts = null;
    }
}
