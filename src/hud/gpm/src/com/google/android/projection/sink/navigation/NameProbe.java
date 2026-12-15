package com.google.android.projection.sink.navigation;

import java.lang.reflect.Method;

/**
 * The name probe, for filming how the cluster and HUD draw a name while parked: line breaks, how
 * many lines and characters fit, which characters the font has. While guidance is active and
 * debug.eg.name_probe holds a value, the names GPM sends carry the probe's text instead:
 *
 *   [TARGETS=]BODY
 *
 * TARGETS, any of r (the cluster's road name), h (the HUD list's road name; GPM cuts it at
 * HUD_MAX_CHARS), d (the destination name); without it, all three. BODY:
 *   ruler:L:C  L lines (1-8) of C characters (1-80): the first is the line's number, then the
 *              column's last digit, with A, B, C... in place of 0 at 10, 20, 30...
 *   wide:L:C   the same with W between the markers (a wide letter)
 *   words:C    one line of C characters (1-120): two-digit words and spaces, no break, to see
 *              where a long name wraps or is cut
 *   glyphs:N   set N (1-3, glyphs alone is 1): two lines of arrows, symbols and letters
 *   anything else: the text itself, \n a line break and \\ a backslash
 *
 * Whatever the value, the names sent have at most two lines (NameLines): a ruler of more lines
 * comes out as its first line and the others joined on the second; the HUD's, one line
 * (NameLines.forHud). GPM's own road name too wide for the cluster's line 1 is broken onto two
 * (NameLines.forCluster), the probe's text never.
 *
 * Unset or empty, nothing changes; any other value (a bad count) is off. The switch is read with
 * the cluster probe's, every 500 ms while guidance is active and the car isn't moving; a change
 * re-sends the road and destination names at once and is written back to SEEN_PROP (TARGETS,
 * then the body as parsed; "off" for a value it refused). Guidance ending turns it off.
 *
 * Parsing and the texts are pure Java (the host test); poll() reads the switch through LaneLogger.
 */
public final class NameProbe {
    public static final String PROP = "debug.eg.name_probe";
    public static final String SEEN_PROP = "debug.eg.name_probe_seen";
    /** GPM's HUD list frame holds at most 78 bytes of UTF-16, 39 characters (sendHudList). */
    public static final int HUD_MAX_CHARS = 39;

    private static final String[][] GLYPHS = {
        {"→ ← ↑ ↗ ↖ ↱ ↰ ⇒", "· • – — … ° ½ ★"},
        {"⚡ ✓ ✗ ⓘ ⏱ ⛽ 🔌 🅿", "Ä Ö Ü é ñ ç ß ø"},
        {"한국어 漢字 日本語", "Ж ы Ω π € £ ¥"},
    };

    private static volatile String sValue = "";
    private static volatile String sText = null;
    private static volatile boolean sRoad, sHud, sDest;
    // GPM's turn manager and the names it last gave, for sending them again when the probe changes
    private static volatile Object sManager = null;
    private static volatile String sRoadIn = null;
    private static volatile String sDestIn = null;

    private NameProbe() {}

    /** {targets, text} for a value, or null (off). targets: some of "rhd", in that order. */
    public static String[] parse(String v) {
        try {
            if (v == null) return null;
            v = v.trim();
            if (v.length() == 0) return null;
            String targets = "rhd";
            int eq = v.indexOf('=');
            if (eq > 0 && eq <= 3 && v.substring(0, eq).matches("[rhd]+")) {
                String t = v.substring(0, eq);
                targets = (t.indexOf('r') >= 0 ? "r" : "") + (t.indexOf('h') >= 0 ? "h" : "") + (t.indexOf('d') >= 0 ? "d" : "");
                v = v.substring(eq + 1);
            }
            String text = body(v);
            if (text == null || text.length() == 0) return null;
            return new String[]{targets, text};
        } catch (Throwable t) {
            return null;
        }
    }

    private static String body(String v) {
        String[] f = v.split(":", -1);
        if (("ruler".equals(f[0]) || "wide".equals(f[0])) && f.length == 3) {
            int lines = num(f[1], 1, 8), cols = num(f[2], 1, 80);
            if (lines < 0 || cols < 0) return null;
            return ruler(lines, cols, "wide".equals(f[0]));
        }
        if ("words".equals(f[0]) && f.length == 2) {
            int cols = num(f[1], 1, 120);
            return cols < 0 ? null : words(cols);
        }
        if ("glyphs".equals(f[0]) && f.length <= 2) {
            int set = f.length == 2 ? num(f[1], 1, GLYPHS.length) : 1;
            return set < 0 ? null : GLYPHS[set - 1][0] + "\n" + GLYPHS[set - 1][1];
        }
        if (f.length > 1 && f[0].matches("ruler|wide|words|glyphs")) return null;
        return unescape(v);
    }

    private static int num(String s, int min, int max) {
        try {
            int n = Integer.parseInt(s.trim());
            return n >= min && n <= max ? n : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** Lines of cols characters: the line's number, then each column's last digit, A, B, C... at 10, 20, 30... */
    static String ruler(int lines, int cols, boolean wide) {
        StringBuilder b = new StringBuilder();
        for (int l = 1; l <= lines; l++) {
            if (l > 1) b.append('\n');
            b.append((char) ('0' + l));
            for (int c = 2; c <= cols; c++) {
                if (c % 10 == 0) b.append((char) ('A' + c / 10 - 1));
                else b.append(wide ? 'W' : (char) ('0' + c % 10));
            }
        }
        return b.toString();
    }

    /** One line of cols characters: "01 02 03 ...", cut at cols. */
    static String words(int cols) {
        StringBuilder b = new StringBuilder();
        for (int w = 1; b.length() < cols; w++) {
            if (b.length() > 0) b.append(' ');
            b.append(w % 100 < 10 ? "0" : "").append(w % 100);
        }
        return b.substring(0, cols);
    }

    /** \n a line break, \\ a backslash; any other backslash stays. */
    static String unescape(String v) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '\\' && i + 1 < v.length() && (v.charAt(i + 1) == 'n' || v.charAt(i + 1) == '\\')) {
                b.append(v.charAt(++i) == 'n' ? '\n' : '\\');
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }

    /** What SEEN_PROP shows for a parsed value: TARGETS:BODY, a literal text as text:<characters>. */
    static String seen(String value, String[] p) {
        if (p == null) return value == null || value.trim().length() == 0 ? "" : "off";
        String v = value.trim();
        int eq = v.indexOf('=');
        if (eq > 0 && eq <= 3 && v.substring(0, eq).matches("[rhd]+")) v = v.substring(eq + 1);
        String kind = v.split(":", -1)[0];
        String body = kind.matches("ruler|wide|words|glyphs") ? v : "text:" + p[1].codePointCount(0, p[1].length());
        return p[0] + ":" + body;
    }

    /**
     * GPM's road name for the cluster (updateTPCrossroadName): the probe's text when it is on for r.
     * Either way at most two lines (NameLines), the probe's too. GPM's own of one line too wide for
     * the cluster's line 1 goes out as two (NameLines.forCluster, breaking at the step's road name's
     * end among others); the probe's text goes as it is, to show what the cluster does with it.
     */
    public static String road(Object manager, String name) {
        if (manager != null) sManager = manager;
        sRoadIn = name;
        String t = sText;
        if (t != null && sRoad) return NameLines.atMostTwo(t);
        return NameLines.forCluster(NameLines.atMostTwo(name), TurnFormat.stepRoadIn(name));
    }

    /**
     * GPM's road name for the HUD list (sendHudList): the probe's text when it is on for h; one
     * line, as the HUD draws it (NameLines.forHud).
     */
    public static String hud(String name) {
        String t = sText;
        return NameLines.forHud(t != null && sHud ? t : name);
    }

    /**
     * GPM's destination name (updateTPFlexibleDestinationName, sendDestName): the probe's text when
     * it is on for d; at most two lines.
     */
    public static String dest(Object manager, String name) {
        if (manager != null) sManager = manager;
        sDestIn = name;
        String t = sText;
        return NameLines.atMostTwo(t != null && sDest ? t : name);
    }

    /** Reads the switch (with the cluster probe's, on the cluster handler); true when it changed. */
    static boolean poll() {
        try {
            String v = TurnFormat.probesHeld() ? "" : LaneLogger.prop(PROP);
            if (v == null) v = "";
            if (v.equals(sValue)) return false;
            sValue = v;
            boolean destBefore = sDest;
            String[] p = parse(v);
            sRoad = p != null && p[0].indexOf('r') >= 0;
            sHud = p != null && p[0].indexOf('h') >= 0;
            sDest = p != null && p[0].indexOf('d') >= 0;
            sText = p != null ? p[1] : null;
            String seen = seen(v, p);
            LaneLogger.logNameProbe(v, seen);
            LaneLogger.setProp(SEEN_PROP, seen);
            resend(destBefore);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Guidance ended: off until the switch is read again; GPM clears its names itself. */
    static void stop() {
        sValue = "";
        sText = null;
        sRoad = sHud = sDest = false;
    }

    /**
     * The road name sent again through GPM, and the destination name when the probe takes or took
     * it, so the hooks above apply the probe or drop it (GPM's own name, or empty if it sent none).
     */
    private static void resend(boolean destBefore) {
        Object m = sManager;
        if (m == null) return;
        call(m, "updateTPCrossroadName", sRoadIn != null ? sRoadIn : "");
        if (sDest || destBefore) call(m, "updateTPFlexibleDestinationName", sDestIn != null ? sDestIn : "");
    }

    private static void call(Object m, String method, String arg) {
        try {
            Method f = m.getClass().getDeclaredMethod(method, String.class);
            f.setAccessible(true);
            f.invoke(m, arg);
        } catch (Throwable t) {
            // GPM without the method: the probe shows with GPM's next send
        }
    }

    static void resetForTest() {
        stop();
        sManager = null;
        sRoadIn = null;
        sDestIn = null;
    }
}
