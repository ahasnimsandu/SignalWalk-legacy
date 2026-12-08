package com.signalwalk.app;

import android.telephony.CellInfo;
import android.telephony.CellInfoLte;
import android.telephony.CellInfoNr;
import android.telephony.CellInfoWcdma;
import android.telephony.CellSignalStrengthLte;
import android.telephony.CellSignalStrengthNr;
import android.telephony.CellSignalStrengthWcdma;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.util.List;
import java.util.Locale;

/**
 * Reads the highest-priority registered cell from {@link TelephonyManager} and
 * extracts a usable signal-strength reading plus enough identity to display.
 *
 * Signal strength is the most actionable on-device number we have.  RSSI in dBm
 * is negative; stronger signals are less negative (e.g. -50 dBm is better than
 * -100 dBm).  We expose that raw value plus a coarse strength class so the UI
 * can colour-code it.
 */
public final class CellReader {

    private static final String TAG = "SignalWalk/Cell";

    public static final int SIGNAL_MIN = -120;   // effectively no signal
    public static final int SIGNAL_MAX = -40;    // excellent (rare on LTE)

    /**
     * Read the current registered cell and report signal info.  Always returns
     * a {@link NetInfo} (never null); if nothing is readable it reports
     * {@link NetInfo#UNKNOWN}.
     */
    public NetInfo read(TelephonyManager tm) {
        if (tm == null) return new NetInfo();

        // Mobile vs WiFi (only WiFi matters for "is the phone on a hotspot?")
        boolean isMobile = tm.getDataState() == TelephonyManager.DATA_STATE_CONNECTED;
        boolean isWifi = tm.getNetworkType() == TelephonyManager.NETWORK_TYPE_WIFI;

        // Prefer the serving cell from getCellInfoList; fall back to getDisconnected()
        List<CellInfo> infos = tm.getCellInfoList();
        if (infos == null || infos.isEmpty()) {
            // Some ROMs populate this lazily; try the raw network type as a hint
            int nt = tm.getNetworkType();
            String tech = techName(nt);
            return new NetInfo(UNKNOWN, tech, -1, -1, null, isMobile, isWifi, 0);
        }

        // pick the strongest registered cell
        CellInfo best = null;
        int bestDbm = SIGNAL_MIN;
        for (CellInfo info : infos) {
            if (!info.isRegistered()) continue;
            int dbm = dBm(info);
            if (dbm > bestDbm) {
                bestDbm = dbm;
                best = info;
            }
        }

        if (best == null) {
            // no registered cell: use whatever the telephony manager says about
            // the current network type as a fallback label
            int nt = tm.getNetworkType();
            return new NetInfo(UNKNOWN, techName(nt), -1, -1, null, isMobile, isWifi, 0);
        }

        int dbm = dBm(best);
        String tech = techName(best);
        String band = bandLabel(best);
        int ci = cellId(best);
        int tac = tac(best);

        Log.d(TAG, "cell: " + tech + " " + dbm + " dBm ci=" + ci + " tac=" + tac
                + (band != null ? " band=" + band : ""));

        return new NetInfo(dbm, tech, ci, tac, band, isMobile, isWifi, 0);
    }

    // ------------------------------------------------------------- extraction

    private static int dBm(CellInfo info) {
        if (info instanceof CellInfoLte) {
            CellSignalStrengthLte s = ((CellInfoLte) info).getCellSignalStrength();
            return s.getRssi();
        }
        if (info instanceof CellInfoNr) {
            CellSignalStrengthNr s = ((CellInfoNr) info).getCellSignalStrength();
            return s.getRssi();
        }
        if (info instanceof CellInfoWcdma) {
            CellSignalStrengthWcdma s = ((CellInfoWcdma) info).getCellSignalStrength();
            return s.getRusf() == -1 ? UNKNOWN : -(113 + s.getRusf() * 2); // approximate
        }
        // fallback: what Android reports for the technology
        try {
            return info.getCellSignalStrength().getDbm();
        } catch (Exception e) {
            return UNKNOWN;
        }
    }

    private static int cellId(CellInfo info) {
        if (info instanceof CellInfoLte) {
            return ((CellInfoLte) info).getCellIdentity().getCellId();
        }
        if (info instanceof CellInfoNr) {
            return ((CellInfoNr) info).getCellIdentity().getCellId();
        }
        if (info instanceof CellInfoWcdma) {
            return ((CellInfoWcdma) info).getCellIdentity().getCellId();
        }
        try {
            return info.getCellIdentity().getCellId();
        } catch (Exception e) {
            return -1;
        }
    }

    private static int tac(CellInfo info) {
        if (info instanceof CellInfoLte) {
            return ((CellInfoLte) info).getCellIdentity().getTac();
        }
        if (info instanceof CellInfoNr) {
            return ((CellInfoNr) info).getCellIdentity().getTac();
        }
        if (info instanceof CellInfoWcdma) {
            return ((CellInfoWcdma) info).getCellIdentity().getCid();
        }
        try {
            return info.getCellIdentity().getTac();
        } catch (Exception e) {
            return -1;
        }
    }

    private static String bandLabel(CellInfo info) {
        if (info instanceof CellInfoLte) {
            try {
                int bw = ((CellInfoLte) info).getCellIdentity().getBandwidth();
                // map common LTE EARFCN/band hints if available via the
                // registered frequency band (some devices expose it)
                return null; // we don't have a reliable band query on device
            } catch (Exception e) {
                return null;
            }
        }
        if (info instanceof CellInfoNr) {
            try {
                int bw = ((CellInfoNr) info).getCellIdentity().getBandwidth();
                return null;
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

    private static String techName(CellInfo info) {
        if (info instanceof CellInfoLte) return "LTE";
        if (info instanceof CellInfoNr) return "5G";
        if (info instanceof CellInfoWcdma) return "WCDMA";
        int nt = info.getCellType();
        return techName(nt);
    }

    private static String techName(int nt) {
        switch (nt) {
            case TelephonyManager.NETWORK_TYPE_Lte:
                return "LTE";
            case TelephonyManager.NETWORK_TYPE_Nr:
                return "5G";
            case TelephonyManager.NETWORK_TYPE_Wcdma:
                return "WCDMA";
            case TelephonyManager.NETWORK_TYPE_Edge:
                return "EDGE";
            case TelephonyManager.NETWORK_TYPE_Gsm:
                return "GSM";
            case TelephonyManager.NETWORK_TYPE_Tdma:
                return "TDMA";
            case TelephonyManager.NETWORK_TYPE_1xRTT:
                return "1xRTT";
            case TelephonyManager.NETWORK_TYPE_Ehrpan:
                return "EHRPD";
            case TelephonyManager.NETWORK_TYPE_Hsdpa:
                return "HSDPA";
            case TelephonyManager.NETWORK_TYPE_Hsupa:
                return "HSUPA";
            case TelephonyManager.NETWORK_TYPE_Hspa:
                return "HSPA";
            case TelephonyManager.NETWORK_TYPE_HspaPlus:
                return "HSPA+";
            case TelephonyManager.NETWORK_TYPE_Lte:
                return "LTE";
            case TelephonyManager.NETWORK_TYPE_LteCa:
                return "LTE+";
            default:
                return "Cell";
        }
    }

    // ------------------------------------------------------------- utilities

    /**
     * Coarse strength class for colouring/noisy threshold logic.
     * 0 = none/unknown, 1 = few bars, ... 4 = full.
     */
    public static int strengthClass(int rssi) {
        if (rssi <= SIGNAL_MIN) return 0;
        if (rssi >= -45) return 4;
        if (rssi >= -55) return 3;
        if (rssi >= -70) return 2;
        if (rssi >= -85) return 1;
        return 0;
    }

    /**
     * Human label for a raw dBm value.
     */
    public static String label(int rssi) {
        if (rssi == UNKNOWN) return "unknown";
        if (rssi >= -45) return "excellent";
        if (rssi >= -55) return "good";
        if (rssi >= -70) return "fair";
        if (rssi >= -85) return "weak";
        if (rssi >= -100) return "poor";
        return "no signal";
    }

    /**
     * Suggested movement advice string for a given signal level and current
     * heading.  The calling activity uses this when painting the "move this way"
     * cue.
     */
    public static String advice(int rssi, float headingDeg) {
        if (rssi == UNKNOWN) return "No cell reading";
        if (rssi >= -55) return "Good signal — stay or keep moving";
        if (rssi >= -70) return "Fair — walk in your current heading";
        if (Float.isNaN(headingDeg)) {
            return "Weak — move around and watch the number";
        }
        String dir = compassDir(headingDeg);
        return "Weak (" + rssi + " dBm) — try walking " + dir;
    }

    private static String compassDir(float deg) {
        String[] dirs = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        int idx = Math.round(deg / 45f) % 8;
        if (idx < 0) idx += 8;
        return dirs[idx];
    }

    private static final String[] BAND_LABELS = {
            "B1", "B2", "B3", "B4", "B5", "B6", "B7", "B8", "B9", "B10",
            "B11", "B12", "B13", "B14", "B15", "B16", "B17", "B18", "B19",
            "B20", "B21", "B22", "B23", "B24", "B25", "B26", "B27", "B28",
            "B29", "B30", "B31", "B32", "B33", "B34", "B35", "B36", "B37",
            "B38", "B39", "B40", "B41", "B42", "B43", "B44", "B45", "B46",
            "B47", "B48", "B49", "B50", "B51", "B52", "B53", "B54", "B55",
            "B56", "B57", "B58", "B59", "B60", "B61", "B62", "B63", "B64",
            "B65", "B66", "B67", "B68", "B69", "B70", "B71", "n1", "n2",
            "n3", "n4", "n5", "n7", "n8", "n9", "n10", "n11", "n12", "n13",
            "n14", "n15", "n16", "n17", "n18", "n19", "n20", "n21", "n22",
            "n23", "n24", "n25", "n26", "n27", "n28", "n29", "n30", "n31",
            "n32", "n33", "n34", "n35", "n36", "n37", "n38", "n39", "n40",
            "n41", "n42", "n43", "n44", "n45", "n46", "n47", "n48", "n49",
            "n50", "n51", "n52", "n53", "n54", "n55", "n56", "n57", "n58",
            "n59", "n60", "n61", "n62", "n63", "n64", "n65", "n66", "n67",
            "n68", "n69", "n70", "n71", "n72", "n73", "n74", "n75", "n76",
            "n77", "n78", "n79", "n80", "n81", "n82", "n83", "n84", "n85",
            "n86", "n87", "n88", "n89", "n90", "n91", "n92", "n93", "n94",
            "n95", "n96"
    };

    /**
     * Best-effort band label from the cell's frequency band index if the device
     * exposes it via {@link CellIdentityLte#getEarfcn()} or NR equivalent.
     * Many devices do not expose this, so callers should handle null.
     */
    static String bandFromEarfcn(int earfcn) {
        if (earfcn < 0) return null;
        // LTE: 0..65535 maps to bands; this is an approximation used only for
        // display — not for any decision-making.  See 3GPP TS 38.104.
        int idx = (earfcn / 100) % BAND_LABELS.length;
        if (idx >= 0 && idx < BAND_LABELS.length) {
            return BAND_LABELS[idx];
        }
        return null;
    }
}
