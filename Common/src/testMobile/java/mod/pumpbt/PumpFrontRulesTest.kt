package mod.pumpbt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.mod.pumpbt.FrontFacts
import tk.glucodata.mod.pumpbt.FrontHelper
import tk.glucodata.mod.pumpbt.FrontLook
import tk.glucodata.mod.pumpbt.ModBtHelperRules
import tk.glucodata.mod.pumpbt.PumpFrontRules
import tk.glucodata.mod.pumpbt.PumpFrontRules.Decision
import tk.glucodata.mod.pumpbt.PumpFrontRules.State
import tk.glucodata.mod.pumpbt.PumpFrontRules.Why
import tk.glucodata.mod.pumpbt.PumpHands

/**
 * JugglucoNGmod, build 48: another app's Bluetooth server in front of ours - whom to call (the helper silently, or the
 * person), when the call sounds, its pause, what it says; when the pump needs the person's hands (the AOD's "!").
 */
class PumpFrontRulesTest {

    private val now = 1_800_000_000_000L
    private val sec = 1_000L
    private val min = 60_000L

    /** Our helper is there, its switch on, nothing done yet. */
    private val ready = FrontHelper(installed = true)

    private fun decide(
        helper: FrontHelper = ready, on: Boolean = true, front: Boolean = true, bondLost: Boolean = false, pairing: Boolean = false,
        pump: Boolean = false, waited: Long = 0L,
    ) = PumpFrontRules.decide(FrontFacts(on, front, bondLost, pairing, pump, helper, waited))

    private fun call(why: Why) = Decision(State.CALL, why)

    @Test
    fun theHelperGoesFirstInSilence() {
        assertEquals(Decision(State.WAIT_HELPER), decide())
        // one restart did not help: the second one goes, still silent
        assertEquals(Decision(State.WAIT_HELPER), decide(ready.copy(tries = 1)))
        assertEquals(Decision(State.RESTARTING), decide(ready.copy(restarting = true)))
        // our own restart takes the front away for a moment: not "nothing in front"
        assertEquals(Decision(State.RESTARTING), decide(ready.copy(restarting = true, tries = 2), front = false))
    }

    @Test
    fun thePersonIsCalledWhenNobodyElseMendsIt() {
        assertEquals(call(Why.NO_HELPER), decide(FrontHelper(installed = false)))
        assertEquals(call(Why.HELPER_OFF), decide(ready.copy(on = false)))
        assertEquals(call(Why.PAIRING), decide(pairing = true))
        assertEquals(call(Why.FAILED), decide(ready.copy(tries = 1, failed = true)))
        assertEquals(call(Why.NOT_HELPED), decide(ready.copy(tries = ModBtHelperRules.HELPER_TRIES)))
        // the hourly restarts after them change nothing
        assertEquals(call(Why.NOT_HELPED), decide(ready.copy(tries = 7)))
    }

    @Test
    fun nobodyIsToldToBreakAWorkingPumpsLink() {
        // nor could such a call end by itself: our server's place is not looked at again while the pump is there
        val helpers = listOf(
            ready, ready.copy(tries = 1), ready.copy(tries = 2), ready.copy(tries = 1, failed = true), ready.copy(on = false),
            FrontHelper(installed = false),
        )
        for (h in helpers) {
            assertEquals("$h", Decision(State.WAIT_PUMP), decide(h, pump = true))
            assertEquals("$h, it has just been paired", Decision(State.WAIT_PUMP), decide(h, pump = true, pairing = true))
        }
        // a restart that runs says so whoever is there
        assertEquals(Decision(State.RESTARTING), decide(ready.copy(restarting = true), pump = true))
    }

    @Test
    fun aPairingAfterALossIsCalledForLikeAFirstOne() {
        assertEquals(call(Why.PAIRING), decide(bondLost = true, pairing = true))
        assertEquals(Decision(State.NOT_JUDGED), decide(bondLost = true, pairing = true, front = false))
        assertEquals(Decision(State.WAIT_PUMP), decide(bondLost = true, pairing = true, pump = true))
    }

    @Test
    fun theHelperIsNotWaitedForForever() {
        // whatever it is stuck on (a sleeping timer, a check that is always busy)
        assertEquals(Decision(State.WAIT_HELPER), decide(waited = 5 * min - 1))
        assertEquals(call(Why.WAITED), decide(waited = 5 * min))
        assertEquals("the pump works: nothing to hurry for", Decision(State.WAIT_PUMP), decide(pump = true, waited = 5 * min))
    }

    @Test
    fun nothingToCallFor() {
        for (h in listOf(ready, FrontHelper(installed = false), ready.copy(tries = 2), ready.copy(restarting = true))) {
            assertEquals(Decision(State.SOURCE_OFF), decide(h, on = false))
            assertEquals(Decision(State.SOURCE_OFF), decide(h, on = false, bondLost = true))
            // its own notification says to pair again
            assertEquals(Decision(State.BOND_LOST), decide(h, bondLost = true))
        }
        // Bluetooth off, or our server not judged yet: silent, but not the end
        assertEquals(Decision(State.NOT_JUDGED), decide(front = false))
        assertEquals(Decision(State.NOT_JUDGED), decide(FrontHelper(installed = false), front = false, pairing = true))
    }

    @Test
    fun itSoundsOnceAMinuteWithATolerance() {
        assertTrue(PumpFrontRules.ringDue(null, now))
        assertFalse(PumpFrontRules.ringDue(now, now))
        assertFalse(PumpFrontRules.ringDue(now - 49 * sec, now))
        // the round's alarm a little early still sounds
        assertTrue(PumpFrontRules.ringDue(now - 50 * sec, now))
        assertTrue(PumpFrontRules.ringDue(now - 60 * sec, now))
        assertTrue("clock went back", PumpFrontRules.ringDue(now + min, now))
    }

    @Test
    fun thePauseLastsAnHour() {
        assertNull(PumpFrontRules.pausedUntil(null, now))
        assertEquals(now + 60 * min, PumpFrontRules.pausedUntil(now + 60 * min, now))
        assertEquals(now + 1, PumpFrontRules.pausedUntil(now + 1, now))
        assertNull(PumpFrontRules.pausedUntil(now, now))
        assertNull("clock went back: no pause longer than it is", PumpFrontRules.pausedUntil(now + 61 * min, now))
    }

    @Test
    fun whatTheCallSaysAndItsButton() {
        fun look(h: FrontHelper, omron: Boolean = false, pump: Boolean = false, pairing: Boolean = false) =
            PumpFrontRules.look(decide(h, pump = pump, pairing = pairing), h, omron)
        assertEquals(FrontLook(), look(FrontHelper(installed = false, tries = 2)))
        // the switch off stops the automatic restart, not the person's
        assertEquals(FrontLook(canRestart = true), look(ready.copy(on = false)))
        assertEquals(FrontLook(notHelped = true, canRestart = true, omron = true), look(ready.copy(tries = 2), omron = true))
        // the helper cannot restart Bluetooth: the person does it in the settings, whatever was tried
        assertEquals(FrontLook(), look(ready.copy(tries = 2, failed = true)))
        assertTrue(look(ready.copy(restarting = true)).restarting)
        assertEquals(FrontLook(canRestart = true, pairing = true), look(ready, pairing = true))
        // nobody is called: the window says that it is done by itself, or shows nothing
        assertEquals(FrontLook(canRestart = true, byItself = true), look(ready))
        assertTrue(look(ready.copy(tries = 2), pump = true).pumpWorks)
        assertFalse(look(ready.copy(tries = 2)).pumpWorks)
    }

    @Test
    fun whenThePumpNeedsHands() {
        assertFalse(PumpHands.needed(sourceOn = true, calling = false, bondLost = false, btOffForMs = null))
        assertTrue(PumpHands.needed(sourceOn = true, calling = true, bondLost = false, btOffForMs = null))
        assertTrue(PumpHands.needed(sourceOn = true, calling = false, bondLost = true, btOffForMs = null))
        // a restart takes seconds
        assertFalse(PumpHands.needed(sourceOn = true, calling = false, bondLost = false, btOffForMs = 0L))
        assertFalse(PumpHands.needed(sourceOn = true, calling = false, bondLost = false, btOffForMs = 90 * sec - 1))
        assertTrue(PumpHands.needed(sourceOn = true, calling = false, bondLost = false, btOffForMs = 90 * sec))
        // no pump in use
        assertFalse(PumpHands.needed(sourceOn = false, calling = true, bondLost = true, btOffForMs = 10 * min))
    }
}
