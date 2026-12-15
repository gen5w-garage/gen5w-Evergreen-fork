package com.google.android.projection.protocol;

/**
 * Clean-room Sensor 26 (EV battery % calibration curve) frame builder.
 *
 * Maps live BMS usable energy percentage (available Wh / learned capacity Wh)
 * to dashboard display SoC so Google Maps' arrival % matches the cluster
 * (~2% dash display remains when BMS usable energy reaches 0 Wh).
 *
 * Wire layout inside AA SensorBatch (0x8003):
 *   field 26 (0xd2 0x01, len) ->
 *     field 1 (0x0a, len) ->
 *       repeated field 4 (0x22, len=10):
 *         field 3 (0x1d, fixed32 LE float raw_pct)
 *         field 4 (0x25, fixed32 LE float shown_pct)
 */
final class EvBatteryCurve {
    static final float ZERO_SHOWN_PCT = 2.0f;
    private static final float LOW_ANCHOR_RAW = 0.1f;
    private static final float HIGH_ANCHOR_RAW = 99.9f;
    private static final float HIGH_ANCHOR_SHOWN = 100.0f;
    private static final float MAX_LIVE_RAW = 105.0f;

    private EvBatteryCurve() {}

    /**
     * Build a complete AA 0x8003 SensorBatch frame for Sensor 26 from
     * DISPLAY_SOC (0.5% steps), BMS available energy (Wh), and capacity (Wh).
     * Returns null (send nothing) before first valid reads or if invalid.
     */
    static byte[] buildMessage(int halfPct, int availWh, int capacityWh) {
        if (halfPct < 0 || halfPct > 200 || availWh <= 0 || capacityWh <= 0) {
            return null;
        }
        float rawPct = (availWh * 100.0f) / capacityWh;
        float shownPct = halfPct * 0.5f;
        return buildMessage(rawPct, shownPct);
    }

    /**
     * Build a Sensor 26 AA frame from raw energy % and shown dash %.
     * Returns null if inputs are non-finite or no strictly valid curve exists.
     */
    static byte[] buildMessage(float rawPct, float shownPct) {
        float[][] pts = buildCurvePoints(rawPct, shownPct);
        if (pts == null) {
            return null;
        }
        return encodeCurveMessage(pts[0], pts[1]);
    }

    /** Construct monotone (raw, shown) points inside (0, 100), or null. */
    static float[][] buildCurvePoints(float rawPct, float shownPct) {
        if (!isFinite(rawPct) || !isFinite(shownPct)) {
            return null;
        }
        if (shownPct < 0.0f || shownPct > 100.0f) {
            return null;
        }
        if (rawPct <= 0.0f || rawPct > MAX_LIVE_RAW) {
            return null;
        }

        boolean hasLowAnchor = rawPct > LOW_ANCHOR_RAW;
        boolean hasMidPoint = rawPct < HIGH_ANCHOR_RAW;
        int n = (hasLowAnchor ? 1 : 0) + (hasMidPoint ? 1 : 0) + 1;
        float[] raw = new float[n];
        float[] shown = new float[n];
        int i = 0;
        if (hasLowAnchor) {
            raw[i] = LOW_ANCHOR_RAW;
            shown[i] = Math.min(ZERO_SHOWN_PCT, shownPct);
            i++;
        }
        if (hasMidPoint) {
            raw[i] = rawPct;
            shown[i] = shownPct;
            i++;
        }
        raw[i] = HIGH_ANCHOR_RAW;
        shown[i] = HIGH_ANCHOR_SHOWN;

        if (!isValidCurve(raw, shown)) {
            return null;
        }
        return new float[][] { raw, shown };
    }

    /** Strict validation required by Maps: finite, 0 < raw < 100, 0 <= shown <= 100, monotone. */
    static boolean isValidCurve(float[] raw, float[] shown) {
        if (raw == null || shown == null || raw.length < 2 || raw.length != shown.length) {
            return false;
        }
        for (int i = 0; i < raw.length; i++) {
            float r = raw[i];
            float s = shown[i];
            if (!isFinite(r) || !isFinite(s)) {
                return false;
            }
            if (!(r > 0.0f && r < 100.0f)) {
                return false;
            }
            if (!(s >= 0.0f && s <= 100.0f)) {
                return false;
            }
            if (i > 0) {
                if (!(r > raw[i - 1])) {
                    return false;
                }
                if (!(s >= shown[i - 1])) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Encode validated points into a 0x8003 SensorBatch protobuf frame, or null. */
    static byte[] encodeCurveMessage(float[] raw, float[] shown) {
        if (!isValidCurve(raw, shown)) {
            return null;
        }
        int n = raw.length;
        int innerListLen = n * 12; // each cdqt item: 0x22 0x0a + 10 bytes
        int curveMsgLen = 1 + varintSize(innerListLen) + innerListLen; // 0x0a + len + items
        int msgLen = 2 + 2 + varintSize(curveMsgLen) + curveMsgLen; // 80 03 + d2 01 + len + body

        byte[] out = new byte[msgLen];
        int p = 0;
        out[p++] = (byte) 0x80;
        out[p++] = 0x03;
        out[p++] = (byte) 0xd2;
        out[p++] = 0x01;
        p = writeVarint(out, p, curveMsgLen);
        out[p++] = 0x0a;
        p = writeVarint(out, p, innerListLen);
        for (int i = 0; i < n; i++) {
            out[p++] = 0x22;
            out[p++] = 0x0a;
            out[p++] = 0x1d;
            p = writeFloatLe(out, p, raw[i]);
            out[p++] = 0x25;
            p = writeFloatLe(out, p, shown[i]);
        }
        return out;
    }

    private static boolean isFinite(float v) {
        return !Float.isNaN(v) && !Float.isInfinite(v);
    }

    private static int varintSize(int v) {
        int n = 1;
        while ((v & ~0x7f) != 0) {
            n++;
            v >>>= 7;
        }
        return n;
    }

    private static int writeVarint(byte[] b, int off, int v) {
        while ((v & ~0x7f) != 0) {
            b[off++] = (byte) ((v & 0x7f) | 0x80);
            v >>>= 7;
        }
        b[off++] = (byte) v;
        return off;
    }

    private static int writeFloatLe(byte[] b, int off, float v) {
        int bits = Float.floatToRawIntBits(v);
        b[off++] = (byte) bits;
        b[off++] = (byte) (bits >> 8);
        b[off++] = (byte) (bits >> 16);
        b[off++] = (byte) (bits >> 24);
        return off;
    }
}
