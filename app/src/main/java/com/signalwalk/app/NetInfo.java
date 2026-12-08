package com.signalwalk.app;

/**
 * Immutable snapshot of network state from one cell-read cycle.
 */
public final class NetInfo {
    public final int rssi;            // dBm, UNKNOWN if not readable
    public final String cellTech;     // "LTE", "4G", "5G", "HSPA", "EDGE", null
    public final int servingCellId;
    public final int tac;
    public final String bandLabel;    // e.g. "B3", "n78", null
    public final boolean isMobile;
    public final boolean isWifi;
    public final int gpsAlt;          // altitude in m, or 0

    public NetInfo() {
        this(UNKNOWN, null, -1, -1, null, false, false, 0);
    }

    public NetInfo(int rssi, String cellTech, int servingCellId, int tac,
            String bandLabel, boolean isMobile, boolean isWifi, int gpsAlt) {
        this.rssi = rssi;
        this.cellTech = cellTech;
        this.servingCellId = servingCellId;
        this.tac = tac;
        this.bandLabel = bandLabel;
        this.isMobile = isMobile;
        this.isWifi = isWifi;
        this.gpsAlt = gpsAlt;
    }

    public static final int UNKNOWN = -129;

    public boolean hasCell() {
        return rssi != UNKNOWN && cellTech != null;
    }
}
