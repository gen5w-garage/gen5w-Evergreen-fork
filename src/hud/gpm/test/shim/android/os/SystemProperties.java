package android.os;

import java.util.HashMap;
import java.util.Map;

/** The car's hidden SystemProperties, with values the test sets. */
public final class SystemProperties {
    private static final Map<String, String> sValues = new HashMap<String, String>();

    private SystemProperties() {}

    public static synchronized String get(String key, String def) {
        String v = sValues.get(key);
        return v != null ? v : def;
    }

    /** As the car's: sets it (the test reads it back with get). */
    public static synchronized void set(String key, String value) {
        sValues.put(key, value == null ? "" : value);
    }

    /** null removes the property. */
    public static synchronized void setForTest(String key, String value) {
        if (value == null) {
            sValues.remove(key);
        } else {
            sValues.put(key, value);
        }
    }

    public static synchronized void clearForTest() {
        sValues.clear();
    }
}
