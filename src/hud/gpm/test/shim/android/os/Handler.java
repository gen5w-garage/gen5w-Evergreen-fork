package android.os;

public class Handler {
    public Handler() {}

    public Handler(Looper looper) {}

    public boolean post(Runnable r) {
        if (r != null) {
            r.run();
        }
        return true;
    }

    public boolean postDelayed(Runnable r, long delayMillis) {
        return true;
    }

    public void removeCallbacks(Runnable r) {}

    public void removeCallbacksAndMessages(Object token) {}

    public boolean sendMessage(Message m) {
        return true;
    }
}
