package com.signalwalk.app;

import android.app.Application;
import android.content.Context;
import android.util.Log;

/**
 * App-wide state.  We don't persist anything because the signal and heading are
 * live — the user wants real-time, not historical.
 */
public final class SignalWalkApp extends Application {
    private static final String TAG = "SignalWalk/App";
    static SignalWalkApp instance;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        Log.i(TAG, "SignalWalk starting, SDK " + android.os.Build.VERSION.SDK_INT);
    }

    public static Context context() {
        return instance;
    }
}
