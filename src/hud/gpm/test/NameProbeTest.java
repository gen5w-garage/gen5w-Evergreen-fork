package com.google.android.projection.sink.navigation;

import android.os.SystemProperties;
import java.io.File;
import java.nio.file.Files;

/**
 * The name probe: its values and texts, the names GPM sends taken over only while it is on, the
 * names sent again when it changes, and nothing while the car moves or after guidance.
 */
public class NameProbeTest {
    private static int sPassed;

    private static String cps(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) b.append(String.format("%04x ", (int) s.charAt(i)));
        return b.toString();
    }

    /** The text without spaces, the separators forCluster may drop and "…": what a line break must keep. */
    private static String content(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (" \u00b7\u2022/-\u2013\u2014\u2026".indexOf(c) < 0) b.append(c);
        }
        return b.toString();
    }

    private static void check(String msg, boolean cond) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            System.exit(1);
        }
        sPassed++;
    }

    /**
     * GPM's turn manager as the probe reaches it: the two private senders and sendDestName, through
     * the hooks. The road name and the destination share the cluster's destination slot: GPM's
     * handler sends the road there while the next step is to carry on, sendDestName the destination.
     */
    static class Manager {
        String road = null, dest = null, mDestName = null;
        int roadSends = 0, destSends = 0;

        @SuppressWarnings("unused")
        private void updateTPCrossroadName(String s) {
            road = NameProbe.road(this, s);
            roadSends++;
        }

        @SuppressWarnings("unused")
        private void updateTPFlexibleDestinationName(String s) {
            dest = NameProbe.dest(this, s);
            destSends++;
        }

        void sendDestName() {
            if (mDestName == null) return;
            dest = NameProbe.dest(this, mDestName);
            destSends++;
        }
    }

    private static String seen() {
        return SystemProperties.get(NameProbe.SEEN_PROP, "");
    }

    private static void set(String v) {
        SystemProperties.setForTest(NameProbe.PROP, v);
    }

    public static void main(String[] args) throws Exception {
        SystemProperties.clearForTest();
        LaneLogger.resetSwitchCachesForTest();
        NameProbe.resetForTest();

        // Values
        check("unset, empty and blanks are off", NameProbe.parse(null) == null && NameProbe.parse("") == null
                && NameProbe.parse("   ") == null);
        String[] p = NameProbe.parse("ruler:2:12");
        check("ruler: all three targets", p != null && "rhd".equals(p[0]));
        check("ruler: the line's number, then the columns, A at 10", "123456789A12\n223456789A12".equals(p[1]));
        check("ruler: 80 columns end at H", NameProbe.parse("ruler:1:80")[1].endsWith("789H")
                && NameProbe.parse("ruler:1:80")[1].length() == 80);
        check("ruler: 8 lines of 80", NameProbe.parse("ruler:8:80")[1].length() == 8 * 80 + 7);
        check("ruler: 0 or 9 lines, 0 or 81 columns, a word, a missing count are off",
                NameProbe.parse("ruler:0:10") == null && NameProbe.parse("ruler:9:10") == null
                && NameProbe.parse("ruler:2:0") == null && NameProbe.parse("ruler:2:81") == null
                && NameProbe.parse("ruler:two:10") == null && NameProbe.parse("ruler:2") == null);
        check("wide: W between the markers", "1WWWWWWWWA\n2WWWWWWWWA".equals(NameProbe.parse("wide:2:10")[1]));
        check("words: one line, cut at the count", "01 02 03 04".equals(NameProbe.parse("words:11")[1])
                && NameProbe.parse("words:120")[1].length() == 120 && NameProbe.parse("words:120")[1].indexOf('\n') < 0
                && NameProbe.parse("words:121") == null);
        check("glyphs: set 1 alone or by number, two lines", NameProbe.parse("glyphs")[1].equals(NameProbe.parse("glyphs:1")[1])
                && NameProbe.parse("glyphs:3")[1].split("\n").length == 2 && NameProbe.parse("glyphs:4") == null);
        check("glyphs: set 2 has a character outside the BMP", NameProbe.parse("glyphs:2")[1].codePointCount(0,
                NameProbe.parse("glyphs:2")[1].length()) < NameProbe.parse("glyphs:2")[1].length());
        check("text: \\n a break, \\\\ a backslash, other backslashes kept",
                "Route 9 EAST\nRiverside \\ x\\y".equals(NameProbe.parse("Route 9 EAST\\nRiverside \\\\ x\\y")[1]));
        check("text: a colon in it is text", "Exit 4: Elm St".equals(NameProbe.parse("Exit 4: Elm St")[1]));
        p = NameProbe.parse("hr=ruler:1:5");
        check("targets: given, in r h d order", p != null && "rh".equals(p[0]) && "12345".equals(p[1]));
        check("targets: d alone", "d".equals(NameProbe.parse("d=Home")[0]));
        check("targets: not r, h or d is text", "rhd".equals(NameProbe.parse("x=1")[0]) && "x=1".equals(NameProbe.parse("x=1")[1]));
        check("seen: targets and the preset", "rhd:ruler:2:12".equals(NameProbe.seen("ruler:2:12", NameProbe.parse("ruler:2:12")))
                && "rh:wide:1:5".equals(NameProbe.seen("hr=wide:1:5", NameProbe.parse("hr=wide:1:5"))));
        check("seen: a text as its length", "d:text:4".equals(NameProbe.seen("d=Home", NameProbe.parse("d=Home"))));
        check("seen: off, or empty when unset", "off".equals(NameProbe.seen("ruler:9:9", null)) && "".equals(NameProbe.seen("", null)));
        check("seen: fits a property (91)", NameProbe.seen("rhd=glyphs:3", NameProbe.parse("rhd=glyphs:3")).length() <= 91);

        // Off: the names as GPM gives them
        Manager m = new Manager();
        check("off: road as given", "Elm St".equals(NameProbe.road(m, "Elm St")) && "Elm St".equals(NameProbe.hud("Elm St"))
                && "Home".equals(NameProbe.dest(m, "Home")) && NameProbe.road(m, null) == null);

        String longRoad = "Riverside Library \u2013 Ashcombe Ave entrance";
        check("off: GPM's road name too wide for the cluster's line 1: two lines for the cluster, the HUD's as before",
                "Riverside Library\nAshcombe Ave entrance".equals(NameProbe.road(m, longRoad))
                && NameLines.forHud(longRoad).equals(NameProbe.hud(longRoad)) && longRoad.equals(NameProbe.hud(longRoad))
                && longRoad.equals(NameProbe.dest(m, longRoad)));
        check("off: three lines from GPM: two, and line 2 left to the cluster's cut", "Riverside Library\nAshcombe Ave \u00b7 North entrance and car park"
                .equals(NameProbe.road(m, "Riverside Library\nAshcombe Ave\nNorth entrance and car park")));

        // At most two lines, whatever comes in (NameLines): one break or none is left as it is
        String one = "Route 9 EAST\nRiverside";
        check("two lines: as given, the same string", NameLines.atMostTwo(one) == one && NameLines.atMostTwo("Elm St") == "Elm St"
                && NameLines.atMostTwo(null) == null && "".equals(NameLines.atMostTwo("")) && "Elm St\n".equals(NameLines.atMostTwo("Elm St\n")));
        check("three to five lines: the rest joins the second", "A\nB \u00b7 C".equals(NameLines.atMostTwo("A\nB\nC"))
                && "A\nB \u00b7 C \u00b7 D".equals(NameLines.atMostTwo("A\nB\nC\nD"))
                && "1\n2 \u00b7 3 \u00b7 4 \u00b7 5".equals(NameLines.atMostTwo("1\n2\n3\n4\n5")));
        String[] seps = {"\r\n", "\r", "\u000b", "\u000c", "\u0085", "\u2028", "\u2029"};
        boolean sepsOk = true;
        for (String sep : seps) {
            sepsOk &= "A\nB".equals(NameLines.atMostTwo("A" + sep + "B"))
                    && "A\nB \u00b7 C".equals(NameLines.atMostTwo("A" + sep + "B" + sep + "C"))
                    && "A\nB \u00b7 C".equals(NameLines.atMostTwo("A\nB" + sep + "C"));
        }
        check("every other separator is a break too (CR LF one)", sepsOk);
        check("blank lines and blanks around a line dropped", "A\nB".equals(NameLines.atMostTwo("A\n\nB"))
                && "A".equals(NameLines.atMostTwo("\n\nA")) && "".equals(NameLines.atMostTwo("\n\n"))
                && "A\nB".equals(NameLines.atMostTwo(" A \n \n B \n")));
        java.util.Random rnd = new java.util.Random(7);
        char[] alphabet = {'a', 'B', ' ', '\u00b7', '\n', '\r', '\u000b', '\u000c', '\u0085', '\u2028', '\u2029', '\u2192', '\uD83D', '\uDD0C'};
        boolean propOk = true;
        for (int n = 0; n < 20000 && propOk; n++) {
            StringBuilder b = new StringBuilder();
            for (int k = rnd.nextInt(14); k > 0; k--) b.append(alphabet[rnd.nextInt(alphabet.length)]);
            String in = b.toString(), out = NameLines.atMostTwo(in);
            int lf = 0;
            boolean other = false;
            for (int k = 0; k < out.length(); k++) {
                if (out.charAt(k) == '\n') lf++;
                else if (NameLines.otherBreak(out.charAt(k))) other = true;
            }
            int inLf = 0;
            boolean inOther = false;
            for (int k = 0; k < in.length(); k++) {
                if (in.charAt(k) == '\n') inLf++;
                else if (NameLines.otherBreak(in.charAt(k))) inOther = true;
            }
            propOk = lf <= 1 && !other && NameLines.atMostTwo(out).equals(out)
                    && (inLf > 1 || inOther || out == in);
            if (!propOk) System.err.println("NameLines: " + in.replace("\n", "\\n") + " -> " + out.replace("\n", "\\n"));
        }
        check("20000 random names: at most one \\n, no other separator, the same again, and untouched when two lines or fewer", propOk);
        check("the hooks: three to five lines from GPM go out as two (the HUD's as one)", "A\nB \u00b7 C".equals(NameProbe.road(m, "A\nB\nC"))
                && "A \u00b7 B \u00b7 C \u00b7 D".equals(NameProbe.hud("A\nB\nC\nD"))
                && "1\n2 \u00b7 3 \u00b7 4 \u00b7 5".equals(NameProbe.dest(m, "1\n2\n3\n4\n5")));

        // The road name first (NameLines.roadFirst): line 1 up to the end of the road name, line 2 the rest
        check("road first: signposts after the road go to line 2", "I-90 W\nHalvering / Lakeview".equals(NameLines.roadFirst("I-90 W Halvering / Lakeview", "I-90 W")));
        check("road first: what comes before the road stays on line 1",
                "Exit 12B Hwy 9 E\nHalvering / Lakeview".equals(NameLines.roadFirst("Exit 12B Hwy 9 E Halvering / Lakeview", "Exit 12B Hwy 9 E")));
        check("road first: an address after the place", "Riverside Library\n1450 Ashcombe Ave".equals(NameLines.roadFirst("Riverside Library 1450 Ashcombe Ave", "Riverside Library")));
        check("road first: the road alone stays the same string", NameLines.roadFirst("Pellmoor St", "Pellmoor St") == "Pellmoor St"
                && NameLines.roadFirst("Turn onto Pellmoor St", "Pellmoor St") == "Turn onto Pellmoor St");
        String twoAlready = "41 WEST   Dunmarrow\nHalvering / Lakeview";
        check("road first: road, break, destinations: unchanged, spacing as sent", twoAlready.equals(NameLines.roadFirst(twoAlready, "41 WEST   Dunmarrow")));
        check("road first: the road name matched as whole words only (I-5 isn't inside I-505)",
                "I-5\nTake I-505 N".equals(NameLines.roadFirst("Take I-505 N", "I-5"))
                && "Take I-5\nSouthgate".equals(NameLines.roadFirst("Take I-5 Southgate", "I-5"))
                && "Take I-505 N to I-5\nSouthgate".equals(NameLines.roadFirst("Take I-505 N to I-5 Southgate", "I-5")));
        check("road first: a blank road leaves the instruction", NameLines.roadFirst("Turn right", " ") == "Turn right"
                && NameLines.roadFirst("Turn right", null) == "Turn right" && NameLines.roadFirst(null, "") == null);
        check("road first: an instruction without the road goes under it",
                "Northfield Freeway\nLakeview, Halvering".equals(NameLines.roadFirst("  Lakeview, Halvering", "Northfield Freeway")));
        check("road first: a blank instruction gives the road", "Lakeview, Halvering".equals(NameLines.roadFirst("    ", "Lakeview, Halvering"))
                && "Elm".equals(NameLines.roadFirst(null, " Elm ")));
        check("road first: separators between dropped", "Route 7\nNorthfield".equals(NameLines.roadFirst("Route 7 • Northfield", "Route 7"))
                && "Route 7\nNorthfield".equals(NameLines.roadFirst("Route 7\n- Northfield,", "Route 7")));
        String longFirst = "WWWW MMMM Interchange Road Northfield";
        check("road first: line 1 too wide for the cluster: the instruction as sent",
                NameLines.roadFirst(longFirst, "WWWW MMMM Interchange Road") == longFirst);
        String cut = NameLines.roadFirst("Pellmoor St Halvering / Lakeview / Northfield / Wrenfield", "Pellmoor St");
        String rest = "Halvering / Lakeview / Northfield / Wrenfield", line2 = cut.substring(cut.indexOf('\n') + 1);
        String kept = line2.substring(0, line2.length() - 1);
        check("road first: line 2 too wide is cut with … to fit, keeping as much as fits",
                cut.startsWith("Pellmoor St\nHalvering / Lake") && line2.endsWith("…") && rest.startsWith(kept)
                && NameLines.clusterWidth(line2) <= NameLines.CLUSTER_WIDTH
                && NameLines.clusterWidth(rest.substring(0, kept.length() + 1).trim() + "…") > NameLines.CLUSTER_WIDTH);
        check("cluster width: digits 1, capitals wider, W widest, a space narrower", NameLines.clusterWidth("0123456789") == 10f
                && NameLines.clusterWidth("AB") > 2f && NameLines.clusterWidth("W") > NameLines.clusterWidth("A")
                && NameLines.clusterWidth(" ") < 1f);
        // What the cluster showed before its "...": 21 digits fit, and one character more than each line it
        // cut never counts as fitting
        check("cluster width: 21 digits fit, 22 don't", NameLines.clusterWidth("012345678901234567890") <= NameLines.CLUSTER_WIDTH
                && NameLines.clusterWidth("0123456789012345678901") > NameLines.CLUSTER_WIDTH);
        check("cluster width: never narrower than the cluster cut",
                NameLines.clusterWidth("ABCDEFGHIJKLMNOPQRSTU") > NameLines.CLUSTER_WIDTH
                && NameLines.clusterWidth("1WWWWWWWWAWWWWWW") > NameLines.CLUSTER_WIDTH
                && NameLines.clusterWidth("123456789A123456789B12") > NameLines.CLUSTER_WIDTH
                && NameLines.clusterWidth("01 02 03 04 05 06 07 08 09 1") > NameLines.CLUSTER_WIDTH);
        java.util.Random rr = new java.util.Random(11);
        String[] words = {"Elm", "St", "W", "I-90", "•", "/", "Lakeview", "\n", "MMMM", "Exit", "12B", "🔌", " ", ","};
        boolean rfOk = true;
        for (int n = 0; n < 20000 && rfOk; n++) {
            StringBuilder b = new StringBuilder();
            for (int k = rr.nextInt(9); k > 0; k--) b.append(words[rr.nextInt(words.length)]).append(rr.nextBoolean() ? " " : "");
            String in = b.toString();
            String road = in.length() > 3 && rr.nextBoolean() ? in.substring(0, rr.nextInt(in.length())) : words[rr.nextInt(words.length)];
            String out = NameLines.roadFirst(in, road);
            if (out == in || out == null) continue;
            String[] ls = out.split("\n", -1);
            rfOk = ls.length <= 2;
            if (ls.length == 2) for (String l : ls) rfOk &= NameLines.clusterWidth(l) <= NameLines.CLUSTER_WIDTH;
            rfOk &= !(ls.length == 2 && Character.isLowSurrogate(ls[1].isEmpty() ? 'x' : ls[1].charAt(0)));
            if (!rfOk) System.err.println("  roadFirst(" + in + ", " + road + ") = " + out);
        }
        check("road first: when it changes the instruction, at most two lines, both fitting the cluster when two", rfOk);

        // The cluster's road line (NameLines.forCluster): one line too wide for line 1 goes out as two,
        // line 1 fitting, ending at the natural break that leaves it longest, else at a space
        String fits = "Halvering Lakeside Rd", wide = "WOLMAR MEWS NORTH WAY";
        check("cluster line: one that fits, two lines, null: as given, the same string",
                NameLines.forCluster(fits, null) == fits && NameLines.forCluster("Pellmoor St", "Pellmoor St") == "Pellmoor St"
                && NameLines.forCluster("012345678901234567890", null) == "012345678901234567890"
                && NameLines.forCluster(null, "Elm") == null && "".equals(NameLines.forCluster("", null)));
        String twoLong = "Exit 12B Hwy 9 E Halvering Lakeview\nNorthfield";
        check("cluster line: already two lines (line 1 too wide too): as given", NameLines.forCluster(twoLong, null) == twoLong);
        check("cluster line: capitals and wide letters counted, not characters: 21 of them may not fit",
                fits.length() == 21 && wide.length() == 21 && NameLines.clusterWidth(wide) > NameLines.CLUSTER_WIDTH
                && "WOLMAR MEWS\nNORTH WAY".equals(NameLines.forCluster(wide, null)));
        check("cluster line: our join dropped (exit number, then the instruction)",
                "Exit 3\nAt the roundabout, take the 3rd exit".equals(NameLines.forCluster("Exit 3 \u00b7 At the roundabout, take the 3rd exit", null))
                && NameLines.clusterWidth("Exit 3 \u00b7 At the roundabout,") > NameLines.CLUSTER_WIDTH);
        check("cluster line: a comma, semicolon or colon ends line 1",
                "Keep left at the fork,\nfollow signs for Halvering".equals(NameLines.forCluster("Keep left at the fork, follow signs for Halvering", null))
                && "Keep right;\nthen Northfield Lakeview Rd".equals(NameLines.forCluster("Keep right; then Northfield Lakeview Rd", null))
                && "Caution:\nPellmoor St closed ahead".equals(NameLines.forCluster("Caution: Pellmoor St closed ahead", null)));
        check("cluster line: a slash, dash or bullet dropped",
                "Northfield Ave\nLakeview Rd / Wrenfield".equals(NameLines.forCluster("Northfield Ave / Lakeview Rd / Wrenfield", null))
                && "Riverside Library\nAshcombe Ave entrance".equals(NameLines.forCluster("Riverside Library \u2013 Ashcombe Ave entrance", null))
                && "Riverside Library\nAshcombe Ave entrance".equals(NameLines.forCluster("Riverside Library - Ashcombe Ave entrance", null))
                && "Riverside Library\nAshcombe Ave entrance".equals(NameLines.forCluster("Riverside Library \u2014 Ashcombe Ave entrance", null))
                && "7 A \u2022 90 Northfield\nLakeview / Wrenfield".equals(NameLines.forCluster("7 A \u2022 90 Northfield / Lakeview / Wrenfield", null)));
        check("cluster line: line 2 starts with an opening parenthesis",
                "Pellmoor St\n(Halvering Lakeview Bypass)".equals(NameLines.forCluster("Pellmoor St (Halvering Lakeview Bypass)", null)));
        check("cluster line: of the natural breaks, the longest line 1 that fits",
                "Elm St / Oak Ave\nNorthfield Lakeview".equals(NameLines.forCluster("Elm St / Oak Ave / Northfield Lakeview", null)));
        // The exit's number first: our join (or a bullet) wins when line 2 fits whole, else the longest fit
        check("cluster line: the join when line 2 fits whole, over a longer comma that fits",
                "Exit 2\nLakeview, Halvering".equals(NameLines.forCluster("Exit 2 \u00b7 Lakeview, Halvering", null))
                && NameLines.clusterWidth("Exit 2 \u00b7 Lakeview,") <= NameLines.CLUSTER_WIDTH
                && "Exit 2\nLakeview, Halvering".equals(NameLines.forCluster("Exit 2 \u00b7 Lakeview, Halvering", "Lakeview")));
        check("cluster line: the comma when the join's line 2 would be cut",
                "Exit 2 \u00b7 Lakeview,\nHalvering Northfield".equals(NameLines.forCluster("Exit 2 \u00b7 Lakeview, Halvering Northfield", null))
                && NameLines.clusterWidth("Lakeview, Halvering Northfield") > NameLines.CLUSTER_WIDTH);
        check("cluster line: a bullet after an exit's number as the join, the later of two that qualify",
                "7 A\nNorthfield / Lakeview".equals(NameLines.forCluster("7 A \u2022 Northfield / Lakeview", null))
                && NameLines.clusterWidth("7 A \u2022 Northfield") <= NameLines.CLUSTER_WIDTH
                && "Exit 4 \u00b7 2 B\nLakeview Rd".equals(NameLines.forCluster("Exit 4 \u00b7 2 B \u2022 Lakeview Rd", null))
                && NameLines.clusterWidth("2 B \u2022 Lakeview Rd") <= NameLines.CLUSTER_WIDTH);
        String rb = "Exit 3 \u00b7 Pellmoor St toward Halvering";
        check("cluster line: the road name's end, when known, beats a shorter natural break; a natural break beats a longer space",
                "Exit 3 \u00b7 Pellmoor St\ntoward Halvering".equals(NameLines.forCluster(rb, "Pellmoor St"))
                && "Exit 3\nPellmoor St toward Halvering".equals(NameLines.forCluster(rb, null))
                && "Exit 3\nPellmoor St toward Halvering".equals(NameLines.forCluster(rb, "Pell")));
        check("cluster line: no natural break fits: the longest line 1 at a space",
                "Wrenfield Parkway\nNortheast Extension, Halvering".equals(NameLines.forCluster("Wrenfield Parkway Northeast Extension, Halvering", null))
                && "Wrenfield Parkway\nNortheast Extension".equals(NameLines.forCluster("Wrenfield Parkway Northeast Extension", "Wrenfield Parkway Northeast Extension")));
        // The exit's road name itself too wide: a space, but not one leaving a direction letter at the start of line 2,
        // which the plain longest space would (it fits)
        String exit = "Exit 12B Hwy 9 E I-90 W Halvering / Lakeview";
        float ruleCut = NameLines.clusterWidth("I-90 W Halvering / Lakeview") - NameLines.CLUSTER_WIDTH;
        float plainCut = NameLines.clusterWidth("W Halvering / Lakeview") - NameLines.CLUSTER_WIDTH;
        check("cluster line: a word of one letter stays with a short road word, line 2 cut a little more for it",
                "Exit 12B Hwy 9 E\nI-90 W Halvering / Lakeview".equals(NameLines.forCluster(exit, "Exit 12B Hwy 9 E I-90 W"))
                && NameLines.clusterWidth("Exit 12B Hwy 9 E I-90") <= NameLines.CLUSTER_WIDTH
                && NameLines.clusterWidth("Exit 12B Hwy 9 E I-90 W") > NameLines.CLUSTER_WIDTH
                && plainCut > 0 && ruleCut - plainCut < NameLines.LOT_CUT);
        check("cluster line: ... also when the plain space's line 2 would fit and its own is cut (less than LOT_CUT)",
                "Exit 12B Hwy 9 E\nI-90 W Halvering Lakeview".equals(NameLines.forCluster("Exit 12B Hwy 9 E I-90 W Halvering Lakeview", null))
                && NameLines.clusterWidth("W Halvering Lakeview") <= NameLines.CLUSTER_WIDTH
                && NameLines.clusterWidth("I-90 W Halvering Lakeview") > NameLines.CLUSTER_WIDTH);
        check("cluster line: ... but not when the word before it is long and the cluster would cut LOT_CUT more of line 2",
                "Exit 1 Wrenfieldpier\n4 Halvering / Lakeview".equals(NameLines.forCluster("Exit 1 Wrenfieldpier 4 Halvering / Lakeview", null))
                && NameLines.clusterWidth("Wrenfieldpier 4 Halvering / Lakeview") - NameLines.clusterWidth("4 Halvering / Lakeview")
                        >= NameLines.LOT_CUT);
        // A direction after a word without a digit (not a route) or a street type is the next name's prefix
        check("cluster line: a direction before a name starts line 2 with it",
                "Northfieldlakeviews\nW Halvering".equals(NameLines.forCluster("Northfieldlakeviews W Halvering", null))
                && "Exit 12 Northfieldway\nE Halvering / Lakeview".equals(NameLines.forCluster("Exit 12 Northfieldway E Halvering / Lakeview", null)));
        check("cluster line: ... and doesn't end line 1",
                "Lakeside Halvering\nW Northfield".equals(NameLines.forCluster("Lakeside Halvering W Northfield", null))
                && NameLines.clusterWidth("Lakeside Halvering W") <= NameLines.CLUSTER_WIDTH);
        check("cluster line: no good space that fits: the longest space that fits",
                "Northfieldlakeviews\nSt".equals(NameLines.forCluster("Northfieldlakeviews St", null)));
        // A street type stays with its name: never alone at the start of line 2
        check("cluster line: a street type stays with its name",
                "Halvering\nLakeview Rd".equals(NameLines.forCluster("Halvering Lakeview Rd", null))
                && NameLines.clusterWidth("Halvering Lakeview") <= NameLines.CLUSTER_WIDTH
                && "Halvering\nLakeview St. North".equals(NameLines.forCluster("Halvering Lakeview St. North", null))
                && "Halvering\nLakeview rd, Lakeside".equals(NameLines.forCluster("Halvering Lakeview rd, Lakeside", null))
                && NameLines.clusterWidth("Halvering Lakeview rd,") > NameLines.CLUSTER_WIDTH);
        check("cluster line: ... and a street type then a direction letter: the break goes before the name",
                "Old Mill\nPellmoor St N Lakeside".equals(NameLines.forCluster("Old Mill Pellmoor St N Lakeside", null))
                && NameLines.clusterWidth("Old Mill Pellmoor St") <= NameLines.CLUSTER_WIDTH
                && NameLines.clusterWidth("Old Mill Pellmoor St N") > NameLines.CLUSTER_WIDTH);
        check("cluster line: ... but not when the name is long and the cluster would cut LOT_CUT more of line 2",
                "Exit 4 Northfieldlake\nRd Halvering Lakeside".equals(NameLines.forCluster("Exit 4 Northfieldlake Rd Halvering Lakeside", null))
                && NameLines.clusterWidth("Northfieldlake Rd Halvering Lakeside") - NameLines.CLUSTER_WIDTH >= NameLines.LOT_CUT
                && NameLines.clusterWidth("Rd Halvering Lakeside") <= NameLines.CLUSTER_WIDTH);
        check("cluster line: a name suffix stays with the name before it, as a street type",
                "Al Lakes\nHalvering Jr Way".equals(NameLines.forCluster("Al Lakes Halvering Jr Way", null))
                && NameLines.clusterWidth("Al Lakes Halvering Jr") <= NameLines.CLUSTER_WIDTH
                && "Al Lakes\nHalvering Jr. Way".equals(NameLines.forCluster("Al Lakes Halvering Jr. Way", null)));
        check("cluster line: St and Dr before a name start it (Saint, Doctor): line 2 starts with them, line 1 doesn't end on them",
                "Halvering Lakes\nSt Johns Rd".equals(NameLines.forCluster("Halvering Lakes St Johns Rd", null))
                && "Halvering Lakes\nDr. Pellmoor Way".equals(NameLines.forCluster("Halvering Lakes Dr. Pellmoor Way", null))
                && NameLines.clusterWidth("Halvering Lakes St") <= NameLines.CLUSTER_WIDTH);
        check("cluster line: ... and before punctuation, a number or a direction, a street type",
                "Halvering\nLakeview St, Northfield".equals(NameLines.forCluster("Halvering Lakeview St, Northfield", null))
                && "Halvering\nLakeview St 12 Northfield".equals(NameLines.forCluster("Halvering Lakeview St 12 Northfield", null))
                && "Old Mill\nPellmoor St N Lakeside".equals(NameLines.forCluster("Old Mill Pellmoor St N Lakeside", null)));
        check("cluster line: Exit stays with its number",
                "Lakes Halvering\nExit 12 Northfield".equals(NameLines.forCluster("Lakes Halvering Exit 12 Northfield", null))
                && NameLines.clusterWidth("Lakes Halvering Exit") <= NameLines.CLUSTER_WIDTH
                && "Exit\nthe traffic circle".equals(NameLines.forCluster("Exit the traffic circle", null)));
        // Line 1 doesn't end on a small word: it goes to line 2, with what it leads into
        check("cluster line: a small word at the end of line 1 moves to line 2",
                "Use the left 2 lanes\nto turn left".equals(NameLines.forCluster("Use the left 2 lanes to turn left", null))
                && NameLines.clusterWidth("Use the left 2 lanes to") <= NameLines.CLUSTER_WIDTH);
        check("cluster line: ... not a capital A (an exit's letter)",
                "Exit 17 A\nNorthfieldlakes".equals(NameLines.forCluster("Exit 17 A Northfieldlakes", null)));
        check("cluster line: ... but not when the cluster would cut LOT_CUT more of line 2 (small words only before it)",
                "Keep on toward the\nNorthfieldlakeviews Halvering".equals(NameLines.forCluster("Keep on toward the Northfieldlakeviews Halvering", null))
                && NameLines.clusterWidth("on toward the Northfieldlakeviews Halvering")
                        - NameLines.clusterWidth("Northfieldlakeviews Halvering") >= NameLines.LOT_CUT);
        check("cluster line: small words before a name keep its start on line 1, its street type to line 2",
                "toward W Northfield\nBlvd".equals(NameLines.forCluster("toward W Northfield Blvd", null))
                && "toward Wrenfield\nTerrace".equals(NameLines.forCluster("toward Wrenfield Terrace", null))
                && NameLines.clusterWidth("toward Wrenfield Terrace") > NameLines.CLUSTER_WIDTH);
        check("cluster line: ... but alone on line 1 rather than splitting a route from its direction",
                "toward\nHalvering-90 W".equals(NameLines.forCluster("toward Halvering-90 W", null))
                && NameLines.clusterWidth("toward Halvering-90") <= NameLines.CLUSTER_WIDTH
                && NameLines.clusterWidth("toward Halvering-90 W") > NameLines.CLUSTER_WIDTH);
        check("cluster line: a direction in full stays with the name, its street type to line 2",
                "West Northfieldlake\nBoulevard".equals(NameLines.forCluster("West Northfieldlake Boulevard", null))
                && "NORTH WRENFIELD\nAVENUE".equals(NameLines.forCluster("NORTH WRENFIELD AVENUE", null))
                && NameLines.clusterWidth("NORTH WRENFIELD AVENUE") > NameLines.CLUSTER_WIDTH
                && "toward\nWest Northfield Blvd".equals(NameLines.forCluster("toward West Northfield Blvd", null)));
        check("cluster line: ... but one in full after a name may be that name's: it stays on line 1 with it",
                "Halvering South\nEntrance 12 Northfield Terrace".equals(NameLines.forCluster("Halvering South Entrance 12 Northfield Terrace", null))
                && NameLines.clusterWidth("Halvering South Entrance") > NameLines.CLUSTER_WIDTH);        check("cluster line: a direction letter kept, a small word moved: the space between them",
                "Exit 5 Hwy 9 N\ntoward Halvering Lakeside".equals(NameLines.forCluster("Exit 5 Hwy 9 N toward Halvering Lakeside", null))
                && NameLines.clusterWidth("Exit 5 Hwy 9 N toward") <= NameLines.CLUSTER_WIDTH
                && NameLines.clusterWidth("toward Halvering Lakeside") - NameLines.CLUSTER_WIDTH < NameLines.LOT_CUT);
        String token = "Halveringlakeviewnorthfieldstrasse 12";
        String cutTwo = NameLines.forCluster(token, null);
        String cut1 = cutTwo.substring(0, cutTwo.indexOf('\n')), cut2 = cutTwo.substring(cutTwo.indexOf('\n') + 1);
        check("cluster line: one long word: line 1 cut with \u2026, line 2 the rest of the text",
                cut1.equals(NameLines.cutForCluster(token)) && cut1.endsWith("\u2026")
                && token.equals(cut1.substring(0, cut1.length() - 1) + cut2) && cut2.endsWith(" 12")
                && "Halveringlakeviewnorthfieldstrassehalveringlakeview".startsWith(
                        NameLines.forCluster("Halveringlakeviewnorthfieldstrassehalveringlakeview", null).replace("\u2026\n", "")));
        check("cluster line: spaces around trimmed; fitting once trimmed, trimmed",
                "Lakeview, Halvering,\nNorthfield Wrenfield".equals(NameLines.forCluster("  Lakeview, Halvering, Northfield Wrenfield ", null))
                && "Pellmoor St".equals(NameLines.forCluster("                                            Pellmoor St  ", null)));
        java.util.Random rw = new java.util.Random(13);
        String[] parts = {"Elm", "St", "W", "E", "2", "I-90", "Lakeview", "Northfieldlakeviewstrasse", "MMMM", "Exit", "12B",
                "\uD83D\uDD0C", "\u00b7", "\u2022", "/", "-", "\u2013", ",", ";", ":", "(Bypass)", "  ", "\u2026", "to", "the", "a",
                "Rd.", "Avenue,", "A", "Jr", "N", "Dr"};
        boolean wrapOk = true;
        int wrapped = 0;
        for (int n = 0; n < 50000 && wrapOk; n++) {
            StringBuilder b = new StringBuilder();
            for (int k = 1 + rw.nextInt(14); k > 0; k--) b.append(parts[rw.nextInt(parts.length)]).append(rw.nextInt(4) == 0 ? "" : " ");
            String in = b.toString();
            String road = rw.nextBoolean() || in.length() < 2 ? null : in.substring(rw.nextInt(in.length() / 2), in.length() / 2 + rw.nextInt(in.length() / 2 + 1));
            String out = NameLines.forCluster(in, road);
            if (NameLines.clusterWidth(in) <= NameLines.CLUSTER_WIDTH) {
                wrapOk = out == in;
            } else if (NameLines.clusterWidth(in.trim()) <= NameLines.CLUSTER_WIDTH) {
                wrapOk = out.equals(in.trim());
            } else {
                wrapped++;
                String[] ls = out.split("\n", -1);
                wrapOk = ls.length == 2 && ls[0].length() > 0 && ls[1].length() > 0
                        && ls[0].equals(ls[0].trim()) && ls[1].equals(ls[1].trim())
                        && NameLines.clusterWidth(ls[0]) <= NameLines.CLUSTER_WIDTH
                        && !Character.isLowSurrogate(ls[1].charAt(0))
                        && NameLines.forCluster(out, road) == out
                        && content(in).equals(content(ls[0] + ls[1]));
            }
            if (!wrapOk) System.err.println("  forCluster(" + in + ", " + road + ") = " + out.replace("\n", "\\n"));
        }
        check("50000 random lines: as given when they fit, else two, line 1 fitting, none empty or untrimmed, nothing lost but a separator, the same again ("
                + wrapped + " broken)", wrapOk && wrapped > 10000);

        // The HUD: one line. Two lines joined with JOIN when that fits HUD_WIDTH, else line 1 alone
        check("HUD: one line as it is, the same string", NameLines.forHud("Elm St") == "Elm St"
                && NameLines.forHud(null) == null && "".equals(NameLines.forHud("")));
        check("HUD: two short lines joined", "I-5 N \u00b7 Seattle".equals(NameLines.forHud("I-5 N\nSeattle"))
                && "Exit 12 \u00b7 Elm St".equals(NameLines.forHud("Exit 12\nElm St")));
        check("HUD: too long joined, line 1 alone", "Route 9 EAST".equals(NameLines.forHud("Route 9 EAST\nRiverside"))
                && "123456789A12".equals(NameLines.forHud("123456789A12\n223456789A12")));
        check("HUD: line 1 alone even when it is too long itself (the HUD cuts it)",
                "Riverside Hillcrest Maple Grove".equals(NameLines.forHud("Riverside Hillcrest Maple Grove\nNorth")));
        check("HUD: an empty line leaves the other", "Elm St".equals(NameLines.forHud("Elm St\n"))
                && "Elm St".equals(NameLines.forHud("\nElm St")) && "Elm St".equals(NameLines.forHud(" Elm St \n ")));
        check("HUD: three lines, then fitted", "A \u00b7 B \u00b7 C".equals(NameLines.forHud("A\nB\nC"))
                && "123456".equals(NameLines.forHud("123456\n223456\n323456")));
        check("HUD widths: 16 digits fit, 17 don't; the filmed 21-letter name fits",
                NameLines.hudWidth("1234567890123456") <= NameLines.HUD_WIDTH
                && NameLines.hudWidth("12345678901234567") > NameLines.HUD_WIDTH
                && NameLines.hudWidth("Route 9 EASTRiverside") <= NameLines.HUD_WIDTH);
        check("HUD widths: a character outside the BMP counts once, wide",
                NameLines.hudWidth("\uD83D\uDD0C") == 1.6f && NameLines.hudWidth("\uD55C") == 1.6f);
        rnd = new java.util.Random(11);
        boolean hudOk = true;
        for (int n = 0; n < 20000 && hudOk; n++) {
            StringBuilder b = new StringBuilder();
            for (int k = rnd.nextInt(30); k > 0; k--) b.append(alphabet[rnd.nextInt(alphabet.length)]);
            String in = b.toString(), out = NameLines.forHud(in);
            boolean sep = false;
            for (int k = 0; k < out.length(); k++) sep |= out.charAt(k) == '\n' || NameLines.otherBreak(out.charAt(k));
            String two = NameLines.atMostTwo(in);
            hudOk = !sep && NameLines.forHud(out).equals(out)
                    && (two.indexOf('\n') >= 0 || out.equals(two))
                    && (out.indexOf(NameLines.JOIN) < 0 || two.indexOf(NameLines.JOIN) >= 0 || NameLines.hudWidth(out) <= NameLines.HUD_WIDTH);
            if (!hudOk) System.err.println("forHud: " + cps(in) + " -> " + cps(out) + " two " + cps(two));
        }
        check("20000 random names on the HUD: no break or separator, the same again, one line untouched, a join only where it fits", hudOk);
        NameProbe.dest(m, "Home");
        NameProbe.road(m, null);

        // On (guidance active, parked): the names carry the text and are sent again at once
        m.updateTPCrossroadName("Elm St");
        int roads = m.roadSends, dests = m.destSends;
        set("r=Route 9 EAST\\nRiverside");
        check("set: changed", NameProbe.poll());
        check("set: written back", "r:text:22".equals(seen()));
        check("set: the road name sent again, with the text", m.roadSends == roads + 1 && "Route 9 EAST\nRiverside".equals(m.road));
        check("set: not the destination (not a target, never sent)", m.destSends == dests);
        check("set: HUD and destination as given (r only)", "Elm St".equals(NameProbe.hud("Elm St")) && "Home".equals(NameProbe.dest(m, "Home")));
        check("unchanged: nothing sent", !NameProbe.poll() && m.roadSends == roads + 1);
        m.updateTPCrossroadName("Oak Ave");
        check("GPM's next name: the text still", "Route 9 EAST\nRiverside".equals(m.road));
        set("r=words:40");
        NameProbe.poll();
        check("the probe's one line too wide: as it is (the cluster's own cut is what it shows)",
                m.road.indexOf('\n') < 0 && NameLines.clusterWidth(m.road) > NameLines.CLUSTER_WIDTH);
        set("r=Route 9 EAST\\nRiverside");
        NameProbe.poll();

        set("ruler:2:12");
        NameProbe.poll();
        check("all targets: road, HUD (line 1: the join doesn't fit) and destination", "123456789A12\n223456789A12".equals(m.road)
                && "123456789A12".equals(NameProbe.hud("Oak Ave")) && "123456789A12\n223456789A12".equals(m.dest));
        int destBefore = m.destSends;

        set("hr=ruler:1:5");
        NameProbe.poll();
        check("destination dropped from the targets: sent again with GPM's own", m.destSends == destBefore + 1 && "Home".equals(m.dest));

        set("ruler:9:9");
        NameProbe.poll();
        check("refused: off, written back", "off".equals(seen()) && "Oak Ave".equals(m.road) && "Oak Ave".equals(NameProbe.hud("Oak Ave")));

        // Moving: as unset; stopped again: back
        set("ruler:1:5");
        NameProbe.poll();
        check("parked: on", "12345".equals(m.road));
        TurnFormat.onVehicleSpeed(20, true);
        check("moving: off at the next read, GPM's name sent again", NameProbe.poll() && "Oak Ave".equals(m.road) && "".equals(seen()));
        TurnFormat.onVehicleSpeed(0, true);
        check("stopped: on again", NameProbe.poll() && "12345".equals(m.road));
        TurnFormat.onVehicleSpeed(0, false);

        // Guidance ended: off until read again (GPM clears its names itself)
        NameProbe.stop();
        check("stopped: names as given", "Oak Ave".equals(NameProbe.road(m, "Oak Ave")) && "Oak Ave".equals(NameProbe.hud("Oak Ave")));
        check("stopped: the next read takes the switch again", NameProbe.poll() && "12345".equals(m.road));

        // A manager without the senders: the probe still answers through the hooks
        NameProbe.resetForTest();
        set("ruler:1:3");
        NameProbe.road(new Object(), "Elm St");
        check("no senders: nothing thrown, the next name carries the text", NameProbe.poll() && "123".equals(NameProbe.road(null, "Elm St")));

        // The destination slot's two senders: cleared, the slot gets the last name GPM sent there,
        // and GPM's destination field is never changed
        NameProbe.resetForTest();
        set("");
        Manager g = new Manager();
        g.updateTPFlexibleDestinationName("Oak Ave");
        g.mDestName = "Home";
        g.sendDestName();
        set("d=ruler:1:5");
        check("destination slot: the text at once", NameProbe.poll() && "12345".equals(g.dest));
        g.sendDestName();
        check("sendDestName: the text, GPM's field as it was", "12345".equals(g.dest) && "Home".equals(g.mDestName));
        g.updateTPFlexibleDestinationName("Oak Ave");
        check("the road in the destination's place: the text", "12345".equals(g.dest));
        g.sendDestName();
        set("");
        check("cleared: the last name GPM sent there", NameProbe.poll() && "Home".equals(g.dest));

        // The probe's own text too: a ruler of four lines goes out as two
        NameProbe.resetForTest();
        set("ruler:4:12");
        Manager four = new Manager();
        four.updateTPCrossroadName("Elm St");
        check("probe: four lines go out as two, the rest on the second", NameProbe.poll()
                && "123456789A12\n223456789A12 \u00b7 323456789A12 \u00b7 423456789A12".equals(four.road)
                && "123456789A12".equals(NameProbe.hud("Elm St")));

        // The log line, escaped; the value is the operator's text, so it is there without detailed logs
        File dir = Files.createTempDirectory("nameprobe").toFile();
        File logs = new File(dir, "files/evergreen");
        LaneLogger.setLogDirForTest(logs);
        SystemProperties.setForTest("persist.eg.tbt_log", "1");
        LaneLogger.resetSwitchCachesForTest();
        set("A\\nB\tC");
        NameProbe.poll();
        Thread.sleep(2500);
        String text = new String(Files.readAllBytes(new File(logs, "evergreen_tbt_aa.log").toPath()), "UTF-8");
        check("log: one name-probe-set line, the break and the tab escaped",
                text.contains("\tname-probe-set\tA\\\\nB\\tC\trhd:text:5\n"));
        for (File f : logs.listFiles()) f.delete();
        logs.delete();
        new File(dir, "files").delete();
        dir.delete();

        NameProbe.resetForTest();
        SystemProperties.clearForTest();
        LaneLogger.resetSwitchCachesForTest();
        System.out.println("PASS: NameProbeTest (" + sPassed + " checks).");
    }
}
