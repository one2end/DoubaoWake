package com.desmond.doubowake;

import android.content.res.AssetManager;
import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.KeywordSpotter;
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig;
import com.k2fsa.sherpa.onnx.KeywordSpotterResult;
import com.k2fsa.sherpa.onnx.OnlineModelConfig;
import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Offline sherpa-onnx keyword spotter. Adapted from GPTWake's KwsEngine (Apache-2.0) with the
 * Japanese engine and measurement hooks removed. The ONNX models remain resident; only the
 * OnlineStream is rebuilt between calls.
 */
public final class KwsEngine {
    private static final String DIR = "kws";
    private static final String ENCODER = DIR + "/encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx";
    private static final String DECODER = DIR + "/decoder-epoch-13-avg-2-chunk-16-left-64.onnx";
    private static final String JOINER = DIR + "/joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx";
    private static final String TOKENS = DIR + "/tokens.txt";
    private static final String KEYWORDS = DIR + "/empty_keywords.txt";

    public static volatile float keywordsScore = 1.5f;
    public static volatile float keywordsThreshold = WakeStore.DEFAULT_THRESHOLD;
    public static volatile int numTrailingBlanks = 1;

    private volatile KeywordSpotter spotter;
    private volatile OnlineStream stream;
    private volatile String customKeywordLine =
            WakeStore.DEFAULT_CALL_LINE + "\n" + WakeStore.DEFAULT_VOICE_LINE;

    public boolean isLoaded() {
        return spotter != null;
    }

    public synchronized void configure(String keywordLine) {
        customKeywordLine = (keywordLine == null || keywordLine.trim().isEmpty())
                ? WakeStore.DEFAULT_CALL_LINE + "\n" + WakeStore.DEFAULT_VOICE_LINE : keywordLine;
    }

    public synchronized void load(AssetManager assets) throws Exception {
        if (spotter != null) return;
        for (String f : new String[]{ENCODER, DECODER, JOINER, TOKENS, KEYWORDS}) {
            L.i("KWS_MODEL_SHA256 " + f + " = " + sha256Asset(assets, f));
        }
        long t0 = System.currentTimeMillis();
        L.i("KWS_MODEL_LOAD_BEGIN score=" + keywordsScore
                + " threshold=" + keywordsThreshold + " trailingBlanks=" + numTrailingBlanks);

        OnlineTransducerModelConfig transducer = new OnlineTransducerModelConfig();
        transducer.setEncoder(ENCODER);
        transducer.setDecoder(DECODER);
        transducer.setJoiner(JOINER);

        OnlineModelConfig model = new OnlineModelConfig();
        model.setTransducer(transducer);
        model.setTokens(TOKENS);
        model.setNumThreads(1);
        model.setProvider("cpu");
        model.setModelType("zipformer2");
        model.setDebug(false);

        FeatureConfig feat = new FeatureConfig();
        feat.setSampleRate(16000);
        feat.setFeatureDim(80);

        KeywordSpotterConfig cfg = new KeywordSpotterConfig();
        cfg.setFeatConfig(feat);
        cfg.setModelConfig(model);
        cfg.setMaxActivePaths(4);
        // createStream(custom) adds to this file in sherpa-onnx. Keep it empty so replacing the
        // phrase does not leave the previous phrase armed.
        cfg.setKeywordsFile(KEYWORDS);
        cfg.setKeywordsScore(keywordsScore);
        cfg.setKeywordsThreshold(keywordsThreshold);
        cfg.setNumTrailingBlanks(numTrailingBlanks);

        spotter = new KeywordSpotter(assets, cfg);
        L.i("KWS_MODEL_READY loadMs=" + (System.currentTimeMillis() - t0));
    }

    public synchronized void newStream() {
        KeywordSpotter sp = spotter;
        if (sp == null) throw new IllegalStateException("KWS model is not loaded");
        releaseStream();
        String keywords = streamKeywords();
        stream = sp.createStream(keywords);
        if (stream == null || stream.getPtr() == 0) {
            stream = null;
            throw new IllegalStateException("Keyword spotter rejected the wake word");
        }
        L.i("KWS_STREAM_NEW custom=\"" + keywords.replace("\n", "\\n") + "\"");
    }

    private String streamKeywords() {
        String line = customKeywordLine;
        if (line == null || line.trim().isEmpty()) {
            line = WakeStore.DEFAULT_CALL_LINE + "\n" + WakeStore.DEFAULT_VOICE_LINE;
        }
        String parameters = " :" + keywordsScore + " #" + keywordsThreshold;
        StringBuilder out = new StringBuilder();
        for (String raw : line.split("\\r?\\n")) {
            String part = raw.trim();
            if (part.isEmpty()) continue;
            int label = part.indexOf(" @");
            String decorated = label < 0 ? part + parameters
                    : part.substring(0, label) + parameters + part.substring(label);
            if (out.length() > 0) out.append('\n');
            out.append(decorated);
        }
        return out.toString();
    }

    public synchronized void releaseStream() {
        OnlineStream s = stream;
        stream = null;
        if (s != null) {
            try {
                s.release();
            } catch (Throwable error) {
                L.e("KWS_STREAM_RELEASE_FAIL", error);
            }
        }
    }

    /** Feed one chunk and return the detected keyword, or null. */
    public synchronized String accept(float[] samples, int sampleRate) {
        KeywordSpotter sp = spotter;
        OnlineStream st = stream;
        if (sp == null || st == null) return null;
        st.acceptWaveform(samples, sampleRate);
        String hit = null;
        while (sp.isReady(st)) {
            sp.decode(st);
            KeywordSpotterResult r = sp.getResult(st);
            String kw = r.getKeyword();
            if (kw != null && !kw.isEmpty()) {
                sp.reset(st);
                hit = kw;
                break;
            }
        }
        return hit;
    }

    public synchronized void release() {
        releaseStream();
        KeywordSpotter sp = spotter;
        spotter = null;
        if (sp != null) {
            try {
                sp.release();
            } catch (Throwable error) {
                L.e("KWS_MODEL_RELEASE_FAIL", error);
            }
        }
    }

    private static String sha256Asset(AssetManager am, String path) {
        try (InputStream in = am.open(path)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return "ERR:" + t;
        }
    }
}
