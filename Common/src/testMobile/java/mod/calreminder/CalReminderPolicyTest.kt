package mod.calreminder

import org.junit.Assert.assertEquals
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
import tk.glucodata.mod.calreminder.CalReminderSettings
import tk.glucodata.mod.calreminder.CalResult
import tk.glucodata.mod.calreminder.CalSensorState
import tk.glucodata.mod.calreminder.CalStability

/** JugglucoNGmod, calibration reminder: the pure rules (plan steps 1-7). Every value and time here is made up. */
class CalReminderPolicyTest {

    private val s = CalReminderSettings.DEFAULT
    private val t0 = 100L * DAY_MS
    private val noon = 12 * 60
    private val fresh = CalSensorState(sensor = "A")

    private fun p(id: Long, ago: Long, finger: Double, screen: Double = finger, manual: Boolean = true) =
        CalPoint(id, t0 - ago, finger, screen, manual)

    private fun remind(d: CalDecision): CalDecision.Remind = d as CalDecision.Remind

    // ---------- defaults: the owner's answers of 06.12 ----------

    @Test
    fun defaultsAreThePlan() {
        assertTrue(s.enabled && s.levelPoint && s.secondPoint)
        assertEquals(3, s.checkDays)
        assertEquals(9, s.startHour)
        assertEquals(21, s.endHour)
        assertEquals(24, s.minGapHours)
        assertEquals(60, s.lowMaxTenths)
        assertEquals(110, s.highMinTenths)
        assertEquals(39, s.floorTenths)
        assertEquals(160, s.ceilTenths)
        assertEquals(24, s.quietSensorHours)
        assertEquals(15, s.stableMinutes)
        assertEquals(3, s.stableChecks)
        assertEquals(7, s.levelValidDays)
        assertEquals(0, s.okTenths)
    }

    @Test
    fun sanitizedFallsBackOnValuesOutsideTheChoices() {
        val bad = s.copy(checkDays = 6, startHour = 30, lowMaxTenths = 61, okTenths = 7, levelValidDays = 0, stableMinutes = 1)
        assertEquals(s, bad.sanitized())
    }

    // ---------- levels and range ----------

    @Test
    fun levelsByTheOwnersHabit() {
        assertEquals(CalLevel.LOW, CalReminderPolicy.levelOf(4.0, s))
        assertEquals(CalLevel.LOW, CalReminderPolicy.levelOf(5.99, s))
        assertEquals(CalLevel.MID, CalReminderPolicy.levelOf(6.0, s))
        assertEquals(CalLevel.MID, CalReminderPolicy.levelOf(9.0, s))
        assertEquals(CalLevel.HIGH, CalReminderPolicy.levelOf(11.0, s))
        assertEquals(CalLevel.HIGH, CalReminderPolicy.levelOf(14.0, s))
        assertTrue(CalReminderPolicy.inRange(3.9, s))
        assertTrue(!CalReminderPolicy.inRange(3.8, s))
        assertTrue(CalReminderPolicy.inRange(16.0, s))
        assertTrue(!CalReminderPolicy.inRange(16.1, s))
        assertTrue(!CalReminderPolicy.inRange(Double.NaN, s))
    }

    // ---------- step 2: window ----------

    @Test
    fun dayWindow() {
        assertTrue(!CalReminderPolicy.inWindow(8 * 60 + 59, s))
        assertTrue(CalReminderPolicy.inWindow(9 * 60, s))
        assertTrue(CalReminderPolicy.inWindow(20 * 60 + 59, s))
        assertTrue(!CalReminderPolicy.inWindow(21 * 60, s))
    }

    @Test
    fun windowAcrossMidnight() {
        val night = s.copy(startHour = 22, endHour = 7)
        assertTrue(CalReminderPolicy.inWindow(23 * 60, night))
        assertTrue(CalReminderPolicy.inWindow(0, night))
        assertTrue(CalReminderPolicy.inWindow(6 * 60 + 59, night))
        assertTrue(!CalReminderPolicy.inWindow(7 * 60, night))
        assertTrue(!CalReminderPolicy.inWindow(12 * 60, night))
        val allDay = s.copy(startHour = 5, endHour = 5)
        assertTrue(CalReminderPolicy.inWindow(3 * 60, allDay))
    }

    @Test
    fun notTodayLastsUntilTheWindowOpens() {
        assertEquals(21 * 60, CalReminderPolicy.minutesToNextStart(noon, s)) // 12:00 -> 09:00 tomorrow
        assertEquals(1440, CalReminderPolicy.minutesToNextStart(9 * 60, s))
        assertEquals(60, CalReminderPolicy.minutesToNextStart(8 * 60, s))
        val st = CalReminderPolicy.notToday(s, fresh.copy(pendingSinceMs = t0, pendingIdMark = 5), t0, noon)
        assertEquals(t0 + 21 * HOUR_MS, st.snoozeUntilMs)
        assertEquals(0L, st.pendingSinceMs)
        // still snoozed inside the window before that moment (the minute of day is only for the window check here)
        assertEquals("snoozed", CalReminderPolicy.gate(s, st, t0 + 20 * HOUR_MS, noon, true, 100))
        assertNull(CalReminderPolicy.gate(s, st, t0 + 21 * HOUR_MS, 9 * 60, true, 100))
    }

    @Test
    fun laterIsTwoHoursAndOutlivesARestart() {
        val st = CalReminderPolicy.later(fresh, t0)
        assertEquals(t0 + 2 * HOUR_MS, st.snoozeUntilMs)
        // the state is stored: a restart reads the same value back (store test) - the gate still says snoozed
        assertEquals("snoozed", CalReminderPolicy.gate(s, st, t0 + 2 * HOUR_MS - 1, noon, true, 100))
        assertNull(CalReminderPolicy.gate(s, st, t0 + 2 * HOUR_MS, noon, true, 100))
    }

    @Test
    fun laterBringsTheSameReminderBackAfterTwoHours() {
        // critics 06.12: the marks of the shown reminder are put back, else "Later" meant a day or three
        val points = listOf(p(1, 5 * DAY_MS, 9.0))
        val noLevel = s.copy(levelPoint = false)
        val before = fresh.copy(lastShownMs = t0 - 5 * DAY_MS, checkShownMs = t0 - 5 * DAY_MS)
        val d = remind(CalReminderPolicy.choose(noLevel, before, t0, 6.2, points))
        val shown = before.shown(d.kind, d.level, t0, 1)
        val later = CalReminderPolicy.later(shown, t0)
        assertEquals(before.lastShownMs, later.lastShownMs)
        assertEquals(before.checkShownMs, later.checkShownMs)
        assertEquals(0L, later.pendingSinceMs)
        val t2 = t0 + 2 * HOUR_MS + MINUTE_MS
        assertNull(CalReminderPolicy.gate(noLevel, later, t2, noon + 121, true, 100))
        assertEquals(CalKind.CHECK, remind(CalReminderPolicy.choose(noLevel, later, t2, 6.2, points)).kind)
    }

    @Test
    fun laterOnALevelReminderAndNotTodayPutMarksBack() {
        val points = listOf(p(1, DAY_MS, 9.0))
        val shown = fresh.shown(CalKind.LEVEL, CalLevel.LOW, t0, 1)
        val later = CalReminderPolicy.later(shown, t0)
        assertEquals(0L, later.lowAskedMs)
        assertEquals(0L, later.lastShownMs)
        assertEquals(CalKind.LEVEL, remind(CalReminderPolicy.choose(s, later, t0 + 2 * HOUR_MS, 4.6, points)).kind)
        val nt = CalReminderPolicy.notToday(s, shown, t0, noon)
        assertEquals(0L, nt.lowAskedMs)
        assertEquals(t0 + 21 * HOUR_MS, nt.snoozeUntilMs)
        assertEquals(CalKind.LEVEL, remind(CalReminderPolicy.choose(s, nt, t0 + 21 * HOUR_MS, 4.6, points)).kind)
    }

    @Test
    fun laterOnTheSecondPointKeepsItArmed() {
        val armed = fresh.copy(lastShownMs = t0 - HOUR_MS, secondLevel = CalLevel.HIGH, secondUntilMs = t0 + 10 * HOUR_MS)
        val shown = armed.shown(CalKind.SECOND, CalLevel.HIGH, t0, 1)
        assertNull(shown.secondLevel)
        val later = CalReminderPolicy.later(shown, t0)
        assertEquals(CalLevel.HIGH, later.secondLevel)
        assertEquals(t0 + 10 * HOUR_MS, later.secondUntilMs)
        assertEquals(t0 - HOUR_MS, later.lastShownMs)
    }

    @Test
    fun swipeForgetsTheReminderWithoutTakingItBack() {
        val shown = fresh.shown(CalKind.LEVEL, CalLevel.LOW, t0, 1)
        val swiped = shown.clearPending()
        assertEquals(t0, swiped.lowAskedMs)
        assertEquals(t0, swiped.lastShownMs)
        assertNull(swiped.shownKind)
        // a later "Later" (none on screen) changes no mark
        assertEquals(t0, CalReminderPolicy.later(swiped, t0 + MINUTE_MS).lowAskedMs)
    }

    // ---------- steps 1-3: gates ----------

    @Test
    fun gatesInOrder() {
        assertEquals("off", CalReminderPolicy.gate(s.copy(enabled = false), fresh, t0, noon, true, 100))
        assertEquals("sensor", CalReminderPolicy.gate(s, fresh, t0, noon, false, 100))
        assertEquals("nothing on", CalReminderPolicy.gate(s.copy(levelPoint = false, checkDays = 0), fresh, t0, noon, true, 100))
        assertEquals("window", CalReminderPolicy.gate(s, fresh, t0, 22 * 60, true, 100))
        assertEquals("age unknown", CalReminderPolicy.gate(s, fresh, t0, noon, true, -1))
        assertEquals("new sensor", CalReminderPolicy.gate(s, fresh, t0, noon, true, 23))
        assertNull(CalReminderPolicy.gate(s, fresh, t0, noon, true, 24))
        assertNull(CalReminderPolicy.gate(s.copy(quietSensorHours = 0), fresh, t0, noon, true, 0))
        assertEquals("gap", CalReminderPolicy.gate(s, fresh.copy(lastShownMs = t0 - 23 * HOUR_MS), t0, noon, true, 100))
        assertNull(CalReminderPolicy.gate(s, fresh.copy(lastShownMs = t0 - 24 * HOUR_MS), t0, noon, true, 100))
    }

    @Test
    fun secondPointPassesTheDailyGap() {
        val st = fresh.copy(lastShownMs = t0 - HOUR_MS, secondLevel = CalLevel.HIGH, secondUntilMs = t0 + HOUR_MS)
        assertNull(CalReminderPolicy.gate(s, st, t0, noon, true, 100))
        assertEquals("gap", CalReminderPolicy.gate(s.copy(secondPoint = false), st, t0, noon, true, 100))
        assertEquals("gap", CalReminderPolicy.gate(s, st, t0 + 2 * HOUR_MS, noon, true, 100)) // 12 h over
    }

    // ---------- steps 5-6: which reminder ----------

    @Test
    fun levelWithoutFreshPointAsksForIt() {
        val points = listOf(p(1, DAY_MS, 9.0), p(2, DAY_MS, 13.0)) // middle and high fresh, low none
        val d = remind(CalReminderPolicy.choose(s, fresh, t0, 4.6, points))
        assertEquals(CalKind.LEVEL, d.kind)
        assertEquals(CalLevel.LOW, d.level)
        assertEquals(1, d.daysSince)
    }

    @Test
    fun freshLevelGivesNoLevelReminder() {
        val points = listOf(p(1, DAY_MS, 4.2), p(2, DAY_MS, 9.0), p(3, DAY_MS, 13.0))
        assertEquals(CalDecision.Wait("nothing due"), CalReminderPolicy.choose(s, fresh, t0, 4.6, points))
    }

    @Test
    fun freshLowAndHighCoverTheMiddle() {
        // low and high fresh, now in the middle and steady - no medium reminder
        val both = listOf(p(1, 8 * HOUR_MS, 5.0), p(2, 19 * HOUR_MS, 14.0))
        assertEquals(CalDecision.Wait("nothing due"), CalReminderPolicy.choose(s, fresh, t0, 6.2, both))
        // only one of them - the middle is still asked for
        val lowOnly = listOf(p(1, 8 * HOUR_MS, 5.0))
        assertEquals(CalLevel.MID, remind(CalReminderPolicy.choose(s, fresh, t0, 6.2, lowOnly)).level)
        val highOld = listOf(p(1, 8 * HOUR_MS, 5.0), p(2, 7 * DAY_MS + MINUTE_MS, 14.0))
        assertEquals(CalLevel.MID, remind(CalReminderPolicy.choose(s, fresh, t0, 6.2, highOld)).level)
        // the low and high levels are still asked for on their own
        assertEquals(CalLevel.HIGH, remind(CalReminderPolicy.choose(s, fresh, t0, 12.0, lowOnly)).level)
    }

    @Test
    fun levelOlderThanSevenDaysCountsAsMissing() {
        val points = listOf(p(1, 7 * DAY_MS + MINUTE_MS, 4.2), p(2, DAY_MS, 9.0))
        val d = remind(CalReminderPolicy.choose(s, fresh, t0, 4.6, points))
        assertEquals(CalKind.LEVEL, d.kind)
        assertEquals(CalLevel.LOW, d.level)
        // at 7 days sharp still fresh
        val edge = listOf(p(1, 7 * DAY_MS, 4.2), p(2, DAY_MS, 9.0))
        assertEquals(CalDecision.Wait("nothing due"), CalReminderPolicy.choose(s, fresh, t0, 4.6, edge))
    }

    @Test
    fun levelIgnoredIsNotAskedAgainForNDays() {
        val points = listOf(p(1, DAY_MS, 9.0))
        val asked = fresh.copy(lowAskedMs = t0 - 2 * DAY_MS, lastShownMs = t0 - 2 * DAY_MS)
        assertEquals(CalDecision.Wait("nothing due"), CalReminderPolicy.choose(s, asked, t0, 4.6, points))
        val later = asked.copy(lowAskedMs = t0 - 3 * DAY_MS)
        assertEquals(CalKind.LEVEL, remind(CalReminderPolicy.choose(s, later, t0, 4.6, points)).kind)
    }

    @Test
    fun checkAfterNDaysWhenAllLevelsAreFresh() {
        val points = listOf(p(1, 4 * DAY_MS, 4.2), p(2, 3 * DAY_MS, 9.0), p(3, 3 * DAY_MS + HOUR_MS, 13.0))
        val d = remind(CalReminderPolicy.choose(s, fresh, t0, 6.2, points))
        assertEquals(CalKind.CHECK, d.kind)
        assertEquals(3, d.daysSince)
        // two days - not yet
        val newer = points + p(4, 2 * DAY_MS, 7.0)
        assertEquals(CalDecision.Wait("nothing due"), CalReminderPolicy.choose(s, fresh, t0, 6.2, newer))
    }

    @Test
    fun everyCalibrationRestartsTheCount() {
        val points = listOf(p(1, 5 * DAY_MS, 9.0), p(2, MINUTE_MS, 9.5))
        assertEquals(CalDecision.Wait("nothing due"), CalReminderPolicy.choose(s.copy(levelPoint = false), fresh, t0, 6.2, points))
    }

    @Test
    fun checkIgnoredRepeatsOnlyAfterNDays() {
        val points = listOf(p(1, 5 * DAY_MS, 9.0))
        val noLevel = s.copy(levelPoint = false)
        val shown = fresh.copy(checkShownMs = t0 - 2 * DAY_MS, lastShownMs = t0 - 2 * DAY_MS)
        assertEquals(CalDecision.Wait("nothing due"), CalReminderPolicy.choose(noLevel, shown, t0, 6.2, points))
        assertEquals(CalKind.CHECK,
            remind(CalReminderPolicy.choose(noLevel, shown.copy(checkShownMs = t0 - 3 * DAY_MS), t0, 6.2, points)).kind)
    }

    @Test
    fun checkOffNoCheck() {
        val points = listOf(p(1, 10 * DAY_MS, 9.0))
        assertEquals(CalDecision.Wait("nothing due"),
            CalReminderPolicy.choose(s.copy(checkDays = 0, levelPoint = false), fresh, t0, 9.0, points))
    }

    @Test
    fun noPointsAtAllWithLevelOffIsACheckWithoutDays() {
        val d = remind(CalReminderPolicy.choose(s.copy(levelPoint = false), fresh, t0, 6.2, emptyList()))
        assertEquals(CalKind.CHECK, d.kind)
        assertEquals(-1, d.daysSince)
    }

    @Test
    fun outOfRangeNothing() {
        assertEquals(CalDecision.Wait("out of range"), CalReminderPolicy.choose(s, fresh, t0, 3.5, emptyList()))
        assertEquals(CalDecision.Wait("out of range"), CalReminderPolicy.choose(s, fresh, t0, 17.0, emptyList()))
    }

    @Test
    fun secondPointOnlyOnItsLevelAndBeforeTheGap() {
        val points = listOf(p(1, HOUR_MS, 4.2), p(2, DAY_MS, 9.0), p(3, DAY_MS, 13.0))
        val st = fresh.copy(lastShownMs = t0 - HOUR_MS, secondLevel = CalLevel.HIGH, secondUntilMs = t0 + 11 * HOUR_MS)
        assertEquals(CalKind.SECOND, remind(CalReminderPolicy.choose(s, st, t0, 12.5, points)).kind)
        assertEquals(CalDecision.Wait("gap"), CalReminderPolicy.choose(s, st, t0, 6.5, points))
    }

    @Test
    fun secondPointGoesOnceThatLevelWasCalibrated() {
        val armedAt = t0 - 2 * HOUR_MS
        val st = fresh.copy(lastShownMs = armedAt, secondLevel = CalLevel.HIGH, secondUntilMs = armedAt + 12 * HOUR_MS)
        val own = listOf(p(1, HOUR_MS, 13.0)) // typed without the reminder, after the difference
        assertEquals(CalDecision.Wait("gap"), CalReminderPolicy.choose(s, st, t0, 12.5, own))
        val older = listOf(p(1, 3 * HOUR_MS, 13.0)) // before it was armed - still asks
        assertEquals(CalKind.SECOND, remind(CalReminderPolicy.choose(s, st, t0, 12.5, older)).kind)
    }

    @Test
    fun secondPointDoesNotChain() {
        val waitingSecond = fresh.shown(CalKind.SECOND, CalLevel.HIGH, t0 - 10 * MINUTE_MS, 10)
        val off = CalReminderPolicy.result(s, waitingSecond, t0, listOf(p(11, 0, 13.0, 16.0))) as CalResult.Off
        assertNull(CalReminderPolicy.afterResult(s, waitingSecond, off, t0).secondLevel)
    }

    @Test
    fun shownStateRecordsKindAndClearsSecond() {
        val st = fresh.copy(secondLevel = CalLevel.HIGH, secondUntilMs = t0 + HOUR_MS)
        val after = st.shown(CalKind.SECOND, CalLevel.HIGH, t0, 42)
        assertEquals(t0, after.lastShownMs)
        assertEquals(t0, after.highAskedMs)
        assertEquals(t0, after.pendingSinceMs)
        assertEquals(42L, after.pendingIdMark)
        assertNull(after.secondLevel)
        assertEquals(t0, fresh.shown(CalKind.CHECK, CalLevel.MID, t0, 1).checkShownMs)
        assertEquals(t0, fresh.shown(CalKind.LEVEL, CalLevel.LOW, t0, 1).lowAskedMs)
    }

    // ---------- step 7: result ----------

    private val waiting = fresh.copy(pendingSinceMs = t0 - 10 * MINUTE_MS, pendingIdMark = 10)

    @Test
    fun noNewPointKeepsWaitingThenExpires() {
        val old = listOf(p(10, DAY_MS, 6.0, 6.3))
        assertNull(CalReminderPolicy.result(s, waiting, t0, old))
        assertEquals(CalResult.Expired, CalReminderPolicy.result(s, waiting, t0 + 50 * MINUTE_MS, old))
        assertNull(CalReminderPolicy.result(s, fresh, t0, old)) // nothing pending
    }

    @Test
    fun journalPointGivesNoResult() {
        val pts = listOf(p(11, 0, 6.0, 9.0, manual = false))
        assertNull(CalReminderPolicy.result(s, waiting, t0, pts))
    }

    @Test
    fun fineWithinMeterAccuracy() {
        // below 5.55: 0.83 absolute
        assertTrue(CalReminderPolicy.result(s, waiting, t0, listOf(p(11, 0, 4.6, 5.4))) is CalResult.Fine)
        assertTrue(CalReminderPolicy.result(s, waiting, t0, listOf(p(11, 0, 4.6, 5.5))) is CalResult.Off)
        // above: 15 %
        assertTrue(CalReminderPolicy.result(s, waiting, t0, listOf(p(11, 0, 10.0, 11.5))) is CalResult.Fine)
        assertTrue(CalReminderPolicy.result(s, waiting, t0, listOf(p(11, 0, 10.0, 11.6))) is CalResult.Off)
    }

    @Test
    fun fixedTolerance() {
        val one = s.copy(okTenths = 10)
        assertTrue(CalReminderPolicy.result(one, waiting, t0, listOf(p(11, 0, 10.0, 11.0))) is CalResult.Fine)
        assertTrue(CalReminderPolicy.result(one, waiting, t0, listOf(p(11, 0, 10.0, 11.2))) is CalResult.Off)
    }

    @Test
    fun bigDifferenceAsksForTheOtherLevel() {
        val low = CalReminderPolicy.result(s, waiting, t0, listOf(p(11, 0, 4.2, 5.6))) as CalResult.Off
        assertEquals(CalLevel.HIGH, low.other)
        val high = CalReminderPolicy.result(s, waiting, t0, listOf(p(11, 0, 13.0, 15.5))) as CalResult.Off
        assertEquals(CalLevel.LOW, high.other)
        val midLow = CalReminderPolicy.result(s, waiting, t0, listOf(p(11, 0, 7.0, 9.0))) as CalResult.Off
        assertEquals(CalLevel.HIGH, midLow.other)
        val midHigh = CalReminderPolicy.result(s, waiting, t0, listOf(p(11, 0, 10.0, 12.0))) as CalResult.Off
        assertEquals(CalLevel.LOW, midHigh.other)
        val after = CalReminderPolicy.afterResult(s, waiting, low, t0)
        assertEquals(0L, after.pendingSinceMs)
        assertEquals(CalLevel.HIGH, after.secondLevel)
        assertEquals(t0 + 12 * HOUR_MS, after.secondUntilMs)
        assertNull(CalReminderPolicy.afterResult(s.copy(secondPoint = false), waiting, low, t0).secondLevel)
    }

    @Test
    fun newestTypedPointCountsAndNoScreenValueSaysNothing() {
        val pts = listOf(p(11, 0, 6.0, 9.0), p(12, 0, 6.0, 6.1))
        assertTrue(CalReminderPolicy.result(s, waiting, t0, pts) is CalResult.Fine)
        assertEquals(CalResult.NoCompare, CalReminderPolicy.result(s, waiting, t0, listOf(p(11, 0, 6.0, 0.0))))
    }

    @Test
    fun mgdlUserGetsTheSameRules() {
        // the inputs convert to mmol/L: 83 mg/dL finger, 98 on screen -> 0.83 mmol/L apart, at the edge of fine
        val f = 83.0 / CalReminderPolicy.MGDL_PER_MMOL
        val sc = 98.0 / CalReminderPolicy.MGDL_PER_MMOL
        assertTrue(CalReminderPolicy.result(s, waiting, t0, listOf(p(11, 0, f, sc))) is CalResult.Fine)
        assertEquals(CalLevel.LOW, CalReminderPolicy.levelOf(f, s))
    }

    // ---------- steady ----------

    @Test
    fun steadyNeedsThreeChecksInARow() {
        val st = CalStability()
        assertEquals(1, st.feed(t0, true))
        assertEquals(2, st.feed(t0 + 5 * MINUTE_MS, true))
        assertEquals(0, st.feed(t0 + 10 * MINUTE_MS, false))
        assertEquals(1, st.feed(t0 + 15 * MINUTE_MS, true))
        assertEquals(2, st.feed(t0 + 20 * MINUTE_MS, true))
        assertEquals(3, st.feed(t0 + 25 * MINUTE_MS, true))
    }

    @Test
    fun aLongGapStartsAgain() {
        val st = CalStability()
        st.feed(t0, true)
        st.feed(t0 + 5 * MINUTE_MS, true)
        assertEquals(1, st.feed(t0 + 30 * MINUTE_MS, true))
        st.reset()
        assertEquals(0, st.streak)
    }
}
