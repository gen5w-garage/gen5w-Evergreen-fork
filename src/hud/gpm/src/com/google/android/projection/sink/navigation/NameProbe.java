package com.google.android.projection.sink.navigation;

/**
 * The names GPM sends have at most two lines (NameLines); the HUD's, one line
 * (NameLines.forHud). GPM's own road name too wide for the cluster's line 1 is broken onto two
 * (NameLines.forCluster).
 */
public final class NameProbe {
    private NameProbe() {}

    /**
     * GPM's road name for the cluster (updateTPCrossroadName): at most two lines (NameLines). One
     * line too wide for the cluster's line 1 goes out as two (NameLines.forCluster, breaking at the
     * step's road name's end among others).
     */
    public static String road(Object manager, String name) {
        return NameLines.forCluster(NameLines.atMostTwo(name), TurnFormat.stepRoadIn(name));
    }

    /**
     * GPM's road name for the HUD list (sendHudList): one line, as the HUD draws it
     * (NameLines.forHud).
     */
    public static String hud(String name) {
        return NameLines.forHud(name);
    }

    /**
     * GPM's destination name (updateTPFlexibleDestinationName, sendDestName): at most two lines.
     */
    public static String dest(Object manager, String name) {
        return NameLines.atMostTwo(name);
    }
}
