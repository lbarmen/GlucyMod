package tk.glucodata.mod.pumpbt

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import tk.glucodata.mod.aod.ModAodMarks
import tk.glucodata.mod.carelink.PumpSourceSwitch

/**
 * JugglucoNGmod, build 48 (the owner, 25.12): whether the pump needs the person's hands now - the red "!" at the pump's
 * data on the AOD ([ModAodMarks.pumpNeedsHands]). Three causes, each of which leaves the pump without a link until
 * somebody does something: the call to restart Bluetooth ([PumpFrontCall.calling], its sound paused or not), the lost
 * pairing, and Bluetooth off for [BT_OFF_MS]. Anything that mends itself (the pump out of reach, the helper at work) is
 * not here: a mark that is often there is not looked at.
 */
internal object PumpHands {

    /** Bluetooth off for this long is not a restart (it takes seconds) and not a slip of the finger. */
    const val BT_OFF_MS = 90_000L

    // tests put their own
    @Volatile internal var elapsed: () -> Long = { SystemClock.elapsedRealtime() }
    @Volatile internal var bluetoothOff: (Context) -> Boolean = ::offByAdapter

    /** Since when (elapsedRealtime) Bluetooth is seen off in this process; null - on. */
    private var offSince: Long? = null
    private var receiver: BroadcastReceiver? = null

    /** [btOffForMs] - how long Bluetooth has been off, null - it is on. */
    fun needed(sourceOn: Boolean, calling: Boolean, bondLost: Boolean, btOffForMs: Long?): Boolean =
        sourceOn && (calling || bondLost || (btOffForMs != null && btOffForMs >= BT_OFF_MS))

    /**
     * Once per process, where the pump source starts: the AOD asks from now on. Bluetooth off already - counted from
     * now, what was before this process is not known.
     */
    @Synchronized
    fun start(context: Context) {
        if (receiver != null) return
        val app = context.applicationContext
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) btOffForMs(app)
            }
        }
        try {
            // a system broadcast, registered like upstream's receivers
            app.registerReceiver(r, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        } catch (t: Throwable) {
            // without it a restart between two looks of the AOD is not seen, and that is all
            PumpBtLog.w("Bluetooth state not followed for the AOD mark (${t.javaClass.simpleName})")
        }
        receiver = r
        btOffForMs(app)
        ModAodMarks.pumpNeedsHands = { now(app) }
    }

    /** Asked by the AOD at every refresh; any thread. */
    fun now(app: Context): Boolean {
        val off = btOffForMs(app)
        return needed(PumpSourceSwitch.bluetoothOn(app), PumpFrontCall.calling, PumpBtSource.state.value.bondLost, off)
    }

    /** Looks at Bluetooth and keeps since when it is off. */
    @Synchronized
    private fun btOffForMs(app: Context): Long? {
        if (!bluetoothOff(app)) {
            offSince = null
            return null
        }
        val e = elapsed()
        val since = offSince ?: e.also { offSince = it }
        return e - since
    }

    /** No adapter or no answer - not "off": there is nothing for the person to turn on. */
    private fun offByAdapter(app: Context): Boolean = try {
        (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.let { !it.isEnabled } ?: false
    } catch (_: Throwable) {
        false
    }

    @Synchronized
    internal fun resetForTest() {
        elapsed = { SystemClock.elapsedRealtime() }
        bluetoothOff = ::offByAdapter
        offSince = null
        if (receiver != null) ModAodMarks.pumpNeedsHands = null
        receiver = null
    }
}
