package com.desmond.doubowake;

import android.content.Context;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * Debug-only offline check: feeds the TTS WAV directly into a fresh KWS engine. This verifies the
 * model, tokenizer line and PCM feeding, independent of the microphone/acoustic path.
 */
public final class KwsSelfTest {
    private KwsSelfTest() {
    }

    public static void run(Context ctx) {
        long t0 = SystemClock.elapsedRealtime();
        KwsEngine engine = new KwsEngine();
        try {
            KwsEngine.keywordsThreshold = WakeStore.threshold(ctx);
            engine.configure(WakeStore.combinedLine(ctx));
            engine.load(ctx.getAssets());
            engine.newStream();
            int resId = ctx.getResources().getIdentifier("wake_test", "raw",
                    ctx.getPackageName());
            if (resId == 0) {
                L.e("SELFTEST_NO_RAW", null);
                engine.release();
                return;
            }
            byte[] wav;
            try (InputStream in = ctx.getResources().openRawResource(resId);
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                wav = out.toByteArray();
            }
            if (wav.length < 44 || !"RIFF".equals(new String(wav, 0, 4))
                    || !"WAVE".equals(new String(wav, 8, 4))) {
                L.e("SELFTEST_BAD_WAV", null);
                engine.release();
                return;
            }
            int channels = 0, rate = 0, bits = 0, dataOff = -1, dataLen = 0;
            int p = 12;
            while (p + 8 <= wav.length) {
                String id = new String(wav, p, 4);
                int len = le32(wav, p + 4);
                int body = p + 8;
                if ("fmt ".equals(id) && body + 16 <= wav.length) {
                    channels = le16(wav, body + 2);
                    rate = le32(wav, body + 4);
                    bits = le16(wav, body + 14);
                } else if ("data".equals(id)) {
                    dataOff = body;
                    dataLen = Math.min(len, wav.length - body);
                    break;
                }
                p = body + len + (len & 1);
            }
            if (channels != 1 || rate != 16000 || bits != 16 || dataOff < 0) {
                L.e("SELFTEST_UNSUPPORTED_FORMAT ch=" + channels + " rate=" + rate
                        + " bits=" + bits + " dataOff=" + dataOff, null);
                engine.release();
                return;
            }
            int totalFrames = 1280;
            float[] frame = new float[totalFrames];
            int dataSamples = dataLen / 2;
            int lead = 1280 * 5;
            int tail = 1280 * 12;
            int total = lead + dataSamples + tail;
            int frames = 0;
            String firstHit = null;
            int firstHitFrame = -1;
            for (int start = 0; start < total; start += 1280) {
                for (int i = 0; i < 1280; i++) {
                    int idx = start + i;
                    int sample = 0;
                    if (idx >= lead && idx < lead + dataSamples) {
                        int b = dataOff + (idx - lead) * 2;
                        sample = (short) ((wav[b] & 0xff) | (wav[b + 1] << 8));
                    }
                    frame[i] = sample / 32768.0f;
                }
                String hit = engine.accept(frame, 16000);
                frames++;
                if (hit != null && firstHit == null) {
                    firstHit = hit;
                    firstHitFrame = frames;
                    L.i("SELFTEST_HIT keyword=" + hit + " atFrame=" + frames
                            + " elapsedMs=" + (SystemClock.elapsedRealtime() - t0));
                    break;
                }
            }
            L.i("SELFTEST_RESULT hit=" + (firstHit != null) + " keyword=" + firstHit
                    + " atFrame=" + firstHitFrame + " frames=" + frames
                    + " elapsedMs=" + (SystemClock.elapsedRealtime() - t0)
                    + " callPhrase=" + WakeStore.callPhrase(ctx)
                    + " voicePhrase=" + WakeStore.voicePhrase(ctx)
                    + " threshold=" + KwsEngine.keywordsThreshold);
        } catch (Throwable t) {
            L.e("SELFTEST_FAIL", t);
        } finally {
            try {
                engine.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private static int le16(byte[] b, int o) {
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8);
    }

    private static int le32(byte[] b, int o) {
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8)
                | ((b[o + 2] & 0xff) << 16) | ((b[o + 3] & 0xff) << 24);
    }
}
