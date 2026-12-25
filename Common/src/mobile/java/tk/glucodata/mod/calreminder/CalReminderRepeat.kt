package tk.glucodata.mod.calreminder

/** Where an unanswered reminder stands ([CalReminderRepeat.phase]). */
enum class CalRepeatPhase {
    /** No unanswered reminder (or one is on screen). */
    NONE,

    /** The interval since it was shown is not over yet. */
    WAIT,

    /**
     * No repeat any more: the repeat is off, the day window is over, or the "at most once per" time since the first
     * showing is over - the marks of the reminder shown stay.
     */
    END,

    /** The interval is over: judge the moment as if it had not been shown ([CalReminderRepeat.base]). */
    DUE,
}

/**
 * JugglucoNGmod, calibration reminder: the repeat of a reminder nobody answered (owner's decision 07.12 - "I may swipe it
 * and forget"). Not answered = shown, and neither "Later" nor "Not today" pressed, nor a calibration typed: swiped, or
 * gone by itself after [CalReminderPolicy.PENDING_MS]. Then, [CalReminderSettings.repeatMinutes] after it was shown, it
 * comes again - only when the moment still fits the rules ([CalReminderPolicy.gate] and [CalReminderPolicy.choose]:
 * steady glucose, the day window, the band - level and text taken anew), judged as if the unanswered one had not been
 * shown. A repeat keeps the "at most once per" mark at the first showing ([reshown]): it never pushes the next day's
 * reminder later than the first did. "Later" (2 h) and "Not today" take the reminder back as before and end the repeats;
 * a calibration ends them; the window over - no repeat until the next day, the marks of the reminder shown stay (as a
 * swipe left them before 07.12). At most [CalReminderSettings.maxRepeats] repeats (3 by default, 0 - no limit), counted
 * in [CalSensorState.repeatsShown]. Pure: no Android.
 */
object CalReminderRepeat {

    /**
     * The reminder on screen was swiped or its hour is over without an answer: kept for a repeat (its marks and its
     * undo), or - the repeat off - forgotten as before 07.12 ([CalSensorState.clearPending]). Nothing on screen -
     * unchanged.
     */
    fun unanswered(s: CalReminderSettings, state: CalSensorState): CalSensorState = when {
        state.pendingSinceMs <= 0L -> state
        s.repeatMinutes <= 0 -> state.clearPending()
        else -> state.copy(pendingSinceMs = 0L, unansweredMs = state.pendingSinceMs)
    }

    /**
     * An unanswered reminder at [nowMs] ([minuteOfDay] - local): wait, end, or judge the moment. A show time in the
     * future (the phone's clock set back) counts as long ago.
     */
    fun phase(s: CalReminderSettings, state: CalSensorState, nowMs: Long, minuteOfDay: Int): CalRepeatPhase {
        if (state.unansweredMs <= 0L || state.pendingSinceMs > 0L) return CalRepeatPhase.NONE
        if (s.repeatMinutes <= 0 || !CalReminderPolicy.inWindow(minuteOfDay, s)) return CalRepeatPhase.END
        // a window "all day" has no end: the repeats end where the next ordinary reminder may come (decision of 07.12)
        if (nowMs - state.lastShownMs >= s.minGapHours * CalReminderPolicy.HOUR_MS) return CalRepeatPhase.END
        // "How many repeats" used up: the series ends, the reminder waits for its usual time (owner, 07.12)
        if (limitReached(state.repeatsShown, s.maxRepeats)) return CalRepeatPhase.END
        val since = nowMs - state.unansweredMs
        return if (since < 0L || since >= s.repeatMinutes * CalReminderPolicy.MINUTE_MS) CalRepeatPhase.DUE
        else CalRepeatPhase.WAIT
    }

    /** [shown] repeats against a limit of [max] (0 - none). */
    fun limitReached(shown: Int, max: Int): Boolean = max > 0 && shown >= max

    /** A calibration typed by hand since the unanswered reminder was shown: no repeat. */
    fun calibratedSince(state: CalSensorState, points: List<CalPoint>): Boolean =
        points.any { it.manual && it.id > state.pendingIdMark }

    /** The repeats end; the reminder shown keeps its marks (as a swipe left it before 07.12). */
    fun end(state: CalSensorState): CalSensorState = state.clearPending()

    /** The state the moment is judged on: as if the unanswered reminder had not been shown. */
    fun base(state: CalSensorState): CalSensorState = state.undoShown().copy(unansweredMs = 0L)

    /**
     * The reminder shown again at [nowMs] as [kind] on [level] (waiting for a point above [idMark]): its undo goes back
     * to before the first showing; the "at most once per" mark and the kind's mark (the check's or the band's) stay at
     * the time of the first showing - a repeat late in the day must not push the next check or band reminder later
     * (critic 07.12); only the wait for a calibration ([CalSensorState.pendingSinceMs]) starts now. The band may have
     * changed since the first showing (the glucose moved): the new band gets the first showing's time as well (the
     * series is one reminder), the old band's mark goes back to before the series - it was never answered, so it may be
     * asked for again once the daily limit allows (decision of 07.12).
     */
    fun reshown(state: CalSensorState, kind: CalKind, level: CalLevel, nowMs: Long, idMark: Long): CalSensorState =
        base(state).shown(kind, level, state.lastShownMs, idMark)
            .copy(pendingSinceMs = nowMs, repeatsShown = state.repeatsShown + 1)
}
