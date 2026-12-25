package tk.glucodata.mod.pumpbt.ble

import tk.glucodata.mod.pumpbt.PumpBtNameVariant
import tk.glucodata.mod.pumpbt.PumpBtStage
import tk.glucodata.mod.pumpbt.core.HistoryRead
import tk.glucodata.mod.pumpbt.core.HistoryReadStatus
import tk.glucodata.mod.pumpbt.core.PumpUuid
import tk.glucodata.mod.pumpbt.core.RawHistoryRecord
import tk.glucodata.mod.pumpbt.core.StatusReaderOpcode
import tk.glucodata.mod.pumpbt.core.WriteRequest
import tk.glucodata.mod.pumpbt.core.bytesOf
import tk.glucodata.mod.pumpbt.core.le32
import java.util.UUID

/**
 * JugglucoNGmod, pump over Bluetooth (trial): the link's decisions as plain functions (tested without Android).
 *
 * - Which device is the pump: Android's GATT server callback reports every device connected to the phone - also the
 *   Sibionics sensor JugglucoNG connects to itself. A connection alone is not the pump; the pump is the device that
 *   reads our device information (service 0x0900) or writes to SAKE (its CCCD or the port).
 * - The phone never starts a connection to the pump: the GATT client may only attach to a pump that is connected to
 *   our GATT server right now.
 * - No dead ends: every failure drops the link and advertises again, with a pause growing to a minute.
 * - History: read from the number the history memory gives, in pages, up to the newest; the result is reported as it
 *   is (complete, gap, timed out, failed) - the link keeps no number.
 */
internal object PumpLinkRules {

    /** What a device did on our GATT server. */
    enum class ServerEvent { CONNECTED, DISCONNECTED, READ_DEVICE_INFO, READ_OTHER, WRITE_SAKE_PORT, WRITE_OTHER, WRITE_SAKE_CCCD, WRITE_OTHER_DESCRIPTOR }

    private val appDeviceInfo = PumpUuid.parse(PumpUuid.APP_DEVICE_INFO_SERVICE)
    private val sakePort = PumpUuid.parse(PumpUuid.SAKE_PORT)
    private val cccd = PumpUuid.parse(PumpUuid.CCCD)

    fun countsAsPump(event: ServerEvent): Boolean =
        event == ServerEvent.READ_DEVICE_INFO || event == ServerEvent.WRITE_SAKE_PORT || event == ServerEvent.WRITE_SAKE_CCCD

    /** A read request on a characteristic of service [service]. */
    fun classifyRead(service: UUID?): ServerEvent = if (service == appDeviceInfo) ServerEvent.READ_DEVICE_INFO else ServerEvent.READ_OTHER

    fun classifyWrite(characteristic: UUID): ServerEvent = if (characteristic == sakePort) ServerEvent.WRITE_SAKE_PORT else ServerEvent.WRITE_OTHER

    fun classifyDescriptorWrite(descriptor: UUID, characteristic: UUID?): ServerEvent =
        if (descriptor == cccd && characteristic == sakePort) ServerEvent.WRITE_SAKE_CCCD else ServerEvent.WRITE_OTHER_DESCRIPTOR

    /** Whether the GATT client may attach now. */
    enum class Attach(val text: String) {
        ALLOWED("the pump is connected to our GATT server"),
        NO_PUMP("no pump identified on our GATT server"),
        NOT_CONNECTED("the pump is not connected to our GATT server (the phone never starts a connection)"),
    }

    /** [serverConnected] - `BluetoothManager.getConnectionState(pump, GATT_SERVER) == STATE_CONNECTED`, right now. */
    fun clientAttach(pumpKnown: Boolean, serverConnected: Boolean): Attach = when {
        !pumpKnown -> Attach.NO_PUMP
        !serverConnected -> Attach.NOT_CONNECTED
        else -> Attach.ALLOWED
    }

    /** The client reported "connected": keep it only while the pump is still on our GATT server. */
    fun keepClientConnection(serverConnected: Boolean): Boolean = serverConnected

    /**
     * A bond change shown as the "pairing" stage: of the identified pump, or - before any device counts as the pump -
     * of a device on our GATT server while we advertise for pairing (Android bonds before the pump reads anything).
     */
    fun bondCountsAsPairing(device: String, pump: String?, onOurServer: Boolean, pairMode: Boolean): Boolean =
        if (pump != null) device == pump else pairMode && onOurServer

    /** What a device on our GATT server did to count as the pump. */
    enum class Claim {
        /** It already is the pump. */
        SAME,

        /** It becomes the pump. */
        TAKE,

        /** Another device is the pump and stays. */
        IGNORE,
    }

    /**
     * [device] read our device information ([bySake] false) or wrote to SAKE ([bySake] true). [known] - the device
     * that counts as the pump now, [knownBySake] - it has written to SAKE, [knownLinked] - it is still on our GATT
     * server. A SAKE writer overrides a device known only from reading 0x0900: only the pump writes to SAKE.
     */
    fun claim(known: String?, knownBySake: Boolean, knownLinked: Boolean, device: String, bySake: Boolean): Claim = when {
        known == null -> Claim.TAKE
        known == device -> Claim.SAME
        !knownLinked -> Claim.TAKE
        bySake && !knownBySake -> Claim.TAKE
        else -> Claim.IGNORE
    }

    /** What to do when a device left our GATT server or a pairing failed. */
    enum class Drop {
        NOTHING,

        /** The pump is gone: [PumpLink] handles it as a lost pump. */
        PUMP_LOST,

        /** No pump identified yet: the connection may have ended the advertisement - "stop + start" it again. */
        ADVERTISE_AGAIN,

        /** Another device left and the pump does not look connected: check again in [RECHECK_MS]. */
        RECHECK,
    }

    /**
     * "Disconnected" from the GATT server callback. [pumpKnown] - a device counts as the pump, [isPumpAddress] - the
     * callback's address is the pump's, [pumpStillLinked] - the pump is still on our GATT server (the address in a
     * callback may differ from the one the pump was identified by: random address before the bond, identity after).
     * Another device left and the pump looks gone: [Drop.RECHECK] - ask again in [RECHECK_MS] before calling it lost
     * (a false "not connected" at that moment would otherwise end a working session).
     */
    fun serverDisconnect(running: Boolean, pumpKnown: Boolean, isPumpAddress: Boolean, pumpStillLinked: Boolean): Drop = when {
        pumpKnown && isPumpAddress -> Drop.PUMP_LOST
        pumpKnown && !pumpStillLinked -> Drop.RECHECK
        pumpKnown -> Drop.NOTHING
        running -> Drop.ADVERTISE_AGAIN
        else -> Drop.NOTHING
    }

    /** After [Drop.RECHECK]: lost only when the same pump is still the pump and still not on our GATT server. */
    fun recheckLost(samePump: Boolean, stillLinked: Boolean): Boolean = samePump && !stillLinked

    const val RECHECK_MS = 1_000L

    /** Several drops in a row give one advertising restart, [ADVERTISE_AGAIN_DELAY_MS] after the last. */
    const val ADVERTISE_AGAIN_DELAY_MS = 500L

    /** A bond went from "bonding" to "none" (pairing refused or failed). */
    fun bondFailed(running: Boolean, pumpKnown: Boolean, wasBonding: Boolean, nowNone: Boolean): Drop =
        if (running && !pumpKnown && wasBonding && nowNone) Drop.ADVERTISE_AGAIN else Drop.NOTHING

    /**
     * The stage after a drop before the pump is identified: back from "pairing" / "pump connected" to advertising
     * only when the pairing failed ([pairingFailed]) or the device whose pairing the screen shows left
     * ([shownPairingDeviceLeft]); another device leaving does not change the stage. Null - keep.
     */
    fun stageAfterDrop(current: PumpBtStage, pairMode: Boolean, pairingFailed: Boolean, shownPairingDeviceLeft: Boolean): PumpBtStage? {
        if (!pairingFailed && !shownPairingDeviceLeft) return null
        return when (current) {
            PumpBtStage.PAIRING, PumpBtStage.PUMP_CONNECTED -> if (pairMode) PumpBtStage.ADVERTISING_PAIR else PumpBtStage.WAITING
            else -> null
        }
    }

    /**
     * A GATT command Android did not start (busy): try again while [attempt] (retries so far) is below [GATT_RETRIES].
     * After a command timed out ([sinceTimeoutMs] - since then) Android may still be busy with it: wait (retry every
     * [GATT_RETRY_MS]) up to [GATT_STALE_MAX_MS] instead of dropping the next command.
     */
    fun gattRetry(attempt: Int, sinceTimeoutMs: Long? = null): Boolean =
        if (sinceTimeoutMs != null) sinceTimeoutMs < GATT_STALE_MAX_MS else attempt < GATT_RETRIES

    const val GATT_RETRIES = 10
    const val GATT_RETRY_MS = 500L
    const val GATT_STALE_MAX_MS = 30_000L

    /** Notification failures written to the journal: the first and every 20th. */
    fun logNotifyFailure(failures: Int): Boolean = failures == 1 || (failures > 0 && failures % 20 == 0)

    /** Bonded devices named in the journal: only pump-like names (starts with "Pump", contains MiniMed or Medtronic). */
    fun pumpLikeName(name: String?): Boolean = name != null &&
        (name.startsWith("Pump", ignoreCase = true) || name.contains("MiniMed", ignoreCase = true) || name.contains("Medtronic", ignoreCase = true))

    /** The stage at the end of a read cycle: "connected, data read" only when the serial number was read on this link. */
    fun cycleDoneStage(serialRead: Boolean): PumpBtStage = if (serialRead) PumpBtStage.DATA_READ else PumpBtStage.READING

    enum class Advertising { PAIR, RECONNECT }

    /**
     * No advertising while stopped or once the pump is there; pairing (FE82) otherwise - also with another app's
     * server in front of ours ([foreignInFront]: there is no bond to lose, and the window asks to turn Bluetooth off and
     * on first); no reconnect advertisement (FE81) while another app's server lies in front of ours (build 17: the
     * paired pump would hang on it and Android would remove the bond); reconnect otherwise.
     */
    fun advertising(active: Boolean, pumpPresent: Boolean, pairMode: Boolean, foreignInFront: Boolean = false): Advertising? = when {
        !active || pumpPresent -> null
        pairMode -> Advertising.PAIR
        foreignInFront -> null
        else -> Advertising.RECONNECT
    }

    // MARK: - Another app's GATT server in front of ours (build 17)

    /**
     * Phone log of 28.11: on every connection of the paired pump Android asks it to encrypt the link (SMP Security
     * Request) and removes the bond when that does not happen within 30 s. Before encrypting, the pump reads the CCCDs
     * (0x2902) of all phone services from handle 1 up to the end of ours; a service of another app whose server does
     * not answer that read keeps the pump waiting past 30 s. An app cannot drop the link before that:
     * the SMP channel holds it 60 s and `BluetoothGattServer.cancelConnection` does nothing for an incoming connection.
     * Android gives a new service the handles right after the service with the largest start handle and never hands
     * out freed ranges again; on Android 14 (logcat 28.11) the first app service starts at 134.
     * 28.11: our SAKE got 134 after Bluetooth on, then 161 after our process restarted - behind another app's server at 157-160, and the pump hung.
     * So the paired pump is not called while another app's services may lie in front of ours.
     *
     * Why nothing is learned and "the pump came through once" does not count: on Android 14+ the first app service is
     * always 134 (AOSP; logcat 28.11), so there is nothing to learn. A server that answered the pump once may stay
     * silent later: on 28.11 the other app's process was alive in the background and did not answer - likely frozen
     * by Android as a cached app (a guess). So only the person's "call the pump anyway" lets the pump come with
     * another app in front, and only until the process ends (kept in memory, not in a file; cleared when Bluetooth
     * turns off and when the link stops). On Android 13 and older there is no protection: our handle is compared
     * with itself and always counts as clear.
     */
    enum class Front {
        /** Our SAKE is the first app service: nothing in front. */
        CLEAR,

        /** Services of another app lie in front, but the person told the app to call the pump anyway (in this process). */
        ACCEPTED,

        /** Services of another app lie in front: the paired pump is not called. */
        FOREIGN,
    }

    /**
     * Where our SAKE ([handle]) stands: [firstApp] - the first app service handle, [accepted] - our SAKE handle when
     * the person let the pump come anyway (in this process; null - not let).
     */
    fun front(handle: Int, firstApp: Int, accepted: Int?): Front = when {
        handle <= firstApp -> Front.CLEAR
        accepted != null && handle <= accepted -> Front.ACCEPTED
        else -> Front.FOREIGN
    }

    /** The first app service handle on Android 14 (logcat 28.11; LE Audio services at 40, 90, 130). */
    const val ANDROID14_FIRST_APP_HANDLE = 134

    /**
     * The first app service handle: 134 on Android 14+, else our own [handle] (nothing known - counted as clear: no
     * protection on Android 13 and older).
     */
    fun firstAppHandle(sdk: Int, handle: Int): Int = if (sdk >= 34) ANDROID14_FIRST_APP_HANDLE else handle

    /**
     * The first check again after a pause appears comes this soon: right after an update the services of our own old
     * process may still lie in front until the system removes them (a guess). [FRONT_RECHECK_MS] - for the next ones.
     */
    const val FRONT_FIRST_RECHECK_MS = 30_000L

    /**
     * With another app's server in front of ours the link opens its GATT server anew this often to check again (after
     * the first check). Build 19: every minute, not every 5 - the pause does not keep the pump away (it may connect
     * through Samsung's own connectable advertisement, phone 28.11 18:00), so the sooner the other server is seen gone,
     * the sooner the urgent notification goes and our advertising comes back. A check costs little: our services are
     * removed and added again within a second (they are the last ones, so they get the same handles back - phone
     * 28.11 17:59:42, 161 again), never while the pump is connected to our server, pairing or while our services are
     * being added. Accepted risk (critic of build 19, N6): for about a second a minute our services are not there; a
     * pump connecting just then sees only the other app's services - it would hang on that server anyway.
     */
    const val FRONT_RECHECK_MS = 60_000L

    /**
     * Build 48: the check after the pump left our server with another app's in front - at once, only the callbacks of
     * its leaving go first.
     */
    const val FRONT_PUMP_LEFT_MS = 1_000L

    /** Of the checks in a row that find the same server in front, every this many is written to the journal. */
    const val FRONT_STILL_WRITTEN_EVERY = 10

    /** [FRONT_RECHECK_MS] in the journal lines ("1 min"). */
    private val recheckText: String get() = "${FRONT_RECHECK_MS / 60_000} min"

    /**
     * The paired pump connected, and [STUCK_CHECK_MS] later the link is not encrypted and the pump asked our server
     * nothing (it usually encrypts at about 20 s after reading our CCCD; 28.11): it hangs on a server in front of ours,
     * or - with our services the first app services (build 24) - its walk through the phone's services is slow or
     * stuck. Only written to the journal ([heldLine]).
     */
    fun pumpHeld(stillConnected: Boolean, bonded: Boolean, encryptedOrAsked: Boolean): Boolean = stillConnected && bonded && !encryptedOrAsked

    const val STUCK_CHECK_MS = 24_000L

    /** The pump's bond went to "none" no later than [HELD_BOND_LOSS_MS] after [pumpHeld]: Android's 30 s time limit. */
    fun heldBondLoss(heldAtMs: Long?, nowMs: Long): Boolean = heldAtMs != null && nowMs - heldAtMs in 0..HELD_BOND_LOSS_MS

    const val HELD_BOND_LOSS_MS = 15_000L

    /** BluetoothDevice.TRANSPORT_* of an encryption change, for the journal. */
    fun transportName(transport: Int): String = when (transport) {
        1 -> "BR/EDR"
        2 -> "LE"
        else -> "transport $transport"
    }

    /** The journal line of [front] after our services were added. */
    fun frontLine(front: Front, handle: Int, firstApp: Int, accepted: Int?): String = when (front) {
        Front.CLEAR -> "our services are the first app services (SAKE at handle $handle)"
        Front.ACCEPTED -> "services of another app lie in front of ours (handles $firstApp-${handle - 1}), " +
            "the person let the pump come anyway (accepted at SAKE handle $accepted): advertising"
        Front.FOREIGN -> "services of another app lie in front of ours (handles $firstApp-${handle - 1}): no advertising for the pump - " +
            "connecting now it could hang on that app's server and Android would remove the bond at 30 s; " +
            "Bluetooth off and on clears it, checked again every $recheckText"
    }

    fun frontStillLine(handle: Int, checks: Int = 1): String =
        "another app's server still lies in front of ours (SAKE at handle $handle): checked again in $recheckText" +
            (if (checks > 1) " (check $checks in a row, every ${FRONT_STILL_WRITTEN_EVERY}th written)" else "")

    fun encryptionLine(device: String, enabled: Boolean, status: Int, keySize: Int, transport: Int, afterMs: Long?): String =
        "GATT server: $device link encryption ${if (enabled) "on" else "off"} (status $status, key $keySize bytes, ${transportName(transport)})" +
            (if (afterMs != null) " $afterMs ms after it connected" else "")

    fun pairingRequestLine(device: String, variant: Int, afterMs: Long?): String =
        "pairing request from $device (variant $variant)" + (if (afterMs != null) " $afterMs ms after it connected" else "") +
            " - only recorded, the system asks the person"

    /**
     * Build 24: our SAKE ([handle]) is known to be the first app service - only on Android 14+ ([sdk] ≥ 34), where the
     * first app handle is known (134); on Android 13 and older it is not known, so false (the line keeps the text of
     * build 17).
     */
    fun ourServicesFirst(sdk: Int, handle: Int, accepted: Int?): Boolean =
        sdk >= 34 && handle > 0 && front(handle, firstAppHandle(sdk, handle), accepted) == Front.CLEAR

    /**
     * The journal line of [pumpHeld]. [ourFirst] - [ourServicesFirst] (SAKE at [handle], build 24): no other app's
     * server stands in front, so the pump's walk through the phone's services is slow or stuck; else it most likely
     * hangs on another app's server in front of ours (build 17).
     */
    fun heldLine(device: String, seconds: Long, ourFirst: Boolean = false, handle: Int = 0): String =
        if (ourFirst) {
            "the pump $device has been connected $seconds s without encrypting the link or asking our server anything: " +
                "our services are the first app services (SAKE at handle $handle), so no other app's server stands in front - " +
                "the pump's walk through the phone's services is slow or stuck (weak signal?); Android removes the bond at 30 s, " +
                "an app cannot drop the link before that"
        } else {
            "the pump $device has been connected $seconds s without encrypting the link or asking our server anything: " +
                "most likely it hangs on another app's Bluetooth server in front of ours - Android removes the bond at 30 s, " +
                "an app cannot drop the link before that"
        }

    /** The journal line of [heldBondLoss]; [ourFirst] - as at [heldLine]: a slow walk, not another app's server. */
    fun heldBondLossLine(device: String, ourFirst: Boolean = false): String =
        if (ourFirst) {
            "Android removed the bond of $device 30 s after it connected without encrypting (our services were the first - no " +
                "other app in front): pair again"
        } else {
            "Android removed the bond of $device right after it hung on another app's server: turn Bluetooth off and on, then pair again"
        }

    /** OMRON connect: its GATT server can hold the pump (it does not answer the pump's read). */
    const val OMRON_CONNECT = "com.omronhealthcare.omronconnect"

    /** Apps whose GATT server held the pump (28.11): the window and one notification name them while installed. */
    val KNOWN_HOLDERS = listOf(OMRON_CONNECT)

    /** Variant A: Medtronic manufacturer data (company 0x01F9): `00 + "Mobile NNNNNN" + 00`. */
    fun manufacturerData(advertisedName: String): ByteArray = byteArrayOf(0) + advertisedName.toByteArray(Charsets.US_ASCII) + byteArrayOf(0)

    /** Bytes of the pairing advertisement (flags 3 + FE82 4 + name or manufacturer data); the limit is 31. */
    fun pairAdvertisementBytes(variant: PumpBtNameVariant, advertisedName: String): Int = 3 + 4 + when (variant) {
        PumpBtNameVariant.A -> 2 + 2 + manufacturerData(advertisedName).size
        PumpBtNameVariant.B -> 2 + advertisedName.length
    }

    // MARK: - Read cycle and history (the link keeps no history number: it reads from what it is given)

    /**
     * One logical operation of a read cycle. Every write it sends is [write] - the test checks each against
     * [ReadOnlyPolicy]; the link sends exactly this request (through [PumpGate]).
     */
    sealed class LinkOp {
        /** The write this operation sends to the pump; null - a characteristic read. */
        open fun write(): WriteRequest? = null

        data class Read(val service: String, val characteristic: String) : LinkOp() {
            override fun toString() = "read $characteristic"
        }

        data class StatusReader(val opcode: StatusReaderOpcode) : LinkOp() {
            override fun write() = WriteRequest(PumpUuid.IDD_SERVICE, PumpUuid.IDD_STATUS_READER_CP, opcode.request)
            override fun toString() = "status reader $opcode"
        }

        /** RACP "first record" (33 66 0F): the oldest record on the pump. */
        object HistoryFirst : LinkOp() {
            override fun write() = WriteRequest(PumpUuid.IDD_SERVICE, PumpUuid.RECORD_ACCESS_CP, bytesOf(0x33, 0x66, 0x0F))
            override fun toString() = "history: first record"
        }

        /** RACP "last record" (33 69 0F): the newest record on the pump. */
        object HistoryLast : LinkOp() {
            override fun write() = WriteRequest(PumpUuid.IDD_SERVICE, PumpUuid.RECORD_ACCESS_CP, bytesOf(0x33, 0x69, 0x0F))
            override fun toString() = "history: last record"
        }

        /** RACP "records within range" by sequence number (33 5A 0F from to, both included). */
        data class HistoryRange(val from: Long, val to: Long) : LinkOp() {
            override fun write() =
                WriteRequest(PumpUuid.IDD_SERVICE, PumpUuid.RECORD_ACCESS_CP, bytesOf(0x33, 0x5A, 0x0F) + le32(from) + le32(to))
            override fun toString() = "history $from…$to"
        }

        /**
         * Not a request: [FIRST_RECORD_QUIET_MS] of silence after "first record" timed out - history notifications and
         * RACP answers that arrive meanwhile are late answers to it and are dropped. Sends nothing.
         */
        object HistoryQuiet : LinkOp() {
            override fun toString() = "history: pause after \"first record\""
        }

        val isHistory: Boolean get() = this is HistoryFirst || this is HistoryLast || this is HistoryRange || this is HistoryQuiet
    }

    /**
     * The fixed part of a read cycle: status, active insulin, algorithm, basal, time in range (unless the pump said it
     * does not support it - [timeInRange] false), battery, IDD Features once per link ([features]), and - with
     * [history] - "first record" and "last record"; the pages follow from [historyPages] once both are known.
     */
    fun cycleOps(timeInRange: Boolean, features: Boolean, history: Boolean): List<LinkOp> = buildList {
        add(LinkOp.Read(PumpUuid.IDD_SERVICE, PumpUuid.IDD_STATUS))
        add(LinkOp.StatusReader(StatusReaderOpcode.GET_INSULIN_ON_BOARD))
        add(LinkOp.StatusReader(StatusReaderOpcode.GET_THERAPY_ALGORITHM_STATES))
        add(LinkOp.StatusReader(StatusReaderOpcode.GET_ACTIVE_BASAL_RATE_DELIVERY))
        if (timeInRange) add(LinkOp.StatusReader(StatusReaderOpcode.GET_TIME_IN_RANGE))
        // GST Battery Level (0x0400) is notify-only on the 780G ("Reading is not permitted").
        add(LinkOp.Read(PumpUuid.BATTERY_SERVICE, PumpUuid.BATTERY_LEVEL))
        if (features) add(LinkOp.Read(PumpUuid.IDD_SERVICE, PumpUuid.IDD_FEATURES))
        if (history) {
            add(LinkOp.HistoryFirst)
            add(LinkOp.HistoryLast)
        }
    }

    /**
     * Where the history read starts: [from] (asked of the history memory; null - from the oldest record), but never
     * before the oldest record on the pump ([oldest]); with neither - [HISTORY_FALLBACK_SPAN] records back from the
     * newest (the pump keeps 4-5 days; what it answers to a range below its oldest record is not verified - the result
     * says it honestly). Null - nothing to read: no newest record, or [from] is past it.
     */
    fun historyStart(from: Long?, oldest: Long?, newest: Long?): Long? {
        if (newest == null || newest < 0) return null
        val start = when {
            from == null -> oldest ?: (newest - HISTORY_FALLBACK_SPAN)
            oldest != null && from < oldest -> oldest
            else -> from
        }
        return if (start > newest) null else start.coerceAtLeast(0)
    }

    const val HISTORY_FALLBACK_SPAN = 3_000L

    /** How the pump answered "first record" or "last record": RACP success, "no records", or anything else / no answer. */
    enum class EndAnswer { SUCCESS, NO_RECORDS, FAILED }

    /** What follows the answers to "first record" and "last record". */
    sealed class HistoryPlan {
        abstract val oldest: Long?
        abstract val newest: Long?

        /** Read [from]..[to] in pages; [fallback] - neither the memory's number nor the oldest record was known. */
        data class Read(val from: Long, val to: Long, override val oldest: Long?, override val newest: Long, val fallback: Boolean) : HistoryPlan()

        /** Nothing to read (no records, nothing new): the read is complete without records. */
        data class NothingToRead(override val oldest: Long?, override val newest: Long?) : HistoryPlan()

        /** "Last record" failed: the read failed. */
        data class Failed(override val oldest: Long?) : HistoryPlan() {
            override val newest: Long? get() = null
        }
    }

    /**
     * The history read after "first record" ([first], the smallest number seen during it: [firstSeq]) and "last record"
     * ([last], the largest number seen: [lastSeq]). Only "last record" decides success: a failed, refused or
     * unanswered "first record" just leaves the oldest record unknown (the pump's support for it is not verified).
     * The oldest is trusted only after a successful answer and when it is not above the newest.
     */
    fun historyPlan(from: Long?, first: EndAnswer, firstSeq: Long?, last: EndAnswer, lastSeq: Long?): HistoryPlan {
        var oldest = if (first == EndAnswer.SUCCESS) firstSeq else null
        if (last == EndAnswer.NO_RECORDS) return HistoryPlan.NothingToRead(null, null)
        if (last != EndAnswer.SUCCESS || lastSeq == null || lastSeq < 0) return HistoryPlan.Failed(oldest)
        // "first record" went wrong and the newest is below the memory's number: it may be a late answer to "first
        // record" taken for "last record" - not given out (the memory would take it for a new pump and clear itself;
        // a real new pump is caught by the serial number's hash)
        if (first != EndAnswer.SUCCESS && from != null && lastSeq < from - 1) return HistoryPlan.Failed(null)
        if (oldest != null && oldest > lastSeq) oldest = null
        val start = historyStart(from, oldest, lastSeq) ?: return HistoryPlan.NothingToRead(oldest, lastSeq)
        return HistoryPlan.Read(start, lastSeq, oldest, lastSeq, fallback = from == null && oldest == null)
    }

    /** Pages of at most [HISTORY_PAGE] records from [from] to [to], oldest first; no cap on the total. */
    fun historyPages(from: Long, to: Long): List<LinkOp.HistoryRange> {
        if (from > to) return emptyList()
        val pages = ArrayList<LinkOp.HistoryRange>(((to - from) / HISTORY_PAGE + 1).toInt())
        var start = from
        while (start <= to) {
            val end = minOf(to, start + HISTORY_PAGE - 1)
            pages += LinkOp.HistoryRange(start, end)
            start = end + 1
        }
        return pages
    }

    const val HISTORY_PAGE = 100L

    /** How a history read ended: all pages answered, an operation timed out, or the link / an answer failed. */
    enum class HistoryEnding { DONE, TIMED_OUT, FAILED }

    /**
     * The honest result of one history read. [received] - sequence numbers that came within the requested range.
     * [requestedFrom] null - nothing was asked (no records, nothing new): [HistoryReadStatus.COMPLETE] when the
     * answers came, otherwise the ending. `contiguousTo` - the last number up to which every number from
     * [requestedFrom] came; `missing` - every requested number that did not come (for a timed-out or failed read it
     * includes the part not read yet).
     */
    fun historyOutcome(
        ending: HistoryEnding, requestedFrom: Long?, requestedTo: Long?, oldest: Long?, newest: Long?, received: Collection<Long>,
    ): HistoryRead {
        val status = when (ending) {
            HistoryEnding.TIMED_OUT -> HistoryReadStatus.TIMED_OUT
            HistoryEnding.FAILED -> HistoryReadStatus.FAILED
            HistoryEnding.DONE -> HistoryReadStatus.COMPLETE
        }
        if (requestedFrom == null || requestedTo == null || requestedTo < requestedFrom) {
            return HistoryRead(status, oldestOnPump = oldest, newestOnPump = newest)
        }
        val got = received.filter { it in requestedFrom..requestedTo }.distinct().sorted()
        val missing = ArrayList<LongRange>()
        var next: Long = requestedFrom
        for (s in got) {
            if (s > next) missing += next until s
            next = s + 1
        }
        if (next <= requestedTo) missing += next..requestedTo
        val contiguous: Long? = when {
            missing.isEmpty() -> requestedTo
            missing.first().first == requestedFrom -> null
            else -> missing.first().first - 1
        }
        val finalStatus = if (status == HistoryReadStatus.COMPLETE && missing.isNotEmpty()) HistoryReadStatus.GAP else status
        return HistoryRead(finalStatus, requestedFrom, requestedTo, oldest, newest, contiguous, missing)
    }

    /** After "first record" timed out: this long nothing is sent and late answers are dropped before "last record". */
    const val FIRST_RECORD_QUIET_MS = 5_000L

    /**
     * Fallback read (neither the memory's number nor the oldest record known, from newest − [HISTORY_FALLBACK_SPAN]):
     * a page error before any record came counts as "no records" (the range lies below the oldest record; what the
     * pump answers there is not verified).
     */
    fun fallbackPageErrorIsEmpty(fallback: Boolean, receivedAny: Boolean): Boolean = fallback && !receivedAny

    /**
     * The result of a fallback read: the read starts at the smallest number that came, which is also the oldest
     * record on the pump - no false holes below it. Nothing came at all - failed (the pump has records: "last record"
     * said so).
     */
    fun fallbackOutcome(ending: HistoryEnding, requestedFrom: Long, requestedTo: Long, newest: Long?, received: Collection<Long>): HistoryRead {
        val start = received.filter { it in requestedFrom..requestedTo }.minOrNull()
            ?: return historyOutcome(HistoryEnding.FAILED, requestedFrom, requestedTo, null, newest, emptyList())
        return historyOutcome(ending, start, requestedTo, start, newest, received)
    }

    /** From the pump's identification to its SAKE subscription: 2 min while pairing (a person confirms), else 30 s. */
    fun identifyToSakeMs(pairMode: Boolean): Long = if (pairMode) PAIRING_IDENTIFY_TO_SAKE_MS else HANDSHAKE_TIMEOUT_MS

    const val PAIRING_IDENTIFY_TO_SAKE_MS = 120_000L

    /** Records per type of one read, by their headers only (no values): "0x0069×2, 0xF00E×1". */
    fun typeCounts(records: Collection<RawHistoryRecord>): String =
        records.groupingBy { it.type }.eachCount().toSortedMap().entries.joinToString(", ") { "0x%04X×%d".format(it.key, it.value) }

    /**
     * IDD RACP answer `0F 0F <request opcode> <code>`: the code; null - not such an answer, or (with [request]) an
     * answer to another request opcode.
     */
    fun racpCode(plain: ByteArray, request: Int? = null): Int? {
        if (plain.size < 4 || plain[0].toInt() and 0xFF != 0x0F) return null
        if (request != null && plain[2].toInt() and 0xFF != request) return null
        return plain[3].toInt() and 0xFF
    }

    /**
     * A device in the journal: its address only in the detailed journal, otherwise a short tag that tells devices
     * apart without the address.
     */
    fun deviceTag(address: String?, verbose: Boolean): String = when {
        address == null -> "?"
        verbose -> address
        else -> "device-%04x".format(address.uppercase().hashCode() and 0xFFFF)
    }

    /** A journal line with quoted names (the phone's own Bluetooth name) hidden, outside the detailed journal. */
    fun hideQuoted(line: String): String = line.replace(Regex("\"[^\"]*\""), "\"…\"")

    /** BluetoothDevice.BOND_NONE / BOND_BONDING / BOND_BONDED (the platform's values, kept here for plain tests). */
    const val BOND_NONE = 10
    const val BOND_BONDING = 11
    const val BOND_BONDED = 12

    fun bondName(state: Int): String = when (state) {
        BOND_NONE -> "none"
        BOND_BONDING -> "bonding"
        BOND_BONDED -> "bonded"
        else -> "unknown"
    }

    /**
     * The journal line of a bond change, the one format for the link's receiver and the source's: [device] as
     * [deviceTag] gives it (the address only in the detailed journal), the states and the system's reason as a number
     * (-1 - none given). After the update of build 14 over 13 the pump's bond was gone without the person removing it:
     * the reason shows who took it next time.
     */
    fun bondLine(device: String, before: Int, now: Int, reason: Int): String =
        "bond state of $device: ${bondName(before)} → ${bondName(now)}, reason $reason"

    /**
     * A bond change of our pump, as the source sees it: the device not given (counted as ours, the safe side), the
     * paired pump's address, or a pump-like name.
     */
    fun ourPumpBond(deviceAddress: String?, deviceName: String?, pumpAddress: String?): Boolean =
        deviceAddress == null || deviceAddress.equals(pumpAddress, ignoreCase = true) || pumpLikeName(deviceName)

    /**
     * The source's bond line (build 15: the bond went 10 s after the link was stopped, and only the link wrote the
     * reason): only for our pump and only while the link is not running - a running link has its receiver on and
     * writes the line itself, so no line twice. null - the source writes nothing.
     */
    fun sourceBondLine(linkRunning: Boolean, ours: Boolean, device: String, before: Int, now: Int, reason: Int): String? =
        if (linkRunning || !ours) null else bondLine(device, before, now, reason)

    const val RACP_SUCCESS = 0xF0
    const val RACP_NO_RECORDS = 0x06

    /**
     * The request opcode a Status Reader answer belongs to: the answer opcode of a known request, or the request
     * opcode inside a "response code" answer (`03 03 <request> <code>`); null - neither. Only an answer to the running
     * request ends it (a late answer must not end the next one).
     */
    fun statusReaderAnswerFor(plain: ByteArray): Int? {
        if (plain.size < 2) return null
        val opcode = (plain[0].toInt() and 0xFF) or ((plain[1].toInt() and 0xFF) shl 8)
        if (opcode == STATUS_READER_RESPONSE_CODE) {
            if (plain.size < 4) return null
            return (plain[2].toInt() and 0xFF) or ((plain[3].toInt() and 0xFF) shl 8)
        }
        return StatusReaderOpcode.entries.firstOrNull { it.responseOpcode == opcode }?.raw
    }

    /** A "response code" answer saying the request is not supported (`03 03 <request> 70`); the request or null. */
    fun statusReaderUnsupported(plain: ByteArray): StatusReaderOpcode? {
        if (plain.size < 5) return null
        val opcode = (plain[0].toInt() and 0xFF) or ((plain[1].toInt() and 0xFF) shl 8)
        if (opcode != STATUS_READER_RESPONSE_CODE || plain[4].toInt() and 0xFF != OPCODE_NOT_SUPPORTED) return null
        return StatusReaderOpcode.of((plain[2].toInt() and 0xFF) or ((plain[3].toInt() and 0xFF) shl 8))
    }

    const val STATUS_READER_RESPONSE_CODE = 0x0303
    const val OPCODE_NOT_SUPPORTED = 0x70

    /** A string characteristic of the pump (serial, firmware, model): without NUL bytes and blanks at both ends. */
    fun pumpString(plain: ByteArray): String = String(plain, Charsets.UTF_8).trim { it == '\u0000' || it.isWhitespace() }

    // MARK: - No dead ends

    /**
     * Pause before advertising again after a failure (5 failed client attaches, advertising not started, session
     * lost, handshake over time, any error): 1 s, doubling, at most [RECOVER_MAX_MS]; [failures] - failures since the
     * last complete handshake (0 for the first). Advertising never stops for good.
     */
    fun recoverDelayMs(failures: Int): Long = minOf(RECOVER_MAX_MS, 1_000L shl failures.coerceIn(0, 16))

    const val RECOVER_MAX_MS = 60_000L

    /**
     * From the pump's identification to its SAKE subscription, and from the subscription to the end of the handshake;
     * past it the link is dropped. While a pairing is running it is extended at most [HANDSHAKE_EXTENSIONS] times.
     */
    const val HANDSHAKE_TIMEOUT_MS = 30_000L
    const val HANDSHAKE_EXTENSIONS = 2

    /** The handshake time limit ran out: extend while pairing ([extensions] so far), else drop the link. */
    fun handshakeExtend(bonding: Boolean, extensions: Int): Boolean = bonding && extensions < HANDSHAKE_EXTENSIONS

    /**
     * Short wake hold of a handshake or read cycle: [WAKE_STEP_MS] from now, at most until [WAKE_MAX_MS] after the
     * start ([elapsedMs] since then); 0 - no more. Extended after every history page. No permanent hold.
     */
    fun wakeHoldMs(elapsedMs: Long): Long = if (elapsedMs >= WAKE_MAX_MS) 0 else minOf(WAKE_STEP_MS, WAKE_MAX_MS - elapsedMs)

    const val WAKE_STEP_MS = 30_000L
    const val WAKE_MAX_MS = 180_000L

    /**
     * A failed pairing (only recognised; advertising goes on): a bond of a device on our server or of the pump went
     * from "bonding" to "none", or - while advertising for pairing - a device left less than [PAIRING_DROP_MS] after
     * it connected without counting as the pump ([connectedForMs] null - its connection was not seen).
     */
    fun pairingFailedByBond(wasBonding: Boolean, nowNone: Boolean, ourDevice: Boolean): Boolean = wasBonding && nowNone && ourDevice

    fun pairingFailedByDrop(pairMode: Boolean, identified: Boolean, connectedForMs: Long?): Boolean =
        pairMode && !identified && connectedForMs != null && connectedForMs < PAIRING_DROP_MS

    const val PAIRING_DROP_MS = 5_000L

    /**
     * What a device gets for a request to our GATT server: only the device that is (or may become) the pump gets our
     * device information or a SAKE write accepted; another device gets a refusal and nothing else ([claim] - its
     * [Claim] at the request).
     */
    fun serves(event: ServerEvent, claim: Claim): Boolean = countsAsPump(event) && claim != Claim.IGNORE

    /** Android's AdvertiseCallback error codes, for the journal. */
    fun advertiseError(code: Int): String = when (code) {
        1 -> "data too large"
        2 -> "too many advertisers"
        3 -> "already started"
        4 -> "internal error"
        5 -> "feature unsupported"
        else -> "error"
    } + " (code $code)"
}
