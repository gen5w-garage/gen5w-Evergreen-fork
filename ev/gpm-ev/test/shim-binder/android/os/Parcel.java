package android.os;

import java.util.ArrayList;

/**
 * Host stand-in for android.os.Parcel, for BcmReplyTest: values in order, read back as the real one
 * does past the end (an int is 0) and with a wrong array length (readByteArray throws).
 */
public final class Parcel {
    private final ArrayList<Object> values = new ArrayList<Object>();
    private int position;

    public static Parcel obtain() { return new Parcel(); }
    public void recycle() { }
    public void setDataPosition(int p) { position = p; }
    public int dataAvail() { return values.size() - position; }
    private Object next() { return position < values.size() ? values.get(position++) : null; }

    public void writeInterfaceToken(String t) { values.add(t); }
    public void enforceInterface(String t) {
        if (!t.equals(next())) throw new SecurityException("Binder invocation to an incorrect interface");
    }
    public void writeInt(int v) { values.add(Integer.valueOf(v)); }
    public int readInt() { Object o = next(); return o == null ? 0 : ((Integer) o).intValue(); }
    public void writeNoException() { writeInt(0); }
    public void readException() { if (readInt() != 0) throw new RuntimeException("exception in the reply"); }

    public void writeByteArray(byte[] b) {
        writeInt(b == null ? -1 : b.length);
        for (int i = 0; b != null && i < b.length; i++) values.add(Byte.valueOf(b[i]));
    }
    public void readByteArray(byte[] into) {
        int n = readInt();
        if (n < 0 || n != into.length) throw new RuntimeException("bad array lengths");
        for (int i = 0; i < n; i++) into[i] = ((Byte) next()).byteValue();
    }
}
