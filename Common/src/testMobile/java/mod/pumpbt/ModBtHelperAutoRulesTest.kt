package mod.pumpbt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.mod.pumpbt.ModBtHelperRules
import tk.glucodata.mod.pumpbt.ModBtHelperRules.Auto
import tk.glucodata.mod.pumpbt.ModBtHelperRules.AutoGuard
import tk.glucodata.mod.pumpbt.ModBtHelperRules.Fail
import tk.glucodata.mod.pumpbt.ModBtHelperRules.Kind
import tk.glucodata.mod.pumpbt.ModBtHelperRules.Mode
import tk.glucodata.mod.pumpbt.ModBtHelperRules.Parsed
import tk.glucodata.mod.pumpbt.ModBtHelperRules.Verdict

/** Pairing insurance, step 2: the automatic restart's decision, its loop guard, the daily check and the notices. */
class ModBtHelperAutoRulesTest {

    private val now = 1_800_000_000_000L
    private val min = 60_000L

    private fun decide(
        pairing: Boolean = false, switchOn: Boolean = true, kind: Kind = Kind.WORKS, ever: Boolean = true,
        bluetoothOn: Boolean = true, busy: Boolean = false, guard: AutoGuard = AutoGuard(), front: Boolean = false, at: Long = now,
    ) = ModBtHelperRules.autoDecide(pairing, switchOn, kind, ever, bluetoothOn, busy, at, guard, front)

    @Test
    fun thresholdIsTheOwnersTwentyFiveSecondsBeforeAndroidsThirty() {
        assertEquals(25_000L, ModBtHelperRules.AUTO_RESTART_MS)
        assertTrue(ModBtHelperRules.AUTO_WAKE_MS > ModBtHelperRules.AUTO_RESTART_MS)
        assertTrue("the restart must come before Android's 30 s", ModBtHelperRules.AUTO_RESTART_MS < 30_000L)
    }

    @Test
    fun goesWithOurHelperTheSwitchOnAndBluetoothOn() {
        assertEquals(Auto.GO, decide())
        // an older helper of ours still works
        assertEquals(Auto.GO, decide(kind = Kind.UPDATE))
    }

    @Test
    fun neverDuringAPairing() {
        assertEquals(Auto.PAIRING, decide(pairing = true))
        // a pairing wins over everything, also a loop
        assertEquals(Auto.PAIRING, decide(pairing = true, guard = AutoGuard(inRow = ModBtHelperRules.AUTO_LOOP_LIMIT)))
    }

    @Test
    fun theSwitchAndTheHelperDecide() {
        assertEquals(Auto.SWITCH_OFF, decide(switchOn = false))
        assertEquals(Auto.NOT_INSTALLED, decide(kind = Kind.NONE))
        assertEquals(Auto.NOT_INSTALLED, decide(kind = Kind.NOT_INSTALLED, ever = false))
        assertEquals(Auto.HELPER_GONE, decide(kind = Kind.NOT_INSTALLED, ever = true))
        assertEquals(Auto.FOREIGN, decide(kind = Kind.FOREIGN))
        // switched off: nothing told even with the helper gone
        assertEquals(Auto.SWITCH_OFF, decide(switchOn = false, kind = Kind.NOT_INSTALLED, ever = true))
    }

    @Test
    fun bluetoothOffOrBusyStops() {
        assertEquals(Auto.BLUETOOTH_OFF, decide(bluetoothOn = false))
        assertEquals(Auto.BUSY, decide(busy = true))
    }

    @Test
    fun notMoreOftenThanEveryTwentySeconds() {
        assertEquals(20_000L, ModBtHelperRules.AUTO_MIN_GAP_MS)
        assertTrue(
            "a real cycle (the pump back, then held this long) is longer than the gap: the gap never stops one",
            ModBtHelperRules.AUTO_MIN_GAP_MS < ModBtHelperRules.AUTO_RESTART_MS,
        )
        val g = AutoGuard(lastAtMs = now - 19_000L, inRow = 1)
        assertEquals(Auto.TOO_SOON, decide(guard = g))
        assertEquals(Auto.GO, decide(guard = g.copy(lastAtMs = now - 20_000L)))
        // 13.12 10:15:25.768: the third restart of a spell, 57 s after the second - refused at 60 s, goes now
        assertEquals(Auto.GO, decide(guard = g.copy(lastAtMs = now - 57_000L, inRow = 2)))
        // the pump came back 56 s after a restart (the slowest seen) and hung again within 5 min: restarted again
        assertEquals(Auto.GO, decide(guard = g.copy(lastAtMs = now - 56_000L - ModBtHelperRules.AUTO_RESTART_MS)))
        // the clock went back: counts as long ago
        assertEquals(Auto.GO, decide(guard = g.copy(lastAtMs = now + 10 * min)))
        // the server in front keeps the gap too
        assertEquals(Auto.TOO_SOON, decide(guard = g, front = true))
    }

    @Test
    fun tenInARowHalfAMinuteApartStillRest() {
        assertEquals(10, ModBtHelperRules.AUTO_LOOP_LIMIT)
        var g = AutoGuard()
        var t = now
        // the shortest real cycle, about 30 s: every one goes, and the loop guard still stops the eleventh
        repeat(ModBtHelperRules.AUTO_LOOP_LIMIT) {
            assertEquals(Auto.GO, decide(guard = g, at = t))
            g = ModBtHelperRules.afterAuto(g, t, front = false)
            t += 30_000L
        }
        assertEquals(Auto.LOOP_STOP, decide(guard = g, at = t))
    }

    @Test
    fun theSpellOf13DecemberIsCarriedThrough() {
        // restarts at 10:13:09 and 10:14:28, then hung connections at about 10:15:00, 10:15:54 and 10:19:17: each one's
        // check at its 25th second gets its restart (with 60 s and 3 in a row the third was refused and the fourth rested)
        val start = now
        val at = listOf(0L, 79_000L, 136_500L, 190_000L, 393_000L).map { start + it }
        var g = AutoGuard()
        for (t in at) {
            assertEquals(Auto.GO, decide(guard = g, at = t))
            g = ModBtHelperRules.afterAuto(g, t, front = false)
        }
        assertEquals(5, g.inRow)
        // the pump encrypted at last: the count starts again
        assertEquals(0, ModBtHelperRules.afterEncryption(g).inRow)
    }

    @Test
    fun aRefusedStartIsNotCounted() {
        val g = AutoGuard(lastAtMs = now - 10 * min, inRow = 2)
        // a check ran already: the cycle did not start - nothing changes, the next held pump still gets its restart
        assertEquals(g, ModBtHelperRules.afterAttempt(g, now, front = false, started = false))
        val started = ModBtHelperRules.afterAttempt(g, now, front = false, started = true)
        assertEquals(3, started.inRow)
        assertEquals(now, started.lastAtMs)
        assertEquals(2, ModBtHelperRules.afterAttempt(g, now, front = true, started = true).inRow)
    }

    @Test
    fun theCheckIsArmedOnlyWithinAndroidsThirtySeconds() {
        assertEquals(25_000L, ModBtHelperRules.autoCheckDelay(0L))
        assertEquals(1_000L, ModBtHelperRules.autoCheckDelay(24_000L))
        // a repeated "connected" past 25 s: at once
        assertEquals(0L, ModBtHelperRules.autoCheckDelay(27_000L))
        // a connection time left over from a closed server (or too late to help): nothing armed
        assertNull(ModBtHelperRules.autoCheckDelay(30_000L))
        assertNull(ModBtHelperRules.autoCheckDelay(10 * min))
    }

    @Test
    fun theHelperIsBoundInAdvanceBeforeTheRestart() {
        assertTrue(ModBtHelperRules.PREBIND_AT_MS < ModBtHelperRules.AUTO_RESTART_MS)
        assertTrue(ModBtHelperRules.PREBIND_AT_MS + ModBtHelperRules.PREBIND_LIMIT_MS > ModBtHelperRules.BOND_ERASE_MS)
        assertEquals(15_000L, ModBtHelperRules.prebindDelay(0L))
        assertEquals(0L, ModBtHelperRules.prebindDelay(20_000L))
        assertNull(ModBtHelperRules.prebindDelay(25_000L))
    }

    @Test
    fun theServerInFrontNeedsOurHelperAndTheSwitchNotTheRest() {
        assertTrue(ModBtHelperRules.frontReady(Kind.WORKS, true))
        assertTrue(ModBtHelperRules.frontReady(Kind.UPDATE, true))
        assertFalse(ModBtHelperRules.frontReady(Kind.WORKS, false))
        assertFalse(ModBtHelperRules.frontReady(Kind.FOREIGN, true))
        assertFalse(ModBtHelperRules.frontReady(Kind.NOT_INSTALLED, true))
        assertFalse(ModBtHelperRules.frontReady(Kind.NONE, true))
    }

    @Test
    fun tenInARowWithoutEncryptionRestAnHour() {
        var g = AutoGuard()
        var t = now
        repeat(ModBtHelperRules.AUTO_LOOP_LIMIT) {
            assertEquals(Auto.GO, decide(guard = g, at = t))
            g = ModBtHelperRules.afterAuto(g, t, front = false)
            t += 6 * min
        }
        assertEquals(ModBtHelperRules.AUTO_LOOP_LIMIT, g.inRow)
        // the eleventh: the pump failed after each of ten restarts - the rest starts
        assertEquals(Auto.LOOP_STOP, decide(guard = g, at = t))
        g = ModBtHelperRules.pauseNow(g, t)
        assertEquals(0, g.inRow)
        assertEquals(t + 60 * min, g.pausedUntilMs)
        assertEquals(Auto.PAUSED, decide(guard = g, at = t + 59 * min))
        // the hour is over
        assertEquals(Auto.GO, decide(guard = g, at = t + 60 * min))
    }

    @Test
    fun encryptionStartsTheCountAgainAndEndsTheRest() {
        val g = ModBtHelperRules.afterAuto(ModBtHelperRules.afterAuto(AutoGuard(), now - 20 * min, false), now - 10 * min, false)
        assertEquals(2, g.inRow)
        val after = ModBtHelperRules.afterEncryption(g)
        assertEquals(0, after.inRow)
        assertEquals("the last time stays for the gap", now - 10 * min, after.lastAtMs)
        val resting = ModBtHelperRules.pauseNow(g, now)
        assertNull(ModBtHelperRules.afterEncryption(resting).pausedUntilMs)
        assertEquals(Auto.GO, decide(guard = ModBtHelperRules.afterEncryption(resting), at = now + 6 * min))
    }

    @Test
    fun theServerInFrontIsNotCountedAndNotStoppedByTheRest() {
        val g = ModBtHelperRules.afterAuto(AutoGuard(inRow = 1), now - 10 * min, front = true)
        assertEquals(1, g.inRow)
        assertEquals(now - 10 * min, g.lastAtMs)
        assertEquals(Auto.GO, decide(guard = AutoGuard(inRow = ModBtHelperRules.AUTO_LOOP_LIMIT), front = true))
        assertEquals(Auto.GO, decide(guard = AutoGuard(pausedUntilMs = now + 10 * min), front = true))
    }

    @Test
    fun aRestFurtherThanAnHourAheadIsAClockThatJumped() {
        assertFalse(ModBtHelperRules.resting(AutoGuard(pausedUntilMs = now + 2 * 60 * min), now))
        assertTrue(ModBtHelperRules.resting(AutoGuard(pausedUntilMs = now + 30 * min), now))
        assertFalse(ModBtHelperRules.resting(AutoGuard(pausedUntilMs = now - 1), now))
    }

    @Test
    fun whatIsToldAsNotWorking() {
        assertEquals(Fail.HELPER_GONE, ModBtHelperRules.failOf(Auto.HELPER_GONE))
        assertEquals(Fail.FOREIGN, ModBtHelperRules.failOf(Auto.FOREIGN))
        for (a in listOf(Auto.GO, Auto.PAIRING, Auto.SWITCH_OFF, Auto.NOT_INSTALLED, Auto.BUSY, Auto.TOO_SOON, Auto.PAUSED, Auto.LOOP_STOP, Auto.BLUETOOTH_OFF)) {
            assertNull(a.name, ModBtHelperRules.failOf(a))
        }
        assertEquals(Fail.REFUSED, ModBtHelperRules.failOf(Verdict.REFUSED))
        assertEquals(Fail.NO_ANSWER, ModBtHelperRules.failOf(Verdict.NO_ANSWER))
        assertEquals(Fail.NOT_OFF, ModBtHelperRules.failOf(Verdict.NOT_OFF))
        assertEquals(Fail.FOREIGN, ModBtHelperRules.failOf(Verdict.NOT_OURS))
        assertEquals(Fail.NO_BLUETOOTH, ModBtHelperRules.failOf(Verdict.NO_BLUETOOTH))
        // done, or Bluetooth not on again (the "turn Bluetooth on?" notice of step 1 instead)
        for (v in listOf(Verdict.OK, Verdict.OK_NO_PUMP, Verdict.OK_BOND_LOST, Verdict.NOT_ON, Verdict.BUSY, Verdict.WAS_OFF)) {
            assertNull(v.name, ModBtHelperRules.failOf(v))
        }
    }

    @Test
    fun theFailureNoticeAtMostOnceAnHour() {
        val gap = ModBtHelperRules.FAIL_NOTICE_GAP_MS
        assertTrue(ModBtHelperRules.noticeDue(null, now, gap))
        assertFalse(ModBtHelperRules.noticeDue(now - 59 * min, now, gap))
        assertTrue(ModBtHelperRules.noticeDue(now - 60 * min, now, gap))
        assertTrue("clock went back", ModBtHelperRules.noticeDue(now + min, now, gap))
    }

    @Test
    fun theDailyCheckOnceADayAndOnlyWithAHelperInstalled() {
        val day = ModBtHelperRules.DAILY_MS
        assertTrue(ModBtHelperRules.dailyDue(Kind.WORKS, null, now))
        assertFalse(ModBtHelperRules.dailyDue(Kind.WORKS, now - day + min, now))
        assertTrue(ModBtHelperRules.dailyDue(Kind.WORKS, now - day, now))
        assertTrue(ModBtHelperRules.dailyDue(Kind.UPDATE, null, now))
        // not ours is checked (and told), no helper is not reminded
        assertTrue(ModBtHelperRules.dailyDue(Kind.FOREIGN, null, now))
        assertFalse(ModBtHelperRules.dailyDue(Kind.NOT_INSTALLED, null, now))
        assertFalse(ModBtHelperRules.dailyDue(Kind.NONE, null, now))
        // the watchdog's first question needs no helper read: only the time
        assertTrue(ModBtHelperRules.dailyTimeDue(null, now))
        assertFalse(ModBtHelperRules.dailyTimeDue(now - 5 * min, now))
        assertTrue(ModBtHelperRules.dailyTimeDue(now - day, now))
        assertTrue("clock went back", ModBtHelperRules.dailyTimeDue(now + min, now))
    }

    @Test
    fun theDailyLineSaysVersionAndBattery() {
        val ok = Parsed.Ok(ModBtHelperRules.Status(1, 1, false, emptyList()))
        assertTrue(ModBtHelperRules.dailyAnswered(ModBtHelperRules.OK, ok))
        assertEquals(
            "helper: daily check - answered, version 1, battery unrestricted",
            ModBtHelperRules.dailyLine(ModBtHelperRules.OK, ok, true),
        )
        assertEquals(
            "helper: daily check - answered, version 1, battery restricted",
            ModBtHelperRules.dailyLine(ModBtHelperRules.OK, ok, false),
        )
        assertTrue(ModBtHelperRules.dailyAnswered(ModBtHelperRules.OK, Parsed.Newer(2)))
        assertFalse(ModBtHelperRules.dailyAnswered(null, null))
        assertFalse(ModBtHelperRules.dailyAnswered(ModBtHelperRules.NOT_OURS, null))
        assertFalse(ModBtHelperRules.dailyAnswered(ModBtHelperRules.OK, Parsed.Broken))
        assertTrue(ModBtHelperRules.dailyLine(null, null, null).contains("NOT answered (no answer)"))
        assertTrue(ModBtHelperRules.dailyLine(ModBtHelperRules.NOT_OURS, null, true).contains("not our signature"))
    }

    @Test
    fun theServerInFrontOncePerUpdateOtherwiseOnceADay() {
        val day = ModBtHelperRules.FRONT_GAP_MS
        assertTrue(ModBtHelperRules.updatedRecently(now - 9 * min, now))
        assertFalse(ModBtHelperRules.updatedRecently(now - 10 * min, now))
        assertFalse(ModBtHelperRules.updatedRecently(null, now))
        assertTrue(ModBtHelperRules.frontRestartDue(false, null, now))
        assertFalse(ModBtHelperRules.frontRestartDue(false, now - day + min, now))
        assertTrue(ModBtHelperRules.frontRestartDue(false, now - day, now))
        // just updated: even within the day
        assertTrue(ModBtHelperRules.frontRestartDue(true, now - min, now))
    }

    @Test
    fun journalLinesNameTheSecondAndTheReason() {
        val go = ModBtHelperRules.autoLine(Auto.GO, Mode.AUTO, 25_034L, AutoGuard(), now) { "t" }
        assertEquals(
            "helper: auto restart - the pump has not secured the link (no encryption, no SAKE subscription) 25034 ms " +
                "after connecting: the helper turns Bluetooth off and on",
            go,
        )
        val soon = ModBtHelperRules.autoLine(Auto.TOO_SOON, Mode.AUTO, 25_000L, AutoGuard(lastAtMs = now - 15_000L), now) { "t" }
        assertTrue(soon, soon.startsWith("helper: auto restart not done - ") && soon.contains("15 s ago") && soon.contains("every 20 s"))
        val loop = ModBtHelperRules.autoLine(Auto.LOOP_STOP, Mode.AUTO, 25_000L, AutoGuard(inRow = 10), now) { "t" }
        assertTrue(loop, loop.contains("10 restarts in a row"))
        assertEquals(
            "helper: auto restart - from the pump's connection: the helper asked after 25040 ms, Bluetooth off after 26100 ms " +
                "(Android erases the pairing at 30000 ms; helper bound in advance)",
            ModBtHelperRules.timingLine(Mode.AUTO, 25_040L, 26_100L, prebound = true),
        )
        assertEquals(
            "helper: auto restart - from the pump's connection: the helper never asked, Bluetooth not seen off " +
                "(Android erases the pairing at 30000 ms; helper bound at the restart)",
            ModBtHelperRules.timingLine(Mode.AUTO, null, null, prebound = false),
        )
        val rest = ModBtHelperRules.autoLine(Auto.PAUSED, Mode.AUTO, 25_000L, AutoGuard(pausedUntilMs = now + min), now) { "12:34:00" }
        assertTrue(rest, rest.contains("resting until 12:34:00"))
        assertTrue(ModBtHelperRules.autoLine(Auto.PAIRING, Mode.AUTO, 25_000L, AutoGuard(), now) { "t" }.contains("pairing"))
        assertTrue(ModBtHelperRules.autoLine(Auto.GO, Mode.FRONT, null, AutoGuard(), now) { "t" }.contains("server still lies in front"))
        assertTrue(ModBtHelperRules.autoLine(Auto.GO, Mode.AUTO, null, AutoGuard(), now) { "t" }.contains("trial"))
        assertEquals(
            "helper: auto restart - off after 700 ms, on after 1200 ms, the pump is still bonded",
            ModBtHelperRules.checkLine(ModBtHelperRules.OK, 700, 1200, true, false, ModBtHelperRules.label(Mode.AUTO)),
        )
        assertTrue(ModBtHelperRules.automatic(Mode.AUTO) && ModBtHelperRules.automatic(Mode.FRONT))
        assertFalse(ModBtHelperRules.automatic(Mode.MANUAL) || ModBtHelperRules.automatic(Mode.DELAYED))
    }
}
