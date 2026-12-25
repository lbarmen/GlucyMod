package tk.glucodata.ng.mod.bthelper;

import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.Parcel;
import android.os.PowerManager;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * The helper's only component. JugglucoNGmod binds it (explicit component) and calls {@link Protocol#CODE_RESTART}
 * or {@link Protocol#CODE_STATUS}. Every call first compares the caller's signature with the helper's own
 * ({@link PackageManager#checkSignatures(int, int)}); another key gets {@link Protocol#NOT_OURS} and nothing happens.
 *
 * RESTART answers at once; the cycle - disable(), wait for STATE_OFF (polled every 100 ms, at most 15 s), enable(),
 * wait for STATE_ON (at most 15 s) - runs on its own thread under a partial wake lock of at most 40 s. Bluetooth that
 * was off before the request is left off. The last {@link Protocol#MAX_RECORDS} cycles are kept in the helper's own
 * preferences for STATUS. No address, name or other data of any device is read or kept.
 */
public final class RestartService extends Service {

    private static final String TAG = "ModBtHelper";
    static final String PREFS = "restarts";
    private static final String K_RECORDS = "records";
    /** Wall-clock start of a cycle that has not ended yet (UpdateReceiver). */
    static final String K_CYCLE_AT = "cycle_at";

    private static final Object LOCK = new Object();
    // process-wide: one cycle at a time, whichever binding asked
    private static boolean running;

    private final Binder binder = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code != Protocol.CODE_RESTART && code != Protocol.CODE_STATUS) {
                return super.onTransact(code, data, reply, flags);
            }
            int caller = Binder.getCallingUid();
            if (!ours(caller)) {
                Log.println(Log.WARN, TAG, "call refused: caller uid " + caller + " has another signature");
                if (reply != null) reply.writeInt(Protocol.NOT_OURS);
                return true;
            }
            data.enforceInterface(Protocol.DESCRIPTOR);
            long token = Binder.clearCallingIdentity();
            try {
                if (code == Protocol.CODE_RESTART) {
                    int answer = restart();
                    if (reply != null) reply.writeInt(answer);
                } else if (reply != null) {
                    reply.writeInt(Protocol.OK);
                    reply.writeLongArray(status());
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
            return true;
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    /** The caller is signed exactly like this helper (JugglucoNGmod of the same key). */
    private boolean ours(int uid) {
        try {
            return getPackageManager().checkSignatures(uid, Process.myUid()) == PackageManager.SIGNATURE_MATCH;
        } catch (Throwable t) {
            return false;
        }
    }

    private BluetoothAdapter adapter() {
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        return bm == null ? null : bm.getAdapter();
    }

    /** RESTART: starts the cycle or says why not. Never blocks longer than disable() itself. */
    private int restart() {
        final BluetoothAdapter a = adapter();
        if (a == null) return Protocol.NO_BLUETOOTH;
        synchronized (LOCK) {
            if (running) return Protocol.BUSY;
            int state = a.getState();
            if (state == BluetoothAdapter.STATE_OFF) return Protocol.WAS_OFF;
            if (state != BluetoothAdapter.STATE_ON) return Protocol.BUSY;
            final long at = System.currentTimeMillis();
            final long t0 = SystemClock.elapsedRealtime();
            // the cycle mark: if this process dies before enable() (an update of the helper, ...), UpdateReceiver turns
            // Bluetooth back on after the update (critic 05.12)
            prefs().edit().putLong(K_CYCLE_AT, at).commit();
            boolean off;
            try {
                off = a.disable();
            } catch (Throwable t) {
                Log.println(Log.WARN, TAG, "disable() failed (" + t.getClass().getSimpleName() + ")");
                off = false;
            }
            if (!off) {
                prefs().edit().remove(K_CYCLE_AT).commit();
                record(new long[]{at, 0, -1, -1, -1, Protocol.REFUSED});
                Log.println(Log.WARN, TAG, "disable() refused");
                return Protocol.DISABLE_REFUSED;
            }
            running = true;
            Thread thread = new Thread(() -> cycle(a, at, t0), "ModBtHelperRestart");
            thread.start();
            return Protocol.OK;
        }
    }

    /** The rest of the cycle after disable() returned true. Always ends with running = false. */
    private void cycle(BluetoothAdapter a, long at, long t0) {
        PowerManager.WakeLock wake = null;
        long offAfter = -1;
        long onAfter = -1;
        int enable = -1;
        int outcome;
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JugglucoNGmodHelper:restart");
                wake.setReferenceCounted(false);
                wake.acquire(Protocol.WAKE_MS);
            }
            offAfter = waitFor(a, BluetoothAdapter.STATE_OFF, t0, Protocol.WAIT_OFF_MS);
            // also when it did not go off in time: Bluetooth must not be left half off
            try {
                enable = a.enable() ? 1 : 0;
            } catch (Throwable t) {
                Log.println(Log.WARN, TAG, "enable() failed (" + t.getClass().getSimpleName() + ")");
                enable = 0;
            }
            // on after - from the request too; its own 15 s count from enable()
            if (enable == 1) {
                onAfter = waitFor(a, BluetoothAdapter.STATE_ON, t0, SystemClock.elapsedRealtime() - t0 + Protocol.WAIT_ON_MS);
            }
            if (offAfter < 0) outcome = Protocol.NOT_OFF;
            else if (enable != 1) outcome = Protocol.ENABLE_REFUSED;
            else if (onAfter < 0) outcome = Protocol.NOT_ON;
            else outcome = Protocol.DONE_OK;
        } catch (Throwable t) {
            Log.println(Log.WARN, TAG, "restart cycle failed (" + t.getClass().getSimpleName() + ")");
            outcome = offAfter < 0 ? Protocol.NOT_OFF : Protocol.NOT_ON;
        }
        prefs().edit().remove(K_CYCLE_AT).commit();
        record(new long[]{at, 1, offAfter, enable, onAfter, outcome});
        Log.println(Log.INFO, TAG, "restart: outcome " + outcome + ", off after " + offAfter + " ms, on after " + onAfter + " ms");
        synchronized (LOCK) {
            running = false;
        }
        if (wake != null) {
            try {
                wake.release();
            } catch (Throwable ignored) {
            }
        }
    }

    /** ms from [t0] until [a] reaches [state], polled every 100 ms; -1 - not within [limitMs]. */
    private static long waitFor(BluetoothAdapter a, int state, long t0, long limitMs) {
        while (true) {
            long now = SystemClock.elapsedRealtime();
            if (a.getState() == state) return now - t0;
            if (now - t0 >= limitMs) return -1;
            SystemClock.sleep(Protocol.POLL_MS);
        }
    }

    // ---- the last cycles, newest first ----

    private void record(long[] r) {
        synchronized (LOCK) {
            List<long[]> list = records();
            list.add(0, r);
            while (list.size() > Protocol.MAX_RECORDS) list.remove(list.size() - 1);
            StringBuilder sb = new StringBuilder();
            for (long[] x : list) {
                if (sb.length() > 0) sb.append(';');
                for (int i = 0; i < x.length; i++) {
                    if (i > 0) sb.append(',');
                    sb.append(x[i]);
                }
            }
            prefs().edit().putString(K_RECORDS, sb.toString()).commit();
        }
    }

    private List<long[]> records() {
        List<long[]> out = new ArrayList<>();
        String s = prefs().getString(K_RECORDS, "");
        if (s == null || s.isEmpty()) return out;
        for (String part : s.split(";")) {
            String[] f = part.split(",");
            if (f.length != Protocol.RECORD_LONGS) continue;
            long[] r = new long[Protocol.RECORD_LONGS];
            try {
                for (int i = 0; i < r.length; i++) r[i] = Long.parseLong(f[i]);
            } catch (NumberFormatException e) {
                continue;
            }
            out.add(r);
        }
        return out;
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** STATUS: [format, versionCode, running, n, records...] (Protocol). */
    private long[] status() {
        List<long[]> list;
        boolean now;
        synchronized (LOCK) {
            list = records();
            now = running;
        }
        long[] out = new long[4 + list.size() * Protocol.RECORD_LONGS];
        out[0] = Protocol.STATUS_FORMAT;
        out[1] = versionCode();
        out[2] = now ? 1 : 0;
        out[3] = list.size();
        int i = 4;
        for (long[] r : list) {
            System.arraycopy(r, 0, out, i, Protocol.RECORD_LONGS);
            i += Protocol.RECORD_LONGS;
        }
        return out;
    }

    @SuppressWarnings("deprecation")
    private long versionCode() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
        } catch (Throwable t) {
            return -1;
        }
    }
}
