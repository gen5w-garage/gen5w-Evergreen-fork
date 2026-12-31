package com.google.android.projection.protocol;

import android.os.IBinder;
import android.os.Parcel;

/**
 * The body control service's calls to EvCar's listener, made and read back as its own proxy does.
 * Two of them have an out byte array: only its length is sent, and an array of that length must
 * come back, else readByteArray throws inside the service.
 */
public final class BcmReplyTest {
    private static final String LISTENER = "com.hkmc.bcm.IBCMListener";

    public static void main(String[] a) throws Exception {
        // As at the first use: looks the calls' numbers up (there is no service here to register with)
        check(EvCar.driveMode() == -1, "no drive mode before a call");
        EvCar.BcmListener listener = new EvCar.BcmListener();
        int pass = 0;
        for (int code : new int[] {0x25, 0x27}) {
            for (int length : new int[] {0, 1, 8, 255, 4096}) {
                byte[] out = new byte[length];
                java.util.Arrays.fill(out, (byte) 7);
                Parcel reply = call(listener, code, length);
                reply.readByteArray(out);
                for (byte b : out) check(b == 0, "code " + code + ": zeroed");
                check(reply.dataAvail() == 0, "code " + code + ": nothing after the array");
                pass++;
            }
            // no array at all: the service's own stub answers -1 too
            check(call(listener, code, -1).readInt() == -1, "code " + code + ": no array for none");
            pass++;
        }
        // every other call: acknowledged, and nothing more in the reply
        for (int code = 1; code <= 0x40; code++) {
            if (code == 0x25 || code == 0x27) continue;
            check(call(listener, code, 2).dataAvail() == 0, "code " + code + ": an empty reply");
            pass++;
        }
        check(EvCar.driveMode() == 2, "the drive mode is still read");
        pass++;
        // one-way (no reply), and a call from another interface
        Parcel data = Parcel.obtain();
        data.writeInterfaceToken(LISTENER);
        data.writeInt(8);
        check(listener.transact(0x25, data, null, IBinder.FLAG_ONEWAY), "one-way");
        pass++;
        data = Parcel.obtain();
        data.writeInterfaceToken("other");
        data.writeInt(8);
        check(!listener.transact(0x25, data, Parcel.obtain(), 0), "another interface is refused");
        pass++;
        System.out.println("BcmReplyTest: " + pass + " passed");
    }

    /** What the service's proxy does: the token, one int (a value, or the out array's length), then the reply's exception code. */
    private static Parcel call(EvCar.BcmListener listener, int code, int value) throws Exception {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        data.writeInterfaceToken(LISTENER);
        data.writeInt(value);
        check(listener.transact(code, data, reply, 0), "code " + code + ": handled");
        reply.readException();
        return reply;
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
