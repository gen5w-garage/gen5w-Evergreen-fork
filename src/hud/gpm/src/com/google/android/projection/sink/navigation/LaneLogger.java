package com.google.android.projection.sink.navigation;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import com.hkmc.cluster.NavigationCluster;

public class LaneLogger {
    private static final String TAG = "Leafia";
    // Each switch is the property persist.eg.<name>, on when 1.
    private static volatile Method sPropGet = null;
    private static volatile boolean sPropLogged = false;
    private static final String PKG = "com.google.android.projection.sink";
    private static final char[] HEX_CHARS = "0123456789abcdef".toCharArray();

    // --- Lane direction model & state ---
    public static class LaneDir {
        public final int shape;
        public final boolean highlighted;
        public LaneDir(int shape, boolean highlighted) {
            this.shape = shape;
            this.highlighted = highlighted;
        }
    }

    private static volatile BroadcastReceiver sCarLanesReceiver = null;
    private static volatile Context sAppContext = null;
    private static volatile Long sMockNow = null;

    private static long now() {
        Long m = sMockNow;
        return m != null ? m.longValue() : SystemClock.uptimeMillis();
    }

    public static void setMockNowForTest(Long nowMs) {
        sMockNow = nowMs;
    }

    /** A system property, or "" when it is unset or can't be read. The process's first read is logged once. */
    static String prop(String key) {
        String value = "";
        String failed = null;
        try {
            Method get = sPropGet;
            if (get == null) {
                get = Class.forName("android.os.SystemProperties").getMethod("get", String.class, String.class);
                sPropGet = get;
            }
            Object v = get.invoke(null, key, "");
            if (v != null) value = v.toString().trim();
        } catch (Throwable t) {
            failed = t.getClass().getSimpleName();
        }
        if (!sPropLogged) {
            sPropLogged = true;
            try {
                Log.i(TAG, failed == null ? "first property read: " + key + "=" + value
                        : "first property read failed: " + key + " (" + failed + ")");
            } catch (Throwable ignored) {}
        }
        return value;
    }

    /** Switch persist.eg.<name>: on when 1. */
    static boolean switchOn(String name) {
        return "1".equals(prop("persist.eg." + name));
    }

    /** <GPM's files folder>/evergreen (read-only path resolution without creating directories). */
    static File appEvergreenDir() {
        File files = null;
        try {
            Context c = sAppContext;
            if (c == null) c = currentApplication();
            if (c != null) files = c.getFilesDir();
        } catch (Throwable t) {}
        if (files == null) files = new File("/data/data/" + PKG + "/files");
        return new File(files, "evergreen");
    }

    private static Context currentApplication() {
        try {
            return (Context) Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }

    // Testing hooks
    public static void resetSwitchCachesForTest() {
        sLastNightHoldCheckTime = Long.MIN_VALUE / 4;
    }

    public static String bytesToHex(byte[] bytes, int start, int length) {
        if (bytes == null || start >= bytes.length) return "";
        int end = Math.min(start + length, bytes.length);
        char[] hex = new char[(end - start) * 2];
        for (int i = start; i < end; i++) {
            int v = bytes[i] & 0xFF;
            hex[(i - start) * 2] = HEX_CHARS[v >>> 4];
            hex[(i - start) * 2 + 1] = HEX_CHARS[v & 0x0F];
        }
        return new String(hex);
    }

    public static byte[] hexToBytes(String s) {
        if (s == null) return null;
        int len = s.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            int h = Character.digit(s.charAt(i), 16);
            int l = Character.digit(s.charAt(i + 1), 16);
            if (h < 0 || l < 0) return null;
            data[i / 2] = (byte) ((h << 4) + l);
        }
        return data;
    }

    private static int readVarint(byte[] buf, int offset) {
        int val = 0;
        int shift = 0;
        int i = offset;
        while (i < buf.length) {
            byte b = buf[i++];
            val |= (b & 0x7F) << shift;
            shift += 7;
            if ((b & 0x80) == 0) break;
        }
        return val;
    }

    private static int skipVarint(byte[] buf, int offset) {
        int i = offset;
        while (i < buf.length) {
            byte b = buf[i++];
            if ((b & 0x80) == 0) break;
        }
        return i;
    }

    /**
     * The keys of the dump's destinations (field 2, each with its address in field 1), in order: a
     * hash of the address's bytes (never 0), 0 when an entry has none. Only whole entries count (a dump
     * can be cut short); the addresses are not kept.
     */
    static int[] destinationKeys(byte[] data) {
        List<Integer> keys = new ArrayList<Integer>();
        int idx = 0;
        while (idx < data.length) {
            int tag = readVarint(data, idx);
            idx = skipVarint(data, idx);
            int fn = tag >>> 3, wt = tag & 7;
            if (wt == 0) {
                idx = skipVarint(data, idx);
            } else if (wt == 2) {
                int len = readVarint(data, idx);
                idx = skipVarint(data, idx);
                if (len < 0 || len > data.length - idx) break;
                if (fn == 2) {
                    int key = 0, d = idx, end = idx + len;
                    while (d < end) {
                        int dtag = readVarint(data, d);
                        d = skipVarint(data, d);
                        int dwt = dtag & 7;
                        if (dwt == 0) {
                            d = skipVarint(data, d);
                        } else if (dwt == 2) {
                            int dlen = readVarint(data, d);
                            d = skipVarint(data, d);
                            if (dlen < 0 || dlen > end - d) break;
                            if ((dtag >>> 3) == 1) {
                                key = 1;
                                for (int i = d; i < d + dlen; i++) key = 31 * key + data[i];
                                if (key == 0) key = 1;
                            }
                            d += dlen;
                        } else if (dwt == 1) {
                            d += 8;
                        } else if (dwt == 5) {
                            d += 4;
                        } else {
                            break;
                        }
                    }
                    keys.add(key);
                }
                idx += len;
            } else if (wt == 1) {
                idx += 8;
            } else if (wt == 5) {
                idx += 4;
            } else {
                break;
            }
        }
        int[] out = new int[keys.size()];
        for (int i = 0; i < out.length; i++) out[i] = keys.get(i);
        return out;
    }

    // --- S Blob parsing (Event 33) ---
    public static void onNavDump(String navdump) {
        try {
            if (navdump == null || !navdump.startsWith("S ")) {
                return;
            }
            int firstSpace = navdump.indexOf(' ');
            int secondSpace = navdump.indexOf(' ', firstSpace + 1);
            if (secondSpace < 0) return;
            String hexStr = navdump.substring(secondSpace + 1).trim();
            byte[] data = hexToBytes(hexStr);
            if (data == null || data.length == 0) return;
            try {
                // a long message arrives cut: fewer bytes than its length says
                int declared = Integer.parseInt(navdump.substring(firstSpace + 1, secondSpace));
                TurnFormat.onDestinationKeys(destinationKeys(data), data.length < declared);
            } catch (Throwable t) {
                // the stop flag keeps its "1"
            }

            // Find field 1 (Step)
            int idx = 0;
            int stepStart = -1;
            int stepLen = -1;
            while (idx < data.length) {
                int tag = readVarint(data, idx);
                idx = skipVarint(data, idx);
                int fn = tag >>> 3;
                int wt = tag & 7;
                if (wt == 0) {
                    idx = skipVarint(data, idx);
                } else if (wt == 2) {
                    int len = readVarint(data, idx);
                    idx = skipVarint(data, idx);
                    if (fn == 1) {
                        stepStart = idx;
                        stepLen = len;
                        break;
                    }
                    idx += len;
                } else if (wt == 1) {
                    idx += 8;
                } else if (wt == 5) {
                    idx += 4;
                } else {
                    break;
                }
            }

            if (stepStart < 0 || stepLen <= 0) return;

            // Inside Step, scan for field 3 (Lane, repeated)
            idx = stepStart;
            int stepEnd = Math.min(stepStart + stepLen, data.length);
            List<List<LaneDir>> stepLanes = new ArrayList<List<LaneDir>>();
            int mType = -1, mExit = -1, mAngle = -1;
            String stepRoad = null, stepCue = null;

            while (idx < stepEnd) {
                int tag = readVarint(data, idx);
                idx = skipVarint(data, idx);
                int fn = tag >>> 3;
                int wt = tag & 7;
                if (wt == 0) {
                    idx = skipVarint(data, idx);
                } else if (wt == 2) {
                    int len = readVarint(data, idx);
                    idx = skipVarint(data, idx);
                    if (fn == 3) {
                        int lidx = idx;
                        int lend = Math.min(idx + len, stepEnd);
                        List<LaneDir> dirs = new ArrayList<LaneDir>();
                        while (lidx < lend) {
                            int ltag = readVarint(data, lidx);
                            lidx = skipVarint(data, lidx);
                            int lfn = ltag >>> 3;
                            int lwt = ltag & 7;
                            if (lwt == 0) {
                                lidx = skipVarint(data, lidx);
                            } else if (lwt == 2) {
                                int dlen = readVarint(data, lidx);
                                lidx = skipVarint(data, lidx);
                                if (lfn == 1) {
                                    int didx = lidx;
                                    int dend = Math.min(lidx + dlen, lend);
                                    int shape = 0;
                                    boolean hl = false;
                                    while (didx < dend) {
                                        int dtag = readVarint(data, didx);
                                        didx = skipVarint(data, didx);
                                        int dfn = dtag >>> 3;
                                        int dwt = dtag & 7;
                                        if (dwt == 0) {
                                            int v = readVarint(data, didx);
                                            didx = skipVarint(data, didx);
                                            if (dfn == 1) shape = v;
                                            else if (dfn == 2) hl = (v != 0);
                                        } else if (dwt == 2) {
                                            int skipL = readVarint(data, didx);
                                            didx = skipVarint(data, didx) + skipL;
                                        } else if (dwt == 1) {
                                            didx += 8;
                                        } else if (dwt == 5) {
                                            didx += 4;
                                        } else {
                                            break;
                                        }
                                    }
                                    dirs.add(new LaneDir(shape, hl));
                                }
                                lidx += dlen;
                            } else if (lwt == 1) {
                                lidx += 8;
                            } else if (lwt == 5) {
                                lidx += 4;
                            } else {
                                break;
                            }
                        }
                        stepLanes.add(dirs);
                    } else if (fn == 1) {
                        // The maneuver: 1 type (the Car App Library's Maneuver.TYPE_*), 2 roundabout exit
                        // number, 3 roundabout angle
                        int midx = idx, mend = Math.min(idx + len, stepEnd);
                        while (midx < mend) {
                            int mtag = readVarint(data, midx);
                            midx = skipVarint(data, midx);
                            int mfn = mtag >>> 3, mwt = mtag & 7;
                            if (mwt == 0) {
                                int v = readVarint(data, midx);
                                midx = skipVarint(data, midx);
                                if (mfn == 1) mType = v;
                                else if (mfn == 2) mExit = v;
                                else if (mfn == 3) mAngle = v;
                            } else if (mwt == 2) {
                                int skipM = readVarint(data, midx);
                                midx = skipVarint(data, midx) + skipM;
                            } else if (mwt == 1) {
                                midx += 8;
                            } else if (mwt == 5) {
                                midx += 4;
                            } else {
                                break;
                            }
                        }
                    } else if (fn == 2 && stepRoad == null) {
                        // The road: 1 its name
                        stepRoad = firstString(data, idx, Math.min(idx + len, stepEnd));
                    } else if (fn == 4 && stepCue == null) {
                        // The cue: 1 its lines (the instruction is the first)
                        stepCue = firstString(data, idx, Math.min(idx + len, stepEnd));
                    }
                    idx += len;
                } else if (wt == 1) {
                    idx += 8;
                } else if (wt == 5) {
                    idx += 4;
                } else {
                    break;
                }
            }

            TurnFormat.onStepText(stepRoad, stepCue);
            Set<String> lit = getGoogleHighlightedDirections(stepLanes);
            boolean slightOnly = lit != null && !lit.contains("S") && (lit.contains("sl") || lit.contains("sr"));
            TurnFormat.onRawManeuver(mType, mExit, mAngle, slightOnly);
        } catch (Throwable t) {
            // Never throw
        }
    }

    /** A message's first field 1 as UTF-8 text, between start and end of data; null without one. */
    static String firstString(byte[] data, int start, int end) {
        int i = start;
        while (i < end) {
            int tag = readVarint(data, i);
            i = skipVarint(data, i);
            int fn = tag >>> 3, wt = tag & 7;
            if (wt == 0) {
                i = skipVarint(data, i);
            } else if (wt == 2) {
                int len = readVarint(data, i);
                i = skipVarint(data, i);
                if (len < 0 || i + len > end) return null;
                if (fn == 1) {
                    try {
                        return new String(data, i, len, "UTF-8");
                    } catch (java.io.UnsupportedEncodingException e) {
                        return null;
                    }
                }
                i += len;
            } else if (wt == 1) {
                i += 8;
            } else if (wt == 5) {
                i += 4;
            } else {
                return null;
            }
        }
        return null;
    }

    /** The direction of one of the phone's lane shapes (S, sl, sr, L, R, U), or null for one not known. */
    static String phoneShapeDir(int shape) {
        switch (shape) {
            case 1: return "S";
            case 2: return "sl";
            case 3: return "sr";
            case 4:
            case 6: return "L";
            case 5:
            case 7: return "R";
            case 8:
            case 9: return "U";
            default: return null;
        }
    }

    private static Set<String> getGoogleHighlightedDirections(List<List<LaneDir>> stepLanes) {
        if (stepLanes == null || stepLanes.isEmpty()) return null;
        Set<String> set = new HashSet<String>();
        for (List<LaneDir> lane : stepLanes) {
            for (LaneDir d : lane) {
                if (d.highlighted) {
                    String dir = phoneShapeDir(d.shape);
                    if (dir != null) set.add(dir);
                }
            }
        }
        return set;
    }

    /** GPM's night mode as the car last set it (setNightMode): 1 night, 0 day, -1 not set yet. */
    private static volatile int sNight = -1;

    /** For tests: the night mode the car last set (1 night, 0 day, -1 not set). */
    public static void setNightForTest(int night) { sNight = night; }

    private static final Object HUD_LOCK = new Object();

    /** The end of guidance (releaseGuidance, on GPM's callback thread). */
    public static void resetLaneDedupe() {
        try {
            sLastHudUnit = -1;
            sLastHudTenths = -1;
            sLastHudInt = -1;
        } catch (Throwable t) {}
    }

    private static volatile int sLastHudUnit = -1;
    private static volatile int sLastHudTenths = -1;
    private static volatile int sLastHudInt = -1;

    /** Sends the HUD distance (updateTBTSubInfo2C) when its displayed int/tenths/unit change. */
    public static void sendHudDistIfChanged(NavigationCluster cluster, float dist, int unit) {
        try {
            if (cluster == null || dist < 0.0f || unit < 0 || unit > 4) return;
            int intPart = Math.min(0xfff, (int) dist);
            int tenths = 0;
            if (unit == 1 || unit == 2) {
                tenths = Math.round((dist - (float) intPart) * 10.0f);
                if (tenths < 0) tenths = 0;
                if (tenths > 9) tenths = 9;
            }
            if (unit != sLastHudUnit || tenths != sLastHudTenths || intPart != sLastHudInt) {
                synchronized (HUD_LOCK) {
                    if (unit == sLastHudUnit && tenths == sLastHudTenths && intPart == sLastHudInt) return;
                    sLastHudUnit = unit;
                    sLastHudTenths = tenths;
                    sLastHudInt = intPart;
                }
                logClusterTbtSubInfo2C(unit, tenths, intPart, 0, 0, 0, 0, 0, 0);
                cluster.updateTBTSubInfo2C(unit, tenths, intPart, 0, 0, 0, 0, 0, 0);
            }
        } catch (Throwable t) {}
    }

    // --- Car Lanes Receiver ---
    public static class CarLanesReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            try {
                if (intent == null) return;
                String action = intent.getAction();
                if (!"com.evergreen.CAR_LANES".equals(action)) return;
                String kind = intent.getStringExtra("kind");
                long up = intent.getLongExtra("up", 0);
                long now = SystemClock.uptimeMillis();
                if ("trap".equals(kind)) {
                    int[] trap = intent.getIntArrayExtra("trap");
                    if (trap != null) {
                        TurnFormat.onCarTrap(trap, up);
                    }
                } else if ("tunnel".equals(kind)) {
                    int[] tunnel = intent.getIntArrayExtra("tunnel");
                    if (tunnel != null && tunnel.length >= 1) {
                        onTunnelState(tunnel[0] == 1, now);
                    }
                }
            } catch (Throwable t) {
                // Never throw
            }
        }
    }

    public static synchronized void startCarLanes(Context ctx) {
        try {
            if (ctx == null) return;
            Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            sAppContext = appCtx;
            if (sCarLanesReceiver == null) {
                CarLanesReceiver receiver = new CarLanesReceiver();
                IntentFilter filter = new IntentFilter("com.evergreen.CAR_LANES");
                appCtx.registerReceiver(receiver, filter, "com.hkmc.permission.BROADCASTRECEIVER", null);
                sCarLanesReceiver = receiver;
            }
        } catch (Throwable t) {}
    }

    public static synchronized void stopCarLanes() {
        try {
            if (sCarLanesReceiver != null && sAppContext != null) {
                sAppContext.unregisterReceiver(sCarLanesReceiver);
            }
        } catch (Throwable t) {
        } finally {
            sCarLanesReceiver = null;
        }
    }

    /** GPM's own HUD distance as it sends it: sendHudDistIfChanged then sends only a different one. */
    public static void logClusterTbtSubInfo2C(int d1, int t1, int u1, int d2, int t2, int u2, int d3, int t3, int u3) {
        try {
            synchronized (HUD_LOCK) {
                sLastHudUnit = d1;
                sLastHudTenths = t1;
                sLastHudInt = u1;
            }
        } catch (Throwable t) {}
    }

    // --- Day/night for the phone, kept to the cluster's ---
    //
    // In automatic dimming GPM's night mode follows the car's light sensor, which goes dark in a
    // tunnel and under a bridge or trees, while the car's screens follow its theme. The theme is
    // chosen in the car's settings: always light, always dark, scheduled hours, or sunrise to
    // sunset. In the last two the car's theme service sets the system night mode at each change,
    // which this car's Android applies outside car mode too. With night_hold on, in automatic
    // dimming, the night GPM reports to the phone is the system night
    // mode while the theme follows hours or the sun, at once and whatever the light sensor says; a
    // change of it is a configuration change, on which GPM (in a session) sets its night mode again
    // and sends it to the phone if it changed. With a fixed theme, or a theme or night mode that
    // can't be read, the light sensor, held: a turn to night is withheld while the car is in a
    // tunnel and for a while after it, and otherwise until it has lasted. A turn to day, and a night
    // or day chosen by hand, pass at once.

    /** A turn to night outside a tunnel passes once it has lasted this long. */
    static final long NIGHT_SHADE_MS = 15000L;
    /** After a tunnel, a night that began in it is withheld this long at most. */
    static final long NIGHT_TUNNEL_EXIT_MS = 60000L;
    /** A tunnel the navigation app hasn't repeated for this long is over (it repeats every 5 s). */
    static final long NIGHT_TUNNEL_STALE_MS = 15000L;
    /** A tunnel withholds night this long at most. */
    static final long NIGHT_TUNNEL_MAX_MS = 600000L;
    /** A night that began up to this long before the tunnel was reported counts as begun in it. */
    static final long NIGHT_TUNNEL_LEAD_MS = 2000L;
    static final long NIGHT_TICK_MS = 1000L;

    private static final Object NIGHT_LOCK = new Object();
    /** The car's own night (1), day (0), or not said (-1), and since when a withheld night has lasted. */
    private static int sNightRaw = -1;
    private static long sNightRawSince = 0;
    private static boolean sNightWithheld = false;
    private static boolean sTunnelIn = false;
    private static long sTunnelEnterMs = Long.MIN_VALUE / 4, sTunnelSeenMs = Long.MIN_VALUE / 4,
            sTunnelExitMs = Long.MIN_VALUE / 4;
    /** GPM's driving sensors (the object setNightMode is called on) and its dimming mode, for the re-check. */
    private static Object sNightOwner = null;
    private static int sNightDim = 0;
    private static Method sNightSet = null, sNightSend = null;
    private static int sNightSensorType = 0;
    private static Class<?> sNightOwnerClass = null;
    private static boolean sNightOwnerOk = false;
    private static Handler sNightHandler = null;
    private static boolean sNightTickPosted = false;
    private static final Runnable NIGHT_TICK = new Runnable() {
        @Override public void run() { nightTick(); }
    };

    /** The theme service's modes that follow a schedule: scheduled hours, sunrise to sunset. */
    public static final int THEME_SCHEDULED = 2, THEME_SUNRISE_SUNSET = 3;
    /** The system night mode's day and night (UiModeManager.MODE_NIGHT_NO, MODE_NIGHT_YES). */
    public static final int SYSTEM_DAY = 1, SYSTEM_NIGHT = 2;
    private static java.lang.reflect.Constructor<?> sThemeNew = null;
    private static Method sThemeGetMode = null;
    private static boolean sThemeReceiverOn = false;
    /** For tests: {theme mode, system night mode} in place of the car's; null for the car's. */
    private static volatile int[] sThemeForTest = null;
    /** For tests: a session up or not; null for MediaResume's. */
    private static volatile Boolean sInSessionForTest = null;

    private static volatile boolean sNightHoldCache = false;
    private static volatile long sLastNightHoldCheckTime = Long.MIN_VALUE / 4;

    /** persist.eg.night_hold: on when 1. */
    public static boolean isNightHoldEnabled() {
        long n = SystemClock.uptimeMillis();
        if (n - sLastNightHoldCheckTime > 2000 || n < sLastNightHoldCheckTime) {
            sLastNightHoldCheckTime = n;
            sNightHoldCache = "1".equals(prop("persist.eg.night_hold"));
        }
        return sNightHoldCache;
    }

    /** How to set the night mode again and send it to the phone, found once per class of owner. */
    private static boolean nightOwnerOkLocked(Object owner) {
        if (owner == null) return false;
        Class<?> c = owner.getClass();
        if (c == sNightOwnerClass) return sNightOwnerOk;
        sNightOwnerClass = c;
        sNightOwnerOk = false;
        try {
            Method set = c.getMethod("setNightMode", int.class);
            set.setAccessible(true);
            Method send = null;
            for (Class<?> k = c; k != null && send == null; k = k.getSuperclass()) {
                try { send = k.getDeclaredMethod("v", int.class); } catch (NoSuchMethodException e) {}
            }
            if (send == null) return false;
            send.setAccessible(true);
            int type = Class.forName("com.google.android.projection.protocol.SensorSource")
                    .getField("SENSOR_TYPE_NIGHT_MODE").getInt(null);
            sNightSet = set;
            sNightSend = send;
            sNightSensorType = type;
            sNightOwnerOk = true;
        } catch (Throwable t) {
            sNightOwnerOk = false;
        }
        return sNightOwnerOk;
    }

    /** The car's night by its theme: 1 night, 0 day; -1 for a fixed theme, or one that can't be read. */
    static int themeNight() {
        int mode, night;
        int[] t = sThemeForTest;
        if (t != null) {
            mode = t[0];
            night = t[1];
        } else {
            try {
                Context c = sAppContext != null ? sAppContext : currentApplication();
                if (c == null) return -1;
                if (sThemeGetMode == null) {
                    Class<?> k = Class.forName("com.hkmc.theme.ThemeScheduleManger");
                    sThemeNew = k.getConstructor(Context.class);
                    sThemeGetMode = k.getMethod("getMode");
                }
                // A new manager each time: one made before the service was up never reaches it
                mode = ((Integer) sThemeGetMode.invoke(sThemeNew.newInstance(c))).intValue();
                if (mode != THEME_SCHEDULED && mode != THEME_SUNRISE_SUNSET) return -1;
                android.app.UiModeManager ui =
                        (android.app.UiModeManager) c.getSystemService(Context.UI_MODE_SERVICE);
                if (ui == null) return -1;
                night = ui.getNightMode();
            } catch (Throwable e) {
                return -1;
            }
        }
        if (mode != THEME_SCHEDULED && mode != THEME_SUNRISE_SUNSET) return -1;
        return night == SYSTEM_NIGHT ? 1 : night == SYSTEM_DAY ? 0 : -1;
    }

    /** The configuration-change receiver for nightRecheck, registered once in GPM's process. */
    private static void themeReceiver() {
        try {
            Context c = sAppContext != null ? sAppContext : currentApplication();
            if (c == null) return;
            synchronized (NIGHT_LOCK) {
                if (sThemeReceiverOn) return;
                sThemeReceiverOn = true;
            }
            c.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    nightRecheck();
                }
            }, new IntentFilter(Intent.ACTION_CONFIGURATION_CHANGED));
        } catch (Throwable t) {}
    }

    /**
     * On a configuration change (the system night mode's among them), with night_hold on, in
     * automatic dimming and while a session is up: GPM sets its night mode again, and sends it to
     * the phone if it changed. Between sessions the last session's sensors are left alone; the next
     * session's own first value comes through nightFor.
     */
    public static void nightRecheck() {
        try {
            Object owner;
            int dim, before, type;
            Method set, send;
            synchronized (NIGHT_LOCK) {
                owner = sNightOwner; dim = sNightDim; set = sNightSet; send = sNightSend; type = sNightSensorType;
                before = sNight;
            }
            if (owner == null || set == null || send == null || !(dim == 0 || dim == 3) || !isNightHoldEnabled()) return;
            Boolean t = sInSessionForTest;
            if (!(t != null ? t.booleanValue() : MediaResume.inSession())) return;
            set.invoke(owner, dim);
            if (sNight != before) send.invoke(owner, type);
        } catch (Throwable t) {}
    }

    /** For tests: the car's theme mode and system night mode (null: the car's own). */
    public static void setThemeForTest(int[] modeAndNight) { sThemeForTest = modeAndNight; }

    /** For tests: a session up or not (null: MediaResume's). */
    public static void setInSessionForTest(Boolean on) { sInSessionForTest = on; }


    /** Why a turn to night is still withheld at now, or null when it passes. */
    private static String nightHoldReasonLocked(long now) {
        if (sTunnelIn && now - sTunnelSeenMs > NIGHT_TUNNEL_STALE_MS) {
            sTunnelIn = false;
            sTunnelExitMs = sTunnelSeenMs;
        }
        boolean capped = now - sTunnelEnterMs > NIGHT_TUNNEL_MAX_MS;
        if (sTunnelIn && !capped) return "tunnel";
        if (!sTunnelIn && !capped && sNightRawSince >= sTunnelEnterMs - NIGHT_TUNNEL_LEAD_MS
                && sNightRawSince <= sTunnelExitMs && now - sTunnelExitMs < NIGHT_TUNNEL_EXIT_MS) {
            return "tunnel-exit";
        }
        if (now - sNightRawSince < NIGHT_SHADE_MS) return "shade";
        return null;
    }

    /**
     * The night mode GPM keeps and reports for the car's own (rawNight) in dimming mode dim: called
     * from setNightMode with what it computed, and the result replaces it.
     */
    public static boolean nightFor(Object owner, int dim, boolean rawNight) {
        try {
            boolean out;
            boolean receiver = false;
            synchronized (NIGHT_LOCK) {
                long now = now();
                int before = sNight;
                boolean wasWithheld = sNightWithheld;
                boolean sameOwner = owner == sNightOwner;
                sNightOwner = owner;
                sNightDim = dim;
                sNightRaw = rawNight ? 1 : 0;
                boolean auto = dim == 0 || dim == 3;
                boolean hold = isNightHoldEnabled();
                int theme = auto && hold ? themeNight() : -1;
                if (hold && nightOwnerOkLocked(owner)) receiver = !sThemeReceiverOn;
                if (theme >= 0) {
                    // The car's theme: at once, whatever the light sensor says
                    out = theme == 1;
                    sNightWithheld = false;
                // Withheld only from a day this same owner reported; a first value passes as it is
                } else if (!rawNight || !auto || !sameOwner || before != 0 || !hold
                        || !nightOwnerOkLocked(owner)) {
                    out = rawNight;
                    sNightWithheld = false;
                } else {
                    if (!wasWithheld) sNightRawSince = now;
                    String reason = nightHoldReasonLocked(now);
                    sNightWithheld = reason != null;
                    out = reason == null;
                }
                sNight = out ? 1 : 0;
                if (sNightWithheld) {
                    postNightTickLocked();
                }
            }
            if (receiver) themeReceiver();
            return out;
        } catch (Throwable t) {
            sNight = rawNight ? 1 : 0;
            return rawNight;
        }
    }

    private static void postNightTickLocked() {
        try {
            if (sNightTickPosted) return;
            if (sNightHandler == null) sNightHandler = new Handler(android.os.Looper.getMainLooper());
            sNightTickPosted = sNightHandler.postDelayed(NIGHT_TICK, NIGHT_TICK_MS);
        } catch (Throwable t) {}
    }

    /**
     * While a night is withheld, once a second: when its reason has ended, GPM sets its night mode
     * again (which comes back through nightFor) and sends it to the phone.
     */
    public static void nightTickForTest() { nightTick(); }

    static void nightTick() {
        try {
            Object owner;
            int dim;
            Method set, send;
            int type;
            synchronized (NIGHT_LOCK) {
                sNightTickPosted = false;
                if (!sNightWithheld) return;
                if (nightHoldReasonLocked(now()) != null && isNightHoldEnabled()) {
                    postNightTickLocked();
                    return;
                }
                owner = sNightOwner; dim = sNightDim; set = sNightSet; send = sNightSend; type = sNightSensorType;
            }
            if (owner == null || set == null || send == null) return;
            // As nightRecheck: nothing goes to a session that has ended
            Boolean t = sInSessionForTest;
            if (!(t != null ? t.booleanValue() : MediaResume.inSession())) return;
            set.invoke(owner, dim);
            send.invoke(owner, type);
        } catch (Throwable t) {}
    }

    /** The navigation app's tunnel state (in a tunnel or not), each change and every 5 s in one. */
    public static void onTunnelState(boolean in, long now) {
        try {
            synchronized (NIGHT_LOCK) {
                if (in) {
                    if (!sTunnelIn) sTunnelEnterMs = now;
                    sTunnelIn = true;
                    sTunnelSeenMs = now;
                } else if (sTunnelIn) {
                    sTunnelIn = false;
                    sTunnelExitMs = now;
                }
            }
        } catch (Throwable t) {}
    }

    /** For tests: everything about the held night as at start. */
    public static void resetNightForTest() {
        synchronized (NIGHT_LOCK) {
            sNight = -1; sNightRaw = -1; sNightRawSince = 0; sNightWithheld = false;
            sTunnelIn = false;
            sTunnelEnterMs = sTunnelSeenMs = sTunnelExitMs = Long.MIN_VALUE / 4;
            sNightOwner = null; sNightOwnerClass = null; sNightOwnerOk = false; sNightTickPosted = false;
            sLastNightHoldCheckTime = Long.MIN_VALUE / 4;
            sThemeForTest = null;
            sInSessionForTest = null;
        }
    }

    /** For tests: the night (1 night, 0 day, -1 not set). */
    public static int nightForTest() { return sNight; }

    /** The density GPM offers the phone, scaled by persist.eg.aa_dpi (100-320; 240, the car's own, is no override). */
    public static int overrideDensity(int width, int height, int density) {
        try {
            String line = prop("persist.eg.aa_dpi");
            if (line.length() > 0) {
                int d = Integer.parseInt(line.trim());
                if (d == 240) return density;
                if (d >= 100 && d <= 320) {
                    int newDensity = Math.round(((float) density * (float) d) / 240.0f);
                    return newDensity;
                }
            }
        } catch (Throwable t) {
        }
        return density;
    }

    /** The file's first line, or null if it is missing or empty. */
    private static String firstLine(File f) {
        java.io.BufferedReader reader = null;
        try {
            if (!f.exists()) return null;
            reader = new java.io.BufferedReader(new java.io.FileReader(f));
            return reader.readLine();
        } catch (Throwable t) {
            return null;
        } finally {
            if (reader != null) {
                try { reader.close(); } catch (Throwable t) {}
            }
        }
    }
}
