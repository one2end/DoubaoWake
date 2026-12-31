package com.desmond.doubowake;

public final class DoubaoConst {
    public static final String PACKAGE = "com.larus.nova";
    public static final String CALL_TILE_SERVICE =
            "com.larus.nova/com.larus.voicecall.impl.tile.RealtimeCallTileService";
    public static final String CALL_ACTIVITY = "com.larus.voicecall.impl.ui.RealtimeCallActivity";
    public static final String CALL_GATE_ACTIVITY = "com.larus.voicecall.impl.ui.RealtimeCallGateActivity";
    public static final String ID_CALL_BUTTON = "com.larus.nova:id/real_time_call_ic_container";
    public static final String ID_CALL_HANGUP = "com.larus.nova:id/voice_call_hangup";
    public static final String ID_CALL_ROOT = "com.larus.nova:id/realtime_call_root";
    public static final String ID_SUBTITLE_BUTTON = "com.larus.nova:id/realtime_call_subtitle_button";
    /** User-side speech captions in the realtime-call screen (verified on Doubao 16.3.0). */
    public static final String ID_USER_CAPTION = "com.larus.nova:id/content";
    public static final String ID_SUBTITLE_LAYOUT = "com.larus.nova:id/voice_call_subtitle_layout";
    public static final String ID_SUBTITLE_RECYCLER = "com.larus.nova:id/recycler";

    private DoubaoConst() {
    }
}
