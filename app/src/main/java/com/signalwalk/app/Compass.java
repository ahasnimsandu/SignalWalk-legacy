package com.signalwalk.app;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Reads the device's orientation via the orientation sensor when available,
 * falls back to GPS bearing from fused location when moving, and periodically
 * fires a mild vibration + heads-up notification when the user is pointed in a
 * direction that is likely to move them toward stronger signal.
 *
 * The core idea is simple: we know the serving cell's azimuthal direction from
 * the serving antenna (TDOA/angle of arrival is carrier-side, so we don't have
 * it on-device), so instead we watch how RSSI changes as the user turns.  When
 * RSSI improves while facing a given heading we remember that as the "good
 * direction"; when it degrades we nudge the user away.  In practice the device
 * has no reliable per-sector azimuth, so this is a heuristic that works best
 * when the user walks a few metres at constant speed and we observe the RSSI
 * delta per degree of heading change.
 */
public final class Compass {

    private static final String TAG = "SignalWalk/Compass";
    private static final int MIN_SAMPLES = 6;     // ~9s of walking at one sample/turn
    private static final float MIN_DELTA_DBM = 3f; // must see at least 3 dBm change to trust
    private static final float RECOMMENDATION_COOLDOWN_MS = 12_000f;

    private final AtomicBoolean active = new AtomicBoolean(false);
    private SensorManager sm;
    private Sensor orientSensor;
    private float headingDeg = Float.NaN;
    private float lastBearing = Float.NaN;
    private final float[] rotationMatrix = new float[9];
    private final float[] orientationAngles = new float[3];
    private final Object lock = new Object();
    private float goodHeading = Float.NaN;   // heading at which RSSI was last best
    private float lastRssi = Float.NaN;
    private int samplesSinceChange = 0;
    private long lastRecommendNano = 0;
    private Vibrator vibrator;

    /**
     * Start listening to the orientation sensor if present.  If the device has
     * no orientation sensor (tablets, some cheap phones) we fall back to GPS
     * bearing only; that is fine because the movement heuristics still work.
     */
    public void startIfAvailable(Context ctx) {
        if (!active.compareAndSet(false, true)) return;
        sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
        if (sm != null && sm.getDefaultSensor(Sensor.TYPE_ORIENTATION) != null) {
            orientSensor = sm.getDefaultSensor(Sensor.TYPE_ORIENTATION);
            sm.registerListener(sensorListener, orientSensor,
                    SensorManager.SENSOR_DELAY_UI);
        } else if (sm != null) {
            // no orientation sensor: that is fine, bearing from GPS will carry us
            Log.i(TAG, "no orientation sensor, relying on GPS bearing");
        }
        vibrator = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
    }

    public void stop() {
        active.set(false);
        if (sm != null && orientSensor != null) {
            sm.unregisterListener(sensorListener, orientSensor);
        }
        sm = null;
        orientSensor = null;
    }

    /**
     * Call when the activity gets a new fused-location bearing (m/s).  When the
     * user is moving faster than ~1 m/s we treat GPS bearing as the authority.
     */
    public void setHeadingTarget(Location loc) {
        if (loc == null || !loc.hasBearing()) return;
        synchronized (lock) {
            lastBearing = (float) loc.getBearing();
        }
    }

    /**
     * Raw compass heading from the orientation sensor.  The service calls this
     * from its tick; the activity may also call it to paint the compass dial.
     */
    public float heading() {
        synchronized (lock) {
            // prefer GPS bearing when we were moving (it's more accurate in
            // motion), fall back to orientation sensor
            float b = lastBearing;
            if (!Float.isNaN(b)) return b;
            return headingDeg;
        }
    }

    /**
     * Feed a new RSSI reading.  We correlate it with the current heading to
     * decide whether the user should turn.
     */
    public void onRssi(int rssi, float headingAtSample) {
        if (Float.isNaN(headingAtSample)) return;
        synchronized (lock) {
            if (Float.isNaN(lastRssi)) {
                lastRssi = rssi;
                goodHeading = headingAtSample;
                return;
            }
            float delta = rssi - lastRssi;
            // track which heading produced the best signal
            if (delta > MIN_DELTA_DBM && rssi > (float) Math.max(0, lastRssi)) {
                goodHeading = headingAtSample;
                samplesSinceChange = 0;
            } else if (delta < -MIN_DELTA_DBM) {
                samplesSinceChange++;
            }
            lastRssi = rssi;
        }
    }

    /**
     * Decide whether the user should move, and in which direction, based on the
     * recent RSSI/heading correlation.  When the device is stationary we suggest
     * the heading that most recently improved signal; when moving we suggest the
     * opposite of the heading that degraded signal.
     *
     * The recommendation is throttled so the phone does not buzz every tick.
     */
    public void recommend(int rssi, float heading, Location loc, Context ctx) {
        if (Float.isNaN(heading)) return;
        long now = System.nanoTime();
        if (now - lastRecommendNano < RECOMMENDATION_COOLDOWN_MS * 1_000_000L) return;

        boolean moving = loc != null && loc.getSpeed() > 0.5f;
        float targetHeading;
        String reason;

        synchronized (lock) {
            // if signal is poor and we've seen a good heading, nudge toward it
            if (rssi < 25 && !Float.isNaN(goodHeading)) {
                targetHeading = goodHeading;
                reason = "signal better that way";
            } else if (rssi < 25) {
                // no memory yet: just suggest turning 90° to the last worse heading
                targetHeading = heading + 90f;
                reason = "try this way";
            } else {
                // signal okay: only nudge if we have a strong bad direction
                if (samplesSinceChange > MIN_SAMPLES && !Float.isNaN(goodHeading)) {
                    targetHeading = (goodHeading + 180f) % 360f;
                    reason = "signal worse that way";
                } else {
                    lastRecommendNano = now;
                    return;
                }
            }
        }

        lastRecommendNano = now;
        vibrate(ctx);
        Intent i = new Intent("com.signalwalk.app/RECOMMEND");
        i.putExtra("heading", targetHeading);
        i.putExtra("reason", reason);
        i.putExtra("rssi", rssi);
        ctx.sendBroadcast(i);
    }

    private void vibrate(Context ctx) {
        if (vibrator == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            vibrator.vibrate(VibrationEffect.createWaveform(
                    new long[]{0, 100, 60, 100}, -1));
        } else {
            vibrator.vibrate(new long[]{0, 100, 60, 100}, -1);
        }
    }

    private final SensorEventListener sensorListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent e) {
            if (e.sensor.getType() != Sensor.TYPE_ORIENTATION) return;
            synchronized (lock) {
                headingDeg = e.values[0];
                if (headingDeg < 0) headingDeg += 360f;
            }
        }
        @Override
        public void onAccuracyChanged(Sensor s, int acc) {}
    };
}
