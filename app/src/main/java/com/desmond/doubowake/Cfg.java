package com.desmond.doubowake;

/** Runtime tuning constants. */
public final class Cfg {
    /** Duplicate wake hits inside this window are ignored and the decoder stream is rebuilt. */
    public static volatile long refractoryMs = 5000;

    private Cfg() {
    }
}
