package com.desmond.doubowake;

import android.content.res.AssetManager;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Convert a Chinese/English wake phrase to the phone/pinyin tokens expected by the sherpa-onnx
 * Zipformer2 keyword spotter. Reused from GPTWake (Apache-2.0), with the Japanese path removed.
 */
public final class WakeWordTokenizer {
    public enum Err {
        NONE, DICT_NOT_LOADED, EMPTY, UNSUPPORTED_HAN, UNKNOWN_ENGLISH, UNSUPPORTED_CHAR,
        UNPARSEABLE, UNSUPPORTED_PHONE, TOO_SHORT, TOO_LONG
    }

    public static final class Result {
        public final boolean ok;
        public final String tokens;
        public final String readable;
        public final String keywordLine;
        public final Err err;
        public final String errArg;
        public final int syllableCount;

        Result(boolean ok, String tokens, String readable, String keywordLine,
               Err err, String errArg, int syllableCount) {
            this.ok = ok;
            this.tokens = tokens;
            this.readable = readable;
            this.keywordLine = keywordLine;
            this.err = err;
            this.errArg = errArg;
            this.syllableCount = syllableCount;
        }

        static Result fail(Err err, String arg) {
            return new Result(false, "", "", "", err, arg, 0);
        }
    }

    private final Map<Character, String[]> han = new HashMap<>(32768);
    private final Map<String, String> english = new HashMap<>(160000);
    private final Set<String> valid = new HashSet<>(512);
    private volatile boolean loaded;

    public boolean isLoaded() {
        return loaded;
    }

    public synchronized void load(AssetManager am) throws Exception {
        if (loaded) return;
        long t0 = System.currentTimeMillis();
        try (BufferedReader r = reader(am, "kws/tokens.txt")) {
            String line;
            while ((line = r.readLine()) != null) {
                int sp = line.lastIndexOf(' ');
                if (sp > 0) valid.add(line.substring(0, sp));
            }
        }
        try (BufferedReader r = reader(am, "kws/pinyin_tokens.txt")) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] f = line.split("\t");
                if (f.length >= 3 && f[0].length() == 1) {
                    han.put(f[0].charAt(0), new String[]{f[1], f[2]});
                }
            }
        }
        try (BufferedReader r = reader(am, "kws/en.phone")) {
            String line;
            while ((line = r.readLine()) != null) {
                int sp = line.indexOf(' ');
                if (sp > 0) english.put(line.substring(0, sp).toUpperCase(Locale.US),
                        line.substring(sp + 1).trim());
            }
        }
        loaded = true;
        L.i("TOKENIZER_READY han=" + han.size() + " english=" + english.size()
                + " modelTokens=" + valid.size() + " loadMs=" + (System.currentTimeMillis() - t0));
    }

    private static BufferedReader reader(AssetManager am, String path) throws Exception {
        return new BufferedReader(new InputStreamReader(am.open(path), StandardCharsets.UTF_8),
                1 << 16);
    }

    private static boolean isHan(char c) {
        return (c >= 0x4E00 && c <= 0x9FFF) || (c >= 0x3400 && c <= 0x4DBF);
    }

    private static boolean isEnglishLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    public Result convert(String phrase) {
        if (!loaded) return Result.fail(Err.DICT_NOT_LOADED, null);
        if (phrase == null) return Result.fail(Err.EMPTY, null);
        String p = phrase.trim().replaceAll("\\s+", " ");
        if (p.isEmpty()) return Result.fail(Err.EMPTY, null);
        if (p.codePointCount(0, p.length()) > 24) {
            return Result.fail(Err.TOO_LONG, null);
        }

        List<String> tokens = new ArrayList<>();
        List<String> readable = new ArrayList<>();
        int syllables = 0;
        int i = 0;
        while (i < p.length()) {
            char c = p.charAt(i);
            if (c == ' ') {
                i++;
                continue;
            }
            if (isHan(c)) {
                String[] entry = han.get(c);
                if (entry == null) return Result.fail(Err.UNSUPPORTED_HAN, String.valueOf(c));
                for (String t : entry[0].split(" ")) tokens.add(t);
                readable.add(entry[1]);
                syllables++;
                i++;
                continue;
            }
            if (isEnglishLetter(c) || c == '\'') {
                int j = i;
                while (j < p.length()
                        && (isEnglishLetter(p.charAt(j)) || p.charAt(j) == '\'')) j++;
                String word = p.substring(i, j).toUpperCase(Locale.US);
                String phones = english.get(word);
                if (phones == null) return Result.fail(Err.UNKNOWN_ENGLISH, word);
                for (String t : phones.split("\\s+")) {
                    tokens.add(t);
                    char stress = t.charAt(t.length() - 1);
                    if (stress >= '0' && stress <= '2') syllables++;
                }
                readable.add(phones);
                i = j;
                continue;
            }
            return Result.fail(Err.UNSUPPORTED_CHAR, String.valueOf(c));
        }
        if (tokens.isEmpty()) return Result.fail(Err.UNPARSEABLE, null);
        for (String t : tokens) {
            if (!valid.contains(t)) return Result.fail(Err.UNSUPPORTED_PHONE, t);
        }
        if (tokens.size() > 80) return Result.fail(Err.TOO_LONG, null);
        String tok = String.join(" ", tokens);
        String display = String.join(" ", readable);
        String line = tok + " @" + p.replace(' ', '_');
        return new Result(true, tok, display, line,
                syllables < 3 ? Err.TOO_SHORT : Err.NONE, null, syllables);
    }
}
