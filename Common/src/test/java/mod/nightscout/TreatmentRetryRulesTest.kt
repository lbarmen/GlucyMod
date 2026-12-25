package mod.nightscout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.mod.nightscout.TreatmentRetryRules

/** JugglucoNGmod, Nightscout: when the treatments may go although upstream's hold after a failed pass is not over. */
class TreatmentRetryRulesTest {

    private val min = 60_000L
    private val t0 = 5_000_000L
    private val rules = TreatmentRetryRules()

    @Test
    fun withoutAFailureTheHoldIsUpstreams() {
        assertFalse(rules.due(t0))
        rules.glucoseAnswered(201, t0)
        assertFalse("a server that never went away is no reason", rules.due(t0 + min))
    }

    @Test
    fun theServerBackAfterAnOutageLetsTheTreatmentsGoAtOnce() {
        rules.glucoseAnswered(-1, t0)
        rules.writeFailed(-1, t0 + 1)
        // hours of outage: glucose every minute; the treatments only when they are due
        var tries = 0
        for (m in 1L..240L) {
            rules.glucoseAnswered(-1, t0 + m * min)
            if (rules.due(t0 + m * min + 1)) {
                tries++
                rules.writeFailed(-1, t0 + m * min + 2)
            }
        }
        assertTrue("every 5 to 6 min, was $tries", tries in 38..52)
        val back = t0 + 241 * min
        rules.glucoseAnswered(201, back)
        assertTrue("in the same pass as the first reading that got through", rules.due(back + 1))
    }

    @Test
    fun aRefusalWhileTheServerIsAwayIsAskedAgainWhenItIsBack() {
        // a proxy in front of a stopped Nightscout: 502 for the readings, 404 for the journal
        rules.glucoseAnswered(502, t0)
        assertNull("a refusal keeps upstream's hold of the entry", rules.writeFailed(404, t0 + 1))
        assertFalse(rules.due(t0 + 10 * min))
        rules.glucoseAnswered(200, t0 + 11 * min)
        assertTrue(rules.due(t0 + 11 * min + 1))
        assertFalse("not with every reading", rules.due(t0 + 12 * min))
        // the entry itself is held by upstream for up to 30 min: still asked after that
        assertTrue(rules.due(t0 + 42 * min))
        assertFalse("not for ever", rules.due(t0 + 47 * min))
    }

    @Test
    fun aRefusalWithTheServerThereKeepsUpstreamsHold() {
        rules.glucoseAnswered(201, t0)
        assertNull(rules.writeFailed(403, t0 + 1))
        for (m in 1L..240L) {
            rules.glucoseAnswered(201, t0 + m * min)
            assertFalse(rules.due(t0 + m * min + 1))
        }
    }

    @Test
    fun aRefusalAfterTheServerCameBackEndsTheReturn() {
        rules.glucoseAnswered(-1, t0)
        rules.writeFailed(-1, t0 + 1)
        rules.glucoseAnswered(201, t0 + min)
        assertTrue(rules.due(t0 + min + 1))
        rules.writeFailed(403, t0 + min + 2)
        assertFalse(rules.due(t0 + 2 * min))
        assertFalse(rules.due(t0 + 60 * min))
    }

    @Test
    fun withoutGlucoseTheDelaysGrowToFiveMinutes() {
        var now = t0
        val delays = (1..6).map {
            val delay = rules.writeFailed(-1, now)!!
            assertFalse(rules.due(now + delay - 1))
            now += delay
            assertTrue(rules.due(now))
            delay / min
        }
        assertEquals(listOf(1L, 2L, 4L, 5L, 5L, 5L), delays)
    }

    @Test
    fun anAnswerLostAfterTheReturnIsAskedAgainInAMinute() {
        rules.glucoseAnswered(-1, t0)
        repeat(4) { rules.writeFailed(-1, t0 + it * 5 * min) }
        rules.glucoseAnswered(201, t0 + 17 * min)
        assertTrue(rules.due(t0 + 17 * min))
        assertEquals(min, rules.writeFailed(-1, t0 + 17 * min + 1))
        assertFalse(rules.due(t0 + 17 * min + 2))
        assertTrue(rules.due(t0 + 18 * min + 1))
    }

    @Test
    fun aRetryIsUsedUpByTheQuestionAndWaitsForALateOne() {
        rules.writeFailed(503, t0)
        // the phone slept for hours: the first question still gets it
        assertTrue(rules.due(t0 + 300 * min))
        assertFalse("one failure, one retry", rules.due(t0 + 301 * min))
    }

    @Test
    fun anotherOutageStartsWithTheShortDelay() {
        repeat(5) { rules.writeFailed(-1, t0 + it * 5 * min) }
        assertEquals(min, rules.writeFailed(-1, t0 + 20 * min + TreatmentRetryRules.SAME_OUTAGE_MS + 1))
    }

    @Test
    fun aRepairedEntryGoesAtOnce() {
        rules.retryNow(t0)
        assertTrue(rules.due(t0))
        assertFalse(rules.due(t0 + 1))
    }

    @Test
    fun onlyATakenReadingIsTheReturn() {
        rules.glucoseAnswered(-1, t0)
        rules.writeFailed(-1, t0 + 1)
        // the host is up, Nightscout behind it is not: 404 for everything
        rules.glucoseAnswered(404, t0 + 10 * min)
        rules.writeFailed(404, t0 + 10 * min + 1)
        assertFalse(rules.due(t0 + 11 * min))
        rules.glucoseAnswered(201, t0 + 12 * min)
        assertTrue(rules.due(t0 + 12 * min + 1))
    }

    @Test
    fun aServerThatComesAndGoesIsAskedEveryFiveMinutesAtMost() {
        var tries = 0
        for (m in 0L until 60L) {
            rules.glucoseAnswered(if (m % 2 == 0L) 502 else 201, t0 + m * min)
            if (rules.due(t0 + m * min + 1)) {
                tries++
                rules.writeFailed(403, t0 + m * min + 2)
            }
        }
        assertTrue("was $tries", tries in 8..12)
    }

    @Test
    fun noAnswerAgainAndAgainFromAServerThatTakesTheGlucoseIsARefusal() {
        var held = 0
        for (m in 0L until 240L) {
            rules.glucoseAnswered(201, t0 + m * min)
            if (m == 0L || rules.due(t0 + m * min + 1)) {
                if (rules.writeFailed(500, t0 + m * min + 2) == null) held++
            }
        }
        assertEquals("then only upstream's own delays are left", 1, held)
        // upstream's tries in between do not start the short delays again
        assertNull(rules.writeFailed(500, t0 + 239 * min + 3))
        // a real outage does
        rules.glucoseAnswered(-1, t0 + 240 * min)
        assertEquals(min, rules.writeFailed(-1, t0 + 260 * min))
    }

    @Test
    fun aReadingEveryFiveMinutesIsEnoughToSeeThatTheServerIsThere() {
        var tries = 0
        for (m in 0L until 240L) {
            if (m % 5 == 0L) rules.glucoseAnswered(201, t0 + m * min)
            if (m == 0L || rules.due(t0 + m * min + 1)) {
                tries++
                rules.writeFailed(500, t0 + m * min + 2)
            }
        }
        assertEquals(TreatmentRetryRules.MAX_UNANSWERED_THERE + 1, tries)
    }

    @Test
    fun anOutageDoesNotUseUpADeletion() {
        listOf(-1, 0, 408, 429, 502).forEach { assertFalse("$it", rules.deletionTryCounts(it, t0)) }
        listOf(-2, 400, 401, 403).forEach { assertTrue("$it", rules.deletionTryCounts(it, t0)) }
        rules.glucoseAnswered(201, t0)
        assertTrue("the server is there and cannot do it", rules.deletionTryCounts(500, t0 + min))
        assertFalse("no network a minute after a reading", rules.deletionTryCounts(-1, t0 + min))
        assertFalse("asked to wait", rules.deletionTryCounts(429, t0 + min))
        rules.glucoseAnswered(502, t0 + 2 * min)
        assertFalse(rules.deletionTryCounts(502, t0 + 2 * min))
    }

    @Test
    fun whatIsAnOutageAndWhatIsARefusal() {
        listOf(-1, -3, 0, 408, 425, 429, 500, 502, 503, 504, 522).forEach {
            assertTrue("$it", TreatmentRetryRules.isOutage(it))
        }
        listOf(-2, 200, 201, 400, 401, 403, 404, 409, 410, 413, 422).forEach {
            assertFalse("$it", TreatmentRetryRules.isOutage(it))
        }
    }

    @Test
    fun aWrongAddressIsNoReturnOfTheServer() {
        rules.glucoseAnswered(-1, t0)
        rules.writeFailed(-2, t0 + 1)
        rules.glucoseAnswered(-2, t0 + min)
        assertFalse(rules.due(t0 + min + 1))
    }
}
