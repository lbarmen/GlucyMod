package tk.glucodata.mod.calreminder

/**
 * JugglucoNGmod, calibration reminder: the white drop of the always-on block (the owner, 25.12) - lit or not. Lit from
 * the moment the reminder is shown while it waits for an answer ([waits]) and the glucose stays steady in range. Steady
 * is looked at with every reading ([due], [look]), not once in five minutes: the drop says "now is the moment", so it
 * goes out with the first reading that moves. It is lit again after [CalReminderSettings.stableMinutes] of steady
 * glucose in a row, as the reminder itself asks. No look for [FRESH_MS] (no readings) - not lit, and the count starts
 * anew; so it does after a restart of the app: how steady it was before is not known. Pure: no Android. Our checking
 * thread writes, the drawing asks from another.
 */
internal class CalDrop {
    private var lit = false

    /** The first look of the current steady run; 0 - not steady. */
    private var steadySinceMs = 0L

    /** The last look; 0 - none. */
    private var lastMs = 0L

    /** The reminder has just been shown: its own rules found the glucose steady for long enough. */
    @Synchronized
    fun shown(nowMs: Long) {
        lit = true
        steadySinceMs = nowMs
        lastMs = nowMs
    }

    /** Time for a look: a reading comes once a minute, other bumps in between do not count. A clock set back - yes. */
    @Synchronized
    fun due(nowMs: Long): Boolean = lastMs == 0L || nowMs - lastMs !in 0L until LOOK_GAP_MS

    /** One look while the reminder waits: [ok] - the glucose is steady and in range. */
    @Synchronized
    fun look(nowMs: Long, ok: Boolean, stableMinutes: Int) {
        if (!ok) {
            lit = false
            steadySinceMs = 0L
        } else {
            if (steadySinceMs == 0L || nowMs - lastMs !in 0L..FRESH_MS) {
                lit = false
                steadySinceMs = nowMs
            }
            if (nowMs - steadySinceMs >= stableMinutes * CalReminderPolicy.MINUTE_MS) lit = true
        }
        lastMs = nowMs
    }

    /** Nothing waits any more: answered, the series over, the reminder off, another sensor. */
    @Synchronized
    fun off() {
        lit = false
        steadySinceMs = 0L
        lastMs = 0L
    }

    /** At a drawing's clock, which may be read a moment before the last look: a little behind it still counts. */
    @Synchronized
    fun lit(nowMs: Long): Boolean = lit && nowMs - lastMs in -CalReminderPolicy.MINUTE_MS..FRESH_MS

    companion object {
        /** A look at most this often: readings come a minute apart, some a little early. */
        const val LOOK_GAP_MS = 50_000L

        /** An older look says nothing about now. */
        const val FRESH_MS = 5L * CalReminderPolicy.MINUTE_MS

        /**
         * A reminder waits for an answer at [nowMs] ([minuteOfDay] - local): on screen, or swiped or gone by itself and
         * to be repeated - later, or as soon as its rules agree ([CalRepeatPhase.DUE]); the reminder on, inside its
         * hours. "Later", "Not today", a calibration typed while it is on screen and the end of the series clear the
         * state, and so this.
         */
        fun waits(s: CalReminderSettings, state: CalSensorState, nowMs: Long, minuteOfDay: Int): Boolean =
            s.enabled && CalReminderPolicy.inWindow(minuteOfDay, s) &&
                (state.pendingSinceMs > 0L || when (CalReminderRepeat.phase(s, state, nowMs, minuteOfDay)) {
                    CalRepeatPhase.WAIT, CalRepeatPhase.DUE -> true
                    CalRepeatPhase.NONE, CalRepeatPhase.END -> false
                })
    }
}
