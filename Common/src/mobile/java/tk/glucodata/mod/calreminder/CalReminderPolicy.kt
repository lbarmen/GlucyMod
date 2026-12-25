package tk.glucodata.mod.calreminder

import kotlin.math.abs

/** Glucose band of a reading or a finger stick, by the owner's own habit (4 / 9 / 12-15 mmol/L, 06.12). */
enum class CalLevel { LOW, MID, HIGH }

/** Which reminder: a point on a band with no fresh one, a periodic single-point check, or the second point after a big difference. */
enum class CalKind { LEVEL, CHECK, SECOND }

/**
 * JugglucoNGmod, calibration reminder: the person's settings. All glucose limits are kept in tenths of mmol/L (the UI
 * shows mg/dL to a mg/dL user). Every choice list holds the default; a value outside its list (an old or damaged file)
 * falls back to the default in [sanitized].
 */
data class CalReminderSettings(
    val enabled: Boolean = true,
    /** "Check after" N days since the newest calibration; 0 - off. */
    val checkDays: Int = 3,
    /** "Point on a band": a band with no fresh calibration is asked for while glucose sits there. */
    val levelPoint: Boolean = true,
    /** Day window, local hours; start == end - all day; start > end - across midnight. */
    val startHour: Int = 9,
    val endHour: Int = 21,
    /** At most one reminder per this many hours (the second point after a big difference excepted). */
    val minGapHours: Int = 24,
    /** Below this (tenths of mmol/L) - low band. */
    val lowMaxTenths: Int = 60,
    /** From this up - high band. */
    val highMinTenths: Int = 110,
    /** No reminder below / above. */
    val floorTenths: Int = 39,
    val ceilTenths: Int = 160,
    /** Silent for the first hours of a sensor; 0 - not. */
    val quietSensorHours: Int = 24,
    /** "Steady" lasts this long: the author's badge rule held on checks 5 minutes apart. */
    val stableMinutes: Int = 15,
    /** "Calibrations fine" when the difference is within: 0 - a meter's accuracy (ISO 15197), else tenths of mmol/L. */
    val okTenths: Int = 0,
    /** After a big difference, ask once for a point on the other band within 12 h. */
    val secondPoint: Boolean = true,
    /** A band's calibration counts as fresh this many days. */
    val levelValidDays: Int = 7,
    /** "If not answered, remind again after" (07.12), minutes; 0 - not ([CalReminderRepeat]). */
    val repeatMinutes: Int = 60,
    /** "How many repeats" of one unanswered reminder (07.12); 0 - no limit ([CalReminderRepeat]). */
    val maxRepeats: Int = 3,
) {
    /** Checks in a row the steady rule needs: one per [CalReminderPolicy.HEAVY_GAP_MS]. */
    val stableChecks: Int get() = (stableMinutes / 5).coerceAtLeast(2)

    fun sanitized(): CalReminderSettings = copy(
        checkDays = checkDays.takeIf { it in CHECK_DAYS } ?: DEFAULT.checkDays,
        startHour = startHour.takeIf { it in 0..23 } ?: DEFAULT.startHour,
        endHour = endHour.takeIf { it in 0..23 } ?: DEFAULT.endHour,
        minGapHours = minGapHours.takeIf { it in MIN_GAP_HOURS } ?: DEFAULT.minGapHours,
        lowMaxTenths = lowMaxTenths.takeIf { it in LOW_MAX } ?: DEFAULT.lowMaxTenths,
        highMinTenths = highMinTenths.takeIf { it in HIGH_MIN } ?: DEFAULT.highMinTenths,
        floorTenths = floorTenths.takeIf { it in FLOOR } ?: DEFAULT.floorTenths,
        ceilTenths = ceilTenths.takeIf { it in CEIL } ?: DEFAULT.ceilTenths,
        quietSensorHours = quietSensorHours.takeIf { it in QUIET_HOURS } ?: DEFAULT.quietSensorHours,
        stableMinutes = stableMinutes.takeIf { it in STABLE_MINUTES } ?: DEFAULT.stableMinutes,
        okTenths = okTenths.takeIf { it in OK_TENTHS } ?: DEFAULT.okTenths,
        levelValidDays = levelValidDays.takeIf { it in LEVEL_VALID_DAYS } ?: DEFAULT.levelValidDays,
        repeatMinutes = repeatMinutes.takeIf { it in REPEAT_MINUTES } ?: DEFAULT.repeatMinutes,
        maxRepeats = maxRepeats.takeIf { it in MAX_REPEATS } ?: DEFAULT.maxRepeats,
    )

    companion object {
        val DEFAULT = CalReminderSettings()
        val CHECK_DAYS = listOf(0, 1, 2, 3, 4, 5, 7)
        val MIN_GAP_HOURS = listOf(12, 24, 48)
        val LOW_MAX = listOf(50, 55, 60, 65, 70)
        val HIGH_MIN = listOf(90, 100, 110, 120, 130)
        val FLOOR = listOf(35, 39, 45)
        val CEIL = listOf(130, 140, 160, 180)
        val QUIET_HOURS = listOf(0, 12, 24, 48)
        val STABLE_MINUTES = listOf(10, 15, 20, 30)
        val OK_TENTHS = listOf(0, 5, 10, 15)
        val LEVEL_VALID_DAYS = listOf(3, 5, 7, 10)
        val REPEAT_MINUTES = listOf(0, 30, 60, 120, 240)
        /** The choices in the order shown: 1, 2, 3, 5, no limit (0). */
        val MAX_REPEATS = listOf(1, 2, 3, 5, 0)
    }
}

/**
 * One enabled calibration of the sensor, in mmol/L. [screenMmol] - what was on screen at that moment (for a GS1 that
 * folds calibration in, already corrected - upstream's comment in CalibrationManager); [manual] - typed in the
 * calibration sheet (a journal-derived point has its screen value re-derived on every sync and gives no result).
 */
data class CalPoint(val id: Long, val timeMs: Long, val fingerMmol: Double, val screenMmol: Double, val manual: Boolean)

/**
 * What this sensor has been told, kept with its serial: a new sensor starts from zero. All times are wall-clock ms.
 * [pendingSinceMs] / [pendingIdMark] - a reminder on screen waiting for a calibration (points with a larger id are new).
 * [shownKind] / [shownLevel] and the `undo*` fields - the reminder on screen and the marks before it: "Later" and "Not
 * today" put them back, so the same reminder may come again once the snooze is over (critics 06.12).
 */
data class CalSensorState(
    val sensor: String = "",
    val lastShownMs: Long = 0L,
    val lowAskedMs: Long = 0L,
    val midAskedMs: Long = 0L,
    val highAskedMs: Long = 0L,
    val checkShownMs: Long = 0L,
    val snoozeUntilMs: Long = 0L,
    val pendingSinceMs: Long = 0L,
    val pendingIdMark: Long = 0L,
    val secondLevel: CalLevel? = null,
    val secondUntilMs: Long = 0L,
    val shownKind: CalKind? = null,
    val shownLevel: CalLevel? = null,
    val undoLastShownMs: Long = 0L,
    val undoKindMs: Long = 0L,
    val undoSecondLevel: CalLevel? = null,
    val undoSecondUntilMs: Long = 0L,
    /**
     * A reminder nobody answered (swiped, or its hour over, without "Later", "Not today" or a calibration): when it was
     * last shown; 0 - none. Its marks, [shownKind] / [shownLevel], the `undo*` fields and [pendingIdMark] stay for the
     * repeat ([CalReminderRepeat], 07.12).
     */
    val unansweredMs: Long = 0L,
    /** Repeats shown of the current unanswered reminder (against [CalReminderSettings.maxRepeats]). */
    val repeatsShown: Int = 0,
) {
    fun askedMs(level: CalLevel): Long = when (level) {
        CalLevel.LOW -> lowAskedMs
        CalLevel.MID -> midAskedMs
        CalLevel.HIGH -> highAskedMs
    }

    /** After a reminder of [kind] on [level] was shown at [nowMs], waiting for a point newer than [idMark]. */
    fun shown(kind: CalKind, level: CalLevel, nowMs: Long, idMark: Long): CalSensorState {
        val before = if (kind == CalKind.CHECK) checkShownMs else askedMs(level)
        val base = copy(
            lastShownMs = nowMs, pendingSinceMs = nowMs, pendingIdMark = idMark,
            shownKind = kind, shownLevel = level, undoLastShownMs = lastShownMs, undoKindMs = before,
            undoSecondLevel = secondLevel, undoSecondUntilMs = secondUntilMs,
        )
        return when (kind) {
            CalKind.CHECK -> base.copy(checkShownMs = nowMs)
            CalKind.LEVEL -> base.asked(level, nowMs)
            CalKind.SECOND -> base.asked(level, nowMs).copy(secondLevel = null, secondUntilMs = 0L)
        }
    }

    /** The marks as they were before the reminder on screen (nothing on screen - unchanged). */
    fun undoShown(): CalSensorState {
        val kind = shownKind ?: return this
        val level = shownLevel ?: CalLevel.MID
        val back = copy(lastShownMs = undoLastShownMs)
        return when (kind) {
            CalKind.CHECK -> back.copy(checkShownMs = undoKindMs)
            CalKind.LEVEL -> back.asked(level, undoKindMs)
            CalKind.SECOND -> back.asked(level, undoKindMs).copy(secondLevel = undoSecondLevel, secondUntilMs = undoSecondUntilMs)
        }
    }

    private fun asked(level: CalLevel, nowMs: Long): CalSensorState = when (level) {
        CalLevel.LOW -> copy(lowAskedMs = nowMs)
        CalLevel.MID -> copy(midAskedMs = nowMs)
        CalLevel.HIGH -> copy(highAskedMs = nowMs)
    }

    /**
     * No longer waiting for a calibration; the reminder on screen is forgotten (no undo after this), an unanswered one
     * too (no repeat).
     */
    fun clearPending(): CalSensorState = copy(
        pendingSinceMs = 0L, pendingIdMark = 0L, shownKind = null, shownLevel = null,
        undoLastShownMs = 0L, undoKindMs = 0L, undoSecondLevel = null, undoSecondUntilMs = 0L, unansweredMs = 0L,
        repeatsShown = 0,
    )
}

/** What a check decided. */
sealed class CalDecision {
    /** Nothing now; [reason] - a short code for the log (no glucose values). */
    data class Wait(val reason: String) : CalDecision()

    /** Show a reminder. [daysSince] - whole days since the newest calibration, -1 - none on this sensor. */
    data class Remind(val kind: CalKind, val level: CalLevel, val daysSince: Int) : CalDecision()
}

/** A calibration typed while a reminder was on screen. */
sealed class CalResult {
    /** Within the tolerance: "calibrations fine". */
    data class Fine(val screenMmol: Double, val fingerMmol: Double) : CalResult()

    /** Bigger: [other] - the band a second point would help most on. */
    data class Off(val screenMmol: Double, val fingerMmol: Double, val other: CalLevel) : CalResult()

    /** A point without a screen value to compare: nothing to say, the reminder just goes. */
    object NoCompare : CalResult()

    /** The reminder's hour is over: stop waiting. */
    object Expired : CalResult()
}

/**
 * JugglucoNGmod, calibration reminder: the rules, without Android (tests on the computer). The owner's plan, steps
 * 1-7: cheap gates first ([gate]), then - when the
 * glucose has been steady ([CalStability]) - which reminder ([choose]); a calibration typed while it is on screen gives
 * the result ([result]).
 */
object CalReminderPolicy {

    const val MINUTE_MS = 60_000L
    const val HOUR_MS = 60L * MINUTE_MS
    const val DAY_MS = 24L * HOUR_MS

    /** The heavy part (history, trend) at most this often: one per five minutes, a reading a minute may come early. */
    const val HEAVY_GAP_MS = 4L * MINUTE_MS + 50_000L

    /** How long a reminder stays on screen and waits for a calibration; the result also lives this long. */
    const val PENDING_MS = HOUR_MS

    /** "Later". */
    const val LATER_MS = 2L * HOUR_MS

    /** After a big difference, the extra reminder for the other band may come within this. */
    const val SECOND_WINDOW_MS = 12L * HOUR_MS

    /** The repeat of a band's reminder when the periodic check is off. */
    const val REPEAT_DAYS_WHEN_CHECK_OFF = 3

    /** The author's "Conditions optimal" badge: |velocity| < 1 mg/dL per minute (CalibrationBottomSheet.kt). */
    const val STEADY_MGDL_PER_MIN = 1.0

    const val MGDL_PER_MMOL = 18.0182

    /** ISO 15197:2013 (from memory): within 15 mg/dL below 100 mg/dL, within 15 % from there up. */
    const val METER_ABS_MMOL = 15.0 / MGDL_PER_MMOL
    const val METER_SPLIT_MMOL = 100.0 / MGDL_PER_MMOL
    const val METER_REL = 0.15

    fun levelOf(mmol: Double, s: CalReminderSettings): CalLevel = when {
        mmol < s.lowMaxTenths / 10.0 -> CalLevel.LOW
        mmol >= s.highMinTenths / 10.0 -> CalLevel.HIGH
        else -> CalLevel.MID
    }

    fun inRange(mmol: Double, s: CalReminderSettings): Boolean =
        mmol.isFinite() && mmol >= s.floorTenths / 10.0 && mmol <= s.ceilTenths / 10.0

    /** [minuteOfDay] (0..1439, local) inside the day window. Equal start and end - all day. */
    fun inWindow(minuteOfDay: Int, s: CalReminderSettings): Boolean {
        val start = s.startHour * 60
        val end = s.endHour * 60
        return when {
            start == end -> true
            start < end -> minuteOfDay in start until end
            else -> minuteOfDay >= start || minuteOfDay < end
        }
    }

    /** Minutes from [minuteOfDay] to the next start of the window ("Not today"); a full day when it starts right now. */
    fun minutesToNextStart(minuteOfDay: Int, s: CalReminderSettings): Int {
        val d = Math.floorMod(s.startHour * 60 - minuteOfDay, 1440)
        return if (d == 0) 1440 else d
    }

    private fun repeatMs(s: CalReminderSettings): Long =
        (if (s.checkDays > 0) s.checkDays else REPEAT_DAYS_WHEN_CHECK_OFF) * DAY_MS

    private fun secondDue(state: CalSensorState, nowMs: Long): Boolean =
        state.secondLevel != null && nowMs < state.secondUntilMs

    /**
     * Steps 1-3 of the plan, all in memory: null - go on to the heavy part; else why not. [sensorOk] - a GS1 that
     * folds calibration in, calibration on, not raw mode; [sensorAgeHours] -1 - unknown (silent).
     */
    fun gate(
        s: CalReminderSettings,
        state: CalSensorState,
        nowMs: Long,
        minuteOfDay: Int,
        sensorOk: Boolean,
        sensorAgeHours: Int,
    ): String? {
        if (!s.enabled) return "off"
        if (!sensorOk) return "sensor"
        if (!s.levelPoint && s.checkDays == 0 && !(s.secondPoint && secondDue(state, nowMs))) return "nothing on"
        if (!inWindow(minuteOfDay, s)) return "window"
        if (nowMs < state.snoozeUntilMs) return "snoozed"
        if (sensorAgeHours < 0) return "age unknown"
        if (sensorAgeHours < s.quietSensorHours) return "new sensor"
        if (nowMs - state.lastShownMs < s.minGapHours * HOUR_MS && !(s.secondPoint && secondDue(state, nowMs))) return "gap"
        return null
    }

    /**
     * Steps 5-6, once the glucose is steady at [currentMmol] (inside the floor and ceiling): which reminder, if any.
     * The second point after a big difference first (it may break the daily limit, once); then a band with no fresh
     * calibration (the middle one not while both low and high are fresh); then the periodic check.
     */
    fun choose(
        s: CalReminderSettings,
        state: CalSensorState,
        nowMs: Long,
        currentMmol: Double,
        points: List<CalPoint>,
    ): CalDecision {
        if (!inRange(currentMmol, s)) return CalDecision.Wait("out of range")
        val level = levelOf(currentMmol, s)
        val newest = points.maxOfOrNull { it.timeMs }
        val daysSince = if (newest == null) -1 else ((nowMs - newest).coerceAtLeast(0L) / DAY_MS).toInt()
        if (s.secondPoint && secondDue(state, nowMs) && state.secondLevel == level) {
            // gone once a point on that band came after the big difference (typed without the reminder)
            val armedAt = state.secondUntilMs - SECOND_WINDOW_MS
            if (points.none { levelOf(it.fingerMmol, s) == level && it.timeMs > armedAt }) {
                return CalDecision.Remind(CalKind.SECOND, level, daysSince)
            }
        }
        if (nowMs - state.lastShownMs < s.minGapHours * HOUR_MS) return CalDecision.Wait("gap")
        if (s.levelPoint) {
            fun freshOn(l: CalLevel) = points.any { levelOf(it.fingerMmol, s) == l && nowMs - it.timeMs <= s.levelValidDays * DAY_MS }
            // fresh low and high points already set the slope: no medium one then (owner request)
            val covered = freshOn(level) || (level == CalLevel.MID && freshOn(CalLevel.LOW) && freshOn(CalLevel.HIGH))
            if (!covered && nowMs - state.askedMs(level) >= repeatMs(s)) {
                return CalDecision.Remind(CalKind.LEVEL, level, daysSince)
            }
        }
        if (s.checkDays > 0) {
            val due = s.checkDays * DAY_MS
            val old = newest == null || nowMs - newest >= due
            if (old && nowMs - state.checkShownMs >= due) return CalDecision.Remind(CalKind.CHECK, level, daysSince)
        }
        return CalDecision.Wait("nothing due")
    }

    /** "Calibrations fine" tolerance at a finger value. */
    fun toleranceMmol(fingerMmol: Double, s: CalReminderSettings): Double =
        if (s.okTenths > 0) s.okTenths / 10.0
        else if (fingerMmol < METER_SPLIT_MMOL) METER_ABS_MMOL
        else METER_REL * fingerMmol

    /** The band a second point helps most on: the far one from the point's band (from the middle - the farther edge). */
    fun otherLevel(fingerMmol: Double, s: CalReminderSettings): CalLevel = when (levelOf(fingerMmol, s)) {
        CalLevel.LOW -> CalLevel.HIGH
        CalLevel.HIGH -> CalLevel.LOW
        CalLevel.MID -> if (fingerMmol < (s.lowMaxTenths + s.highMinTenths) / 20.0) CalLevel.HIGH else CalLevel.LOW
    }

    /**
     * Step 7: while a reminder waits ([CalSensorState.pendingSinceMs]), a hand-typed point newer than its mark gives the
     * result. null - keep waiting.
     */
    fun result(s: CalReminderSettings, state: CalSensorState, nowMs: Long, points: List<CalPoint>): CalResult? {
        if (state.pendingSinceMs <= 0L) return null
        val typed = points.filter { it.manual && it.id > state.pendingIdMark }.maxByOrNull { it.id }
        if (typed == null) {
            return if (nowMs - state.pendingSinceMs >= PENDING_MS) CalResult.Expired else null
        }
        if (!(typed.screenMmol > 0.0) || !typed.screenMmol.isFinite() || !(typed.fingerMmol > 0.0)) return CalResult.NoCompare
        val diff = abs(typed.screenMmol - typed.fingerMmol)
        return if (diff <= toleranceMmol(typed.fingerMmol, s) + 1e-9) {
            CalResult.Fine(typed.screenMmol, typed.fingerMmol)
        } else {
            CalResult.Off(typed.screenMmol, typed.fingerMmol, otherLevel(typed.fingerMmol, s))
        }
    }

    /**
     * The state after [res] at [nowMs]: no longer waiting; a big difference arms the second point (when on) - not after
     * the second point itself, or a lasting difference would chain them past the daily limit (critic 06.12).
     */
    fun afterResult(s: CalReminderSettings, state: CalSensorState, res: CalResult, nowMs: Long): CalSensorState {
        // the hour over without a calibration: not answered - it may come again (07.12)
        if (res is CalResult.Expired) return CalReminderRepeat.unanswered(s, state)
        val cleared = state.clearPending()
        return if (res is CalResult.Off && s.secondPoint && state.shownKind != CalKind.SECOND) {
            cleared.copy(secondLevel = res.other, secondUntilMs = nowMs + SECOND_WINDOW_MS)
        } else cleared
    }

    /** "Later" at [nowMs]: the reminder is taken back and may come again with the first steady glucose after 2 h. */
    fun later(state: CalSensorState, nowMs: Long): CalSensorState =
        state.undoShown().clearPending().copy(snoozeUntilMs = nowMs + LATER_MS)

    /** "Not today": taken back as well, silent until the next start of the window. */
    fun notToday(s: CalReminderSettings, state: CalSensorState, nowMs: Long, minuteOfDay: Int): CalSensorState =
        state.undoShown().clearPending().copy(snoozeUntilMs = nowMs + minutesToNextStart(minuteOfDay, s) * MINUTE_MS)
}

/**
 * Steady glucose: the badge rule (|rate| under 1 mg/dL per minute, inside floor and ceiling) held on [CalReminderSettings
 * .stableChecks] heavy checks in a row. A check more than [MAX_GAP_MS] after the previous one starts the count anew (the
 * phone slept, the window closed).
 */
class CalStability {
    var streak: Int = 0
        private set
    private var lastMs: Long = 0L

    fun feed(nowMs: Long, ok: Boolean): Int {
        streak = when {
            !ok -> 0
            streak > 0 && nowMs - lastMs > MAX_GAP_MS -> 1
            else -> streak + 1
        }
        lastMs = nowMs
        return streak
    }

    fun reset() {
        streak = 0
        lastMs = 0L
    }

    companion object {
        /** Two heavy checks plus a missed reading. */
        const val MAX_GAP_MS = 11L * CalReminderPolicy.MINUTE_MS
    }
}
