package android.os;

public final class Looper {
    private static final Looper sMain = new Looper();

    private Looper() {}

    public static Looper getMainLooper() {
        return sMain;
    }
}
