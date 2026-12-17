package tk.glucodata.mod.pumpbt.ble

import tk.glucodata.mod.pumpbt.ModBtHelperRules

/**
 * JugglucoNGmod, pump over Bluetooth (build 46): the paired pump's real connection to our GATT server, kept on disk so
 * that a new process of the app counts from it. 17.12: the process ended twice within 10 s; the third one got
 * "connected" for the pump that had connected to the second one 4.5 s before, counted the 30 s of Android from that
 * moment, and the Bluetooth helper's restart came 29.5 s after the real connection - Android erased the pairing at
 * 30.55 s.
 *
 * [connectedAtMs] - elapsedRealtime of the connection; [boot] - Settings.Global.BOOT_COUNT then (-1: not known);
 * [secured] - the link was secured (encryption on, or the pump subscribed to SAKE) while a process watched it.
 */
internal data class PumpServerLink(val address: String, val connectedAtMs: Long, val boot: Int, val secured: Boolean)

/** Pure rules of [PumpServerLink]: what a "connected" of a link that was there before our server opened counts from. */
internal object PumpServerLinkRules {

    enum class Kind {
        /** The record of this link: counted from its real connection. */
        KEPT,

        /** The record says the link was secured before the restart: no automatic restart needed. */
        SECURED,

        /** No usable record: counted from now (as before build 46). */
        NOW,
    }

    /** [fromMs] - the connection time to count from (elapsedRealtime); [ageMs] - the record's age; [why] - for [Kind.NOW]. */
    data class Count(val fromMs: Long, val kind: Kind, val ageMs: Long?, val why: String?)

    /**
     * The paired pump at [address] was connected before our server opened (Android reports such links as "connected"
     * when a server opens): the [record] only read, never written here. While no process of the app runs, our
     * advertisement is off and the pump cannot open a new link - a link found connected is the one the last process
     * saw, so its record holds. The same device and boot ([boot]) and a time not ahead of [nowMs]: secured - counted
     * as secured; less than [ModBtHelperRules.BOND_ERASE_MS] ago - from the recorded moment; else from now.
     */
    fun alreadyConnected(record: PumpServerLink?, address: String, nowMs: Long, boot: Int): Count {
        if (record == null) return Count(nowMs, Kind.NOW, null, "no record")
        if (!record.address.equals(address, ignoreCase = true)) return Count(nowMs, Kind.NOW, null, "the record is of another device")
        if (record.boot != boot) return Count(nowMs, Kind.NOW, null, "the record is of another boot")
        val age = nowMs - record.connectedAtMs
        if (age < 0) return Count(nowMs, Kind.NOW, age, "the record lies ahead of the phone's clock")
        if (record.secured) return Count(record.connectedAtMs, Kind.SECURED, age, null)
        if (age < ModBtHelperRules.BOND_ERASE_MS) return Count(record.connectedAtMs, Kind.KEPT, age, null)
        return Count(nowMs, Kind.NOW, age, "the record is $age ms old")
    }

    /** The journal line of [alreadyConnected] for the device [tag] (address only in the detailed journal). */
    fun line(tag: String, c: Count): String {
        val head = "GATT server: $tag was connected before our server opened - "
        return head + when (c.kind) {
            Kind.KEPT -> "counted from its connection ${c.ageMs} ms ago (kept across the app restart)"
            Kind.SECURED -> "secured before the app restart (connected ${c.ageMs} ms ago): no automatic restart needed"
            Kind.NOW -> "no usable record (${c.why}), counted from now"
        }
    }

    /** The record after the link of [address] (connected at [connectedAtMs]) got secured; null - nothing to write. */
    fun securedRecord(record: PumpServerLink?, address: String, connectedAtMs: Long, boot: Int): PumpServerLink? = when {
        record != null && record.address.equals(address, ignoreCase = true) -> if (record.secured) null else record.copy(secured = true)
        else -> PumpServerLink(address, connectedAtMs, boot, secured = true)
    }

    /** The record is dropped when [address] left (null - our server closed: every link). */
    fun dropsRecord(record: PumpServerLink?, address: String?): Boolean =
        record != null && (address == null || record.address.equals(address, ignoreCase = true))
}

/**
 * The record of [PumpServerLink] behind the link (main thread): written at once ([write] is on disk before it returns:
 * 17.12 the second process lived about 7 s after the pump connected).
 */
internal class PumpServerLinkKeeper(
    private val read: () -> PumpServerLink?,
    private val write: (PumpServerLink?) -> Unit,
    private val boot: () -> Int,
) {
    /** A new link of the paired pump at [nowMs]: the record is made anew, not secured. */
    fun connected(address: String, nowMs: Long) {
        write(PumpServerLink(address, nowMs, boot(), secured = false))
    }

    /** A link there before our server opened: the record only read. */
    fun alreadyConnected(address: String, nowMs: Long): PumpServerLinkRules.Count =
        PumpServerLinkRules.alreadyConnected(read(), address, nowMs, boot())

    /** The pump's link got secured. */
    fun secured(address: String, connectedAtMs: Long) {
        PumpServerLinkRules.securedRecord(read(), address, connectedAtMs, boot())?.let(write)
    }

    /** [address] left our server ("disconnected"); null - our server closed (Bluetooth off, link stopped). */
    fun gone(address: String?) {
        if (PumpServerLinkRules.dropsRecord(read(), address)) write(null)
    }
}
