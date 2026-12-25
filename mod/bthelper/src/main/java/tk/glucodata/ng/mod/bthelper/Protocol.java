package tk.glucodata.ng.mod.bthelper;

import android.os.IBinder;

/**
 * The helper's binder protocol. JugglucoNGmod keeps the same numbers in
 * Common/src/mobile/java/tk/glucodata/mod/pumpbt/ModBtHelperRules.kt: change both together, and never reuse an old
 * number for something else (an older JugglucoNGmod may meet a newer helper and the other way round).
 *
 * Every call: the interface token {@link #DESCRIPTOR}, nothing else. Every reply starts with an answer code.
 * RESTART: the answer only - the off-and-on cycle runs on afterwards. STATUS: {@link #OK}, then one long[]:
 * [format, versionCode, running (0/1), n, n records of {@link #RECORD_LONGS} longs each, newest first]; a record is
 * [request time (wall clock, ms), disable() (1 true, 0 false, -1 not called), off after ms (-1 never), enable() (as
 * disable), on after ms (-1 never), outcome]. A new layout gets a new format number.
 */
final class Protocol {
    private Protocol() {}

    static final String DESCRIPTOR = "tk.glucodata.ng.mod.bthelper.IRestart";

    static final int CODE_RESTART = IBinder.FIRST_CALL_TRANSACTION;      // 1
    static final int CODE_STATUS = IBinder.FIRST_CALL_TRANSACTION + 1;   // 2

    // answers
    static final int OK = 0;               // RESTART: accepted, the cycle runs; STATUS: the long[] follows
    static final int BUSY = 1;             // a cycle is running already, or Bluetooth is turning on or off
    static final int DISABLE_REFUSED = 2;  // BluetoothAdapter.disable() returned false
    static final int NO_BLUETOOTH = 3;     // no Bluetooth adapter
    static final int WAS_OFF = 4;          // Bluetooth was off before the request: left off
    static final int NOT_OURS = 5;         // the caller is signed with another key: nothing done

    // outcomes of one cycle
    static final int RUNNING = 0;
    static final int DONE_OK = 1;          // off and on again
    static final int NOT_OFF = 2;          // not off within 15 s (enable() is called anyway)
    static final int NOT_ON = 3;           // off, but not on again within 15 s
    static final int REFUSED = 4;          // disable() returned false
    static final int ENABLE_REFUSED = 5;   // enable() returned false

    static final int STATUS_FORMAT = 1;
    static final int RECORD_LONGS = 6;
    static final int MAX_RECORDS = 10;

    static final long WAIT_OFF_MS = 15_000L;
    static final long WAIT_ON_MS = 15_000L;
    static final long POLL_MS = 100L;
    static final long WAKE_MS = 40_000L;
}
