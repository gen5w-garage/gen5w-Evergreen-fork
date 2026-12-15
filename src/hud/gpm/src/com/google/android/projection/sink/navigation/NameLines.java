package com.google.android.projection.sink.navigation;

/**
 * Names for the cluster and the HUD, never more than two lines. The cluster draws a line break as a
 * second line and has room for two; a third would not show. Every name GPM sends passes through
 * here last: the road name (cluster and HUD list) and the destination name through NameProbe's
 * hooks, the turn list's names in sendClusterAhead. The HUD list's road name is one line
 * (forHud): the HUD draws a break as nothing. The cluster's road name of one line too wide for its
 * line 1 goes out as two (forCluster): a line 1 the cluster cuts would hide line 2.
 *
 * A name with at most one line break (\n) and no other separator is given back as it is, so what
 * the apps send today is unchanged. Otherwise every separator is a break (CR LF, CR, LF, vertical
 * tab, form feed, NEL, line and paragraph separators), blank lines are dropped, the first line
 * stays, and the others join the second line with JOIN (a middle dot between spaces). Applied
 * twice it changes nothing more.
 */
public final class NameLines {
    /** What joins the lines after the first. */
    static final String JOIN = " \u00b7 ";

    private NameLines() {}

    /** The name with at most two lines (null stays null). */
    public static String atMostTwo(String name) {
        if (name == null) return null;
        int breaks = 0;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '\n') {
                breaks++;
            } else if (otherBreak(c)) {
                breaks = 2;
                break;
            }
        }
        if (breaks <= 1) return name;

        String first = null;
        StringBuilder rest = new StringBuilder();
        int start = 0;
        for (int i = 0; i <= name.length(); i++) {
            boolean end = i == name.length();
            char c = end ? '\n' : name.charAt(i);
            if (!end && c != '\n' && !otherBreak(c)) continue;
            String line = name.substring(start, i).trim();
            start = i + 1;
            if (line.length() == 0) continue;
            if (first == null) {
                first = line;
            } else {
                if (rest.length() > 0) rest.append(JOIN);
                rest.append(line);
            }
        }
        if (first == null) return "";
        return rest.length() == 0 ? first : first + "\n" + rest;
    }

    /**
     * The HUD's road name: one line. The HUD draws a line break as nothing, so the two lines would
     * run together. Two lines go out as "line 1 \u00b7 line 2" when that fits the HUD's line
     * (hudWidth at most HUD_WIDTH), otherwise as line 1 alone, so the HUD's own cut never falls in
     * the second line. A name of one line is given back as it is (the HUD cuts one too long).
     */
    public static String forHud(String name) {
        String two = atMostTwo(name);
        if (two == null) return null;
        int nl = two.indexOf('\n');
        if (nl < 0) return two;
        String first = two.substring(0, nl).trim();
        String second = two.substring(nl + 1).trim();
        if (second.length() == 0) return first;
        if (first.length() == 0) return second;
        String joined = first + JOIN + second;
        return hudWidth(joined) <= HUD_WIDTH ? joined : first;
    }

    /** What fits on the HUD's line, in digit widths: about 16 digits, then the HUD cuts with "...". */
    static final float HUD_WIDTH = 16f;

    /**
     * The text's width on the HUD in digit widths, from the HUD's font: digits are its widest
     * ordinary characters (a 21-letter road name with a digit fits where 17 digits don't), so a
     * letter counts less. Erring wide only means line 1 alone more often.
     */
    static float hudWidth(String text) {
        float w = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < text.length()
                    && Character.isLowSurrogate(text.charAt(i + 1))) {
                i++;
                w += 1.6f;
            } else if (c >= '0' && c <= '9') {
                w += 1f;
            } else if (c == ' ' || "iljI.,:;'!|()[]\u00b7".indexOf(c) >= 0) {
                w += 0.4f;
            } else if ("frt-/".indexOf(c) >= 0) {
                w += 0.5f;
            } else if ("mwMW@%".indexOf(c) >= 0) {
                w += 1.25f;
            } else if (c >= 'a' && c <= 'z') {
                w += 0.75f;
            } else if (c >= 'A' && c <= 'Z') {
                w += 0.95f;
            } else if ((c >= 0x1100 && c <= 0x11ff) || (c >= 0x2e80 && c <= 0xa4cf)
                    || (c >= 0xac00 && c <= 0xd7af) || (c >= 0xf900 && c <= 0xfaff)
                    || (c >= 0xff00 && c <= 0xff60)) {
                w += 1.6f;
            } else {
                w += 1f;
            }
        }
        return w;
    }

    /**
     * What fits on one of the cluster's lines, in digit widths: it shows 21 digits, then cuts with "...". A line 1
     * it cuts also hides line 2 (a line 2 it cuts is only cut), so line 1 must fit whole.
     */
    static final float CLUSTER_WIDTH = 21f;
    /** What may stand between the road name and the rest of an instruction, dropped at the rest's ends. */
    static final String BETWEEN = " \t\n•·-,";

    /**
     * The text's width on the cluster in digit widths, erring wide: a cluster line holds 21 digits, 20
     * capitals (A to T), 15 characters of a W ruler and about 26 of "01 02 03...", so a capital counts
     * 1.15, the widest letters 1.6 (W measured about 1.46), a space 0.5 (about 0.4) and anything else a
     * digit. Characters outside the measured ones (full-width scripts, pairs) count 1.8. Erring wide only
     * means the instruction stays as the app sent it more often.
     */
    static float clusterWidth(String text) {
        float w = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < text.length()
                    && Character.isLowSurrogate(text.charAt(i + 1))) {
                i++;
                w += 1.8f;
            } else if (c >= 0x1100) {
                w += 1.8f;
            } else if ("mwMW@%".indexOf(c) >= 0) {
                w += 1.6f;
            } else if (c >= 'A' && c <= 'Z') {
                w += 1.15f;
            } else if (c == ' ') {
                w += 0.5f;
            } else {
                w += 1f;
            }
        }
        return w;
    }

    /** The line cut to fit CLUSTER_WIDTH, ending in "…" (never inside a character pair); whole if it fits. */
    static String cutForCluster(String line) {
        if (clusterWidth(line) <= CLUSTER_WIDTH) return line;
        int end = line.length();
        while (end > 0) {
            end--;
            if (end > 0 && Character.isLowSurrogate(line.charAt(end)) && Character.isHighSurrogate(line.charAt(end - 1))) end--;
            String cut = line.substring(0, end).trim() + "…";
            if (clusterWidth(cut) <= CLUSTER_WIDTH) return cut;
        }
        return "…";
    }

    /**
     * A step's instruction with its road name first, from what the app sends: line 1 is the
     * instruction up to the end of the road name and line 2 what follows it (signposts, an address),
     * the line breaks in each joined with spaces; an instruction without the road name goes under it,
     * and a blank one gives the road name alone. The instruction as it is when the road name is blank,
     * when nothing follows it, or when line 1 would not fit a cluster line (clusterWidth); line 2 too
     * wide is cut to fit (cutForCluster), so neither line runs past the cluster's.
     */
    public static String roadFirst(String instruction, String road) {
        String r = road == null ? "" : road.trim();
        if (r.length() == 0) return instruction;
        if (instruction == null || instruction.trim().length() == 0) return r;
        // The road name as whole words (wordEdge, as forCluster): "I-5" isn't inside "I-505"
        int i = -1;
        for (int at = instruction.indexOf(r); at >= 0; at = instruction.indexOf(r, at + 1)) {
            if (wordEdge(instruction, at) && wordEdge(instruction, at + r.length())) {
                i = at;
                break;
            }
        }
        String line1, rest;
        if (i < 0) {
            line1 = r.replace('\n', ' ');
            rest = instruction.replace('\n', ' ').trim();
            if (rest.equals(line1)) return r;
        } else {
            int end = i + r.length();
            if (end < instruction.length() && Character.isLowSurrogate(instruction.charAt(end))
                    && Character.isHighSurrogate(instruction.charAt(end - 1))) return instruction;
            line1 = instruction.substring(0, end).replace('\n', ' ').trim();
            rest = strip(instruction.substring(end).replace('\n', ' '));
        }
        if (rest.length() == 0) return instruction;
        if (clusterWidth(line1) > CLUSTER_WIDTH) return instruction;
        return line1 + "\n" + cutForCluster(rest);
    }

    /**
     * Where the cluster's road line may break, besides the road name's end: JOIN and the other
     * separators (dropped: the line break takes their place, as names stack on a sign), a comma,
     * semicolon or colon (ending line 1), and before an opening parenthesis (starting line 2).
     */
    private static final String[] BREAKS = {JOIN, " • ", " / ", " - ", " – ", " — ", ", ", "; ", ": ", " ("};
    /** What may stand between the road name's end and line 2, dropped (a comma, semicolon or colon stays on line 1). */
    private static final String DROPPED = " \u00b7\u2022/-\u2013\u2014";
    /** For each of BREAKS, how many of its characters end line 1 ... */
    private static final int[] BREAK_KEEP = {0, 0, 0, 0, 0, 0, 1, 1, 1, 0};
    /** ... and where in it line 2 starts. */
    private static final int[] BREAK_NEXT = {3, 3, 3, 3, 3, 3, 2, 2, 2, 1};
    /** How many of BREAKS come first, when line 2 fits whole: JOIN and the bullet, after an exit's number. */
    private static final int BREAKS_FIRST = 2;
    /** How much more of line 2 the cluster may cut (digit widths) for a better space to break at: about a long word. */
    static final float LOT_CUT = 8f;
    /** Street types, short and full: one stays with its name (any case, a period or punctuation after it; St and Dr as streetType says). */
    static final String[] STREET_TYPES = {"St", "Ave", "Rd", "Dr", "Blvd", "Ln", "Ct", "Pl", "Way", "Pkwy", "Cir", "Ter",
            "Trl", "Sq", "Expy", "Fwy", "Street", "Avenue", "Road", "Drive", "Boulevard", "Lane", "Court", "Place", "Parkway",
            "Circle", "Terrace", "Trail", "Square", "Expressway", "Freeway"};
    /** Name suffixes: one stays with the name before it, as a street type does (any case, a period after it). */
    static final String[] NAME_SUFFIXES = {"Jr", "Sr", "II", "III", "IV"};
    /** Directions: one after a route (a digit in it) or a street type is theirs; after any other word, the next name's prefix. */
    static final String[] DIRECTIONS = {"N", "S", "E", "W", "NE", "NW", "SE", "SW"};
    /** Directions in full: after St or Dr, as a direction letter, they make it a street type. */
    private static final String[] DIRECTION_WORDS = {"North", "South", "East", "West", "Northeast", "Northwest", "Southeast", "Southwest"};
    /** Street types that also start names (Saint, Doctor): streetType tells them apart. */
    private static final String[] NAME_STARTS = {"St", "Dr"};
    /** The word before an exit's number, which stays with it. */
    private static final String EXIT = "Exit";
    /** Small words that lead into what follows, as instructions write them (lower case: a capital A is an exit's letter). */
    static final String[] SMALL_WORDS = {"to", "toward", "towards", "onto", "on", "at", "the", "and", "via", "for", "of", "a", "an"};

    /**
     * The cluster's road line, so that line 1 always shows whole: a name of one line too wide for it
     * (clusterWidth over CLUSTER_WIDTH) goes out as two lines, line 1 fitting and line 2 the rest,
     * which the cluster cuts with its "..." if it must. A name that fits, has two lines already or
     * is null is given back as it is; one that fits once trimmed, trimmed.
     *
     * Line 1 ends at JOIN or the bullet (an exit's number, then the rest) when line 1 fits and line 2
     * fits whole, the last such one. Otherwise at the natural break that leaves it longest and still
     * fitting: a separator or punctuation (BREAKS), or the end of the road name (road, the step's
     * plain road name, when the name holds it). Without one, at the space that leaves it longest and
     * fitting and is a good one (spaceKind: a name and its direction, a route and its direction, an
     * exit and its number kept together; line 1 not ending on a small word), else one moving only a
     * street type to line 2, else one leaving only small words on line 1, unless none fits or the
     * cluster would cut LOT_CUT more of line 2 for it: then at the space that leaves it longest and
     * fitting. With no
     * space that fits (one long word), line 1 is cut with "…" (cutForCluster) and line 2 is
     * everything after what it shows. Both lines are trimmed and never empty; applied again it
     * changes nothing.
     */
    public static String forCluster(String name, String road) {
        if (name == null || name.indexOf('\n') >= 0 || clusterWidth(name) <= CLUSTER_WIDTH) return name;
        String s = name.trim();
        if (clusterWidth(s) <= CLUSTER_WIDTH) return s;
        int end1 = -1, next = -1, firstEnd = -1, firstNext = -1;
        for (int k = 0; k < BREAKS.length; k++) {
            for (int i = s.indexOf(BREAKS[k]); i >= 0; i = s.indexOf(BREAKS[k], i + 1)) {
                int e = i + BREAK_KEEP[k], n = i + BREAK_NEXT[k];
                if (!breakFits(s, e, n)) continue;
                if (k < BREAKS_FIRST && e > firstEnd && clusterWidth(s.substring(n).trim()) <= CLUSTER_WIDTH) {
                    firstEnd = e;
                    firstNext = n;
                }
                if (e > end1) {
                    end1 = e;
                    next = n;
                }
            }
        }
        String r = road == null ? "" : road.trim();
        for (int at = r.length() == 0 ? -1 : s.indexOf(r); at >= 0; at = s.indexOf(r, at + 1)) {
            int e = at + r.length();
            if (!wordEdge(s, at) || !wordEdge(s, e)) continue;
            if (e < s.length() && ",;:".indexOf(s.charAt(e)) >= 0) e++;
            int n = e;
            while (n < s.length() && DROPPED.indexOf(s.charAt(n)) >= 0) n++;
            if (e > end1 && breakFits(s, e, n)) {
                end1 = e;
                next = n;
            }
        }
        if (firstEnd >= 0) {
            end1 = firstEnd;
            next = firstNext;
        }
        if (end1 < 0) {
            int any = -1, anyNext = -1, type = -1, typeNext = -1, lead = -1, leadNext = -1;
            for (int i = 1; i < s.length(); i++) {
                if (s.charAt(i) != ' ' || s.charAt(i - 1) == ' ') continue;
                if (clusterWidth(s.substring(0, i)) > CLUSTER_WIDTH) break;
                int n = i;
                while (n < s.length() && s.charAt(n) == ' ') n++;
                any = i;
                anyNext = n;
                int kind = spaceKind(s, i, n);
                if (kind == SPACE_GOOD) {
                    end1 = i;
                    next = n;
                } else if (kind == SPACE_TYPE) {
                    type = i;
                    typeNext = n;
                } else if (kind == SPACE_LEAD) {
                    lead = i;
                    leadNext = n;
                }
            }
            if (end1 < 0) {
                end1 = type;
                next = typeNext;
            }
            if (end1 < 0) {
                end1 = lead;
                next = leadNext;
            }
            if (end1 < 0 || (end1 != any && hidden(s.substring(next).trim()) - hidden(s.substring(anyNext).trim()) >= LOT_CUT)) {
                end1 = any;
                next = anyNext;
            }
        }
        if (end1 >= 0) return s.substring(0, end1).trim() + "\n" + s.substring(next).trim();
        String line1 = cutForCluster(s);
        return line1 + "\n" + s.substring(line1.length() - 1).trim();
    }

    /** How much of a line the cluster cuts off, in digit widths. */
    private static float hidden(String line) {
        return Math.max(0f, clusterWidth(line) - CLUSTER_WIDTH);
    }

    /** Whether line 1 ending at end1 and line 2 starting at next make two lines, line 1 fitting. */
    private static boolean breakFits(String s, int end1, int next) {
        String line1 = s.substring(0, end1).trim();
        return line1.length() > 0 && s.substring(next).trim().length() > 0 && clusterWidth(line1) <= CLUSTER_WIDTH;
    }

    /** Whether i is at the start or end of the text or between a letter or digit and something else (never inside a pair). */
    private static boolean wordEdge(String s, int i) {
        if (i <= 0 || i >= s.length()) return true;
        if (Character.isLowSurrogate(s.charAt(i)) && Character.isHighSurrogate(s.charAt(i - 1))) return false;
        return !(Character.isLetterOrDigit(s.codePointBefore(i)) && Character.isLetterOrDigit(s.codePointAt(i)));
    }

    /** spaceKind's answers, best first: a good space; one before a street type; one after small words only; none. */
    private static final int SPACE_GOOD = 3, SPACE_TYPE = 2, SPACE_LEAD = 1, SPACE_BAD = 0;

    /**
     * How good a space is for line 1 to end (at end1) and line 2 to start (at next). Line 2 doesn't
     * start with a word of one letter or digit (an exit's number, a route's direction) unless it is a
     * direction before a name, or with a name suffix: each stays with the word before it. Line 1
     * doesn't end on a direction (a letter or in full) or a St or Dr before a name (each goes with the
     * name), on "Exit" before its number, or on a small word. SPACE_TYPE: otherwise good, but line 2
     * starts with a street type, better than a line 1 of only small words (a lone "toward" shows
     * nothing of where to); SPACE_LEAD: line 1 is small words only, better than splitting a route
     * from its direction or an exit from its number.
     */
    private static int spaceKind(String s, int end1, int next) {
        int last = s.lastIndexOf(' ', end1 - 1) + 1;
        if (loneWord(s, next) && !prefix(s, next)) return SPACE_BAD;
        if (isWord(s, next, NAME_SUFFIXES, true) || prefix(s, last)) return SPACE_BAD;
        if (isWord(s, last, NAME_STARTS, true) && !streetType(s, last)) return SPACE_BAD;
        if (EXIT.equalsIgnoreCase(s.substring(last, end1)) && Character.isDigit(s.charAt(next))) return SPACE_BAD;
        if (isWord(s, last, SMALL_WORDS, false)) return smallOnly(s, end1) ? SPACE_LEAD : SPACE_BAD;
        return streetType(s, next) ? SPACE_TYPE : SPACE_GOOD;
    }

    /**
     * Whether the word at i is a direction before a name: a letter (DIRECTIONS) after no word, or one
     * neither a route (a digit in it) nor a street type; or a word in full starting with a capital
     * (DIRECTION_WORDS) after no word or a small word only (after a name it may be that name's).
     */
    private static boolean prefix(String s, int i) {
        boolean letter = isWord(s, i, DIRECTIONS, false);
        if (!letter && !(i < s.length() && Character.isUpperCase(s.charAt(i)) && isWord(s, i, DIRECTION_WORDS, true))) return false;
        int e = i;
        while (e > 0 && s.charAt(e - 1) == ' ') e--;
        if (e == 0) return true;
        int b = s.lastIndexOf(' ', e - 1) + 1;
        if (!letter) return isWord(s, b, SMALL_WORDS, false);
        for (int k = b; k < e; k++)
            if (Character.isDigit(s.charAt(k))) return false;
        return !streetType(s, b);
    }

    /**
     * Whether the word at i is a street type (STREET_TYPES). St and Dr only at a name's end: last, or
     * before a direction (a letter or in full), a number, punctuation or a word in lower case; before a
     * name they start it (Saint, Doctor).
     */
    private static boolean streetType(String s, int i) {
        if (!isWord(s, i, STREET_TYPES, true)) return false;
        int end = s.indexOf(' ', i);
        if (end < 0 || ",;:".indexOf(s.charAt(end - 1)) >= 0) return true;
        String w = s.substring(i, s.charAt(end - 1) == '.' ? end - 1 : end);
        if (!isWord(w, 0, NAME_STARTS, true)) return true;
        int n = end;
        while (n < s.length() && s.charAt(n) == ' ') n++;
        return n == s.length() || !Character.isUpperCase(s.codePointAt(n)) || isWord(s, n, DIRECTIONS, false)
                || isWord(s, n, DIRECTION_WORDS, true);
    }

    /** Whether line 1 ending at end1 is small words only. */
    private static boolean smallOnly(String s, int end1) {
        for (int i = 0; i < end1; i = s.indexOf(' ', i) + 1) {
            if (s.charAt(i) != ' ' && !isWord(s, i, SMALL_WORDS, false)) return false;
            if (s.indexOf(' ', i) < 0) break;
        }
        return true;
    }

    /**
     * Whether the word starting at i (up to a space or the end) is one of words: any case and with a
     * period or punctuation (,;:) after it when street, else exactly.
     */
    private static boolean isWord(String s, int i, String[] words, boolean street) {
        int end = s.indexOf(' ', i);
        String w = s.substring(i, end < 0 ? s.length() : end);
        if (street) {
            if (w.length() > 1 && ",;:".indexOf(w.charAt(w.length() - 1)) >= 0) w = w.substring(0, w.length() - 1);
            if (w.endsWith(".")) w = w.substring(0, w.length() - 1);
        }
        for (String x : words)
            if (street ? x.equalsIgnoreCase(w) : x.equals(w)) return true;
        return false;
    }

    /** Whether the word starting at i is one letter or digit. */
    private static boolean loneWord(String s, int i) {
        if (i >= s.length()) return false;
        int c = s.codePointAt(i), end = i + Character.charCount(c);
        return Character.isLetterOrDigit(c) && (end == s.length() || s.charAt(end) == ' ');
    }

    /** The text without BETWEEN's characters at its ends. */
    private static String strip(String s) {
        int a = 0, b = s.length();
        while (a < b && BETWEEN.indexOf(s.charAt(a)) >= 0) a++;
        while (b > a && BETWEEN.indexOf(s.charAt(b - 1)) >= 0) b--;
        return s.substring(a, b);
    }

    /** A line break other than \n (CR LF is a CR, then an LF: one blank line between, dropped). */
    static boolean otherBreak(char c) {
        return c == '\r' || c == '\u000b' || c == '\u000c' || c == '\u0085'
                || c == '\u2028' || c == '\u2029';
    }
}
