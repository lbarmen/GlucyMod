package tk.glucodata.mod.pumpbt.ble

import tk.glucodata.mod.pumpbt.ModBtHelperRules

/**
 * JugglucoNGmod, pump over Bluetooth (build 46): the paired pump's real connection to our GATT server, kept on disk so
 * that a new process of the app (or our server opened anew) counts from it. 17.12: the process ended twice within
 * 10 s; the third one got "connected" for the pump that had connected to the second one 4.5 s before, counted the 30 s
 * of Android from that moment, and the Bluetooth helper's restart came 29.5 s after the real connection - Android
 * erased the pairing at 30.55 s.
 *
 * [connectedAtMs] - elapsedRealtime of the connection; [boot] - Settings.Global.BOOT_COUNT then (-1: not known);
 * [secured] - the link was secured (encryption on, or the pump subscribed to SAKE) while a process watched it (only for
 * the journal: a link secured in an earlier process is counted from now, as before build 46 - its SAKE session lived in
 * the memory of that process, and the restart at 25 s is what helps a link "alive but dead").
 */
internal data class PumpServerLink(val address: String, val connectedAtMs: Long, val boot: Int, val secured: Boolean)

/** Pure rules of [PumpServerLink]: whether a "connected" reports an earlier link, what it counts from, what is written. */
internal object PumpServerLinkRules {

    /**
     * After our server opens, "connected" of links that were there before comes at once (17.12: 10 ms after the open,
     * before our SAKE service was added); later than this after the open nothing counts as such a link, even when our
     * services never got added.
     */
    const val EARLIER_LINK_WINDOW_MS = 2_000L

    /**
     * The "connected" of a link that was there before our server opened: the device was listed connected just before
     * the open ([preListed]) or the report came before our first service was added ([opening]) - and in either case
     * within [EARLIER_LINK_WINDOW_MS] of the open ([sinceOpenMs]; negative or null - no open seen).
     */
    fun earlierLink(preListed: Boolean, opening: Boolean, sinceOpenMs: Long?): Boolean =
        (preListed || opening) && sinceOpenMs != null && sinceOpenMs in 0..EARLIER_LINK_WINDOW_MS

    enum class Kind {
        /** The record of this link: counted from its real connection. */
        KEPT,

        /** The record says the link was secured earlier: counted from now, as before build 46. */
        SECURED_EARLIER,

        /** No usable record: counted from now. */
        NOW,
    }

    /** [fromMs] - the connection time to count from (elapsedRealtime); [ageMs] - the record's age; [why] - for [Kind.NOW]. */
    data class Count(val fromMs: Long, val kind: Kind, val ageMs: Long?, val why: String?)

    /**
     * The paired pump at [address] was connected before our server opened: the [record] only read, never written here
     * (a third process in a row must not overwrite the real moment). While no process of the app runs, our
     * advertisement is off and the pump cannot open a new link - a link found connected is the one the last process
     * saw. The same device and boot ([boot]), a time not ahead of [nowMs], not secured and less than
     * [ModBtHelperRules.BOND_ERASE_MS] ago - from the recorded moment; else from now.
     */
    fun earlierConnection(record: PumpServerLink?, address: String, nowMs: Long, boot: Int): Count {
        if (record == null) return Count(nowMs, Kind.NOW, null, "no record")
        if (!record.address.equals(address, ignoreCase = true)) return Count(nowMs, Kind.NOW, null, "a record of another device")
        if (record.boot != boot) return Count(nowMs, Kind.NOW, null, "a record of another boot")
        val age = nowMs - record.connectedAtMs
        if (age < 0) return Count(nowMs, Kind.NOW, age, "a record ahead of the phone's clock")
        if (record.secured) return Count(nowMs, Kind.SECURED_EARLIER, age, null)
        if (age < ModBtHelperRules.BOND_ERASE_MS) return Count(record.connectedAtMs, Kind.KEPT, age, null)
        return Count(nowMs, Kind.NOW, age, "a record $age ms old")
    }

    /**
     * What a "connected" of a device on our server does: [fromMs] goes into the link's connection times, [write] - a
     * new record of a new link, [count] - the decision for an earlier link (its journal line); null - none.
     */
    data class Connected(val fromMs: Long, val write: PumpServerLink?, val count: Count?)

    /**
     * A first "connected" of [address] ([earlier] - [earlierLink]); [pumpBonded] - the paired pump, bonded. A new link
     * of the paired pump writes its record anew (not secured); an earlier link only reads it; any other device counts
     * from now, nothing written.
     */
    fun connected(earlier: Boolean, pumpBonded: Boolean, record: PumpServerLink?, address: String, nowMs: Long, boot: Int): Connected =
        when {
            !pumpBonded -> Connected(nowMs, null, null)
            earlier -> earlierConnection(record, address, nowMs, boot).let { Connected(it.fromMs, null, it) }
            else -> Connected(nowMs, PumpServerLink(address, nowMs, boot, secured = false), null)
        }

    /** The journal line of an earlier link of the device [tag] (address only in the detailed journal). */
    fun line(tag: String, c: Count): String {
        val head = "GATT server: $tag was connected before our server opened - "
        return head + when (c.kind) {
            Kind.KEPT -> "counted from its connection ${c.ageMs} ms ago (record)"
            Kind.SECURED_EARLIER -> "secured earlier (connected ${c.ageMs} ms ago) - counted from now, as before"
            Kind.NOW -> "${c.why}, counted from now"
        }
    }

    /**
     * The record after the current link of [address] (connected at [connectedAtMs]) got secured: written anew for this
     * link, whatever an older record of the same address held; null - the same record is there already.
     */
    fun securedRecord(record: PumpServerLink?, address: String, connectedAtMs: Long, boot: Int): PumpServerLink? =
        PumpServerLink(address, connectedAtMs, boot, secured = true).takeIf { it != record }

    /** The record is dropped when [address] left or lost its bond (null - Bluetooth off or the link stopped: every link). */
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
    /** A first "connected" of [address] on our server: [PumpServerLinkRules.connected], its record written when new. */
    fun connected(earlier: Boolean, pumpBonded: Boolean, address: String, nowMs: Long): PumpServerLinkRules.Connected {
        val c = PumpServerLinkRules.connected(earlier, pumpBonded, if (pumpBonded && earlier) read() else null, address, nowMs, boot())
        c.write?.let(write)
        return c
    }

    /** The pump's current link (connected at [connectedAtMs]) got secured. */
    fun secured(address: String, connectedAtMs: Long) {
        PumpServerLinkRules.securedRecord(read(), address, connectedAtMs, boot())?.let(write)
    }

    /** [address] left our server or lost its bond; null - Bluetooth off or the link stopped. */
    fun gone(address: String?) {
        if (PumpServerLinkRules.dropsRecord(read(), address)) write(null)
    }
}
