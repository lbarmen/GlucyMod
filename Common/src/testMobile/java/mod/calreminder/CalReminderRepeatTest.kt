package mod.calreminder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.mod.calreminder.CalDecision
import tk.glucodata.mod.calreminder.CalKind
import tk.glucodata.mod.calreminder.CalLevel
import tk.glucodata.mod.calreminder.CalPoint
import tk.glucodata.mod.calreminder.CalReminderPolicy
import tk.glucodata.mod.calreminder.CalReminderPolicy.DAY_MS
import tk.glucodata.mod.calreminder.CalReminderPolicy.HOUR_MS
import tk.glucodata.mod.calreminder.CalReminderPolicy.MINUTE_MS
import tk.glucodata.mod.calreminder.CalReminderRepeat
import tk.glucodata.mod.calreminder.CalReminderSettings
import tk.glucodata.mod.calreminder.CalRepeatPhase
import tk.glucodata.mod.calreminder.CalResult
import tk.glucodata.mod.calreminder.CalSensorState

/**
 * JugglucoNGmod, calibration reminder: the repeat of a reminder nobody answered (07.12) - swiped or gone by itself, it
 * comes again after the chosen interval when the moment still fits; "Later", "Not today", a calibration, the window
 * over and the repeat off end it; a repeat does not push the "at most once per" mark. Made-up values and times only.
 */
class CalReminderRepeatTest {

    private val s = CalReminderSettings.DEFAULT
    private val t0 = 100L * DAY_MS
    private val noon = 12 * 60
    private val fresh = CalSensorState(sensor = "A")

    /** A low reminder shown at [at] (the day before nothing was shown), waiting for a point above id 5. */
    private fun shownLow(at: Long = t0) = fresh.shown(CalKind.LEVEL, CalLevel.LOW, at, 5)

    private fun p(id: Long, at: Long, finger: Double, manual: Boolean = true) = CalPoint(id, at, finger, finger, manual)

    @Test
    fun theSettingIsOneHourByDefault() {
        assertEquals(60, s.repeatMinutes)
        assertEquals(listOf(0, 30, 60, 120, 240), CalReminderSettings.REPEAT_MINUTES)
        assertEquals(60, s.copy(repeatMinutes = 45).sanitized().repeatMinutes)
        assertEquals(0, s.copy(repeatMinutes = 0).sanitized().repeatMinutes)
    }

    @Test
    fun aSwipeKeepsTheReminderForARepeat() {
        val swiped = CalReminderRepeat.unanswered(s, shownLow())
        assertEquals(0L, swiped.pendingSinceMs)
        assertEquals(t0, swiped.unansweredMs)
        // its marks stay as shown, its undo too
        assertEquals(t0, swiped.lowAskedMs)
        assertEquals(t0, swiped.lastShownMs)
        assertEquals(CalKind.LEVEL, swiped.shownKind)
        assertEquals(5L, swiped.pendingIdMark)
        // nothing on screen: unchanged
        assertEquals(fresh, CalReminderRepeat.unanswered(s, fresh))
    }

    @Test
    fun theHourOverWithoutACalibrationIsNotAnsweredEither() {
        val expired = CalReminderPolicy.afterResult(s, shownLow(), CalResult.Expired, t0 + HOUR_MS)
        assertEquals(t0, expired.unansweredMs)
        assertEquals(0L, expired.pendingSinceMs)
    }

    @Test
    fun repeatOffForgetsItAsBefore() {
        val off = s.copy(repeatMinutes = 0)
        val swiped = CalReminderRepeat.unanswered(off, shownLow())
        assertEquals(0L, swiped.unansweredMs)
        assertNull(swiped.shownKind)
        assertEquals("the marks stay", t0, swiped.lowAskedMs)
        assertEquals(CalRepeatPhase.NONE, CalReminderRepeat.phase(off, swiped, t0 + 5 * HOUR_MS, noon + 300))
        // turned off while one waits: the repeats end
        val waiting = CalReminderRepeat.unanswered(s, shownLow())
        assertEquals(CalRepeatPhase.END, CalReminderRepeat.phase(off, waiting, t0 + 2 * HOUR_MS, noon + 120))
    }

    @Test
    fun itWaitsTheChosenIntervalFromTheShowing() {
        val swiped = CalReminderRepeat.unanswered(s, shownLow())
        assertEquals(CalRepeatPhase.WAIT, CalReminderRepeat.phase(s, swiped, t0 + 59 * MINUTE_MS, noon + 59))
        assertEquals(CalRepeatPhase.DUE, CalReminderRepeat.phase(s, swiped, t0 + 60 * MINUTE_MS, noon + 60))
        for (m in listOf(30, 120, 240)) {
            val c = s.copy(repeatMinutes = m)
            assertEquals("$m", CalRepeatPhase.WAIT, CalReminderRepeat.phase(c, swiped, t0 + (m - 1) * MINUTE_MS, noon))
            assertEquals("$m", CalRepeatPhase.DUE, CalReminderRepeat.phase(c, swiped, t0 + m * MINUTE_MS, noon + m))
        }
        // still on screen: no repeat question at all
        assertEquals(CalRepeatPhase.NONE, CalReminderRepeat.phase(s, shownLow(), t0 + 3 * HOUR_MS, noon + 180))
    }

    @Test
    fun theWindowOverEndsTheRepeatsUntilTheNextDay() {
        val swiped = CalReminderRepeat.unanswered(s, shownLow())
        // 21:30, the window 9-21 is over
        assertEquals(CalRepeatPhase.END, CalReminderRepeat.phase(s, swiped, t0 + 2 * HOUR_MS, 21 * 60 + 30))
        val ended = CalReminderRepeat.end(swiped)
        assertEquals(0L, ended.unansweredMs)
        // the marks of the reminder shown stay (as a swipe left them before): the gap counts from it
        assertEquals(t0, ended.lastShownMs)
        assertEquals(t0, ended.lowAskedMs)
        assertEquals("gap", CalReminderPolicy.gate(s, ended, t0 + 13 * HOUR_MS, 10 * 60, true, 100))
        // a window "all day": the repeats end once the gap since the first showing is over
        val allDay = s.copy(startHour = 0, endHour = 0)
        assertEquals(CalRepeatPhase.DUE, CalReminderRepeat.phase(allDay, swiped, t0 + 23 * HOUR_MS, 3 * 60))
        assertEquals(CalRepeatPhase.END, CalReminderRepeat.phase(allDay, swiped, t0 + 24 * HOUR_MS, 3 * 60))
    }

    @Test
    fun theMomentIsJudgedAsIfItHadNotBeenShown() {
        val swiped = CalReminderRepeat.unanswered(s, shownLow())
        val base = CalReminderRepeat.base(swiped)
        // the gap and the band's mark of the unanswered reminder do not block its repeat
        assertNull(CalReminderPolicy.gate(s, base, t0 + HOUR_MS, noon + 60, true, 100))
        val d = CalReminderPolicy.choose(s, base, t0 + HOUR_MS, 4.5, emptyList())
        assertEquals(CalDecision.Remind(CalKind.LEVEL, CalLevel.LOW, -1), d)
        // the glucose moved to the middle: the level and text are taken anew
        val mid = CalReminderPolicy.choose(s, base, t0 + HOUR_MS, 8.0, emptyList())
        assertEquals(CalLevel.MID, (mid as CalDecision.Remind).level)
        // out of range now: no repeat this time (the next steady moment may)
        assertTrue(CalReminderPolicy.choose(s, base, t0 + HOUR_MS, 20.0, emptyList()) is CalDecision.Wait)
        // outside the window the gate stops it as well
        assertEquals("window", CalReminderPolicy.gate(s, base, t0 + HOUR_MS, 22 * 60, true, 100))
    }

    @Test
    fun aRepeatDoesNotPushTheDailyMark() {
        val swiped = CalReminderRepeat.unanswered(s, shownLow())
        val again = CalReminderRepeat.reshown(swiped, CalKind.LEVEL, CalLevel.LOW, t0 + 2 * HOUR_MS, 7)
        assertEquals("the gap still counts from the first showing", t0, again.lastShownMs)
        assertEquals(t0 + 2 * HOUR_MS, again.pendingSinceMs)
        assertEquals(7L, again.pendingIdMark)
        assertEquals(0L, again.unansweredMs)
        assertEquals(1, again.repeatsShown)
        // the band's mark stays at the first showing too (critic 07.12)
        assertEquals(t0, again.lowAskedMs)
        // the check "after 1 day": a repeat at 20:00 does not push the next check to the next evening
        val checkSet = s.copy(checkDays = 1)
        val check = CalReminderRepeat.unanswered(checkSet, fresh.shown(CalKind.CHECK, CalLevel.MID, t0, 5))
        val checkAgain = CalReminderRepeat.reshown(check, CalKind.CHECK, CalLevel.MID, t0 + 8 * HOUR_MS, 7)
        assertEquals(t0, checkAgain.checkShownMs)
        assertEquals(t0, checkAgain.lastShownMs)
        assertEquals(t0 + 8 * HOUR_MS, checkAgain.pendingSinceMs)
        // the band changed at the repeat: the new band gets the first showing's time, the old one goes back
        val moved = CalReminderRepeat.reshown(swiped, CalKind.LEVEL, CalLevel.MID, t0 + 2 * HOUR_MS, 7)
        assertEquals(t0, moved.midAskedMs)
        assertEquals(0L, moved.lowAskedMs)
        // its hour counts from the repeat: gone by itself, the next repeat counts from it
        assertEquals(t0 + 2 * HOUR_MS, CalReminderRepeat.unanswered(s, moved).unansweredMs)
        // the next ordinary reminder may come 24 h after the first showing, not after the repeat
        val done = again.clearPending()
        assertEquals("gap", CalReminderPolicy.gate(s, done, t0 + 23 * HOUR_MS, noon, true, 100))
        assertNull(CalReminderPolicy.gate(s, done, t0 + 24 * HOUR_MS, noon, true, 100))
        // swiped again: the next repeat counts from the repeat
        val swipedAgain = CalReminderRepeat.unanswered(s, again)
        assertEquals(t0 + 2 * HOUR_MS, swipedAgain.unansweredMs)
        assertEquals(CalRepeatPhase.WAIT, CalReminderRepeat.phase(s, swipedAgain, t0 + 2 * HOUR_MS + 30 * MINUTE_MS, noon + 150))
    }

    /** The unanswered reminder after [n] repeats, each swiped an hour after the last showing. */
    private fun swipedAfterRepeats(n: Int, set: CalReminderSettings = s): CalSensorState {
        var st = CalReminderRepeat.unanswered(set, shownLow())
        for (i in 1..n) {
            st = CalReminderRepeat.unanswered(set, CalReminderRepeat.reshown(st, CalKind.LEVEL, CalLevel.LOW, t0 + i * HOUR_MS, 5L + i))
        }
        return st
    }

    @Test
    fun howManyRepeatsIsASettingThreeByDefault() {
        assertEquals(3, s.maxRepeats)
        assertEquals(listOf(1, 2, 3, 5, 0), CalReminderSettings.MAX_REPEATS)
        assertEquals("not a choice: the default", 3, s.copy(maxRepeats = 4).sanitized().maxRepeats)
        assertEquals(0, s.copy(maxRepeats = 0).sanitized().maxRepeats)
        assertFalse(CalReminderRepeat.limitReached(10, 0))
        assertFalse(CalReminderRepeat.limitReached(1, 2))
        assertTrue(CalReminderRepeat.limitReached(2, 2))
    }

    @Test
    fun theLimitUsedUpEndsTheSeries() {
        val one = s.copy(maxRepeats = 1)
        // one repeat shown and swiped: no more; the series ends and the reminder waits for its usual time
        val afterOne = swipedAfterRepeats(1, one)
        assertEquals(1, afterOne.repeatsShown)
        assertEquals(CalRepeatPhase.END, CalReminderRepeat.phase(one, afterOne, t0 + 3 * HOUR_MS, noon + 180))
        val ended = CalReminderRepeat.end(afterOne)
        assertEquals(0, ended.repeatsShown)
        assertEquals(t0, ended.lowAskedMs)
        assertEquals("gap", CalReminderPolicy.gate(one, ended, t0 + 3 * HOUR_MS, noon + 180, true, 100))
        // three: the second and third still come, not a fourth
        assertEquals(CalRepeatPhase.DUE, CalReminderRepeat.phase(s, swipedAfterRepeats(2), t0 + 4 * HOUR_MS, noon + 240))
        assertEquals(CalRepeatPhase.END, CalReminderRepeat.phase(s, swipedAfterRepeats(3), t0 + 5 * HOUR_MS, noon + 300))
        // no limit: they go on
        val none = s.copy(maxRepeats = 0)
        assertEquals(CalRepeatPhase.DUE, CalReminderRepeat.phase(none, swipedAfterRepeats(6, none), t0 + 8 * HOUR_MS, 9 * 60 + 30))
    }

    @Test
    fun theCountStartsAgainWithEachSeries() {
        val twice = swipedAfterRepeats(2)
        assertEquals(2, twice.repeatsShown)
        assertEquals("the end of a series", 0, CalReminderRepeat.end(twice).repeatsShown)
        val onScreen = CalReminderRepeat.reshown(twice, CalKind.LEVEL, CalLevel.LOW, t0 + 3 * HOUR_MS, 9)
        assertEquals(3, onScreen.repeatsShown)
        assertEquals("Later", 0, CalReminderPolicy.later(onScreen, t0 + 3 * HOUR_MS).repeatsShown)
        assertEquals("Not today", 0, CalReminderPolicy.notToday(s, onScreen, t0 + 3 * HOUR_MS, noon + 180).repeatsShown)
        val typed = CalReminderPolicy.result(s, onScreen, t0 + 3 * HOUR_MS + 5 * MINUTE_MS, listOf(p(10, t0 + 3 * HOUR_MS, 4.5)))!!
        assertEquals("a calibration", 0, CalReminderPolicy.afterResult(s, onScreen, typed, t0 + 3 * HOUR_MS + 5 * MINUTE_MS).repeatsShown)
    }

    @Test
    fun laterAndNotTodayOnARepeatTakeEverythingBack() {
        val again = CalReminderRepeat.reshown(CalReminderRepeat.unanswered(s, shownLow()), CalKind.LEVEL, CalLevel.LOW, t0 + 2 * HOUR_MS, 7)
        val later = CalReminderPolicy.later(again, t0 + 2 * HOUR_MS + MINUTE_MS)
        assertEquals("back to before the first showing", 0L, later.lastShownMs)
        assertEquals(0L, later.lowAskedMs)
        assertEquals(0L, later.unansweredMs)
        assertEquals(t0 + 4 * HOUR_MS + MINUTE_MS, later.snoozeUntilMs)
        assertEquals(CalRepeatPhase.NONE, CalReminderRepeat.phase(s, later, t0 + 3 * HOUR_MS, noon + 180))
        val notToday = CalReminderPolicy.notToday(s, again, t0 + 2 * HOUR_MS, noon + 120)
        assertEquals(0L, notToday.unansweredMs)
        assertEquals(CalRepeatPhase.NONE, CalReminderRepeat.phase(s, notToday, t0 + 5 * HOUR_MS, noon + 300))
        assertTrue(notToday.snoozeUntilMs > t0 + 5 * HOUR_MS)
    }

    @Test
    fun aCalibrationEndsTheRepeats() {
        val swiped = CalReminderRepeat.unanswered(s, shownLow())
        assertFalse(CalReminderRepeat.calibratedSince(swiped, listOf(p(5, t0 - DAY_MS, 6.0))))
        assertFalse("not typed by hand", CalReminderRepeat.calibratedSince(swiped, listOf(p(6, t0 + MINUTE_MS, 6.0, manual = false))))
        assertTrue(CalReminderRepeat.calibratedSince(swiped, listOf(p(6, t0 + MINUTE_MS, 6.0))))
        // a result while on screen: no repeat
        val res = CalReminderPolicy.result(s, shownLow(), t0 + 10 * MINUTE_MS, listOf(p(6, t0 + 5 * MINUTE_MS, 4.5))) as CalResult
        val after = CalReminderPolicy.afterResult(s, shownLow(), res, t0 + 10 * MINUTE_MS)
        assertEquals(0L, after.unansweredMs)
        assertEquals(CalRepeatPhase.NONE, CalReminderRepeat.phase(s, after, t0 + 3 * HOUR_MS, noon + 180))
    }
}
