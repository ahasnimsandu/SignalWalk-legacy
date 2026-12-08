package com.signalwalk.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.os.Build;
import android.os.IBinder;
import android.os.Locale;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.RelativeSizeSpan;
import android.util.Log;
import android.widget.RemoteViews;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Foreground service that polls cell signal every ~3s and GPS heading every
 * heading update, feeds the current reading to the activity via broadcasts, and
 * triggers a directional vibration + heads-up notification when the user should
 * move.
 */
public final class SignalService extends Service {

    private static final String TAG = "SignalWalk/Service";
    private static final long TICK_MS = 3000;
    private static final long HEADING_STALE_MS = 30_000;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private TickThread tickThread;
    private final CellReader cell = new CellReader();
    private final Compass compass = new Compass();
    private NetInfo netInfo = new NetInfo();
    private Vibrator vibrator;
    private NotificationManager nm;

    // recently reported cells to avoid re-triggering the same RSSI over and
    // over when signal is flat
    private int lastRssi = Integer.MIN_VALUE;
    private int stableTicks = 0;
    private long lastTriggerNano = 0;

    public SignalService() {
    }

    @Override
    public void onCreate() {
        super.onCreate();
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);

        // channel for the visible notification
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    "signalwalk", "SignalWalk", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Live signal strength and movement guidance");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground();
        if (!running.getAndSet(true)) {
            compass.startIfAvailable(this);
            tickThread = new TickThread();
            tickThread.start();
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        running.set(false);
        if (tickThread != null) {
            tickThread.interrupt();
            try { tickThread.join(1000); } catch (InterruptedException ignored) {}
        }
        compass.stop();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    // ---------------------------------------------------------------- foreground

    private void startForeground() {
        Intent tap = new Intent(this, MainActivity.class);
        tap.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, tap, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification notif = new Notification.Builder(this, "signalwalk")
                .setSmallIcon(R.drawable.ic_signal)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
        if (Build.VERSION.SDK_INT >= 26) {
            startForeground(1, notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
        } else {
            startForeground(1, notif);
        }
    }

    // ---------------------------------------------------------------- tick loop

    private void tick() {
        if (!running.get()) return;
        try {
            netInfo = cell.read(this);
        } catch (Exception e) {
            Log.w(TAG, "cell read failed", e);
            netInfo = new NetInfo();
        }

        Location loc = compass.lastLocation();
        if (loc != null) {
            compass.setHeadingTarget(loc);
        }

        Reading r = buildReading(netInfo, loc, compass.heading());
        postReading(r);
        evaluate(r, loc);
        updateNotification(r);
    }

    private Reading buildReading(NetInfo ni, Location loc, float compassDeg) {
        int rssi = ni.rssi;
        int strength = rssi == CellReader.UNKNOWN ? -1 : rssi;

        // heading with GPS movement vs compass fallback
        float heading = (float) (loc != null ? loc.getBearing() : compassDeg);
        if (heading < 0) heading += 360f;

        String cellTech = ni.cellTech;
        int servingCi = ni.servingCellId;
        int tac = ni.tac;
        String bandLabel = ni.bandLabel;

        return new Reading(strength, heading, cellTech, servingCi, tac, bandLabel,
                ni.isMobile, ni.isWifi, ni.gpsAlt, loc != null);
    }

    // ---------------------------------------------------------------- evaluation

    private void evaluate(Reading r, Location loc) {
        if (r.haveLocation && loc != null) {
            // movement-aware: only trigger if the user is actually moving (>1 m/s)
            float speed = loc.getSpeed();
            if (speed > 0.5f) {
                evaluateMovement(r, loc);
            } else if (r.strength < 45) {
                // stationary and weak: prompt to move rather than spam vibration
                evaluateStationary(r);
            }
        } else if (r.strength < 45) {
            // no reliable GPS bearing: just tell them signal is weak
            evaluateStationary(r);
        }
    }

    private void evaluateMovement(Reading r, Location loc) {
        if (r.strength <= 20) {
            triggerStrong();
            return;
        }
        if (r.strength < 40) {
            // weak but not critical: subtle reminder
            if (shouldTrigger(r)) {
                triggerWeak();
            }
        }
    }

    private void evaluateStationary(Reading r) {
        if (r.strength <= 20) {
            if (shouldTrigger(r)) triggerStrong();
        } else if (r.strength < 40) {
            if (shouldTrigger(r)) triggerWeak();
        }
    }

    private boolean shouldTrigger(Reading r) {
        // don't re-trigger the same level within 12s
        long now = System.nanoTime();
        if (now - lastTriggerNano < 12_000_000_000L) return false;
        if (r.strength == lastRssi) {
            stableTicks++;
            if (stableTicks > 3) {
                lastRssi = r.strength;
                stableTicks = 0;
                lastTriggerNano = now;
                return true;
            }
            return false;
        }
        lastRssi = r.strength;
        stableTicks = 0;
        lastTriggerNano = now;
        return true;
    }

    // ---------------------------------------------------------------- triggers

    private void triggerStrong() {
        if (vibrator == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            vibrator.vibrate(VibrationEffect.createWaveform(
                    new long[]{0, 120, 40, 120, 40, 240}, -1));
        } else {
            vibrator.vibrate(new long[]{0, 120, 40, 120, 40, 240}, -1);
        }
        postTrigger("WEAK_SIGNAL");
    }

    private void triggerWeak() {
        if (vibrator == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            vibrator.vibrate(VibrationEffect.createWaveform(
                    new long[]{0, 80, 60}, -1));
        } else {
            vibrator.vibrate(new long[]{0, 80, 60}, -1);
        }
        postTrigger("LOW_SIGNAL");
    }

    private void postTrigger(String code) {
        Intent i = new Intent("com.signalwalk.app/TRIGGER");
        i.putExtra("code", code);
        sendBroadcast(i);
    }

    // ---------------------------------------------------------------- reading broadcast

    private void postReading(Reading r) {
        Intent i = new Intent("com.signalwalk.app/READING");
        i.putExtra("rssi", r.strength);
        i.putExtra("heading", r.heading);
        i.putExtra("cell", r.cellTech);
        i.putExtra("ci", r.servingCellId);
        i.putExtra("tac", r.tac);
        i.putExtra("band", r.bandLabel);
        i.putExtra("mobile", r.isMobile);
        i.putExtra("wifi", r.isWifi);
        i.putExtra("gpsAlt", r.gpsAlt);
        i.putExtra("haveLoc", r.haveLocation);
        sendBroadcast(i);
    }

    // ---------------------------------------------------------------- notification

    private void updateNotification(Reading r) {
        RemoteViews views = new RemoteViews(getPackageName(), R.layout.notification);
        views.setImageViewBitmap(R.id.notif_icon, rssiToIcon(r.strength));
        views.setTextViewText(R.id.notif_strength, strengthText(r.strength, r.cellTech));
        views.setTextViewText(R.id.notif_heading, headingText(r.heading));
        views.setTextViewText(R.id.notif_cell, cellText(r.cellTech, r.servingCellId, r.tac, r.bandLabel));
        views.setInt(R.id.notif_strength, "setColorFilter",
                r.strength < 0 ? 0xFF9AA0AE : strengthColor(r.strength));
        Notification notif = new Notification.Builder(this, "signalwalk")
                .setSmallIcon(R.drawable.ic_signal)
                .setContent(views)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
        nm.notify(1, notif);
    }

    private static int strengthColor(int rssi) {
        if (rssi >= 45) return 0xFF34D399;   // green
        if (rssi >= 30) return 0xFFFFB84D;   // amber
        if (rssi >= 15) return 0xFFF87171;   // red-ish
        return 0xFFDC2626;                    // deep red
    }

    private static String strengthText(int rssi, String tech) {
        if (rssi < 0) return "—";
        String label;
        if (rssi >= 45) label = "Good";
        else if (rssi >= 30) label = "Fair";
        else if (rssi >= 15) label = "Weak";
        else label = "Poor";
        return label + " " + rssi + " dBm";
    }

    private static String headingText(float deg) {
        if (Float.isNaN(deg) || deg < 0) return "—";
        String dir = compassDirection(deg);
        return String.format(Locale.US, "%s %.0f°", dir, deg);
    }

    private static String compassDirection(float deg) {
        String[] dirs = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        int idx = Math.round(deg / 45f) % 8;
        if (idx < 0) idx += 8;
        return dirs[idx];
    }

    private static String cellText(String tech, int ci, int tac, String band) {
        StringBuilder sb = new StringBuilder();
        if (tech != null) sb.append(tech);
        if (ci >= 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("CI ").append(ci);
            if (tac >= 0) sb.append("/TAC ").append(tac);
        }
        if (band != null && band.length() > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(band);
        }
        return sb.length() > 0 ? sb.toString() : "Cell";
    }

    private static Bitmap rssiToIcon(int rssi) {
        // draw a 64x64 circle with signal-strength colour
        Bitmap b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int col = rssi < 0 ? 0xFF9AA0AE : strengthColor(rssi);
        p.setColor(col);
        c.drawCircle(32, 32, 28, p);
        // signal bars
        p.setColor(0xFF0E1013);
        int bars = rssi < 0 ? 0 : barCount(rssi);
        float baseY = 48;
        for (int i = 0; i < bars; i++) {
            float x = 20 + i * 8;
            float h = 8 + i * 6;
            c.drawRect(x, baseY - h, x + 4, baseY, p);
        }
        return b;
    }

    private static int barCount(int rssi) {
        if (rssi >= 50) return 4;
        if (rssi >= 38) return 3;
        if (rssi >= 24) return 2;
        if (rssi >= 10) return 1;
        return 0;
    }

    // ---------------------------------------------------------------- tick thread

    private class TickThread extends Thread {
        TickThread() {
            setName("SignalWalk/tick");
            setDaemon(true);
        }
        @Override
        public void run() {
            while (running.get()) {
                tick();
                try {
                    Thread.sleep(TICK_MS);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    // forward location updates from compass to here (the service needs to
    // receive the bearing from the activity/fused location)
    public void onLocation(Location loc) {
        if (loc != null && loc.hasBearing()) {
            compass.setHeadingTarget(loc);
        }
    }

    public void onCompass(float deg) {
        compass.headingDeg = deg;
    }

    public static class Reading {
        final int strength;           // dBm, -1 = unknown
        final float heading;          // 0..360, NaN if none
        final String cellTech;
        final int servingCellId;
        final int tac;
        final String bandLabel;
        final boolean isMobile;
        final boolean isWifi;
        final int gpsAlt;
        final boolean haveLocation;

        Reading(int strength, float heading, String cellTech, int servingCellId,
                int tac, String bandLabel, boolean isMobile, boolean isWifi,
                int gpsAlt, boolean haveLocation) {
            this.strength = strength;
            this.heading = heading;
            this.cellTech = cellTech;
            this.servingCellId = servingCellId;
            this.tac = tac;
            this.bandLabel = bandLabel;
            this.isMobile = isMobile;
            this.isWifi = isWifi;
            this.gpsAlt = gpsAlt;
            this.haveLocation = haveLocation;
        }
    }
}
