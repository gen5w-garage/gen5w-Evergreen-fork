package android.os;

/** Host stand-in for android.os.Binder, for BcmReplyTest: transact hands over to onTransact in the same thread. */
public class Binder implements IBinder {
    public final boolean transact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        data.setDataPosition(0);
        boolean handled = onTransact(code, data, reply, flags);
        if (reply != null) reply.setDataPosition(0);
        return handled;
    }
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException { return false; }
    public String getInterfaceDescriptor() { return null; }
    public boolean pingBinder() { return true; }
    public boolean isBinderAlive() { return true; }
    public IInterface queryLocalInterface(String d) { return null; }
    public void dump(java.io.FileDescriptor fd, String[] args) { }
    public void dumpAsync(java.io.FileDescriptor fd, String[] args) { }
    public void linkToDeath(IBinder.DeathRecipient r, int flags) { }
    public boolean unlinkToDeath(IBinder.DeathRecipient r, int flags) { return true; }
}
