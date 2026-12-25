package mod.pumpbt

import mod.pumpbt.B2Fixtures.ZONE
import mod.pumpbt.B2Fixtures.at
import mod.pumpbt.B2Fixtures.ms
import mod.pumpbt.B2Fixtures.raw
import mod.pumpbt.B2Fixtures.sensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.mod.pumpbt.PumpNoticeKind
import tk.glucodata.mod.pumpbt.PumpNoticeOutcome
import tk.glucodata.mod.pumpbt.PumpNoticeRules
import tk.glucodata.mod.pumpbt.core.HistoryEvent
import tk.glucodata.mod.pumpbt.core.RawHistoryRecord
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

/**
 * Pump signals (09.12): the annunciation record 0xF010 with its timestamp and aux data (layout of OpenMinimed
 * idd-service.md, D 37ac341f9), and the rules of which signals of a cycle become quiet notifications. Made-up records
 * only; pump clock and phone zone UTC+3, 2026-10-15, the cycle read at 12:00.
 */
class PumpNoticeRulesTest {

    private val readAt = ms(12, 0)

    /** Seconds since 2000-01-01 of a pump-local time. */
    private fun stamp(t: LocalDateTime): Long = Duration.between(LocalDateTime.of(2000, 1, 1, 0, 0), t).seconds

    private fun le16(v: Int) = "%02x%02x".format(v and 0xFF, (v shr 8) and 0xFF)
    private fun le32(v: Long) = (0 until 4).joinToString("") { "%02x".format((v shr (8 * it)) and 0xFF) }

    /** An annunciation body: flags, id, type, status, then [tail] as given. */
    private fun body(flags: Int, id: Int, type: Int, status: Int = 0x0F, tail: String = "") =
        "%02x".format(flags) + le16(id) + le16(type) + "%02x".format(status) + tail

    private fun parse(bodyHex: String): HistoryEvent = raw(0xF010, 1, 0, bodyHex).parse().event

    /** A stamped annunciation record (flags bits 0-1, plus bits 2-3 with [aux3] / [aux4]). */
    private fun ann(
        seq: Long, id: Int, type: Int, t: LocalDateTime?, status: Int = 0x0F, aux3: Int? = null, aux4: Int? = null,
    ): RawHistoryRecord {
        var flags = if (t != null) 0x03 else 0
        var tail = t?.let { le32(stamp(it)) } ?: ""
        if (aux3 != null) { flags = flags or 0x04; tail += le16(aux3) }
        if (aux4 != null) { flags = flags or 0x08; tail += le16(aux4) }
        return raw(0xF010, seq, 0, body(flags, id, type, status, tail))
    }

    /** [records] - the history memory after the cycle, its number [contiguousTo] (by default its last record). */
    private fun decide(
        records: List<RawHistoryRecord>, mark: Long?, newPump: Boolean = false, newest: Long? = records.maxOfOrNull { it.sequence },
        contiguousTo: Long? = records.maxOfOrNull { it.sequence }, recent: Map<Int, Long> = emptyMap(), readAtMs: Long = readAt,
    ) = PumpNoticeRules.decide(records, contiguousTo, mark, newPump, newest, recent, readAtMs, ZONE)

    // --- the record ---------------------------------------------------------------------------------------------------

    @Test
    fun aFullRecordGivesFlagsTimestampAndAuxData() {
        // low reservoir: flags bits 0-3, timestamp 04:22, units left 18.5 (FLOAT 0xFF0000B9: aux3 low word, aux4 high)
        val t = at(4, 22)
        val a = parse(body(0x0F, 0x0102, 0xF069, 0x0F, le32(stamp(t)) + le16(0x00B9) + le16(0xFF00))) as HistoryEvent.Annunciation
        assertEquals(HistoryEvent.Annunciation(0x0102, 0x069, 0x0F, 0x0F, stamp(t), 0x00B9, 0xFF00, null, null, 0xF069), a)
        assertEquals(t, PumpNoticeRules.pumpTime(a.timestamp))
        assertEquals(18.5, PumpNoticeRules.unitsRemaining(a)!!, 1e-9)
        // set change: days since the change in the low byte of aux3
        val s = parse(body(0x07, 0x0103, 0xF06D, 0x0F, le32(stamp(t)) + le16(0xAB03))) as HistoryEvent.Annunciation
        assertEquals(3, PumpNoticeRules.daysSinceChange(s))
        assertNull(PumpNoticeRules.unitsRemaining(s))
        // aux5 and aux6 by bits 4 and 5, AuxInfo3-4 absent
        val x = parse(body(0x33, 7, 0xF0AA, 0x55, le32(5) + le16(0x1111) + le16(0x2222))) as HistoryEvent.Annunciation
        assertEquals(5L, x.timestamp)
        assertEquals(listOf(null, null, 0x1111, 0x2222), listOf(x.aux3, x.aux4, x.aux5, x.aux6))
        // bit 6 (alert silenced) is only kept in the flags
        assertEquals(0x40, (parse(body(0x40, 1, 0xF069)) as HistoryEvent.Annunciation).flags and 0x40)
    }

    @Test
    fun shortBodiesNeverThrowAndStayAnnunciations() {
        // no flags: the timestamp read when its 4 bytes are there (the old fixture's form)
        assertEquals(0x04030201L, (parse(body(0, 1, 0xF069, 0x33, "01020304")) as HistoryEvent.Annunciation).timestamp)
        // no flags, 2 bytes, nothing after the status: no timestamp
        for (tail in listOf("0102", "")) {
            val a = parse(body(0, 1, 0xF069, 0x33, tail)) as HistoryEvent.Annunciation
            assertNull(a.timestamp)
            assertEquals(0x069, a.type)
        }
        // all aux announced, the body ends after the timestamp / inside aux3
        for (tail in listOf("01020304", "0102030405")) {
            val a = parse(body(0x3F, 1, 0xF069, 0x0F, tail)) as HistoryEvent.Annunciation
            assertEquals(0x04030201L, a.timestamp)
            assertEquals(listOf<Int?>(null, null, null, null), listOf(a.aux3, a.aux4, a.aux5, a.aux6))
            assertNull(PumpNoticeRules.unitsRemaining(a))
        }
        // timestamp announced, 3 bytes there
        val a = parse(body(0x03, 1, 0xF06D, 0x0F, "010203")) as HistoryEvent.Annunciation
        assertNull(a.timestamp)
        assertNull(PumpNoticeRules.daysSinceChange(a))
        // a lone AuxInfo1 without room for a timestamp and aux3: a u16 as in IDS, then aux3
        val lone = parse(body(0x05, 1, 0xF06D, 0x0F, "aaaa" + "0400")) as HistoryEvent.Annunciation
        assertNull(lone.timestamp)
        assertEquals(4, lone.aux3)
        // the head itself cut short: not parsed, no exception
        assertTrue(parse("01" + "0201" + "69") is HistoryEvent.Unparsed)
    }

    @Test
    fun theOldFormStillWorks() {
        val a = HistoryEvent.Annunciation(5, 0x069, 0x33)
        assertEquals(listOf<Any?>(0, null, null, null), listOf(a.flags, a.timestamp, a.aux3, a.rawType))
        assertEquals(0xF069, PumpNoticeRules.fullType(a))
        assertEquals(PumpNoticeKind.LOW_RESERVOIR, PumpNoticeRules.kind(PumpNoticeRules.fullType(a)))
    }

    // --- kinds and values ---------------------------------------------------------------------------------------------

    @Test
    fun typesAreNamedAndTheRestIsCommon() {
        val named = mapOf(
            0xF069 to PumpNoticeKind.LOW_RESERVOIR, 0xF06A to PumpNoticeKind.LOW_RESERVOIR, 0xF06D to PumpNoticeKind.SET_CHANGE,
            0xF06C to PumpNoticeKind.PERSONAL_REMINDER, 0xF067 to PumpNoticeKind.CHECK_BG, 0xF007 to PumpNoticeKind.NO_DELIVERY,
            0xF02B to PumpNoticeKind.PUMP_ERROR, 0xF03A to PumpNoticeKind.BATTERY_FAILED, 0xF033 to PumpNoticeKind.BOLUS_STOPPED,
            0xF047 to PumpNoticeKind.MAX_FILL, 0xF048 to PumpNoticeKind.MAX_FILL, 0xF075 to PumpNoticeKind.IOB_CLEARED,
        )
        for ((type, kind) in named) assertEquals("0x%04X".format(type), kind, PumpNoticeRules.kind(type))
        // an unknown pump type, and IDS's own 0x0069 (priming issue) - not Medtronic's 0xF069
        assertEquals(PumpNoticeKind.OTHER, PumpNoticeRules.kind(0xF0FE))
        assertEquals(PumpNoticeKind.OTHER, PumpNoticeRules.kind(0x0069))
        assertEquals("0x06C", PumpNoticeRules.codeText(0x06C))
    }

    @Test
    fun numbersOutOfBoundsAreLeftOut() {
        fun low(aux3: Int, aux4: Int) = HistoryEvent.Annunciation(1, 0x069, 0x0F, 0x0F, 0, aux3, aux4, rawType = 0xF069)
        assertEquals(18.0, PumpNoticeRules.unitsRemaining(low(0x0012, 0x0000))!!, 1e-9)
        assertEquals(400.0, PumpNoticeRules.unitsRemaining(low(400, 0))!!, 1e-9)
        assertNull(PumpNoticeRules.unitsRemaining(low(401, 0)))
        assertNull(PumpNoticeRules.unitsRemaining(low(0xFFFF, 0x007F))) // NaN
        assertNull(PumpNoticeRules.unitsRemaining(low(0x0005, 0x00FF).copy(aux4 = null)))
        fun set(aux3: Int) = HistoryEvent.Annunciation(1, 0x06D, 0x0F, 0x07, 0, aux3, rawType = 0xF06D)
        assertEquals(0, PumpNoticeRules.daysSinceChange(set(0)))
        assertEquals(60, PumpNoticeRules.daysSinceChange(set(60)))
        assertNull(PumpNoticeRules.daysSinceChange(set(61)))
    }

    @Test
    fun textsOfUnitsAndTime() {
        val ru = Locale.forLanguageTag("ru")
        assertEquals("18", PumpNoticeRules.unitsText(18.0, ru))
        assertEquals("18,5", PumpNoticeRules.unitsText(18.5, ru))
        assertEquals("18,5", PumpNoticeRules.unitsText(18.46, ru))
        assertEquals("18.5", PumpNoticeRules.unitsText(18.5, Locale.US))
        assertEquals("0", PumpNoticeRules.unitsText(0.02, ru))
        val today = LocalDate.of(2026, 10, 15)
        assertEquals("04:22", PumpNoticeRules.timeText(at(4, 22), today))
        assertEquals("14.10 23:05", PumpNoticeRules.timeText(at(23, 5, day = 14), today))
    }

    // --- which signals ------------------------------------------------------------------------------------------------

    @Test
    fun onlyRecordsAboveTheMarkAndTheMarkMovesToTheCycleEnd() {
        val records = listOf(
            ann(104, 1, 0xF069, at(11, 0)),
            ann(106, 2, 0xF06D, at(11, 30), aux3 = 3),
            sensor(107, 0),
        )
        val plan = decide(records, mark = 105)
        assertEquals(listOf(106L), plan.decisions.map { it.sequence })
        val n = plan.decisions.single().notice
        assertEquals(PumpNoticeOutcome.SHOW, plan.decisions.single().outcome)
        assertEquals(PumpNoticeKind.SET_CHANGE, n.kind)
        assertEquals(3, n.days)
        assertEquals(at(11, 30), n.at)
        assertTrue(n.fromPump)
        assertEquals(ms(11, 30), n.whenMs)
        assertEquals(107L, plan.mark)
        // the next cycle with the same records: nothing new
        assertTrue(decide(records, mark = 107).decisions.isEmpty())
    }

    @Test
    fun theFirstRunAndAnotherPumpTellOnlyTheLast12Hours() {
        val records = listOf(
            ann(10, 1, 0xF069, at(23, 59, day = 14)), // 12 h 1 min before the read
            ann(11, 2, 0xF06D, at(0, 1)),               // 11 h 59 min
        )
        for (plan in listOf(
            decide(records, mark = null),
            decide(records, mark = 5000, newest = 11),   // the pump's numbers below the mark: started again
            decide(records, mark = 5000, newPump = true, newest = 12_000),
        )) {
            assertEquals(listOf(PumpNoticeOutcome.SKIP_OLD, PumpNoticeOutcome.SHOW), plan.decisions.map { it.outcome })
            assertEquals(11L, plan.mark)
        }
    }

    @Test
    fun signalsOlderThan12HoursAreNeverTold() {
        val plan = decide(listOf(ann(101, 1, 0xF069, at(6, 0, day = 14))), mark = 100)
        assertEquals(PumpNoticeOutcome.SKIP_OLD, plan.decisions.single().outcome)
        assertEquals(101L, plan.mark)
    }

    @Test
    fun oneDecisionPerAnnunciationId() {
        val plan = decide(
            listOf(ann(101, 9, 0xF069, at(11, 0), status = 0x33), ann(102, 9, 0xF069, at(11, 0), status = 0x55), ann(103, 4, 0xF06A, at(11, 5))),
            mark = 100,
        )
        assertEquals(listOf(101L, 102L, 103L), plan.decisions.map { it.sequence })
        assertEquals(
            listOf(PumpNoticeOutcome.SHOW, PumpNoticeOutcome.SKIP_SAME, PumpNoticeOutcome.SHOW),
            plan.decisions.map { it.outcome },
        )
        assertEquals(mapOf(9 to readAt, 4 to readAt), plan.recent)
    }

    @Test
    fun theSameAlertInALaterCycleIsNotToldAgainWithin12Hours() {
        val first = decide(listOf(ann(101, 9, 0xF069, at(11, 0), status = 0x33)), mark = 100)
        assertEquals(PumpNoticeOutcome.SHOW, first.decisions.single().outcome)
        // the next cycle: the same alert confirmed on the pump (a new record, another status)
        val later = ms(12, 10)
        val second = decide(
            listOf(ann(101, 9, 0xF069, at(11, 0)), ann(102, 9, 0xF069, at(11, 0), status = 0x55)),
            mark = first.mark, recent = first.recent, readAtMs = later,
        )
        assertEquals(PumpNoticeOutcome.SKIP_SAME, second.decisions.single().outcome)
        assertEquals(mapOf(9 to readAt), second.recent) // kept with the time it was told
        // after 12 h the id is forgotten
        val third = decide(listOf(ann(103, 9, 0xF069, at(1, 0, day = 16))), mark = 102, recent = second.recent, readAtMs = ms(1, 5, day = 16))
        assertEquals(PumpNoticeOutcome.SHOW, third.decisions.single().outcome)
        assertEquals(setOf(9), third.recent.keys)
    }

    @Test
    fun aRecordFromAHoleIsToldWhenTheHoleIsFilled() {
        // 105 did not come: the memory's number stays at 104, 106 waits
        val one = decide(listOf(ann(104, 1, 0xF06C, at(11, 0)), ann(106, 3, 0xF06A, at(11, 10))), mark = 103, contiguousTo = 104)
        assertEquals(listOf(104L), one.decisions.map { it.sequence })
        assertEquals(104L, one.mark)
        // the next cycle brings 105: 105 and 106 are told
        val two = decide(
            listOf(ann(104, 1, 0xF06C, at(11, 0)), ann(105, 2, 0xF069, at(11, 5)), ann(106, 3, 0xF06A, at(11, 10))),
            mark = one.mark, contiguousTo = 106, recent = one.recent,
        )
        assertEquals(listOf(105L, 106L), two.decisions.map { it.sequence })
        assertTrue(two.decisions.all { it.outcome == PumpNoticeOutcome.SHOW })
        assertEquals(106L, two.mark)
        // nothing came without a gap: nothing decided, the mark stays
        val none = decide(listOf(ann(108, 4, 0xF069, at(11, 20))), mark = 106, contiguousTo = null)
        assertTrue(none.decisions.isEmpty())
        assertEquals(106L, none.mark)
    }

    @Test
    fun aPumpTimeFromTheFutureOrBefore2020IsNotBelieved() {
        // 50 min ahead of the read - believed; 1 h 30 min ahead and a lost clock (2019) - the read time counts
        val plan = decide(
            listOf(
                ann(101, 1, 0xF069, at(12, 50)),
                ann(102, 2, 0xF06D, at(13, 30)),
                ann(103, 3, 0xF06C, LocalDateTime.of(2019, 12, 31, 23, 0)),
            ),
            mark = 100,
        )
        assertEquals(listOf(true, false, false), plan.decisions.map { it.notice.fromPump })
        assertEquals(listOf(at(12, 50), at(12, 0), at(12, 0)), plan.decisions.map { it.notice.at })
        assertTrue(plan.decisions.all { it.outcome == PumpNoticeOutcome.SHOW })
        assertEquals(ms(12, 0), plan.decisions[2].notice.whenMs)
    }

    @Test
    fun sensorTypesAreOnlySkipped() {
        val plan = decide(listOf(ann(101, 1, 0xF301, at(11, 0))), mark = 100)
        assertEquals(PumpNoticeOutcome.SKIP_SENSOR, plan.decisions.single().outcome)
        assertEquals(0x301, plan.decisions.single().notice.type)
    }

    @Test
    fun withoutATimestampTheReadTimeCounts() {
        val n = decide(listOf(ann(101, 1, 0xF06C, null)), mark = 100).decisions.single()
        assertEquals(PumpNoticeOutcome.SHOW, n.outcome)
        assertEquals(at(12, 0), n.notice.at)
        assertFalse(n.notice.fromPump)
        assertEquals(PumpNoticeKind.PERSONAL_REMINDER, n.notice.kind)
    }

    @Test
    fun theMarkWithoutRecords() {
        assertEquals(100L, decide(emptyList(), mark = 100).mark)
        assertNull(decide(emptyList(), mark = null).mark)
        assertNull(decide(emptyList(), mark = 100, newPump = true).mark)
        // a cycle that read only older numbers keeps the higher mark
        assertEquals(100L, decide(listOf(sensor(90, 0)), mark = 100, newest = 120).mark)
    }
}
