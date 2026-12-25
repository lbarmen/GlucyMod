package mod.carelink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.mod.carelink.BtOffRound
import tk.glucodata.mod.carelink.NotifyRepeatRules
import tk.glucodata.mod.carelink.NotifyStep

/** JugglucoNGmod, repeat of the important pump notifications (07.12): the pure rules. Made-up times only. */
class NotifyRepeatRulesTest {

    private val t0 = 1_800_000_000_000L
    private val min = 60_000L

    @Test
    fun choicesAndDefault() {
        assertEquals(listOf(0, 15, 30, 60, 120, 240), NotifyRepeatRules.CHOICES_MIN)
        assertEquals(60, NotifyRepeatRules.DEFAULT_MIN)
        assertEquals(15, NotifyRepeatRules.valid(15))
        assertEquals(0, NotifyRepeatRules.valid(0))
        assertEquals("a damaged value acts as the default", 60, NotifyRepeatRules.valid(45))
        assertEquals(60, NotifyRepeatRules.valid(-1))
    }

    @Test
    fun aRepeatComesAfterTheIntervalNotBefore() {
        for (interval in listOf(15, 30, 60, 120, 240)) {
            assertFalse("$interval: 5 min before", NotifyRepeatRules.repeatDue(t0, t0 + (interval - 5) * min, interval))
            assertTrue("$interval: a round a few seconds early counts", NotifyRepeatRules.repeatDue(t0, t0 + interval * min - 30_000L, interval))
            assertTrue("$interval: on time", NotifyRepeatRules.repeatDue(t0, t0 + interval * min, interval))
            assertTrue("$interval: later", NotifyRepeatRules.repeatDue(t0, t0 + interval * min * 3, interval))
        }
    }

    @Test
    fun offNeverRepeats() {
        assertFalse(NotifyRepeatRules.repeatDue(t0, t0 + 24 * 60 * min, NotifyRepeatRules.OFF))
        assertEquals(NotifyStep.KEEP, NotifyRepeatRules.step(true, t0, t0 + 24 * 60 * min, NotifyRepeatRules.OFF))
        // still shown once in a new case
        assertEquals(NotifyStep.POST, NotifyRepeatRules.step(false, null, t0, NotifyRepeatRules.OFF))
    }

    @Test
    fun steps() {
        assertEquals(NotifyStep.POST, NotifyRepeatRules.step(false, null, t0, 60))
        assertEquals(NotifyStep.KEEP, NotifyRepeatRules.step(true, t0, t0 + 30 * min, 60))
        assertEquals(NotifyStep.REPEAT, NotifyRepeatRules.step(true, t0, t0 + 60 * min, 60))
        // a mark of an older build without the time: kept (the caller marks it now), never repeated at once
        assertEquals(NotifyStep.KEEP, NotifyRepeatRules.step(true, null, t0, 60))
        // the phone's clock set back: counts as long ago
        assertEquals(NotifyStep.REPEAT, NotifyRepeatRules.step(true, t0 + 10 * min, t0, 60))
    }

    @Test
    fun bluetoothOffAfterACheck() {
        // a new case: told at once, also with the repeat off
        assertTrue(NotifyRepeatRules.bluetoothOffAfterCheck(null, onSeen = false, nowMs = t0, repeatMin = 0))
        assertTrue(NotifyRepeatRules.bluetoothOffAfterCheck(null, onSeen = true, nowMs = t0, repeatMin = 60))
        // the same case (Bluetooth not seen on since): not after every check any more, only as the repeat
        assertFalse(NotifyRepeatRules.bluetoothOffAfterCheck(t0, onSeen = false, nowMs = t0 + 10 * min, repeatMin = 60))
        assertTrue(NotifyRepeatRules.bluetoothOffAfterCheck(t0, onSeen = false, nowMs = t0 + 60 * min, repeatMin = 60))
        // off: once per case
        assertFalse(NotifyRepeatRules.bluetoothOffAfterCheck(t0, onSeen = false, nowMs = t0 + 600 * min, repeatMin = 0))
        // Bluetooth was on when this check began: a new case, told at once
        assertTrue(NotifyRepeatRules.bluetoothOffAfterCheck(t0, onSeen = true, nowMs = t0 + 10 * min, repeatMin = 0))
    }

    @Test
    fun bluetoothOffRounds() {
        assertEquals(BtOffRound.NONE, NotifyRepeatRules.bluetoothOffRound(null, bluetoothOn = false, nowMs = t0, repeatMin = 60))
        assertEquals(BtOffRound.CLOSE, NotifyRepeatRules.bluetoothOffRound(t0, bluetoothOn = true, nowMs = t0 + min, repeatMin = 60))
        assertEquals(BtOffRound.NONE, NotifyRepeatRules.bluetoothOffRound(t0, bluetoothOn = false, nowMs = t0 + 30 * min, repeatMin = 60))
        assertEquals(BtOffRound.REPEAT, NotifyRepeatRules.bluetoothOffRound(t0, bluetoothOn = false, nowMs = t0 + 60 * min, repeatMin = 60))
        assertEquals(BtOffRound.NONE, NotifyRepeatRules.bluetoothOffRound(t0, bluetoothOn = false, nowMs = t0 + 600 * min, repeatMin = 0))
        // off: the case still closes when Bluetooth is on again
        assertEquals(BtOffRound.CLOSE, NotifyRepeatRules.bluetoothOffRound(t0, bluetoothOn = true, nowMs = t0 + min, repeatMin = 0))
    }
}
