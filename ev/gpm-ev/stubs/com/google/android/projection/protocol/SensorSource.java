package com.google.android.projection.protocol;

/** Stub for javac only — never dexed. The real class is in the GPM smali tree. */
public class SensorSource {
    public int sendRawMessage(byte[] msg) {
        return 0;
    }

    public int reportFuelData(boolean hasPercent, int percent,
            boolean hasRange, int rangeKm,
            boolean hasLowWarning, boolean lowWarning) {
        return 0;
    }
}
