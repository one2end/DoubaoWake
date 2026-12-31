package com.desmond.doubowake;

import android.content.Context;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Bounded in-memory + app-private diagnostic log. No audio, notification text or chat content is
 * ever accepted by this logger.
 */
public final class L {
    public static final String TAG = "DoubaoWake";
    private static final int MAX_MEMORY = 400;
    private static final int MAX_FILE_LINES = 2500;
    private static final ArrayDeque<String> RING = new ArrayDeque<>();
    private static volatile Context app;
    private static long revision;
    private static boolean fileLoaded;

    private L() {
    }

    public static synchronized void init(Context c) {
        if (app == null && c != null) {
            app = c.getApplicationContext();
            loadFileTail();
        }
    }

    public static synchronized long revision() {
        return revision;
    }

    public static synchronized void i(String message) {
        write("I", message, null);
    }

    public static synchronized void w(String message) {
        write("W", message, null);
    }

    public static synchronized void e(String message, Throwable error) {
        write("E", message, error);
    }

    public static synchronized void e(String message) {
        write("E", message, null);
    }

    private static void write(String level, String message, Throwable error) {
        String safe = message == null ? "(null)" : message;
        if (error != null) {
            Log.e(TAG, safe, error);
        } else if ("W".equals(level)) {
            Log.w(TAG, safe);
        } else {
            Log.i(TAG, safe);
        }
        String stamp = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date());
        StringBuilder line = new StringBuilder().append(stamp).append(' ').append(level)
                .append(' ').append(safe);
        if (error != null) line.append(" :: ").append(error.getClass().getSimpleName())
                .append(": ").append(error.getMessage());
        RING.addLast(line.toString());
        while (RING.size() > MAX_MEMORY) RING.removeFirst();
        revision++;
        appendFile(line.toString());
    }

    private static File file() {
        return app == null ? null : new File(app.getFilesDir(), "diagnostics.log");
    }

    private static void loadFileTail() {
        if (fileLoaded) return;
        fileLoaded = true;
        File f = file();
        if (f == null || !f.isFile()) return;
        List<String> lines = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                lines.add(line);
                if (lines.size() > MAX_MEMORY) lines.remove(0);
            }
        } catch (Throwable ignored) {
            return;
        }
        for (String line : lines) RING.addLast(line);
    }

    private static void appendFile(String line) {
        File f = file();
        if (f == null) return;
        try {
            if (!f.exists() || f.length() > 300_000L) {
                File old = new File(f.getParentFile(), "diagnostics.log.1");
                if (old.exists()) old.delete();
                if (f.exists()) f.renameTo(old);
            }
            try (FileOutputStream out = new FileOutputStream(f, true)) {
                out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
            // Diagnostics must never take down capture or the UI.
        }
    }

    public static synchronized String tail(int maxLines) {
        int count = Math.max(1, Math.min(maxLines, RING.size()));
        List<String> snapshot = new ArrayList<>(RING);
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, snapshot.size() - count); i < snapshot.size(); i++) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(snapshot.get(i));
        }
        return sb.toString();
    }

    public static synchronized void clear() {
        RING.clear();
        revision++;
        File f = file();
        if (f != null) f.delete();
        File old = new File(f == null ? "" : f.getParentFile().getPath(), "diagnostics.log.1");
        if (old.exists()) old.delete();
    }
}
