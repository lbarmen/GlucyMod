package tk.glucodata.mod.snooze

import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import tk.glucodata.alerts.AlertType

/** The three buttons of the pause window. */
enum class PauseGroup { LOW, HIGH, ALL }

/** What one press puts on pause, kept apart: "all" is all three with one end. */
enum class PausePart { LOW, HIGH, CUSTOM }

/**
 * One part of a pause as we put it: its end ([untilMs], the press time plus the chosen minutes) and what it snoozed -
 * upstream's alert type ids (as text) or custom alert ids - each with the exact end their store got from us.
 */
data class PauseEntry(val part: PausePart, val untilMs: Long, val items: Map<String, Long>) {
    /**
     * When the part is really over: its end, or later if an item got a later one - upstream's button path takes its
     * time from the latest acknowledgement, which may come from a watch whose clock is ahead.
     */
    val endMs: Long get() = maxOf(untilMs, items.values.maxOrNull() ?: untilMs)
}

/** Our record of the pause: at most one entry per part. */
data class PauseRecord(val entries: List<PauseEntry> = emptyList()) {
    fun entry(part: PausePart): PauseEntry? = entries.firstOrNull { it.part == part }
    val isEmpty: Boolean get() = entries.isEmpty()
    fun without(parts: Collection<PausePart>) = PauseRecord(entries.filter { it.part !in parts })
    fun with(entry: PauseEntry) = PauseRecord((entries.filter { it.part != entry.part } + entry).sortedBy { it.part })
    fun nextEndMs(): Long? = entries.minOfOrNull { it.endMs }
}

/** A record checked against upstream's stores. */
data class Reconciled(
    val record: PauseRecord,
    /** Parts whose end came. */
    val endedByTime: List<PausePart>,
    /** Parts that nothing of ours holds any more: upstream's own ways cleared or replaced every snooze of them. */
    val droppedByOthers: List<PausePart>,
) {
    fun changed(before: PauseRecord): Boolean = record != before
}

/** How the window, the settings row and the notification name a part of the pause. */
enum class SummaryKind { ALL, LOW, HIGH, CUSTOM }

/**
 * JugglucoNGmod, alert pause (build 44): the rules, plain code with no Android in it (tests: SnoozePolicyTest).
 * Groups, the wheel's values, "until when", the red line for a long pause of the lows, our record of the pause and its
 * check against upstream's snooze state.
 */
object SnoozePolicy {

    /** "Lows": low, very low, low soon (forecast) and falling fast. */
    val LOW_TYPES: List<AlertType> = listOf(AlertType.LOW, AlertType.VERY_LOW, AlertType.PRE_LOW, AlertType.FALLING_FAST)

    /** "Highs": high, very high, high soon (forecast), high for long and rising fast. */
    val HIGH_TYPES: List<AlertType> = listOf(
        AlertType.HIGH, AlertType.VERY_HIGH, AlertType.PRE_HIGH, AlertType.PERSISTENT_HIGH, AlertType.RISING_FAST,
    )

    /**
     * Never paused: no reading, signal lost, signal restored, sensor ending (and upstream's old "value available",
     * "amount"). A pause of up to 24 hours must not hide that the sensor stopped.
     */
    val NEVER_TYPES: List<AlertType> = listOf(
        AlertType.MISSED_READING, AlertType.LOSS, AlertType.SIGNAL_RESTORED, AlertType.SENSOR_EXPIRY,
        AlertType.AVAILABLE, AlertType.AMOUNT,
    )

    /** The wheel: 10, 20 ... 60 minutes, then every 30 minutes up to 24 hours - 52 values. */
    val STEPS: List<Int> = (10..60 step 10).toList() + (90..24 * 60 step 30).toList()

    /** The wheel's first position, before anything was chosen. */
    const val DEFAULT_MINUTES = 30

    /** A pause of the lows longer than this gets the red line. */
    const val WARN_LOW_AFTER_MIN = 120

    /** "Pause over": noted only if its end came within this time (not after a long switched-off night). */
    const val ENDED_NOTE_WITHIN_MS = 10 * 60_000L

    private const val MINUTE_MS = 60_000L

    fun parts(group: PauseGroup): List<PausePart> = when (group) {
        PauseGroup.LOW -> listOf(PausePart.LOW)
        PauseGroup.HIGH -> listOf(PausePart.HIGH)
        PauseGroup.ALL -> listOf(PausePart.LOW, PausePart.HIGH, PausePart.CUSTOM)
    }

    /** Upstream's types of a part; custom alerts are not types (an empty list). */
    fun types(part: PausePart): List<AlertType> = when (part) {
        PausePart.LOW -> LOW_TYPES
        PausePart.HIGH -> HIGH_TYPES
        PausePart.CUSTOM -> emptyList()
    }

    fun types(group: PauseGroup): List<AlertType> = parts(group).flatMap(::types)

    /** The wheel's position of [minutes]: the same value, else the nearest (the first on a tie). */
    fun indexOf(minutes: Int): Int {
        val exact = STEPS.indexOf(minutes)
        if (exact >= 0) return exact
        return STEPS.indices.minByOrNull { kotlin.math.abs(STEPS[it] - minutes) } ?: 0
    }

    /** A kept or given number of minutes as one of the wheel's values. */
    fun sanitizeMinutes(minutes: Int): Int = STEPS[indexOf(minutes)]

    /** "10 min", "1 h", "1 h 30 min", "24 h": the formats come from the resources. */
    fun durationLabel(
        minutes: Int,
        onlyMinutes: (Int) -> String,
        onlyHours: (Int) -> String,
        hoursMinutes: (Int, Int) -> String,
    ): String {
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h == 0 -> onlyMinutes(m)
            m == 0 -> onlyHours(h)
            else -> hoursMinutes(h, m)
        }
    }

    fun untilMs(nowMs: Long, minutes: Int): Long = nowMs + minutes * MINUTE_MS

    /** Whether the end falls on a later calendar day than now ("until tomorrow 08:30"). Pauses last 24 h at most. */
    fun isTomorrow(nowMs: Long, untilMs: Long, zone: ZoneId): Boolean =
        Instant.ofEpochMilli(untilMs).atZone(zone).toLocalDate()
            .isAfter(Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate())

    /** The red line under the wheel: a pause of the lows (or of all) this long. */
    fun warnsLow(minutes: Int): Boolean = minutes > WARN_LOW_AFTER_MIN

    /** The same for a pressed button: only lows and all, never highs. */
    fun warnsLow(group: PauseGroup, minutes: Int): Boolean = group != PauseGroup.HIGH && warnsLow(minutes)

    /** The red line of the state: the end of a pause of the lows still more than 2 hours away, else null. */
    fun lowSilentUntil(record: PauseRecord, nowMs: Long): Long? =
        record.entry(PausePart.LOW)?.untilMs?.takeIf { it - nowMs > WARN_LOW_AFTER_MIN * MINUTE_MS }

    /** A new press: the parts of [group] replaced by new entries with the end [untilMs]. */
    fun press(record: PauseRecord, untilMs: Long, items: Map<PausePart, Map<String, Long>>): PauseRecord =
        items.entries.fold(record) { r, (part, its) -> r.with(PauseEntry(part, untilMs, its)) }

    /**
     * Checks the record against upstream's stores. [current] gives what holds a snooze now: for a type id its snooze
     * end, for a custom alert id its "snoozed until" (null - nothing, ended, the alert gone or switched off). An item
     * stays ours while the store still has exactly the end we gave it; a part whose end came is over, a part with no
     * item left was cleared or replaced by upstream's own ways (the alarm screen's "Snooze", the watch, their
     * preemptive snooze). A custom part with no items (no custom alert was on) lives until its end.
     */
    fun reconcile(record: PauseRecord, nowMs: Long, current: (PausePart, String) -> Long?): Reconciled {
        val kept = mutableListOf<PauseEntry>()
        val ended = mutableListOf<PausePart>()
        val dropped = mutableListOf<PausePart>()
        for (e in record.entries) {
            if (nowMs >= e.endMs) {
                ended += e.part
                continue
            }
            if (e.items.isEmpty()) {
                kept += e
                continue
            }
            val still = e.items.filter { (key, until) -> current(e.part, key) == until }
            if (still.isEmpty()) dropped += e.part else kept += e.copy(items = still)
        }
        return Reconciled(PauseRecord(kept), ended, dropped)
    }

    /** "Pause over, alerts on again": the last part ended by its time, and not long ago. */
    fun notesEnd(before: PauseRecord, r: Reconciled, nowMs: Long): Boolean {
        if (!r.record.isEmpty || r.endedByTime.isEmpty()) return false
        val lastEnd = before.entries.filter { it.part in r.endedByTime }.maxOfOrNull { it.endMs } ?: return false
        return nowMs - lastEnd < ENDED_NOTE_WITHIN_MS
    }

    /**
     * What is on pause, in order: "all" when lows, highs and custom share one end (one press of "Pause all"), else
     * each part on its own.
     */
    fun summary(record: PauseRecord): List<Pair<SummaryKind, Long>> {
        val low = record.entry(PausePart.LOW)
        val high = record.entry(PausePart.HIGH)
        val custom = record.entry(PausePart.CUSTOM)
        if (low != null && high != null && custom != null &&
            low.untilMs == high.untilMs && high.untilMs == custom.untilMs
        ) {
            return listOf(SummaryKind.ALL to low.untilMs)
        }
        return listOfNotNull(
            low?.let { SummaryKind.LOW to it.untilMs },
            high?.let { SummaryKind.HIGH to it.untilMs },
            custom?.let { SummaryKind.CUSTOM to it.untilMs },
        )
    }

    /** The parts a "Turn on" of a summary line clears. */
    fun partsOf(kind: SummaryKind): List<PausePart> = when (kind) {
        SummaryKind.ALL -> PausePart.entries
        SummaryKind.LOW -> listOf(PausePart.LOW)
        SummaryKind.HIGH -> listOf(PausePart.HIGH)
        SummaryKind.CUSTOM -> listOf(PausePart.CUSTOM)
    }

    // ---- the record as text in our preferences: "PART until key=end,key=end;PART ..." (keys URL-encoded) ----

    fun encode(record: PauseRecord): String = record.entries.joinToString(";") { e ->
        val items = e.items.entries.joinToString(",") { (k, v) -> "${enc(k)}=$v" }
        "${e.part.name} ${e.untilMs} $items".trimEnd()
    }

    /** Anything unreadable is dropped: a broken record means no pause of ours, upstream's snoozes stay as they are. */
    fun decode(text: String?): PauseRecord {
        if (text.isNullOrBlank()) return PauseRecord()
        val entries = text.split(';').mapNotNull { chunk ->
            val f = chunk.trim().split(' ')
            if (f.size < 2) return@mapNotNull null
            val part = PausePart.entries.firstOrNull { it.name == f[0] } ?: return@mapNotNull null
            val until = f[1].toLongOrNull() ?: return@mapNotNull null
            val items = if (f.size < 3 || f[2].isEmpty()) emptyMap() else f[2].split(',').mapNotNull { kv ->
                val i = kv.lastIndexOf('=')
                if (i <= 0) null else kv.substring(i + 1).toLongOrNull()?.let { dec(kv.substring(0, i)) to it }
            }.toMap()
            PauseEntry(part, until, items)
        }
        return PauseRecord(entries.distinctBy { it.part }.sortedBy { it.part })
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String): String = URLDecoder.decode(s, "UTF-8")
}
