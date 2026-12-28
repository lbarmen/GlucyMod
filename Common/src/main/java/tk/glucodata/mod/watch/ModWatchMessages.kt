package tk.glucodata.mod.watch

import java.nio.ByteBuffer
import tk.glucodata.alerts.AlertType

/**
 * JugglucoNGmod, watch block: the Data Layer contract between our phone and watch code - paths, capabilities and the
 * byte format of our messages. One class for both sides (src/main), tested once for both test tasks.
 *
 * Paths start with [PATH_PREFIX]: upstream's MessageReceiver filters list their own prefixes only, so it never gets
 * ours; our listeners (watch: ModWearListener, phone: ModPhoneListener) filter on `/mod/`.
 *
 * Every message is one version byte ([VERSION]) and then the fields of that path, big-endian. A reader takes the
 * fields it knows and ignores a longer tail, so a later part can append fields without breaking an older peer; a
 * message that is empty, too short, of version 0 or of a newer version is `null` - never an exception.
 */
object ModWatchMessages {

    const val VERSION: Int = 1

    const val PATH_PREFIX = "/mod/"
    /** Watch -> phone: the snooze button was pressed. Body: press time (ms, long). */
    const val PATH_SNOOZE = "/mod/snooze"
    /**
     * Phone -> watch: answer to [PATH_SNOOZE]. Body: snoozed kind (int: an AlertType id, [NO_ALERT] = none, [LATE] =
     * the phone did not get to it in time) and phone time (ms, long).
     */
    const val PATH_SNOOZE_DONE = "/mod/snooze/done"
    /**
     * Phone -> watch, every 5 minutes (and on a battery step, at start, when the watch appears, when the pump's active
     * insulin changed): wake-up and phone battery. Body: battery percent (byte, 0-100 or [BATTERY_UNKNOWN]), charging
     * (byte, 0/1), phone time (ms, long), reason (byte, [REASON_CYCLE] ...; a reason this code does not know is kept as
     * it is); then, only when the phone has one, the pump's active insulin: [IOB_FIELD] (byte), tenths of a unit
     * (int), its age in seconds at sending (int). An older watch reads the first fields and ignores the rest; a tick
     * without the active insulin (an older phone too) means "none".
     */
    const val PATH_TICK = "/mod/tick"
    /** Watch -> phone (DataClient): heart rate and steps batches, `/mod/health/batch/<number>` (part 4). */
    const val PATH_HEALTH_BATCH_PREFIX = "/mod/health/batch/"
    /**
     * Phone -> watch, once a new reading of the main sensor is in (build 32, owner's word 03.12): the phone's own
     * forecast line - the one its always-on display draws - and its active insulin, so the watch face draws the same
     * line and need not compute its own. Only to watches that declare [CAPABILITY_FORECAST]. Body: [Forecast].
     */
    const val PATH_FORECAST = "/mod/forecast"
    /**
     * Phone -> watch, right behind upstream's packet of the alert settings when it goes on our schedule (build 52,
     * WatchAlertSettings): what of an alert that packet does not bring - how strong it vibrates (to him each device has its
     * own, but the watch has no screen for it) and a repeat without a pause (0 minutes, which his reader takes for "not
     * sent"). Body: [AlertExtra] of each alert kind.
     */
    const val PATH_ALERT_EXTRAS = "/mod/alert-extras"

    /** Capability the phone app declares (upstream's mobile/res/values/wear.xml); the watch looks for it. */
    const val CAPABILITY_PHONE = "juggluco"
    /** Capability the watch app declares (upstream's wear/res/values/wear.xml); the phone looks for it. */
    const val CAPABILITY_WATCH = "jugglucowatch"
    /**
     * Capability our watch app adds at run time (build 32, `CapabilityClient.addLocalCapability`, no resource of
     * upstream's overridden): it takes [PATH_FORECAST]. An older watch app never gets the message, so it is not woken.
     */
    const val CAPABILITY_FORECAST = "jugglucomod_forecast"

    /** Kind in a [SnoozeDone] when no standard alert was going on. */
    const val NO_ALERT = -1
    /**
     * Kind in a [SnoozeDone] when the phone's main thread did not run the snooze in time (nothing was snoozed, and
     * nothing will be). A new value of the same field, so still version 1: a reader without it drops the message as
     * broken (below [NO_ALERT]) and stays silent, which is also the right answer to "late".
     */
    const val LATE = -2

    data class SnoozeRequest(val pressedAtMs: Long)

    /**
     * [snoozedKind] - the alert kind that was snoozed (AlertType id), `null` when none was snoozed; [late] - the phone
     * did not get to the press in time (then [snoozedKind] is `null`).
     */
    data class SnoozeDone(val snoozedKind: Int?, val atMs: Long, val late: Boolean = false)

    fun encodeSnooze(request: SnoozeRequest): ByteArray =
        allocate(Long.SIZE_BYTES).putLong(request.pressedAtMs).array()

    fun decodeSnooze(data: ByteArray?): SnoozeRequest? {
        val body = open(data, Long.SIZE_BYTES) ?: return null
        val at = body.long
        return if (at < 0) null else SnoozeRequest(at)
    }

    fun encodeSnoozeDone(done: SnoozeDone): ByteArray =
        allocate(Int.SIZE_BYTES + Long.SIZE_BYTES)
            .putInt(if (done.late) LATE else done.snoozedKind ?: NO_ALERT)
            .putLong(done.atMs)
            .array()

    fun decodeSnoozeDone(data: ByteArray?): SnoozeDone? {
        val body = open(data, Int.SIZE_BYTES + Long.SIZE_BYTES) ?: return null
        val kind = body.int
        val at = body.long
        if (at < 0) return null
        return when {
            kind == NO_ALERT -> SnoozeDone(null, at)
            kind == LATE -> SnoozeDone(null, at, late = true)
            isStandardKind(kind) -> SnoozeDone(kind, at)
            else -> null
        }
    }

    /** Battery percent in a [Tick] when the phone could not read it. */
    const val BATTERY_UNKNOWN = -1

    /** [Tick] reasons: the 5-minute cycle, a battery step, the phone app's start, our watch appeared. */
    const val REASON_CYCLE = 1
    const val REASON_BATTERY = 2
    const val REASON_START = 3
    const val REASON_WATCH = 4
    /**
     * The pump's active insulin changed on the phone (other tenths, or it came or went; at most once a minute). The
     * watch keeps the battery and the active insulin of such a tick, but it does not start the heart rate hand-over
     * or the history hole check (critic 9, M1).
     */
    const val REASON_IOB = 5

    private const val TICK_BYTES = 1 + 1 + Long.SIZE_BYTES + 1

    /** The mark before the active insulin in a tick ('I'): a tail without it is not read as one. */
    const val IOB_FIELD: Int = 0x49
    private const val IOB_BYTES = 1 + Int.SIZE_BYTES + Int.SIZE_BYTES

    /** The most tenths of a unit a tick carries (the face writes "99+" from 100 units). */
    const val IOB_MAX_TENTHS = 99_999

    /** The oldest active insulin a tick carries, seconds (a week: the phone keeps one much shorter). */
    const val IOB_MAX_AGE_SEC = 7 * 24 * 3600

    /**
     * The pump's active insulin as the phone has it: [tenths] of a unit (0 - a known zero) and its [ageSec] at
     * sending, counted on the phone's clock (the watch adds the time since receipt on its own clock).
     */
    data class PumpIob(val tenths: Int, val ageSec: Int)

    /**
     * [batteryPercent] - phone battery 0-100, `null` when unknown; [charging] - the phone is charging (or full on the
     * charger); [sentAtMs] - phone time; [reason] - one of the REASON_ codes (an unknown one is passed through);
     * [iob] - the pump's active insulin, `null` - the phone has none; [leads] - the phone decides about the alarms
     * ([LEAD_FIELD]).
     */
    data class Tick(
        val batteryPercent: Int?,
        val charging: Boolean,
        val sentAtMs: Long,
        val reason: Int,
        val iob: PumpIob? = null,
        val leads: Boolean = false,
    )

    /**
     * Build 43: the mark ('A') after the active insulin in a tick and a forecast - the phone tells the watch about its
     * alarms ([AlarmRelayMessages]), so the watch asks it before an alarm of its own. An older watch app ignores it;
     * without it (an older phone app) the watch alarms by itself, as before.
     */
    const val LEAD_FIELD: Int = 0x41

    fun encodeTick(tick: Tick): ByteArray {
        val percent = tick.batteryPercent?.takeIf { it in 0..100 } ?: BATTERY_UNKNOWN
        val iob = tick.iob
        val buffer = allocate(TICK_BYTES + (if (iob != null) IOB_BYTES else 0) + (if (tick.leads) 1 else 0))
            .put(percent.toByte())
            .put((if (tick.charging) 1 else 0).toByte())
            .putLong(tick.sentAtMs)
            .put(tick.reason.coerceIn(0, 0xff).toByte())
        if (iob != null) {
            buffer.put(IOB_FIELD.toByte())
                .putInt(iob.tenths.coerceIn(0, IOB_MAX_TENTHS))
                .putInt(iob.ageSec.coerceIn(0, IOB_MAX_AGE_SEC))
        }
        if (tick.leads) buffer.put(LEAD_FIELD.toByte())
        return buffer.array()
    }

    fun decodeTick(data: ByteArray?): Tick? {
        val body = open(data, TICK_BYTES) ?: return null
        val percent = body.get().toInt()
        val charging = body.get().toInt()
        val at = body.long
        val reason = body.get().toInt() and 0xff
        if (percent != BATTERY_UNKNOWN && percent !in 0..100) return null
        if (charging != 0 && charging != 1) return null
        if (at < 0) return null
        return Tick(
            if (percent == BATTERY_UNKNOWN) null else percent, charging == 1, at, reason, decodeIob(body), decodeLead(body),
        )
    }

    /** [LEAD_FIELD] right after the active insulin (or in its place when there is none). */
    private fun decodeLead(body: ByteBuffer): Boolean =
        body.hasRemaining() && (body.get().toInt() and 0xff) == LEAD_FIELD

    /** The active insulin after the tick's fields: `null` when there is none, it is cut short or out of range. */
    private fun decodeIob(body: ByteBuffer): PumpIob? {
        if (body.remaining() < IOB_BYTES) return null
        if ((body.get(body.position()).toInt() and 0xff) != IOB_FIELD) return null
        body.get()
        val tenths = body.int
        val age = body.int
        if (tenths !in 0..IOB_MAX_TENTHS || age !in 0..IOB_MAX_AGE_SEC) return null
        return PumpIob(tenths, age)
    }

    /** [Forecast] states: the phone's line is in the message; the forecast is switched off on the phone. */
    const val FORECAST_ON = 1
    const val FORECAST_OFF = 2

    /** [Forecast] lanes: which of upstream's forecast lines the phone sent (their `NotificationPredictionSeries` kinds). */
    const val LANE_AUTO = 0
    const val LANE_RAW = 1
    const val LANE_CALIBRATED = 2

    /** The most points a forecast carries (upstream's horizon is at most 360 minutes in steps of at least 3). */
    const val FORECAST_MAX_POINTS = 200

    /** The furthest point of a forecast after its first, seconds (upstream's horizon is at most 6 hours). */
    const val FORECAST_MAX_SPAN_SEC = 7 * 3600

    /** state, phone time, units, lane, the first point's time, the count of points. */
    private const val FORECAST_HEAD_BYTES = 1 + Long.SIZE_BYTES + 1 + 1 + Long.SIZE_BYTES + Short.SIZE_BYTES
    private const val FORECAST_POINT_BYTES = Int.SIZE_BYTES + Float.SIZE_BYTES

    /** One point of a [Forecast]: its time (ms, the phone's reading clock) and value (display units). */
    data class ForecastPoint(val atMs: Long, val value: Float)

    /**
     * The phone's forecast. [state] - [FORECAST_ON] or [FORECAST_OFF]; [sentAtMs] - phone time (the order of
     * messages); [isMmol] - the units of the values; [lane] - one of the LANE_ codes; [points] - oldest first, the
     * first one is the reading the line starts from (its time and value as the phone has them), empty when off;
     * [iob] - the phone's active insulin as a tick carries it, `null` - the phone has none; [leads] - as in a tick.
     *
     * Wire: the version byte, [state] (byte), [sentAtMs] (long), units (byte, 1 - mmol/L), [lane] (byte), the first
     * point's time (long, 0 when off), the count (short), per point its seconds after the first (int) and value
     * (float); then, only when there is one, the active insulin as in a tick ([IOB_FIELD], tenths, age in seconds),
     * and [LEAD_FIELD] when [leads].
     */
    data class Forecast(
        val state: Int,
        val sentAtMs: Long,
        val isMmol: Boolean,
        val lane: Int,
        val points: List<ForecastPoint>,
        val iob: PumpIob? = null,
        val leads: Boolean = false,
    ) {
        /** The reading the line starts from; `null` when off. */
        val base: ForecastPoint? get() = points.firstOrNull()
    }

    fun encodeForecast(forecast: Forecast): ByteArray {
        val on = forecast.state == FORECAST_ON
        val points = if (on) forecast.points.take(FORECAST_MAX_POINTS) else emptyList()
        val base = points.firstOrNull()?.atMs ?: 0L
        val iob = forecast.iob
        val buffer = allocate(FORECAST_HEAD_BYTES + points.size * FORECAST_POINT_BYTES +
            (if (iob != null) IOB_BYTES else 0) + (if (forecast.leads) 1 else 0))
            .put(forecast.state.coerceIn(0, 0xff).toByte())
            .putLong(forecast.sentAtMs)
            .put((if (forecast.isMmol) 1 else 0).toByte())
            .put(forecast.lane.coerceIn(0, 0xff).toByte())
            .putLong(base)
            .putShort(points.size.toShort())
        for (p in points) {
            buffer.putInt(((p.atMs - base) / 1000L).coerceIn(0L, FORECAST_MAX_SPAN_SEC.toLong()).toInt())
                .putFloat(p.value)
        }
        if (iob != null) {
            buffer.put(IOB_FIELD.toByte())
                .putInt(iob.tenths.coerceIn(0, IOB_MAX_TENTHS))
                .putInt(iob.ageSec.coerceIn(0, IOB_MAX_AGE_SEC))
        }
        if (forecast.leads) buffer.put(LEAD_FIELD.toByte())
        return buffer.array()
    }

    /**
     * The forecast in [data]; `null` when anything is off: a state, units or lane this code does not know, a line with
     * fewer than 2 points or more than [FORECAST_MAX_POINTS], points not in order or beyond [FORECAST_MAX_SPAN_SEC],
     * a value that is not a glucose value, a cut-short message - the watch then keeps its own forecast.
     */
    fun decodeForecast(data: ByteArray?): Forecast? {
        val body = open(data, FORECAST_HEAD_BYTES) ?: return null
        val state = body.get().toInt() and 0xff
        val sentAt = body.long
        val units = body.get().toInt()
        val lane = body.get().toInt() and 0xff
        val base = body.long
        val count = body.short.toInt()
        if (state != FORECAST_ON && state != FORECAST_OFF) return null
        if (sentAt < 0 || (units != 0 && units != 1) || lane !in LANE_AUTO..LANE_CALIBRATED) return null
        val points = ArrayList<ForecastPoint>(count.coerceIn(0, FORECAST_MAX_POINTS))
        if (state == FORECAST_OFF) {
            if (count != 0) return null
        } else {
            if (count !in 2..FORECAST_MAX_POINTS || base <= 0L) return null
            if (body.remaining() < count * FORECAST_POINT_BYTES) return null
            var lastOffset = -1
            for (i in 0 until count) {
                val offset = body.int
                val value = body.float
                if (offset <= lastOffset || offset > FORECAST_MAX_SPAN_SEC) return null
                if (i == 0 && offset != 0) return null
                if (!value.isFinite() || value <= 0.1f || value >= 1000f) return null
                lastOffset = offset
                points += ForecastPoint(base + offset * 1000L, value)
            }
        }
        return Forecast(state, sentAt, units == 1, lane, points, decodeIob(body), decodeLead(body))
    }

    /**
     * What upstream's packet does not bring of one alert: how strong it vibrates ([strength], a name of his HapticProfile;
     * `null` - one this code does not know) and the pause between its repeats, minutes, 0 - none.
     */
    data class AlertExtra(val strength: String?, val repeatMinutes: Int)

    /** Vibration strengths on the wire, index + 1 (0 - unknown): names, so a reorder of upstream's enum keeps them. */
    val STRENGTH_CODES = listOf("SOFT", "STEADY", "STRONG", "ESCALATING")

    private const val ALERT_EXTRA_BYTES = 4

    /** [byKind], for each: the kind and the strength, a byte each, and the pause between repeats, two. */
    fun encodeAlertExtras(byKind: Map<Int, AlertExtra>): ByteArray {
        val body = allocate(byKind.size * ALERT_EXTRA_BYTES)
        for ((kind, extra) in byKind) {
            body.put(kind.toByte()).put((STRENGTH_CODES.indexOf(extra.strength) + 1).toByte())
                .putShort(extra.repeatMinutes.coerceIn(0, Short.MAX_VALUE.toInt()).toShort())
        }
        return body.array()
    }

    /** The extras by alert kind, a kind this code does not know skipped; `null` for a broken message. */
    fun decodeAlertExtras(data: ByteArray?): Map<Int, AlertExtra>? {
        val body = open(data, ALERT_EXTRA_BYTES) ?: return null
        val byKind = LinkedHashMap<Int, AlertExtra>()
        while (body.remaining() >= ALERT_EXTRA_BYTES) {
            val kind = body.get().toInt() and 0xff
            val strength = STRENGTH_CODES.getOrNull((body.get().toInt() and 0xff) - 1)
            val repeatMinutes = body.getShort().toInt()
            if (isStandardKind(kind) && repeatMinutes >= 0) byKind[kind] = AlertExtra(strength, repeatMinutes)
        }
        return byKind
    }

    /** [kind] is one of the standard alert kinds a snooze can name. */
    fun isStandardKind(kind: Int): Boolean = AlertType.settingsEntries.any { it.id == kind }

    /** A message buffer: the version byte written, room for [bodyBytes] of fields. */
    fun allocate(bodyBytes: Int): ByteBuffer =
        ByteBuffer.allocate(1 + bodyBytes).put(VERSION.toByte())

    /**
     * The fields of [data], positioned after the version byte, when it holds at least [bodyBytes] of them and a
     * version this code knows; `null` otherwise. Bytes after the known fields are left for the caller to ignore.
     */
    fun open(data: ByteArray?, bodyBytes: Int): ByteBuffer? {
        if (data == null || data.size < 1 + bodyBytes) return null
        val version = data[0].toInt() and 0xff
        if (version < 1 || version > VERSION) return null
        return ByteBuffer.wrap(data, 1, data.size - 1)
    }
}
