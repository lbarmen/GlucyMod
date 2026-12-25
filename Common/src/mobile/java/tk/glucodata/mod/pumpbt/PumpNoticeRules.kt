package tk.glucodata.mod.pumpbt

import tk.glucodata.mod.pumpbt.core.HistoryEvent
import tk.glucodata.mod.pumpbt.core.MedFloat
import tk.glucodata.mod.pumpbt.core.RawHistoryRecord
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong

/**
 * JugglucoNGmod, pump signals (09.12): what the pump announced in its history (records 0xF010, Annunciation
 * Consolidated) turned into quiet notifications on the phone - the pump sounds by itself, the phone only shows what it
 * was. No Android here. Types and their aux data from OpenMinimed idd-service.md (D 37ac341f9); the list there is not
 * complete, the rest gets a common text with the code.
 *
 * Which records: those 0xF010 of the history memory numbered above the kept mark ("decided up to") and up to the
 * memory's number (a record from a hole comes later and is told then), one per annunciation id (also across cycles:
 * ids told in the last 12 h are kept), never older than [MAX_AGE_HOURS] by the signal's time (a long gap does not pour
 * out old signals); with no mark (first run, e.g. over an older build that read today's signals already) or another
 * pump (its numbers below the mark) the age limit alone. A pump time before 2020 or more than 1 h ahead of the read is
 * not believed: the read time counts. Sensor and SmartGuard types (0xF3xx; the owner's sensor is not Medtronic's) are
 * only written to the link journal. After the cycle the mark is the memory's number, shown or not (a channel turned off
 * gives no repeats later).
 */
internal object PumpNoticeRules {

    const val ANNUNCIATION = 0xF010
    const val MAX_AGE_HOURS = 12L

    /** Units remaining are shown within these bounds, else the text has no number. */
    const val MAX_UNITS = 400.0
    const val MAX_DAYS = 60

    /** A pump time later than the read by more than this, or before [MIN_PUMP_TIME], is not believed. */
    const val MAX_AHEAD_HOURS = 1L
    private val MIN_PUMP_TIME: LocalDateTime = LocalDateTime.of(2020, 1, 1, 0, 0, 0)

    /** At most this many annunciation ids are kept as told (the last 12 h). */
    const val MAX_RECENT = 50

    private val EPOCH_2000: LocalDateTime = LocalDateTime.of(2000, 1, 1, 0, 0, 0)
    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    private val DAY_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM HH:mm")
    private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM")

    /** The type as sent: the old form without it is taken as Medtronic's own (0xF0xx). */
    fun fullType(a: HistoryEvent.Annunciation): Int = a.rawType ?: (0xF000 or a.type)

    /** Sensor and SmartGuard types: not told. */
    fun sensorType(a: HistoryEvent.Annunciation): Boolean = fullType(a) and 0xFF00 == 0xF300

    /** The kind of notification of a pump type; [PumpNoticeKind.OTHER] for every type not named. */
    fun kind(fullType: Int): PumpNoticeKind = when (fullType) {
        0xF069, 0xF06A -> PumpNoticeKind.LOW_RESERVOIR
        0xF06D -> PumpNoticeKind.SET_CHANGE
        0xF06C -> PumpNoticeKind.PERSONAL_REMINDER
        0xF067 -> PumpNoticeKind.CHECK_BG
        0xF007 -> PumpNoticeKind.NO_DELIVERY
        0xF02B -> PumpNoticeKind.PUMP_ERROR
        0xF03A -> PumpNoticeKind.BATTERY_FAILED
        0xF033 -> PumpNoticeKind.BOLUS_STOPPED
        0xF047, 0xF048 -> PumpNoticeKind.MAX_FILL
        0xF075 -> PumpNoticeKind.IOB_CLEARED
        else -> PumpNoticeKind.OTHER
    }

    /** 0xF069: AuxInfo3-4 = units remaining, IEEE-11073 FLOAT (AuxInfo3 the low word); null - not there or out of bounds. */
    fun unitsRemaining(a: HistoryEvent.Annunciation): Double? {
        if (fullType(a) != 0xF069) return null
        val low = a.aux3 ?: return null
        val high = a.aux4 ?: return null
        val units = MedFloat.decode32OrNull(low.toLong() or (high.toLong() shl 16)) ?: return null
        return units.takeIf { !it.isNaN() && it in 0.0..MAX_UNITS }
    }

    /** 0xF06D: the low byte of AuxInfo3 = days since the set change; null - not there or out of bounds. */
    fun daysSinceChange(a: HistoryEvent.Annunciation): Int? {
        if (fullType(a) != 0xF06D) return null
        return a.aux3?.let { it and 0xFF }?.takeIf { it in 0..MAX_DAYS }
    }

    /** The pump's clock of a timestamp (seconds since 2000-01-01, pump-local); null - none or unreadable. */
    fun pumpTime(timestamp: Long?): LocalDateTime? = try {
        timestamp?.let { EPOCH_2000.plusSeconds(it) }
    } catch (_: RuntimeException) {
        null
    }

    /** "04:22" on [today], else "08.12 04:22". */
    fun timeText(at: LocalDateTime, today: LocalDate): String =
        (if (at.toLocalDate() == today) TIME else DAY_TIME).format(at)

    /** "04:22". */
    fun clockText(at: LocalDateTime): String = TIME.format(at)

    /** "08.12". */
    fun dayText(at: LocalDateTime): String = DAY.format(at)

    /** Up to one decimal, with the separator of [locale]: 18, 18.5 (en), 18,5 (ru). */
    fun unitsText(units: Double, locale: Locale): String {
        val tenths = (units * 10).roundToLong() / 10.0
        return DecimalFormat("0.#", DecimalFormatSymbols.getInstance(locale)).format(tenths)
    }

    /** The code of the common text: 0x0XX (the type without 0xF000, as in the link journal). */
    fun codeText(type: Int): String = "0x%03X".format(type and 0x0FFF)

    /** The pump's time of a signal when it can be believed: not before 2020 (clock lost) and at most 1 h ahead of [readAt]. */
    fun trustedPumpTime(timestamp: Long?, readAt: LocalDateTime): LocalDateTime? =
        pumpTime(timestamp)?.takeIf { !it.isBefore(MIN_PUMP_TIME) && !it.isAfter(readAt.plusHours(MAX_AHEAD_HOURS)) }

    /**
     * The signals of one cycle, from the history memory after it: [records] and its number [contiguousTo] (every record
     * up to it came or is given up; records past a hole wait until the hole is filled and are decided then). [mark] -
     * the kept "decided up to" number (null - none yet: first run, e.g. installed over an older build - the memory's
     * signals of the last 12 h are told); [newPump] / [newestOnPump] below the mark - another pump or its numbers
     * started again: the mark does not count. [recent] - annunciation ids told in the last 12 h (id - phone ms): a later
     * record of the same alert (another status) is not told again. [readAtMs] in [zone] - the phone's clock at the end
     * of the cycle (the signal's time when the record has none or it cannot be believed, and "now" of the age limit).
     */
    fun decide(
        records: List<RawHistoryRecord>,
        contiguousTo: Long?,
        mark: Long?,
        newPump: Boolean,
        newestOnPump: Long?,
        recent: Map<Int, Long>,
        readAtMs: Long,
        zone: ZoneId,
    ): PumpNoticePlan {
        val reset = newPump || (mark != null && newestOnPump != null && newestOnPump < mark)
        val from = if (reset) null else mark
        val readAt = LocalDateTime.ofInstant(Instant.ofEpochMilli(readAtMs), zone)
        val oldest = readAt.minusHours(MAX_AGE_HOURS)
        val keepFromMs = readAtMs - MAX_AGE_HOURS * 3_600_000L
        val told = recent.filterValues { it >= keepFromMs }.toMutableMap()
        val seen = HashSet<Int>(told.keys)
        val decisions = if (contiguousTo == null) emptyList() else records
            .filter { it.type == ANNUNCIATION && it.sequence <= contiguousTo && (from == null || it.sequence > from) }
            .sortedBy { it.sequence }
            .mapNotNull { r -> (r.parse().event as? HistoryEvent.Annunciation)?.let { r.sequence to it } }
            .map { (seq, a) ->
                val pumpAt = trustedPumpTime(a.timestamp, readAt)
                val at = pumpAt ?: readAt
                val outcome = when {
                    !seen.add(a.id) -> PumpNoticeOutcome.SKIP_SAME
                    sensorType(a) -> PumpNoticeOutcome.SKIP_SENSOR
                    at.isBefore(oldest) -> PumpNoticeOutcome.SKIP_OLD
                    else -> PumpNoticeOutcome.SHOW
                }
                if (outcome == PumpNoticeOutcome.SHOW) told[a.id] = readAtMs
                val whenMs = at.atZone(zone).toInstant().toEpochMilli()
                PumpNoticeDecision(
                    seq, outcome,
                    PumpNotice(kind(fullType(a)), a.type, at, pumpAt != null, readAt, whenMs, unitsRemaining(a), daysSinceChange(a)),
                )
            }
        val newMark = if (contiguousTo == null) from else maxOf(contiguousTo, from ?: Long.MIN_VALUE)
        val keep = told.entries.sortedByDescending { it.value }.take(MAX_RECENT).associate { it.key to it.value }
        return PumpNoticePlan(decisions, newMark, keep)
    }
}

/** Kinds of pump signals; each its own notification id (common text: one id, its text replaced). Add only at the end. */
internal enum class PumpNoticeKind {
    LOW_RESERVOIR, SET_CHANGE, PERSONAL_REMINDER, CHECK_BG, NO_DELIVERY, PUMP_ERROR, BATTERY_FAILED, BOLUS_STOPPED,
    MAX_FILL, IOB_CLEARED, OTHER,
}

internal enum class PumpNoticeOutcome { SHOW, SKIP_OLD, SKIP_SENSOR, SKIP_SAME }

/**
 * One pump signal to tell. [type] without 0xF000; [at] - the pump's time of the signal ([fromPump]) or the read time;
 * [readAt] - the phone's clock of the cycle ("today" of the text); [whenMs] - [at] as the notification's time.
 */
internal data class PumpNotice(
    val kind: PumpNoticeKind,
    val type: Int,
    val at: LocalDateTime,
    val fromPump: Boolean,
    val readAt: LocalDateTime,
    val whenMs: Long,
    val units: Double? = null,
    val days: Int? = null,
)

internal data class PumpNoticeDecision(val sequence: Long, val outcome: PumpNoticeOutcome, val notice: PumpNotice)

/** The decisions of a cycle (by record number), the mark to keep (null - none yet) and the ids told in the last 12 h. */
internal data class PumpNoticePlan(val decisions: List<PumpNoticeDecision>, val mark: Long?, val recent: Map<Int, Long> = emptyMap())

/** What became of a signal to show. */
internal enum class PumpNoticeResult(val journal: String) {
    SHOWN("shown"),
    CHANNEL_OFF("not shown (channel off)"),
    NOTIFICATIONS_OFF("not shown (notifications off)"),
    FAILED("not shown (failed)"),
    NO_NOTIFIER("not shown (no notifier)"),
}
