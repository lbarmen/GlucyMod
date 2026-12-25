package tk.glucodata.ng.mod.bthelper;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

/**
 * After an update of the helper (MY_PACKAGE_REPLACED, sent by the system only): if the old process died in the middle of
 * a restart cycle - after disable(), before enable() - Bluetooth is turned back on. Only when the cycle began within the
 * last 2 minutes and Bluetooth is off now; Bluetooth the person turned off long ago is left alone.
 */
public final class UpdateReceiver extends BroadcastReceiver {

    private static final long RECENT_MS = 2 * 60_000L;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) return;
        SharedPreferences p = context.getSharedPreferences(RestartService.PREFS, Context.MODE_PRIVATE);
        long at = p.getLong(RestartService.K_CYCLE_AT, 0L);
        if (at == 0L) return;
        p.edit().remove(RestartService.K_CYCLE_AT).commit();
        long age = System.currentTimeMillis() - at;
        if (age < 0 || age > RECENT_MS) return;
        try {
            BluetoothManager bm = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter a = bm == null ? null : bm.getAdapter();
            if (a != null && a.getState() == BluetoothAdapter.STATE_OFF) {
                boolean on = a.enable();
                Log.println(Log.INFO, "ModBtHelper", "after the update: a cycle was cut " + age + " ms ago, enable() " + on);
            }
        } catch (Throwable t) {
            Log.println(Log.WARN, "ModBtHelper", "after the update: enable() failed (" + t.getClass().getSimpleName() + ")");
        }
    }
}
