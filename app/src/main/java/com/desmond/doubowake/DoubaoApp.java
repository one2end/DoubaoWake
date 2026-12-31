package com.desmond.doubowake;

import android.app.Application;

public final class DoubaoApp extends Application {
    private static volatile DoubaoApp instance;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        L.init(this);
        WakeStore.ensureDefaults(this);
    }

    static DoubaoApp getContext() {
        return instance;
    }
}
