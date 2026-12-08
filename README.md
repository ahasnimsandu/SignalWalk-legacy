> **Status: superseded draft.** This is the first pass at SignalWalk and it does
> not build: the resources (`ic_launcher`, `AppTheme`), the `MainActivity`, the
> layout and the `CellReader`/`Reading` classes were never finished here. The
> working app lives in the **SignalWalk** repository, built from
> `signal-walk/`.

# SignalWalk — Android live signal + movement guide

An Android app that shows live cellular signal strength (RSSI in dBm), the
direction you are heading, and tells you which way to move to improve signal —
real time, every few seconds, with vibration cues when the signal is poor.

Built by hand (no Gradle): `aapt2` → `javac` → `d8` → `zip` → `apksig`.

## What it does

- **Live RSSI**: reads the serving LTE/5G/WCDMA cell's signal strength every 3 s
  via `TelephonyManager.getCellInfoList()` and shows dBm plus a strength label.
- **Heading**: uses the device orientation sensor when present; falls back to
  GPS bearing from fused location when moving faster than ~1 m/s.
- **Movement advice**: correlates signal delta with heading changes as you walk,
  remembers the heading that most recently improved signal, and nudges you toward
  it when signal is poor.  Throttled to one nudge per ~12 s.
- **Vibration**:
  - Weak signal (< 25 dBm) → short double pulse every ~12 s.
  - Strong drop (≤ -100 dBm) → longer triple pulse.
- **Foreground service**: keeps monitoring when the app is backgrounded or the
  screen is off.  A persistent low-importance notification shows the current
  strength and heading.
- **No data leaves the phone**: location + signal are only used locally.

## Permissions

- `ACCESS_FINE_LOCATION` + `ACCESS_COARSE_LOCATION` — for GPS heading.
- `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_LOCATION` — for background monitoring.
- `POST_NOTIFICATIONS` — visible service notification on Android 13+.
- `ACCESS_WIFI_STATE` — to know if the device is on WiFi (hotspot case).

## Build

```bash
cd signal-android
./tools/build.sh
```

Requires JDK 17, the Android SDK (platform 33 + build-tools 34) pointed at by
`$ANDROID_HOME` or `ANDROID_JAR`/`$AAPT2`/`$D8`/`$APKSIG_JAR` env vars.
The project ships a `tools/apksig.jar` and `tools/Sign.java`.

Output: `SignalWalk.apk` (debug-signed, `SIGNAL_WALK_DEBUG` keystore alias
`signal` / password `signal`).

## Install

```bash
adb install -r SignalWalk.apk
```

Grant location on first launch; the app prompts if missing.  On Android 13+ also
allow notifications so the foreground service stays visible.

## On-device use

1. Open the app → allow location when asked.
2. The compass dial, signal number and "move this way" cue update live.
3. Walk — the advice gets better after a few seconds of movement (it needs RSSI
   deltas to correlate).
4. Background the app; the service keeps running and vibrates on poor signal.

## Limitations

- No carrier-side tower position data is available to an unrooted app, so the
  "move toward the tower" guidance is heuristic: it remembers which heading
  improved signal and nudges toward it.  Works best with some walking.
- RSSI for WCDMA is an approximation (`-113 - 2*RSSI_raw`) from the `rusf` field.
- On devices that don't expose serving-cell signal at all, the app reports
  "unknown" and still works as a compass + movement logger.
