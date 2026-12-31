package com.hkmc.bcm;

/** Stand-in for the car's interface class, for BcmReplyTest: only the numbers of the calls it makes. */
public interface IBCMListener {
    abstract class Stub {
        static final int TRANSACTION_onDriveModeChanged = 0x11;
        static final int TRANSACTION_onDigitalKeyDataChanged = 0x25;
        static final int TRANSACTION_onModemInfoChanged = 0x27;
    }
}
