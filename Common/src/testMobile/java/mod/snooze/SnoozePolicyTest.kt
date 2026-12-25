package mod.snooze

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.alerts.AlertType
import tk.glucodata.mod.snooze.PauseEntry
import tk.glucodata.mod.snooze.PauseGroup
import tk.glucodata.mod.snooze.PausePart
import tk.glucodata.mod.snooze.PauseRecord
import tk.glucodata.mod.snooze.SnoozePolicy
import tk.glucodata.mod.snooze.SummaryKind

/** JugglucoNGmod, alert pause: the rules (wheel, groups, "until", red line, record). Made-up times. */
class SnoozePolicyTest {

    private val zone = ZoneId.of("Europe/Moscow")
    private val minute = 60_000L

    private fun at(h: Int, m: Int, day: Int = 12): Long =
        LocalDateTime.of(2026, 12, day, h, m).atZone(zone).toInstant().toEpochMilli()

    private fun ru(minutes: Int) = SnoozePolicy.durationLabel(minutes, { "$it мин" }, { "$it ч" }, { h, m -> "$h ч $m мин" })

    @Test
    fun wheelHas52ValuesBy10To60ThenBy30To24Hours() {
        val s = SnoozePolicy.STEPS
        assertEquals(52, s.size)
        assertEquals(listOf(10, 20, 30, 40, 50, 60, 90, 120), s.take(8))
        assertEquals(24 * 60, s.last())
        s.zipWithNext().drop(6).forEach { (a, b) -> assertEquals(30, b - a) }
        assertEquals(s.sorted().distinct(), s)
    }

    @Test
    fun labelsReadAsOnTheWheel() {
        assertEquals("10 мин", ru(10))
        assertEquals("50 мин", ru(50))
        assertEquals("1 ч", ru(60))
        assertEquals("1 ч 30 мин", ru(90))
        assertEquals("2 ч", ru(120))
        assertEquals("23 ч 30 мин", ru(1410))
        assertEquals("24 ч", ru(1440))
        assertEquals(52, SnoozePolicy.STEPS.map(::ru).distinct().size)
    }

    @Test
    fun keptMinutesBecomeAWheelValue() {
        assertEquals(30, SnoozePolicy.DEFAULT_MINUTES)
        assertEquals(2, SnoozePolicy.indexOf(30))
        assertEquals(10, SnoozePolicy.sanitizeMinutes(0))
        assertEquals(10, SnoozePolicy.sanitizeMinutes(-5))
        assertEquals(1440, SnoozePolicy.sanitizeMinutes(5000))
        assertEquals(40, SnoozePolicy.sanitizeMinutes(45)) // a tie goes to the shorter
        assertEquals(90, SnoozePolicy.sanitizeMinutes(80))
    }

    @Test
    fun groupsHoldVeryLowAndVeryHighAndNeverTheSignalAlerts() {
        val low = SnoozePolicy.types(PauseGroup.LOW)
        val high = SnoozePolicy.types(PauseGroup.HIGH)
        val all = SnoozePolicy.types(PauseGroup.ALL)
        assertEquals(setOf(AlertType.LOW, AlertType.VERY_LOW, AlertType.PRE_LOW, AlertType.FALLING_FAST), low.toSet())
        assertEquals(setOf(AlertType.HIGH, AlertType.VERY_HIGH, AlertType.PRE_HIGH, AlertType.PERSISTENT_HIGH,
            AlertType.RISING_FAST), high.toSet())
        assertEquals(low.toSet() + high.toSet(), all.toSet())
        assertEquals(listOf(PausePart.LOW, PausePart.HIGH, PausePart.CUSTOM), SnoozePolicy.parts(PauseGroup.ALL))
        for (never in listOf(AlertType.MISSED_READING, AlertType.LOSS, AlertType.SIGNAL_RESTORED, AlertType.SENSOR_EXPIRY,
            AlertType.AVAILABLE, AlertType.AMOUNT)) {
            assertFalse("$never must never be paused", never in all)
            assertTrue(never in SnoozePolicy.NEVER_TYPES)
        }
    }

    /** A type upstream adds later must be sorted into a group or "never" here, not left out silently. */
    @Test
    fun everyUpstreamTypeIsSortedOnce() {
        val sorted = SnoozePolicy.LOW_TYPES + SnoozePolicy.HIGH_TYPES + SnoozePolicy.NEVER_TYPES
        assertEquals(AlertType.entries.toSet(), sorted.toSet())
        assertEquals(sorted.size, sorted.toSet().size)
    }

    @Test
    fun untilAfterMidnightIsTomorrow() {
        assertFalse(SnoozePolicy.isTomorrow(at(10, 0), SnoozePolicy.untilMs(at(10, 0), 60), zone))
        assertFalse(SnoozePolicy.isTomorrow(at(23, 0), SnoozePolicy.untilMs(at(23, 0), 50), zone)) // 23:50
        assertTrue(SnoozePolicy.isTomorrow(at(23, 50), SnoozePolicy.untilMs(at(23, 50), 10), zone)) // 00:00
        assertTrue(SnoozePolicy.isTomorrow(at(23, 50), SnoozePolicy.untilMs(at(23, 50), 30), zone))
        assertTrue(SnoozePolicy.isTomorrow(at(0, 5), SnoozePolicy.untilMs(at(0, 5), 1440), zone)) // 24 h
        assertEquals(at(8, 30, day = 13), SnoozePolicy.untilMs(at(22, 0), 630))
    }

    @Test
    fun redLineOnlyAfterTwoHoursAndOnlyForLowsAndAll() {
        assertFalse(SnoozePolicy.warnsLow(120))
        assertTrue(SnoozePolicy.warnsLow(150))
        assertFalse(SnoozePolicy.warnsLow(PauseGroup.LOW, 120))
        assertTrue(SnoozePolicy.warnsLow(PauseGroup.LOW, 150))
        assertTrue(SnoozePolicy.warnsLow(PauseGroup.ALL, 150))
        assertFalse(SnoozePolicy.warnsLow(PauseGroup.HIGH, 1440))
        assertEquals(150, SnoozePolicy.STEPS.first { SnoozePolicy.warnsLow(it) })
    }

    @Test
    fun redLineOfTheStateFollowsTheLowsEnd() {
        val now = at(10, 0)
        val low3h = PauseRecord().with(PauseEntry(PausePart.LOW, now + 180 * minute, mapOf("0" to now + 180 * minute)))
        assertEquals(now + 180 * minute, SnoozePolicy.lowSilentUntil(low3h, now))
        assertNull(SnoozePolicy.lowSilentUntil(low3h, now + 60 * minute)) // exactly 2 h left
        val high5h = PauseRecord().with(PauseEntry(PausePart.HIGH, now + 300 * minute, mapOf("1" to now + 300 * minute)))
        assertNull(SnoozePolicy.lowSilentUntil(high5h, now))
    }

    private fun entry(part: PausePart, until: Long, vararg keys: String) =
        PauseEntry(part, until, keys.associateWith { until })

    @Test
    fun aSecondPressReplacesTheEndOfItsPartOnly() {
        val now = at(10, 0)
        val first = SnoozePolicy.press(PauseRecord(), now + 30 * minute, mapOf(
            PausePart.LOW to mapOf("0" to now + 30 * minute), PausePart.HIGH to mapOf("1" to now + 30 * minute)))
        val second = SnoozePolicy.press(first, now + 90 * minute, mapOf(PausePart.LOW to mapOf("0" to now + 90 * minute)))
        assertEquals(now + 90 * minute, second.entry(PausePart.LOW)!!.untilMs)
        assertEquals(now + 30 * minute, second.entry(PausePart.HIGH)!!.untilMs)
        assertEquals(2, second.entries.size)
        // a shorter one replaces too
        val third = SnoozePolicy.press(second, now + 10 * minute, mapOf(PausePart.LOW to mapOf("0" to now + 10 * minute)))
        assertEquals(now + 10 * minute, third.entry(PausePart.LOW)!!.untilMs)
        assertEquals(now + 10 * minute, third.nextEndMs())
    }

    @Test
    fun reconcileKeepsOursDropsWhatUpstreamReplacedOrClearedAndEndsByTime() {
        val now = at(10, 0)
        val u = now + 60 * minute
        val record = PauseRecord()
            .with(entry(PausePart.LOW, u, "0", "5", "7", "12"))
            .with(entry(PausePart.HIGH, u, "1", "6"))
            .with(entry(PausePart.CUSTOM, u))
        // LOW replaced by upstream's preemptive snooze (another end), VERY_LOW still ours, the rest cleared; HIGH all
        // cleared; CUSTOM without items lives until its end.
        val store = mapOf("0" to u + 5 * minute, "5" to u)
        val r = SnoozePolicy.reconcile(record, now) { part, key -> if (part == PausePart.CUSTOM) null else store[key] }
        assertEquals(mapOf("5" to u), r.record.entry(PausePart.LOW)!!.items)
        assertNull(r.record.entry(PausePart.HIGH))
        assertEquals(listOf(PausePart.HIGH), r.droppedByOthers)
        assertTrue(r.endedByTime.isEmpty())
        assertTrue(r.record.entry(PausePart.CUSTOM) != null)
        assertTrue(r.changed(record))

        val later = SnoozePolicy.reconcile(r.record, u) { _, _ -> null }
        assertTrue(later.record.isEmpty)
        assertEquals(setOf(PausePart.LOW, PausePart.CUSTOM), later.endedByTime.toSet())
        assertTrue(SnoozePolicy.notesEnd(r.record, later, u + 1000))
    }

    @Test
    fun theEndIsNotedOnlyWhenTheLastPartEndsByTimeAndNotLongAgo() {
        val now = at(10, 0)
        val u = now + 30 * minute
        val record = PauseRecord().with(entry(PausePart.HIGH, u, "1"))
        val cleared = SnoozePolicy.reconcile(record, now) { _, _ -> null }
        assertFalse("cleared by upstream's ways is not 'pause over'", SnoozePolicy.notesEnd(record, cleared, now))
        val ended = SnoozePolicy.reconcile(record, u + minute) { _, _ -> null }
        assertTrue(SnoozePolicy.notesEnd(record, ended, u + minute))
        val afterNight = SnoozePolicy.reconcile(record, u + 8 * 60 * minute) { _, _ -> null }
        assertFalse(SnoozePolicy.notesEnd(record, afterNight, u + 8 * 60 * minute))
        val two = record.with(entry(PausePart.LOW, u + 60 * minute, "0"))
        val partly = SnoozePolicy.reconcile(two, u + minute) { _, k -> if (k == "0") u + 60 * minute else null }
        assertFalse("one part still on", SnoozePolicy.notesEnd(two, partly, u + minute))
        assertEquals(listOf(PausePart.HIGH), partly.endedByTime)
    }

    @Test
    fun aRecordUnchangedByTheCheckIsNotRewritten() {
        val now = at(10, 0)
        val u = now + 30 * minute
        val record = PauseRecord().with(entry(PausePart.LOW, u, "0", "5"))
        val r = SnoozePolicy.reconcile(record, now) { _, _ -> u }
        assertFalse(r.changed(record))
    }

    @Test
    fun summaryNamesAllForOnePressOfAllElseEachPart() {
        val now = at(10, 0)
        val u = now + 30 * minute
        val all = PauseRecord().with(entry(PausePart.LOW, u, "0")).with(entry(PausePart.HIGH, u, "1"))
            .with(entry(PausePart.CUSTOM, u))
        assertEquals(listOf(SummaryKind.ALL to u), SnoozePolicy.summary(all))
        val lowsLonger = all.with(entry(PausePart.LOW, u + 60 * minute, "0"))
        assertEquals(listOf(SummaryKind.LOW to u + 60 * minute, SummaryKind.HIGH to u, SummaryKind.CUSTOM to u),
            SnoozePolicy.summary(lowsLonger))
        val lowAndHigh = PauseRecord().with(entry(PausePart.HIGH, u, "1")).with(entry(PausePart.LOW, u, "0"))
        assertEquals(listOf(SummaryKind.LOW to u, SummaryKind.HIGH to u), SnoozePolicy.summary(lowAndHigh))
        assertTrue(SnoozePolicy.summary(PauseRecord()).isEmpty())
        assertEquals(PausePart.entries, SnoozePolicy.partsOf(SummaryKind.ALL))
        assertEquals(listOf(PausePart.LOW), SnoozePolicy.partsOf(SummaryKind.LOW))
    }

    @Test
    fun recordSurvivesItsTextAndBrokenTextIsNoPause() {
        val u = at(10, 30)
        val record = PauseRecord()
            .with(PauseEntry(PausePart.LOW, u, mapOf("0" to u, "5" to u + 7)))
            .with(PauseEntry(PausePart.CUSTOM, u, mapOf("id with spaces,=;" to u - 3, "e1b2-…" to u)))
            .with(PauseEntry(PausePart.HIGH, u + 1, emptyMap()))
        assertEquals(record, SnoozePolicy.decode(SnoozePolicy.encode(record)))
        assertTrue(SnoozePolicy.decode(null).isEmpty)
        assertTrue(SnoozePolicy.decode("").isEmpty)
        assertTrue(SnoozePolicy.decode("garbage;LOW x").isEmpty)
        assertEquals(PauseRecord(listOf(PauseEntry(PausePart.HIGH, 5L, emptyMap()))), SnoozePolicy.decode("NOPE 1;HIGH 5"))
    }
}
