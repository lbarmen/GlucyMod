package mod.pumpbt

import org.json.JSONArray
import org.json.JSONObject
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
import tk.glucodata.mod.pumpbt.PumpNoticeResult

/** Pairing insurance, step 2: the automatic restart's decision, its loop guard, the frequent restarts, the daily check and the notices. */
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
        // a pairing wins over everything, also a long count
        assertEquals(Auto.PAIRING, decide(pairing = true, guard = AutoGuard(inRow = 100)))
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
    fun thirtyHalfAMinuteApartAllGo() {
        var g = AutoGuard()
        var t = now
        // the shortest real cycle, about 30 s, for a quarter of an hour: every held connection gets its restart
        repeat(30) {
            assertEquals("restart ${it + 1}", Auto.GO, decide(guard = g, at = t))
            g = ModBtHelperRules.afterAuto(g, t, front = false)
            t += 30_000L
        }
        assertEquals(30, g.inRow)
        assertEquals(Auto.GO, decide(guard = g, at = t))
        assertEquals(30, g.recentMs.size)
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
    fun whatIsWrongWithTheHelperForAServerInFront() {
        fun trouble(kind: Kind, ever: Boolean = true, on: Boolean = true, failed: Fail? = null) =
            ModBtHelperRules.frontTrouble(kind, ever, on, failed)
        assertEquals(Fail.HELPER_GONE, trouble(Kind.NOT_INSTALLED))
        assertEquals(null, trouble(Kind.NOT_INSTALLED, ever = false))
        assertEquals(Fail.FOREIGN, trouble(Kind.FOREIGN))
        // the switch off: nobody counts on it
        assertEquals(null, trouble(Kind.NOT_INSTALLED, on = false))
        assertEquals(null, trouble(Kind.FOREIGN, on = false))
        for (k in listOf(Kind.WORKS, Kind.UPDATE)) {
            assertEquals(null, trouble(k))
            assertEquals(Fail.NOT_OFF, trouble(k, failed = Fail.NOT_OFF))
            // the person's own press that did not work, too
            assertEquals(Fail.NO_ANSWER, trouble(k, on = false, failed = Fail.NO_ANSWER))
        }
        assertEquals("no helper in this APK", null, trouble(Kind.NONE, failed = Fail.NOT_OFF))
    }

    @Test
    fun encryptionStartsTheJournalCountAgainOnly() {
        val g = ModBtHelperRules.afterAuto(ModBtHelperRules.afterAuto(AutoGuard(), now - 2 * min, false), now - min, false)
        assertEquals(2, g.inRow)
        val after = ModBtHelperRules.afterEncryption(g)
        assertEquals(0, after.inRow)
        assertEquals("the last time stays for the gap", now - min, after.lastAtMs)
        assertEquals("the recent ones stay for the notice", g.recentMs, after.recentMs)
        assertEquals(Auto.GO, decide(guard = after))
    }

    /** Restarts for a held pump at these offsets from [now], one after another as [afterAuto] counts them. */
    private fun restarts(vararg offsetsMs: Long): AutoGuard =
        offsetsMs.fold(AutoGuard()) { g, o -> ModBtHelperRules.afterAuto(g, now + o, front = false) }

    @Test
    fun theFrequentNoticeFromTheThirdWithinTenMinutes() {
        assertEquals(3, ModBtHelperRules.FREQUENT_COUNT)
        assertEquals(10 * min, ModBtHelperRules.FREQUENT_WINDOW_MS)
        // two within 10 min: no notice
        assertFalse(ModBtHelperRules.frequentDue(restarts(0L, 5 * min), now + 5 * min))
        // the third within 10 min: the notice
        assertTrue(ModBtHelperRules.frequentDue(restarts(0L, 5 * min, 10 * min), now + 10 * min))
        assertTrue(ModBtHelperRules.frequentDue(restarts(0L, 30_000L, 60_000L), now + 60_000L))
        // three within 11 min: the first is out of the window - no notice
        assertFalse(ModBtHelperRules.frequentDue(restarts(0L, 5 * min, 11 * min), now + 11 * min))
        // and every next one within the window shows it again
        val four = restarts(0L, 5 * min, 10 * min, 12 * min)
        assertTrue(ModBtHelperRules.frequentDue(four, now + 12 * min))
        assertEquals(3, ModBtHelperRules.recentWithin(four, now + 12 * min, ModBtHelperRules.FREQUENT_WINDOW_MS))
    }

    @Test
    fun theRecentOnesAreKeptAnHourAndCountedForTheHour() {
        val g = restarts(0L, 20 * min, 50 * min, 61 * min, 62 * min)
        // the one at 0 is older than an hour at 61 min: dropped when the fourth came
        assertEquals(listOf(20 * min, 50 * min, 61 * min, 62 * min).map { now + it }, g.recentMs)
        assertEquals(4, ModBtHelperRules.recentWithin(g, now + 62 * min, ModBtHelperRules.RECENT_KEEP_MS))
        assertEquals(2, ModBtHelperRules.recentWithin(g, now + 62 * min, ModBtHelperRules.FREQUENT_WINDOW_MS))
        // kept within a limit
        val many = (0 until ModBtHelperRules.RECENT_MAX + 50).map { now + it * 1_000L }
        val kept = ModBtHelperRules.keepRecent(many, now + 10 * min)
        assertEquals(ModBtHelperRules.RECENT_MAX, kept.size)
        assertEquals(many.last(), kept.last())
        assertTrue(
            "the gap lets fewer than the limit into an hour",
            ModBtHelperRules.RECENT_KEEP_MS / ModBtHelperRules.AUTO_MIN_GAP_MS <= ModBtHelperRules.RECENT_MAX,
        )
    }

    @Test
    fun aClockThatWentBackDoesNotBreakTheCount() {
        val g = restarts(0L, min, 2 * min)
        assertTrue(ModBtHelperRules.frequentDue(g, now + 2 * min))
        // the clock went 30 min back: the earlier ones lie ahead - long ago, as `since` says; not counted, dropped at the next
        val back = now - 30 * min
        assertEquals(0, ModBtHelperRules.recentWithin(g, back, ModBtHelperRules.FREQUENT_WINDOW_MS))
        assertEquals(Auto.GO, decide(guard = g, at = back))
        val next = ModBtHelperRules.afterAuto(g, back, front = false)
        assertEquals(listOf(back), next.recentMs)
        assertFalse(ModBtHelperRules.frequentDue(next, back))
        // and counting goes on from there
        val third = ModBtHelperRules.afterAuto(ModBtHelperRules.afterAuto(next, back + min, false), back + 2 * min, false)
        assertTrue(ModBtHelperRules.frequentDue(third, back + 2 * min))
    }

    @Test
    fun theServerInFrontIsNotAmongTheFrequentButKeepsTheGap() {
        val g = ModBtHelperRules.afterAuto(restarts(0L, min), now + 2 * min, front = true)
        assertEquals(2, g.inRow)
        assertEquals(now + 2 * min, g.lastAtMs)
        assertEquals("not among the recent ones", 2, g.recentMs.size)
        assertFalse(ModBtHelperRules.frequentDue(g, now + 2 * min))
        // the gap holds both ways
        assertEquals(Auto.TOO_SOON, decide(guard = g, at = now + 2 * min + 10_000L))
        assertEquals(Auto.TOO_SOON, decide(guard = restarts(0L), at = now + 10_000L, front = true))
        // a long count since the last encryption stops nothing, the server in front neither
        assertEquals(Auto.GO, decide(guard = AutoGuard(inRow = 100), front = true))
        assertEquals(Auto.GO, decide(guard = AutoGuard(inRow = 100)))
    }

    @Test
    fun theStateOfAnOlderBuildIsReadWithoutItsRest() {
        // build 44: the count, the last time and the hour's rest - the rest is not read, nothing rests
        val old = JSONObject()
            .put("auto_last_at", now - 2 * min)
            .put("auto_in_row", 10)
            .put("auto_rest_until", now + 50 * min)
            .put("auto_on", true)
        val g = ModBtHelperRules.guardFrom(old)
        assertEquals(AutoGuard(lastAtMs = now - 2 * min, inRow = 10), g)
        assertEquals(Auto.GO, decide(guard = g))
        // written back: the rest's field goes, the rest of the file stays
        ModBtHelperRules.guardTo(ModBtHelperRules.afterAuto(g, now, front = false), old)
        assertFalse(old.has("auto_rest_until"))
        assertTrue(old.getBoolean("auto_on"))
        assertEquals(11, old.getInt("auto_in_row"))
        assertEquals(now, old.getLong("auto_last_at"))
        // and read again the same
        assertEquals(AutoGuard(now, 11, listOf(now)), ModBtHelperRules.guardFrom(JSONObject(old.toString())))
        // nothing or rubbish: an empty guard
        assertEquals(AutoGuard(), ModBtHelperRules.guardFrom(JSONObject()))
        assertEquals(
            AutoGuard(),
            ModBtHelperRules.guardFrom(JSONObject().put("auto_last_at", "x").put("auto_in_row", -3).put("auto_recent", "y")),
        )
        // an empty guard writes no recent ones and no last time
        val empty = JSONObject().put("auto_recent", JSONArray(listOf(now))).put("auto_last_at", now)
        ModBtHelperRules.guardTo(AutoGuard(), empty)
        assertFalse(empty.has("auto_recent") || empty.has("auto_last_at"))
    }

    @Test
    fun whatIsToldAsNotWorking() {
        assertEquals(Fail.HELPER_GONE, ModBtHelperRules.failOf(Auto.HELPER_GONE))
        assertEquals(Fail.FOREIGN, ModBtHelperRules.failOf(Auto.FOREIGN))
        for (a in listOf(Auto.GO, Auto.PAIRING, Auto.SWITCH_OFF, Auto.NOT_INSTALLED, Auto.BUSY, Auto.TOO_SOON, Auto.BLUETOOTH_OFF)) {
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
    fun theServerInFrontTwicePerCaseThenOnceAnHour() {
        // build 48: once a day left the second case of a day to nobody
        assertEquals(2, ModBtHelperRules.HELPER_TRIES)
        assertTrue(ModBtHelperRules.frontRestartDue(0, null, now))
        // the second one right after the first did not help: at the next judgement
        assertTrue(ModBtHelperRules.frontRestartDue(1, now - min, now))
        // both done: an hour from the last one, for as long as the case lasts
        assertFalse(ModBtHelperRules.frontRestartDue(2, now - min, now))
        assertFalse(ModBtHelperRules.frontRestartDue(2, now - 59 * min, now))
        assertTrue(ModBtHelperRules.frontRestartDue(2, now - 60 * min, now))
        assertFalse(ModBtHelperRules.frontRestartDue(9, now - 59 * min, now))
        assertTrue(ModBtHelperRules.frontRestartDue(9, now - 60 * min, now))
        assertTrue("clock went back", ModBtHelperRules.frontRestartDue(2, now + min, now))
        assertEquals(
            "helper: after the restart for the server in front - another app's server is in front of ours again (restart 2 of this case did not help)",
            ModBtHelperRules.frontAfterLine(foreign = true, tries = 2),
        )
        assertEquals(
            "helper: after the restart for the server in front - our services are the first now",
            ModBtHelperRules.frontAfterLine(foreign = false, tries = 1),
        )
    }

    @Test
    fun thePersonsRestartCountsInTheCaseButIsNotAutomatic() {
        assertTrue(ModBtHelperRules.forFront(Mode.FRONT) && ModBtHelperRules.forFront(Mode.ASKED))
        assertFalse(ModBtHelperRules.forFront(Mode.MANUAL) || ModBtHelperRules.forFront(Mode.DELAYED) || ModBtHelperRules.forFront(Mode.AUTO))
        assertFalse(ModBtHelperRules.automatic(Mode.ASKED))
        assertEquals("every kind has its own name in the journal", Mode.values().size, Mode.values().map { ModBtHelperRules.label(it) }.toSet().size)
    }

    @Test
    fun journalLinesNameTheSecondAndTheReason() {
        val go = ModBtHelperRules.autoLine(Auto.GO, Mode.AUTO, 25_034L, AutoGuard(inRow = 2), now)
        assertEquals(
            "helper: auto restart - the pump has not secured the link (no encryption, no SAKE subscription) 25034 ms " +
                "after connecting: the helper turns Bluetooth off and on (restart 3 since the pump last encrypted)",
            go,
        )
        val soon = ModBtHelperRules.autoLine(Auto.TOO_SOON, Mode.AUTO, 25_000L, AutoGuard(lastAtMs = now - 15_000L), now)
        assertTrue(soon, soon.startsWith("helper: auto restart not done - ") && soon.contains("15 s ago") && soon.contains("every 20 s"))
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
        assertTrue(ModBtHelperRules.autoLine(Auto.PAIRING, Mode.AUTO, 25_000L, AutoGuard(), now).contains("pairing"))
        val front = ModBtHelperRules.autoLine(Auto.GO, Mode.FRONT, null, AutoGuard(inRow = 4), now)
        assertTrue(front, front.contains("server still lies in front") && !front.contains("since the pump last encrypted"))
        assertTrue(ModBtHelperRules.autoLine(Auto.GO, Mode.AUTO, null, AutoGuard(), now).contains("trial"))
        // the silent notice of frequent restarts: shown, or why not
        val g = restarts(-50 * min, -9 * min, -4 * min, 0L)
        assertEquals(
            "helper: frequent restarts - 3 in the last 10 min (4 in the last hour): silent notice",
            ModBtHelperRules.frequentLine(g, now, PumpNoticeResult.SHOWN),
        )
        assertEquals(
            "helper: frequent restarts - 3 in the last 10 min (4 in the last hour): silent notice not shown (channel off)",
            ModBtHelperRules.frequentLine(g, now, PumpNoticeResult.CHANNEL_OFF),
        )
        assertTrue(ModBtHelperRules.frequentLine(g, now, PumpNoticeResult.NOTIFICATIONS_OFF).endsWith("not shown (notifications off)"))
        assertEquals(
            "helper: auto restart - off after 700 ms, on after 1200 ms, the pump is still bonded",
            ModBtHelperRules.checkLine(ModBtHelperRules.OK, 700, 1200, true, false, ModBtHelperRules.label(Mode.AUTO)),
        )
        assertTrue(ModBtHelperRules.automatic(Mode.AUTO) && ModBtHelperRules.automatic(Mode.FRONT))
        assertFalse(ModBtHelperRules.automatic(Mode.MANUAL) || ModBtHelperRules.automatic(Mode.DELAYED))
    }
}
