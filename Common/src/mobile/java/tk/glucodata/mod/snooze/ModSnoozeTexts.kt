package tk.glucodata.mod.snooze

import android.content.Context
import android.text.format.DateFormat
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import tk.glucodata.R
import tk.glucodata.alerts.AlertType

/** JugglucoNGmod, alert pause: the texts made from the rules ([SnoozePolicy]) and our resources. */
object ModSnoozeTexts {

    /** "10 мин", "1 ч", "1 ч 30 мин", "24 ч". */
    fun duration(context: Context, minutes: Int): String = SnoozePolicy.durationLabel(
        minutes,
        { m -> context.getString(R.string.mod_snooze_min, m) },
        { h -> context.getString(R.string.mod_snooze_hours, h) },
        { h, m -> context.getString(R.string.mod_snooze_hours_min, h, m) },
    )

    /** "14:30" or "завтра 08:30" (the phone's 12/24-hour setting). */
    fun clock(context: Context, nowMs: Long, untilMs: Long): String {
        val time = DateFormat.getTimeFormat(context).format(Date(untilMs))
        return if (SnoozePolicy.isTomorrow(nowMs, untilMs, ZoneId.systemDefault()))
            context.getString(R.string.mod_snooze_tomorrow, time) else time
    }

    /** "до 14:30" / "до завтра 08:30". */
    fun until(context: Context, nowMs: Long, untilMs: Long): String =
        context.getString(R.string.mod_snooze_until, clock(context, nowMs, untilMs))

    /** "низкие до 14:30, высокие до завтра 08:30"; null - nothing on pause. */
    fun summary(context: Context, record: PauseRecord, nowMs: Long): String? =
        SnoozePolicy.summary(record).joinToString(", ") { (kind, end) ->
            context.getString(partFormat(kind), clock(context, nowMs, end))
        }.takeIf { it.isNotEmpty() }

    fun rowSubtitle(context: Context, record: PauseRecord, nowMs: Long): String =
        summary(context, record, nowMs)?.let(::capitalized) ?: context.getString(R.string.mod_snooze_none)

    /** The name of a line of the window's state ("Низкие", "Все тревоги сахара"). */
    fun kindName(context: Context, kind: SummaryKind): String = context.getString(
        when (kind) {
            SummaryKind.ALL -> R.string.mod_snooze_kind_all
            SummaryKind.LOW -> R.string.mod_snooze_kind_low
            SummaryKind.HIGH -> R.string.mod_snooze_kind_high
            SummaryKind.CUSTOM -> R.string.mod_snooze_kind_custom
        },
    )

    /** The red line under the wheel: what a pause of the lows (or of all) this long means. */
    fun lowWarningBeforePress(context: Context, nowMs: Long, minutes: Int): String? =
        if (!SnoozePolicy.warnsLow(minutes)) null
        else context.getString(R.string.mod_snooze_warn_choose, clock(context, nowMs, SnoozePolicy.untilMs(nowMs, minutes)))

    /** The red line of the state: lows on pause for more than 2 hours from now. */
    fun lowWarningNow(context: Context, record: PauseRecord, nowMs: Long): String? =
        SnoozePolicy.lowSilentUntil(record, nowMs)?.let {
            context.getString(R.string.mod_snooze_warn_now, clock(context, nowMs, it))
        }

    /** What each button covers and what never goes on pause, in upstream's own alert names. */
    fun about(context: Context): String {
        fun names(types: List<AlertType>) = types.joinToString(", ") {
            context.getString(R.string.mod_snooze_quoted, context.getString(it.nameResId))
        }
        val groups = context.getString(R.string.mod_snooze_groups,
            names(SnoozePolicy.LOW_TYPES), names(SnoozePolicy.HIGH_TYPES))
        val never = context.getString(R.string.mod_snooze_excluded,
            names(listOf(AlertType.LOSS, AlertType.MISSED_READING, AlertType.SIGNAL_RESTORED, AlertType.SENSOR_EXPIRY)))
        return groups + "\n" + never
    }

    private fun partFormat(kind: SummaryKind): Int = when (kind) {
        SummaryKind.ALL -> R.string.mod_snooze_part_all
        SummaryKind.LOW -> R.string.mod_snooze_part_low
        SummaryKind.HIGH -> R.string.mod_snooze_part_high
        SummaryKind.CUSTOM -> R.string.mod_snooze_part_custom
    }

    private fun capitalized(s: String): String = s.replaceFirstChar { it.titlecase(Locale.getDefault()) }
}
