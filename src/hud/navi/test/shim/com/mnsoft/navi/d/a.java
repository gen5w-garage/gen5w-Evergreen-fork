package com.mnsoft.navi.d;

/**
 * The cluster sender: each frame goes to LaneLogger first (the patch's hook); under phone guidance
 * the base mutes types 0 (the compass among them), 2, 3, 100-102 and the lane frame (0x17ef), as
 * its own sendClusterData does; the rest go out. Compass frames (type 0) that go out are counted.
 */
public class a {
    public static int sCompassSent = 0;
    public static int[] sLastInts = null;

    public static void sendClusterData(int type, int[] ints, double[] doubles, String[] strings, byte[] bytes) {
        LaneLogger.noteClusterData(type, ints);
        if (com.mnsoft.navi.util.NaviConfig.projectionRoute()
                && (type == 0x17ef || type == 0 || type == 2 || type == 3 || (type >= 100 && type <= 102))) return;
        if (type == 0) {
            sCompassSent++;
            sLastInts = ints;
        }
    }
}
