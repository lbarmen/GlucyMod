package mod.watch

import org.junit.Assert.assertEquals
import org.junit.Test
import tk.glucodata.mod.watch.SendStamps

/** JugglucoNGmod, watch block: the send times of the phone's alarm messages never go back. */
class SendStampsTest {

    private val now = 1_800_000_000_000L
    private val minute = 60_000L

    @Test
    fun theSendStampNeverGoesBack() {
        val stamps = SendStamps()
        assertEquals(now, stamps.next(now))
        assertEquals(now + minute, stamps.next(now + minute))
        // the phone clock set back 3 minutes (critic M1 of part 7d): still after the last one, so the watch accepts it
        assertEquals(now + minute + 1, stamps.next(now - 2 * minute))
        assertEquals(now + minute + 2, stamps.next(now + minute))
        // the clock caught up: its own time again
        assertEquals(now + 2 * minute, stamps.next(now + 2 * minute))
    }
}
