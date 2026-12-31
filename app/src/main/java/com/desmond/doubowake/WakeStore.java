package com.desmond.doubowake;

import android.content.Context;
import android.content.SharedPreferences;

/** Persistent user settings. No audio and no conversation content is stored here. */
public final class WakeStore {
    /** Keyword label returned by the KWS engine for the realtime-call wake phrase. */
    public static final String LABEL_CALL = "CALL";
    /** Keyword label returned by the KWS engine for the direct voice-input wake phrase. */
    public static final String LABEL_VOICE_INPUT = "VOICE_INPUT";

    public static final String DEFAULT_CALL_PHRASE = "豆包豆包";
    // Same pinyin tokenizer as GPTWake; the trailing label marks the action, not user content.
    public static final String DEFAULT_CALL_LINE = "d òu b āo d òu b āo @CALL";
    public static final String DEFAULT_VOICE_PHRASE = "你好豆包";
    public static final String DEFAULT_VOICE_LINE = "n ǐ h ǎo d òu b āo @VOICE_INPUT";

    public static final float DEFAULT_THRESHOLD = 0.40f;
    public static final float MIN_THRESHOLD = 0.20f;
    public static final float MAX_THRESHOLD = 0.70f;

    /** Launch-mode markers used between WakeController, WakeLauncher and WakeActivity. */
    public static final int MODE_ONESHOT = 1;
    public static final int MODE_CONTINUOUS = 2;

    private WakeStore() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("doubowake", Context.MODE_PRIVATE);
    }

    public static void ensureDefaults(Context c) {
        SharedPreferences p = sp(c);
        SharedPreferences.Editor e = p.edit();
        boolean changed = false;
        if (!p.contains("call_phrase") || !p.contains("call_line")) {
            String oldPhrase = p.getString("phrase", null);
            String oldLine = p.getString("line", null);
            String callPhrase = oldPhrase != null && !oldPhrase.trim().isEmpty()
                    ? oldPhrase : DEFAULT_CALL_PHRASE;
            String callLine = oldLine != null && !oldLine.trim().isEmpty()
                    ? relabel(oldLine, LABEL_CALL) : DEFAULT_CALL_LINE;
            e.putString("call_phrase", callPhrase).putString("call_line", callLine);
            changed = true;
        }
        if (!p.contains("voice_phrase") || !p.contains("voice_line")) {
            e.putString("voice_phrase", DEFAULT_VOICE_PHRASE)
                    .putString("voice_line", DEFAULT_VOICE_LINE);
            changed = true;
        }
        if (!p.contains("threshold")) {
            e.putFloat("threshold", DEFAULT_THRESHOLD);
            changed = true;
        }
        if (changed) e.commit();
    }

    private static String relabel(String line, String label) {
        int at = line.lastIndexOf(" @");
        return at < 0 ? line + " @" + label : line.substring(0, at) + " @" + label;
    }

    public static String callPhrase(Context c) {
        return sp(c).getString("call_phrase", DEFAULT_CALL_PHRASE);
    }

    public static String callLine(Context c) {
        return sp(c).getString("call_line", DEFAULT_CALL_LINE);
    }

    public static String voicePhrase(Context c) {
        return sp(c).getString("voice_phrase", DEFAULT_VOICE_PHRASE);
    }

    public static String voiceLine(Context c) {
        return sp(c).getString("voice_line", DEFAULT_VOICE_LINE);
    }

    /** Both wake phrases are armed together in the same KWS stream, one line each. */
    public static String combinedLine(Context c) {
        return callLine(c) + "\n" + voiceLine(c);
    }

    public static void savePhrases(Context c, String callPhrase, String callLine,
                                   String voicePhrase, String voiceLine) {
        sp(c).edit().putString("call_phrase", callPhrase).putString("call_line", callLine)
                .putString("voice_phrase", voicePhrase).putString("voice_line", voiceLine)
                .remove("phrase").remove("line").remove("qa_mode").commit();
        L.i("WAKEWORDS_SAVED call=" + callPhrase + " voice=" + voicePhrase);
    }

    public static float threshold(Context c) {
        float v = sp(c).getFloat("threshold", DEFAULT_THRESHOLD);
        if (!Float.isFinite(v)) return DEFAULT_THRESHOLD;
        return Math.max(MIN_THRESHOLD, Math.min(MAX_THRESHOLD, v));
    }

    public static void saveThreshold(Context c, float value) {
        float v = Math.max(MIN_THRESHOLD, Math.min(MAX_THRESHOLD, value));
        sp(c).edit().putFloat("threshold", v).apply();
        L.i("THRESHOLD_SAVED " + v);
    }

    public static boolean chargingOnly(Context c) {
        return sp(c).getBoolean("charging_only", false);
    }

    public static void setChargingOnly(Context c, boolean value) {
        sp(c).edit().putBoolean("charging_only", value).apply();
        L.i("CHARGING_ONLY_SAVED " + value);
    }

    /**
     * Continuous-conversation calls only: the accessibility helper turns on Doubao's visible call
     * captions and scans only user-side caption nodes for "豆包退出"/"豆包再见". Default on because
     * it is an explicit product feature; can be turned off in the UI.
     */
    public static boolean byeHangupEnabled(Context c) {
        return sp(c).getBoolean("bye_hangup", true);
    }

    public static void setByeHangupEnabled(Context c, boolean value) {
        sp(c).edit().putBoolean("bye_hangup", value).apply();
        L.i("BYE_HANGUP_SAVED " + value);
    }

    public static boolean listeningEnabled(Context c) {
        return sp(c).getBoolean("listening_enabled", false);
    }

    public static void setListeningEnabled(Context c, boolean value) {
        sp(c).edit().putBoolean("listening_enabled", value).commit();
    }

    public static int wakeCount(Context c) {
        return sp(c).getInt("wake_count", 0);
    }

    public static int incrementWakeCount(Context c) {
        int n = wakeCount(c) + 1;
        sp(c).edit().putInt("wake_count", n).apply();
        return n;
    }
}
