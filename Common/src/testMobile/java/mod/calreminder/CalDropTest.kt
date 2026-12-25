package mod.calreminder

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.mod.calreminder.CalDrop
import tk.glucodata.mod.calreminder.CalKind
import tk.glucodata.mod.calreminder.CalLevel
import tk.glucodata.mod.calreminder.CalReminderPolicy
import tk.glucodata.mod.calreminder.CalReminderPolicy.DAY_MS
import tk.glucodata.mod.calreminder.CalReminderPolicy.HOUR_MS
import tk.glucodata.mod.calreminder.CalReminderPolicy.MINUTE_MS
import tk.glucodata.mod.calreminder.CalReminderRepeat
import tk.glucodata.mod.calreminder.CalReminderSettings
import tk.glucodata.mod.calreminder.CalResult
import tk.glucodata.mod.calreminder.CalSensorState

/**
 * JugglucoNGmod, calibration reminder: the drop of the always-on block (build 48) - lit with the reminder, out with the
 * first reading that moves and with every kind of answer, lit again after steady glucose in a row. Made-up times only.
 */
class CalDropTest {

    private val s = CalReminderSettings.DEFAULT // steady for 15 min
    private val t0 = 100L * DAY_MS
    private val noon = 12 * 60
    private val drop = CalDrop()

    /** Looks once a minute from minute [from] to [to] after [t0]. */
    private fun looks(from: Int, to: Int, ok: Boolean = true) {
        for (m in from..to) drop.look(t0 + m * MINUTE_MS, ok, s.stableMinutes)
    }

    private fun lit(minute: Int) = drop.lit(t0 + minute * MINUTE_MS)

    @Test
    fun litWithTheReminderAndWhileTheGlucoseStaysSteady() {
        assertFalse(lit(0))
        drop.shown(t0)
        assertTrue(lit(0))
        looks(1, 40)
        assertTrue(lit(40))
    }

    @Test
    fun theFirstReadingThatMovesPutsItOut() {
        drop.shown(t0)
        looks(1, 7)
        drop.look(t0 + 8 * MINUTE_MS, false, s.stableMinutes)
        assertFalse(lit(8))
    }

    @Test
    fun litAgainAfterTheWholeSteadyTimeInARow() {
        drop.shown(t0)
        looks(1, 1, ok = false)
        looks(2, 16)
        assertFalse("14 min steady", lit(16))
        looks(17, 17)
        assertTrue("15 min steady", lit(17))
        // a move in between starts the count anew
        looks(18, 18, ok = false)
        looks(19, 30)
        looks(31, 31, ok = false)
        looks(32, 46)
        assertFalse(lit(46))
        looks(47, 47)
        assertTrue(lit(47))
    }

    @Test
    fun theChosenSteadyTimeCounts() {
        for (m in 0..9) drop.look(t0 + m * MINUTE_MS, true, 10)
        assertFalse(lit(9))
        drop.look(t0 + 10 * MINUTE_MS, true, 10)
        assertTrue(lit(10))
    }

    @Test
    fun withoutReadingsItGoesOutAfterFiveMinutesAndCountsAnew() {
        drop.shown(t0)
        looks(1, 2)
        assertTrue(lit(7))
        assertFalse(lit(8))
        // the readings are back: the time without them is not known to be steady
        looks(20, 20)
        assertFalse(lit(20))
        looks(21, 34)
        assertFalse(lit(34))
        looks(35, 35)
        assertTrue(lit(35))
    }

    @Test
    fun aRestartOfTheAppCountsFromNothing() {
        looks(0, 14)
        assertFalse(lit(14))
        looks(15, 15)
        assertTrue(lit(15))
    }

    @Test
    fun anAnswerPutsItOutAndForgetsTheCount() {
        drop.shown(t0)
        looks(1, 5)
        drop.off()
        assertFalse(lit(5))
        looks(6, 20)
        assertFalse(lit(20))
    }

    @Test
    fun aLookWithEveryReadingNotWithEveryBump() {
        assertTrue(drop.due(t0))
        drop.shown(t0)
        assertFalse(drop.due(t0 + 49_999))
        assertTrue(drop.due(t0 + 50_000))
        // the clock set back must not stop the looks
        assertTrue(drop.due(t0 - HOUR_MS))
        drop.off()
        assertTrue(drop.due(t0 + 1))
    }

    @Test
    fun theClockSetBackIsNotSteadyTime() {
        drop.shown(t0)
        assertTrue("a drawing that read its clock just before the look", drop.lit(t0 - 500))
        assertFalse(drop.lit(t0 - HOUR_MS))
        drop.look(t0 - HOUR_MS, true, s.stableMinutes)
        assertFalse(drop.lit(t0 - HOUR_MS))
    }

    // ---------- does a reminder wait ----------

    private val shown = CalSensorState(sensor = "A").shown(CalKind.LEVEL, CalLevel.LOW, t0, 5)

    private fun waits(state: CalSensorState, minute: Int = 10, settings: CalReminderSettings = s) =
        CalDrop.waits(settings, state, t0 + minute * MINUTE_MS, noon + minute)

    @Test
    fun itWaitsOnScreenAndSwipedUntilTheRepeat() {
        assertFalse("nothing shown", waits(CalSensorState(sensor = "A")))
        assertTrue(waits(shown))
        val swiped = CalReminderRepeat.unanswered(s, shown)
        assertTrue(waits(swiped))
        assertTrue(waits(swiped, 59))
        assertFalse("the repeat is due: judged anew, lit again when it is shown", waits(swiped, 60))
        // "remind again" is off: a swipe is the end of it
        val once = s.copy(repeatMinutes = 0)
        assertFalse(waits(CalReminderRepeat.unanswered(once, shown), settings = once))
    }

    @Test
    fun everyAnswerEndsTheWait() {
        val now = t0 + 10 * MINUTE_MS
        assertFalse("later", waits(CalReminderPolicy.later(shown, now), 11))
        assertFalse("not today", waits(CalReminderPolicy.notToday(s, shown, now, noon + 10), 11))
        assertFalse("calibrated", waits(CalReminderPolicy.afterResult(s, shown, CalResult.Fine(6.0, 6.1), now), 11))
        assertFalse("a big difference", waits(CalReminderPolicy.afterResult(s, shown, CalResult.Off(6.0, 9.0, CalLevel.HIGH), now), 11))
        // "Later" on a swiped one too
        assertFalse(waits(CalReminderPolicy.later(CalReminderRepeat.unanswered(s, shown), now), 11))
    }

    @Test
    fun theEndOfTheSeriesTheHoursAndTheSwitchEndIt() {
        val last = shown.copy(repeatsShown = s.maxRepeats)
        assertTrue("the last repeat still on screen", waits(last))
        assertFalse("and swiped", waits(CalReminderRepeat.unanswered(s, last)))
        assertFalse("turned off", waits(shown, settings = s.copy(enabled = false)))
        assertFalse("21:30, the hours 9-21 are over", CalDrop.waits(s, shown, t0 + HOUR_MS / 2, 21 * 60 + 30))
        assertFalse("another sensor starts from zero", waits(CalSensorState(sensor = "B")))
    }
}
