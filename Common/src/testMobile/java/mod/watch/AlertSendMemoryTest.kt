package mod.watch

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.mod.watch.AlertSendMemory
import tk.glucodata.mod.watch.WatchAlertSettings

/**
 * JugglucoNGmod, watch block (part 7d): when a tick carries the alert settings - changed, new or returning watch, an
 * hour old; not every 5 minutes. Pure rules, no Data Layer. Made-up values.
 */
class AlertSendMemoryTest {

    private val now = 1_800_000_000_000L
    private val minute = 60_000L

    /** A new array every time, as the phone encodes the settings anew for each tick. */
    private fun packet(threshold: Int) = "unit=1\na:1:threshold=$threshold\n".toByteArray()

    @Test
    fun theSameSettingsGoAgainOnlyAfterAnHour() {
        val memory = AlertSendMemory()
        assertTrue(memory.due("w", packet(10), now))
        memory.sent("w", packet(10), now)
        assertFalse(memory.due("w", packet(10), now + 5 * minute))
        assertFalse(memory.due("w", packet(10), now + WatchAlertSettings.RESEND_MS - 1))
        assertTrue(memory.due("w", packet(10), now + WatchAlertSettings.RESEND_MS))
        // a clock set back counts as long ago
        assertTrue(memory.due("w", packet(10), now - minute))
    }

    @Test
    fun changedSettingsGoAtTheNextTick() {
        val memory = AlertSendMemory()
        memory.sent("w", packet(10), now)
        assertTrue(memory.due("w", packet(11), now + 5 * minute))
    }

    @Test
    fun aFailedSendAMissingWatchOrAReturningOneIsDueAgain() {
        val memory = AlertSendMemory()
        memory.sent("a", packet(10), now)
        memory.sent("b", packet(10), now)
        memory.failed("a")
        assertTrue(memory.due("a", packet(10), now + minute))
        // "b" was not reachable at a tick: forgotten, due when back
        memory.keepOnly(listOf("a"))
        assertTrue(memory.due("b", packet(10), now + minute))
        memory.sent("a", packet(10), now)
        memory.forget()
        assertTrue(memory.due("a", packet(10), now + minute))
        // a watch per watch: one sent, another still due
        memory.sent("a", packet(10), now)
        assertFalse(memory.due("a", packet(10), now + minute))
        assertTrue(memory.due("c", packet(10), now + minute))
    }
}
