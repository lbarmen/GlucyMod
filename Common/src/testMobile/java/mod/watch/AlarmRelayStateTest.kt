package mod.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.alerts.AlertType
import tk.glucodata.mod.watch.AlarmOutbox
import tk.glucodata.mod.watch.AlarmRelayMessages
import tk.glucodata.mod.watch.AlarmRelayMessages.Alarm
import tk.glucodata.mod.watch.AlarmRelayMessages.End
import tk.glucodata.mod.watch.AlarmRelayMessages.Got
import tk.glucodata.mod.watch.AlarmRelayState
import tk.glucodata.mod.watch.AlarmRelayState.Ring

/**
 * JugglucoNGmod, alarms together (build 43): which alarm of the phone the watch is told about ([AlarmRelayState]) and
 * how often a message is sent ([AlarmOutbox]). Pure rules. Made-up times.
 */
class AlarmRelayStateTest {

    private val t0 = 1_800_000_000_000L
    private val second = 1_000L
    private val minute = 60_000L

    private val low = AlertType.LOW.id
    private val high = AlertType.HIGH.id

    private val state = AlarmRelayState()

    private fun ring(atMs: Long, kind: Int = low, custom: String? = null, test: Boolean = false, value: String = "3,4") =
        Ring(kind, custom, test, atMs, value, "text $value", -1f)

    // ------------------------------------------------------------------ upstream's alarm window

    @Test
    fun aNewAlarmIsToldUnderTheTimeItBegan() {
        assertNull(state.going)
        assertTrue(state.onRing(ring(t0)))
        val g = state.going!!
        assertEquals(t0, g.id)
        assertEquals(t0, g.ringAtMs)
        assertEquals(low, g.kind)
        assertEquals("3,4", g.value)
        assertEquals("text 3,4", g.text)
        assertEquals(-1f, g.rate)
        assertTrue(g.ordinary)
        assertFalse(g.quiet)
    }

    @Test
    fun aRepeatIsANewRingUnderTheSameNumber() {
        state.onRing(ring(t0))
        assertTrue(state.onRing(ring(t0 + 5 * minute, value = "3,1")))
        val g = state.going!!
        assertEquals(t0, g.id)
        assertEquals(t0 + 5 * minute, g.ringAtMs)
        assertEquals("3,1", g.value)
        // the shortest one
        assertTrue(state.onRing(ring(t0 + 5 * minute + AlarmRelayState.RING_GAP_MS)))
        assertEquals(t0, state.going!!.id)
    }

    @Test
    fun theSameDeliverysOtherIntentsAreNotRings() {
        state.onRing(ring(t0))
        // the window's backup, the notification 2 s later; a late intent of the first time
        for (shift in listOf(0L, 100L, 2 * second, AlarmRelayState.RING_GAP_MS - 1, -minute)) {
            assertFalse("$shift", state.onRing(ring(t0 + shift)))
        }
        assertEquals(t0, state.going!!.ringAtMs)
    }

    @Test
    fun aRepeatAfterThePhonesClockWasSetBackRings() {
        state.onRing(ring(t0))
        val back = t0 - AlarmRelayState.CLOCK_JUMP_MS - 1
        assertTrue(state.onRing(ring(back)))
        assertEquals(t0, state.going!!.id)
        assertEquals(back, state.going!!.ringAtMs)
    }

    @Test
    fun anotherAlarmIsANewNumber() {
        state.onRing(ring(t0))
        val ids = mutableListOf(state.going!!.id)
        for (next in listOf(ring(t0 + minute, kind = high), ring(t0 + 2 * minute, kind = high, test = true),
            ring(t0 + 3 * minute, kind = high, custom = "a"), ring(t0 + 4 * minute, kind = high, custom = "b"))) {
            assertTrue(state.onRing(next))
            ids += state.going!!.id
            assertEquals(next.custom, state.going!!.custom)
            assertEquals(next.test, state.going!!.test)
        }
        assertEquals(ids.sorted(), ids)
        assertEquals(ids.size, ids.toSet().size)
        assertFalse(state.going!!.ordinary)
    }

    @Test
    fun theNumberAlwaysGrows() {
        state.onRing(ring(t0))
        // two alarms of one millisecond
        state.onRing(ring(t0, kind = high))
        assertEquals(t0 + 1, state.going!!.id)
        assertEquals(t0, state.going!!.ringAtMs)
        // the clock was set an hour back
        state.end(null, t0)
        assertTrue(state.onRing(ring(t0 - 60 * minute)))
        assertEquals(t0 + 2, state.going!!.id)
        // an alarm found, not shown
        state.end(null, t0)
        assertTrue(state.onFound(high, t0 - 59 * minute))
        assertEquals(t0 + 3, state.going!!.id)
    }

    @Test
    fun theSameAlarmAfterItsEndIsANewNumber() {
        state.onRing(ring(t0))
        assertEquals(t0, state.end(null, t0)!!.id)
        assertNull(state.going)
        assertNull(state.end(null, t0))
        assertTrue(state.onRing(ring(t0 + second)))
        assertEquals(t0 + second, state.going!!.id)
    }

    // ------------------------------------------------------------------ the alert found going on

    @Test
    fun anAlertWithoutAWindowIsAnAlarmToo() {
        assertFalse(state.onFound(null, t0))
        assertTrue(state.onFound(low, t0))
        val g = state.going!!
        assertEquals(low, g.kind)
        assertEquals(t0, g.id)
        assertEquals(t0, g.ringAtMs)
        assertTrue(g.ordinary)
        assertEquals("", g.value)
        assertTrue(g.rate.isNaN())
        // and it goes on
        assertFalse(state.onFound(low, t0 + 5 * second))
        assertEquals(t0, state.going!!.ringAtMs)
    }

    @Test
    fun theAlertOfTheWindowIsNotFoundAgain() {
        state.onRing(ring(t0))
        assertFalse(state.onFound(low, t0 + second))
        assertEquals(t0, state.going!!.id)
        // the window later, of the alert found first: a repeat by its time
        val other = AlarmRelayState()
        other.onFound(low, t0)
        assertFalse(other.onRing(ring(t0 + second)))
        assertTrue(other.onRing(ring(t0 + 6 * second)))
        assertEquals(t0, other.going!!.id)
    }

    @Test
    fun anotherAlertFoundTakesOver() {
        state.onRing(ring(t0, kind = high))
        assertTrue(state.onFound(low, t0 + second))
        assertEquals(low, state.going!!.kind)
        assertEquals(t0 + second, state.going!!.id)
        // a custom alert of the same kind is another alarm
        val custom = AlarmRelayState()
        custom.onRing(ring(t0, custom = "a"))
        assertTrue(custom.onFound(low, t0 + second))
        assertTrue(custom.going!!.ordinary)
    }

    @Test
    fun anAlarmDeclaredOverIsNotFoundAgainUntilItIsGoneOnce() {
        // a signal loss: a new reading came, its sound still plays
        val loss = AlertType.LOSS.id
        state.onFound(loss, t0)
        assertNotNull(state.end(loss, t0))
        assertFalse(state.onFound(loss, t0 + 5 * second))
        assertFalse(state.onFound(loss, t0 + 10 * second))
        assertNull(state.going)
        assertFalse(state.onFound(null, t0 + 15 * second))
        assertTrue(state.onFound(loss, t0 + 20 * second))
    }

    @Test
    fun anAlarmDeclaredOverMutesOnlyItsOwnKind() {
        state.onFound(low, t0)
        state.end(low, t0)
        assertTrue(state.onFound(high, t0 + second))
        state.end(null, t0)
        // it was gone meanwhile (another one was found)
        assertTrue(state.onFound(low, t0 + 2 * second))
    }

    @Test
    fun theWindowOfAMutedKindIsAnAlarm() {
        state.onFound(low, t0)
        state.end(low, t0)
        assertTrue(state.onRing(ring(t0 + second)))
        assertEquals(t0 + second, state.going!!.id)
    }

    @Test
    fun theEndOfACustomAlarmMutesNothing() {
        state.onRing(ring(t0, custom = "a"))
        state.end(low, t0)
        assertTrue(state.onFound(low, t0 + second))
    }

    @Test
    fun theEndOfATestMutesNothing() {
        // a real alert of the kind took the test's place (upstream's supersede): it is an alarm of its own
        state.onRing(ring(t0, test = true))
        state.end(low, t0)
        assertTrue(state.onFound(low, t0 + second))
    }

    // ------------------------------------------------------------------ the sound

    @Test
    fun theSoundStartingAgainIsARing() {
        state.onFound(low, t0)
        assertFalse(state.onSound(true, t0 + second)) // the first look
        assertFalse(state.onSound(true, t0 + minute))
        assertFalse(state.onSound(false, t0 + 2 * minute))
        assertEquals(t0, state.going!!.ringAtMs)
        assertTrue(state.onSound(true, t0 + 3 * minute))
        assertEquals(t0 + 3 * minute, state.going!!.ringAtMs)
        assertEquals(t0, state.going!!.id)
        assertFalse(state.onSound(true, t0 + 4 * minute))
    }

    @Test
    fun aSoundSoonAfterTheRingIsThatRingsOwn() {
        state.onRing(ring(t0))
        assertFalse(state.onSound(false, t0 + second))
        assertFalse(state.onSound(true, t0 + AlarmRelayState.SOUND_RING_GAP_MS - 1))
        assertEquals(t0, state.going!!.ringAtMs)
        // it stops and starts again
        assertFalse(state.onSound(false, t0 + 20 * second))
        assertTrue(state.onSound(true, t0 + 30 * second))
    }

    @Test
    fun theLeastGapBeforeASoundIsARing() {
        state.onRing(ring(t0))
        state.onSound(false, t0 + second)
        assertTrue(state.onSound(true, t0 + AlarmRelayState.SOUND_RING_GAP_MS))
    }

    @Test
    fun theSoundOfOneAlarmIsForgottenWithIt() {
        state.onRing(ring(t0))
        state.onSound(false, t0 + second)
        state.end(null, t0)
        assertFalse(state.onSound(true, t0 + minute))
        state.onRing(ring(t0 + 2 * minute, kind = high))
        assertFalse(state.onSound(true, t0 + 3 * minute))
    }

    // ------------------------------------------------------------------ the quiet window

    @Test
    fun theQuietWindowComingBackLoudIsARing() {
        assertFalse(state.onQuiet(true, t0))
        state.onRing(ring(t0))
        assertFalse(state.onQuiet(false, t0))
        assertFalse(state.onQuiet(true, t0 + second))
        assertTrue(state.going!!.quiet)
        assertEquals(t0, state.going!!.ringAtMs)
        assertTrue(state.onQuiet(false, t0 + minute))
        assertFalse(state.going!!.quiet)
        assertEquals(t0 + minute, state.going!!.ringAtMs)
        assertEquals(t0, state.going!!.id)
        // the watch sees a new ring even in the same millisecond
        state.onQuiet(true, t0 + minute)
        assertTrue(state.onQuiet(false, t0 + minute))
        assertEquals(t0 + minute + 1, state.going!!.ringAtMs)
    }

    // ------------------------------------------------------------------ the watch told again

    private val recall = AlarmRelayState.RECALL_MS

    @Test
    fun anAlarmGoingOnIsToldAgainEverySixMinutesUnderANewNumber() {
        assertFalse(state.onRecall(t0))
        state.onRing(ring(t0))
        assertEquals(6 * minute, recall)
        for (shift in listOf(0L, minute, 5 * minute, recall - 1)) assertFalse("$shift", state.onRecall(t0 + shift))
        assertTrue(state.onRecall(t0 + recall))
        val g = state.going!!
        assertEquals(t0 + recall, g.id)
        assertEquals(t0 + recall, g.ringAtMs)
        assertEquals(t0, g.begunAtMs)
        assertEquals("3,4", g.value)
        assertFalse(state.onRecall(t0 + 2 * recall - 1))
        // and all night long
        for (n in 2..80) {
            assertTrue("$n", state.onRecall(t0 + n * recall))
            assertEquals(t0 + n * recall, state.going!!.id)
            assertEquals(t0, state.going!!.begunAtMs)
        }
        state.end(null, t0 + 81 * recall)
        assertFalse(state.onRecall(t0 + 90 * recall))
    }

    @Test
    fun aRepeatOfUpstreamsBeginsTheSixMinutesAnew() {
        state.onRing(ring(t0))
        state.onRing(ring(t0 + 5 * minute))
        assertFalse(state.onRecall(t0 + recall))
        assertTrue(state.onRecall(t0 + 5 * minute + recall))
        assertEquals(t0, state.going!!.begunAtMs)
        // a window of that moment is the same ring; a repeat keeps the new number
        assertFalse(state.onRing(ring(t0 + 5 * minute + recall + second)))
        assertTrue(state.onRing(ring(t0 + 9 * minute + recall)))
        assertEquals(t0 + 5 * minute + recall, state.going!!.id)
    }

    @Test
    fun theNumberToldAgainIsNeverOneGivenBefore() {
        state.onRing(ring(t0))
        state.onRing(ring(t0, kind = high)) // t0 + 1
        // the clock was set back an hour: the ring seems to be in the future
        assertTrue(state.onRecall(t0 - 60 * minute))
        assertEquals(t0 + 2, state.going!!.id)
        assertEquals(t0 - 60 * minute, state.going!!.ringAtMs)
        // a little back: no
        assertFalse(state.onRecall(t0 - 61 * minute))
    }

    @Test
    fun aCustomAlarmAndARestoredSignalAreNotToldAgain() {
        for (r in listOf(ring(t0, custom = "a"), ring(t0, kind = AlertType.SIGNAL_RESTORED.id))) {
            val other = AlarmRelayState()
            other.onRing(r)
            assertFalse(AlarmRelayState.recalls(other.going!!))
            for (n in 1..5) assertFalse(other.onRecall(t0 + n * recall))
        }
    }

    @Test
    fun aQuietAlarmIsNotToldAgain() {
        state.onRing(ring(t0))
        state.onQuiet(true, t0 + minute)
        assertFalse(state.onRecall(t0 + 2 * recall))
        state.onQuiet(false, t0 + 2 * recall)
        assertFalse(state.onRecall(t0 + 2 * recall + minute))
        assertTrue(state.onRecall(t0 + 3 * recall))
    }

    @Test
    fun theKindsUpstreamNeverEndsAreToldAgainForHalfAnHour() {
        for (type in listOf(AlertType.SENSOR_EXPIRY, AlertType.FALLING_FAST, AlertType.RISING_FAST)) {
            val other = AlarmRelayState()
            other.onRing(ring(t0, kind = type.id))
            for (n in 1..4) assertTrue("${type.name} $n", other.onRecall(t0 + n * recall))
            assertFalse(type.name, other.onRecall(t0 + 5 * recall)) // 30 minutes
            assertFalse(type.name, other.onRecall(t0 + 50 * recall))
        }
        for (type in listOf(AlertType.LOW, AlertType.LOSS, AlertType.MISSED_READING, AlertType.PERSISTENT_HIGH)) {
            val other = AlarmRelayState()
            other.onRing(ring(t0, kind = type.id))
            for (n in 1..20) assertTrue("${type.name} $n", other.onRecall(t0 + n * recall))
        }
    }

    // ------------------------------------------------------------------ an alarm that lost its place

    private val loss = AlertType.LOSS.id
    private val restored = AlertType.SIGNAL_RESTORED.id

    /** A low alarm begun at [t0], a signal loss over it a minute later, its end two minutes later. */
    private fun lossOverLow(state: AlarmRelayState) {
        state.onRing(ring(t0))
        state.onRing(ring(t0 + minute, kind = loss))
        assertEquals(low, state.displaced!!.kind)
        state.end(null, t0 + 2 * minute)
    }

    @Test
    fun anAlarmBehindASignalLossGoesOnAgainUnderANewNumber() {
        lossOverLow(state)
        val asked = mutableListOf<AlarmRelayState.Displaced>()
        // not at once: "signal restored" may come
        for (shift in listOf(0L, second, AlarmRelayState.RESUME_MS - 1)) {
            assertFalse(state.onIdle(t0 + 2 * minute + shift) { asked += it; true })
        }
        assertTrue(asked.isEmpty())
        val at = t0 + 2 * minute + AlarmRelayState.RESUME_MS
        assertTrue(state.onIdle(at) { asked += it; true })
        assertEquals(t0, asked.single().begunAtMs)
        val g = state.going!!
        assertEquals(low, g.kind)
        assertEquals(at, g.id)
        assertEquals(at, g.ringAtMs)
        assertEquals(t0, g.begunAtMs)
        assertEquals("3,4", g.value)
        assertEquals(-1f, g.rate)
        assertTrue(g.resumed)
        assertTrue(g.ordinary)
        assertNull(state.displaced)
        // told again as any other
        assertTrue(state.onRecall(at + recall))
        assertTrue(state.going!!.resumed)
    }

    @Test
    fun anAlarmWhoseReasonIsGoneIsForgotten() {
        lossOverLow(state)
        assertFalse(state.onIdle(t0 + 3 * minute) { false })
        assertNull(state.displaced)
        assertFalse(state.onIdle(t0 + 4 * minute) { true })
        assertNull(state.going)
    }

    @Test
    fun theLossAndThenTheSignalRestoredKeepTheAlarmBehindThem() {
        lossOverLow(state)
        state.onRing(ring(t0 + 2 * minute + second, kind = restored))
        assertFalse(state.onIdle(t0 + 3 * minute) { throw AssertionError("while another goes on") })
        state.end(null, t0 + 3 * minute)
        assertTrue(state.onIdle(t0 + 4 * minute) { it.kind == low && it.begunAtMs == t0 })
        // and again over the resumed one
        state.onRing(ring(t0 + 5 * minute, kind = loss))
        state.end(null, t0 + 6 * minute)
        assertTrue(state.onIdle(t0 + 7 * minute) { it.begunAtMs == t0 })
    }

    @Test
    fun aNewOrdinaryAlarmForgetsIt() {
        lossOverLow(state)
        state.onRing(ring(t0 + 3 * minute, kind = high))
        assertNull(state.displaced)
        state.end(null, t0 + 4 * minute)
        assertFalse(state.onIdle(t0 + 5 * minute) { true })
        // found without a window the same
        val other = AlarmRelayState()
        lossOverLow(other)
        other.onFound(high, t0 + 3 * minute)
        assertNull(other.displaced)
    }

    @Test
    fun theAlarmsThatAreNotAboutTheGlucoseKeepEveryOtherBehindThem() {
        val over = listOf(AlertType.LOSS, AlertType.MISSED_READING, AlertType.SENSOR_EXPIRY, AlertType.SIGNAL_RESTORED)
        for (top in over) for (type in AlertType.settingsEntries) {
            val other = AlarmRelayState()
            other.onRing(ring(t0, kind = type.id))
            if (top != type) other.onRing(ring(t0 + minute, kind = top.id))
            assertEquals("${type.name} under ${top.name}", type.id.takeIf { type !in over }, other.displaced?.kind)
        }
        // any other ordinary alarm is news
        for (top in AlertType.settingsEntries.filter { it !in over && it != AlertType.LOW }) {
            val other = AlarmRelayState()
            other.onRing(ring(t0))
            other.onRing(ring(t0 + minute, kind = top.id))
            assertNull(top.name, other.displaced)
        }
    }

    @Test
    fun aChainOfThemForgetsNothing() {
        state.onRing(ring(t0))
        for ((n, type) in listOf(AlertType.LOSS, AlertType.MISSED_READING, AlertType.SIGNAL_RESTORED, AlertType.SENSOR_EXPIRY).withIndex()) {
            state.onRing(ring(t0 + (n + 1) * minute, kind = type.id))
            assertEquals(type.name, low, state.displaced?.kind)
            if (n == 1) state.end(null, t0 + 2 * minute + second) // ended or taken over, the same
        }
        state.end(null, t0 + 5 * minute)
        assertTrue(state.onIdle(t0 + 6 * minute) { it.kind == low && it.begunAtMs == t0 })
    }

    @Test
    fun aLowAlarmComesBackFromBehindATestAndACustomAlarm() {
        for (kind in listOf(low, AlertType.VERY_LOW.id)) {
            for (over in listOf(ring(t0 + minute, kind = high, test = true), ring(t0 + minute, kind = kind, test = true),
                ring(t0 + minute, kind = loss, test = true), ring(t0 + minute, kind = high, custom = "a"),
                ring(t0 + minute, kind = kind, custom = "a"))) {
                val other = AlarmRelayState()
                other.onRing(ring(t0, kind = kind))
                other.onRing(over)
                assertEquals("$over", kind, other.displaced?.kind)
                other.end(null, t0 + 2 * minute)
                assertTrue("$over", other.onIdle(t0 + 3 * minute) { true })
                assertEquals(kind, other.going!!.kind)
                assertEquals(t0, other.going!!.begunAtMs)
            }
        }
        for (kind in listOf(high, AlertType.PRE_LOW.id, AlertType.FALLING_FAST.id)) {
            for (over in listOf(ring(t0 + minute, test = true), ring(t0 + minute, custom = "a"))) {
                val other = AlarmRelayState()
                other.onRing(ring(t0, kind = kind))
                other.onRing(over)
                assertNull("$kind under $over", other.displaced)
            }
        }
    }

    @Test
    fun theOneThatTookThePlaceIsNotFoundAgainAfterTheReturn() {
        // "signal restored": over, its mark or sound still there - the two would take each other's place for ever
        state.onRing(ring(t0))
        state.onRing(ring(t0 + minute, kind = restored))
        state.end(restored, t0 + 2 * minute)
        assertFalse(state.onFound(restored, t0 + 2 * minute + second))
        assertTrue(state.onIdle(t0 + 3 * minute) { true })
        for (n in 1..5) {
            assertFalse(state.onFound(restored, t0 + 3 * minute + n * second))
            assertEquals(low, state.going!!.kind)
        }
        // gone once, it is a new one
        assertFalse(state.onFound(null, t0 + 4 * minute))
        assertTrue(state.onFound(restored, t0 + 5 * minute))
    }

    @Test
    fun aTestOrACustomAlarmIsNotKept() {
        for (under in listOf(ring(t0, test = true), ring(t0, custom = "a"), ring(t0, kind = restored))) {
            val other = AlarmRelayState()
            other.onRing(under)
            other.onRing(ring(t0 + minute, kind = loss))
            assertNull("$under", other.displaced)
        }
        // a test meanwhile does not forget it
        lossOverLow(state)
        state.onRing(ring(t0 + 3 * minute, kind = high, test = true))
        state.end(null, t0 + 4 * minute)
        assertTrue(state.onIdle(t0 + 5 * minute) { true })
    }

    // ------------------------------------------------------------------ the outbox

    private val box = AlarmOutbox()

    private fun alarm(id: Long = t0, ringAt: Long = t0) =
        Alarm(low, id, ringAt, t0, test = false, custom = false, quiet = false, snoozeMinutes = 15, rate = 0f, value = "", text = "")

    @Test
    fun anAlarmGoesAgainAfter3And6And12And30And60Seconds() {
        box.put(alarm())
        assertEquals(listOf(3 * second, 6 * second, 12 * second, 30 * second, 60 * second), List(5) {
            assertFalse(box.dueAtLook())
            box.sent()
        })
        assertNull(box.sent())
        // then once at every look
        assertTrue(box.dueAtLook())
        assertNull(box.sent())
        assertTrue(box.dueAtLook())
    }

    @Test
    fun theWatchsAnswerEndsIt() {
        box.put(alarm())
        box.sent()
        assertFalse(box.delivered)
        assertTrue(box.got(Got(AlarmRelayMessages.WHAT_ALARM, t0, t0)))
        assertTrue(box.delivered)
        assertNull(box.sent())
        repeat(6) { box.sent() }
        assertFalse(box.dueAtLook())
        // a new ring goes again
        box.put(alarm(ringAt = t0 + minute))
        assertFalse(box.delivered)
        assertEquals(3 * second, box.sent())
    }

    @Test
    fun anAnswerAboutSomethingElseIsNone() {
        assertFalse(box.got(Got(AlarmRelayMessages.WHAT_ALARM, t0, t0)))
        box.put(alarm(ringAt = t0 + minute))
        for (got in listOf(Got(AlarmRelayMessages.WHAT_ALARM, t0 + 1, t0 + minute), Got(AlarmRelayMessages.WHAT_ALARM, t0, t0),
            Got(AlarmRelayMessages.WHAT_END, t0, 0L))) {
            assertFalse("$got", box.got(got))
        }
        box.put(End(low, t0))
        assertFalse(box.got(Got(AlarmRelayMessages.WHAT_ALARM, t0, t0 + minute)))
        assertFalse(box.got(Got(AlarmRelayMessages.WHAT_END, t0 + 1, 0L)))
        assertFalse(box.delivered)
        assertTrue(box.got(Got(AlarmRelayMessages.WHAT_END, t0, 0L)))
    }

    @Test
    fun anEndGoesAgainThreeTimes() {
        box.put(End(low, t0))
        assertEquals(listOf(3 * second, 6 * second, 12 * second), List(3) {
            assertFalse(box.dueAtLook())
            box.sent()
        })
        assertNull(box.sent())
        // then at every look until the watch heard it
        assertTrue(box.dueAtLook())
        assertNull(box.sent())
        assertTrue(box.dueAtLook())
        box.got(Got(AlarmRelayMessages.WHAT_END, t0, 0L))
        assertFalse(box.dueAtLook())
    }

    @Test
    fun anEmptyOutboxSendsNothingMore() {
        assertNull(box.message)
        assertFalse(box.dueAtLook())
    }
}
