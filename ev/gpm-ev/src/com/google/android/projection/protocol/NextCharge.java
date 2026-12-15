package com.google.android.projection.protocol;

import java.util.List;

/**
 * The route's next destination when it is a charging stop, as one short text
 * for other apps on the head unit to show: the distance and time left to it
 * and what Maps plans there. Numbers only: no name or address is kept.
 *
 *   m=<metres left>;s=<seconds left>;kw=<charger power>;c=<planned charging
 *   seconds, -1 none>;p=<battery percent on leaving, -1 unknown>;n=<charging
 *   stops listed>;x=<1 when the list arrived cut short, so n is a lower
 *   bound>;u=<uptime seconds when written>
 *
 * Empty while there is no route, the next destination is no charging stop,
 * or its distance has not arrived. The text changes only when what a reader
 * would show changes (100 m, a minute, a percent) or after REFRESH_S, so a
 * reader can tell a writer that has gone away by the age of u.
 *
 * Pure Java (no Android), so it runs in the host test.
 */
public final class NextCharge {
    /** The property the text is published in. Not persistent: a restart clears it. */
    public static final String PROP = "debug.eg.chg_next";
    /** An unchanged text is written again after this long, with a new u. */
    public static final int REFRESH_S = 30;

    private boolean active;
    private boolean station;
    private int kw = -1, chargeS = -1, departWh = -1, stops, cut;
    private int meters = -1, seconds = -1;
    private String shown = "";
    private String last = "";
    private long lastUptimeS = Long.MIN_VALUE;

    /** Route guidance started or ended (status 1 and 3 are active). */
    public void onNavStatus(int status) {
        active = status == 1 || status == 3;
        if (!active) {
            clear();
        }
    }

    /** The session ended: nothing is left to show. */
    public void onStop() {
        active = false;
        clear();
    }

    private void clear() {
        station = false;
        kw = chargeS = departWh = -1;
        stops = cut = 0;
        meters = seconds = -1;
    }

    /** A destination list; an empty one keeps the last (an update without destinations). */
    public void onDestinations(List<NavProto.Destination> d, boolean listCut) {
        if (d == null || d.isEmpty()) {
            return;
        }
        NavProto.Destination first = d.get(0);
        boolean was = station;
        int wasKw = kw;
        station = first.hasStation;
        kw = first.maxPowerKw;
        chargeS = first.chargeSeconds;
        departWh = first.departureWh;
        int n = 0;
        for (NavProto.Destination x : d) {
            if (x.hasStation) {
                n++;
            }
        }
        stops = n;
        cut = listCut ? 1 : 0;
        if (station != was || kw != wasKw) {
            // another destination: its distance comes with the next distance message
            meters = seconds = -1;
        }
    }

    /** The distance message: its first entry is the next destination's. */
    public void onRemaining(List<NavProto.Remaining> r) {
        if (r == null || r.isEmpty()) {
            return;
        }
        meters = r.get(0).meters;
        seconds = r.get(0).seconds;
    }

    /**
     * The text to publish now, or null when the published one stands.
     * capacityWh is the battery capacity the car's model gave Maps (0 or less:
     * unknown, so no percent).
     */
    public String publish(long uptimeS, int capacityWh) {
        String key = "";
        if (active && station && meters >= 0 && seconds >= 0) {
            int pct = departWh > 0 && capacityWh > 0
                    ? (int) Math.min(100, (departWh * 100L + capacityWh / 2) / capacityWh) : -1;
            int m = meters >= 1000 ? meters / 100 * 100 : meters / 10 * 10;
            int s = (seconds + 30) / 60 * 60;
            int c = chargeS < 0 ? -1 : (chargeS + 30) / 60 * 60;
            key = "m=" + m + ";s=" + s + ";kw=" + kw + ";c=" + c + ";p=" + pct
                    + ";n=" + stops + ";x=" + cut;
        }
        boolean due = key.length() > 0 && uptimeS - lastUptimeS >= REFRESH_S;
        if (key.equals(shown) && !due) {
            return null;
        }
        shown = key;
        lastUptimeS = uptimeS;
        last = key.length() == 0 ? "" : key + ";u=" + uptimeS;
        return last;
    }

    /** The text last given out by publish(). */
    public String last() {
        return last;
    }
}
