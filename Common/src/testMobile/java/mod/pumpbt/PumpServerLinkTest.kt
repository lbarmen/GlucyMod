package mod.pumpbt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.mod.pumpbt.ModBtHelperRules
import tk.glucodata.mod.pumpbt.PumpBtStore
import tk.glucodata.mod.pumpbt.ble.PumpServerLink
import tk.glucodata.mod.pumpbt.ble.PumpServerLinkKeeper
import tk.glucodata.mod.pumpbt.ble.PumpServerLinkRules
import tk.glucodata.mod.pumpbt.ble.PumpServerLinkRules.Kind
import java.io.File
import java.nio.file.Files

/**
 * JugglucoNGmod, pump over Bluetooth (build 46): the paired pump's connection time kept across a restart of the
 * process - what a link found connected when our server opens counts from, and when the record is written, read and
 * dropped. Made-up addresses and clock values only.
 */
class PumpServerLinkTest {

    private val pump = "AA:BB:CC:DD:EE:01"
    private val other = "AA:BB:CC:DD:EE:02"
    private val boot = 7

    /** A made-up elapsedRealtime of the real connection (the case of 17.12: 20:32:47.303). */
    private val realAt = 3_600_000L

    /** "Connected" for the link already there, in the third process (20:32:51.768). */
    private val seenAt = realAt + 4_465L

    @Test
    fun theCaseOf17DecemberCountsFromTheRealConnection() {
        val rec = PumpServerLink(pump, realAt, boot, secured = false)
        val c = PumpServerLinkRules.alreadyConnected(rec, pump, seenAt, boot)
        assertEquals(Kind.KEPT, c.kind)
        assertEquals(realAt, c.fromMs)
        assertEquals(4_465L, c.ageMs)
        // the automatic restart is asked 25.0 s after the real connection, not 29.5 s
        val delay = ModBtHelperRules.autoCheckDelay(seenAt - c.fromMs)!!
        assertEquals(25_000L, seenAt + delay - realAt)
        // as before build 46 (counted from the "connected" of the third process): 29.465 s
        val old = ModBtHelperRules.autoCheckDelay(0L)!!
        assertEquals(29_465L, seenAt + old - realAt)
    }

    @Test
    fun anotherBootDeviceOrAnOldRecordCountsFromNow() {
        val rec = PumpServerLink(pump, realAt, boot, secured = false)
        PumpServerLinkRules.alreadyConnected(rec, pump, seenAt, boot + 1).let {
            assertEquals(Kind.NOW, it.kind)
            assertEquals(seenAt, it.fromMs)
            assertEquals("the record is of another boot", it.why)
        }
        PumpServerLinkRules.alreadyConnected(rec, other, seenAt, boot).let {
            assertEquals(Kind.NOW, it.kind)
            assertEquals(seenAt, it.fromMs)
        }
        // the address as Android may spell it
        assertEquals(Kind.KEPT, PumpServerLinkRules.alreadyConnected(rec, pump.lowercase(), seenAt, boot).kind)
        // Android erases the pairing at 30 s: a record that old is no help
        val edge = realAt + ModBtHelperRules.BOND_ERASE_MS
        assertEquals(Kind.KEPT, PumpServerLinkRules.alreadyConnected(rec, pump, edge - 1, boot).kind)
        PumpServerLinkRules.alreadyConnected(rec, pump, edge, boot).let {
            assertEquals(Kind.NOW, it.kind)
            assertEquals(edge, it.fromMs)
            assertEquals("the record is 30000 ms old", it.why)
        }
        // a time ahead of the clock (another boot without BOOT_COUNT)
        PumpServerLinkRules.alreadyConnected(rec, pump, realAt - 1, boot).let {
            assertEquals(Kind.NOW, it.kind)
            assertEquals(realAt - 1, it.fromMs)
        }
        // no record
        PumpServerLinkRules.alreadyConnected(null, pump, seenAt, boot).let {
            assertEquals(Kind.NOW, it.kind)
            assertEquals(seenAt, it.fromMs)
            assertNull(it.ageMs)
            assertEquals("no record", it.why)
        }
    }

    @Test
    fun aSecuredLinkNeedsNoRestartWhateverItsAge() {
        val rec = PumpServerLink(pump, realAt, boot, secured = true)
        PumpServerLinkRules.alreadyConnected(rec, pump, seenAt, boot).let {
            assertEquals(Kind.SECURED, it.kind)
            assertEquals(realAt, it.fromMs)
        }
        val later = realAt + 3_600_000L
        PumpServerLinkRules.alreadyConnected(rec, pump, later, boot).let {
            assertEquals(Kind.SECURED, it.kind)
            assertEquals(realAt, it.fromMs)
            assertEquals(3_600_000L, it.ageMs)
        }
        // another boot: the mark counts no more
        assertEquals(Kind.NOW, PumpServerLinkRules.alreadyConnected(rec, pump, seenAt, boot + 1).kind)
    }

    @Test
    fun journalLines() {
        val rec = PumpServerLink(pump, realAt, boot, secured = false)
        assertEquals(
            "GATT server: device-ee01 was connected before our server opened - counted from its connection 4465 ms ago (kept across the app restart)",
            PumpServerLinkRules.line("device-ee01", PumpServerLinkRules.alreadyConnected(rec, pump, seenAt, boot)),
        )
        assertEquals(
            "GATT server: device-ee01 was connected before our server opened - secured before the app restart (connected 4465 ms ago): no automatic restart needed",
            PumpServerLinkRules.line("device-ee01", PumpServerLinkRules.alreadyConnected(rec.copy(secured = true), pump, seenAt, boot)),
        )
        assertEquals(
            "GATT server: device-ee01 was connected before our server opened - no usable record (no record), counted from now",
            PumpServerLinkRules.line("device-ee01", PumpServerLinkRules.alreadyConnected(null, pump, seenAt, boot)),
        )
    }

    @Test
    fun theSecuredMarkAndTheDrop() {
        val rec = PumpServerLink(pump, realAt, boot, secured = false)
        assertEquals(rec.copy(secured = true), PumpServerLinkRules.securedRecord(rec, pump, seenAt, boot))
        // already marked: nothing to write
        assertNull(PumpServerLinkRules.securedRecord(rec.copy(secured = true), pump, seenAt, boot))
        // no record of this link (it was found connected without one): a secured record with the time known
        assertEquals(PumpServerLink(pump, seenAt, boot, true), PumpServerLinkRules.securedRecord(null, pump, seenAt, boot))
        assertEquals(PumpServerLink(pump, seenAt, boot, true), PumpServerLinkRules.securedRecord(rec.copy(address = other), pump, seenAt, boot))
        assertTrue(PumpServerLinkRules.dropsRecord(rec, pump))
        assertTrue(PumpServerLinkRules.dropsRecord(rec, pump.lowercase()))
        assertTrue(PumpServerLinkRules.dropsRecord(rec, null))
        assertFalse(PumpServerLinkRules.dropsRecord(rec, other))
        assertFalse(PumpServerLinkRules.dropsRecord(null, null))
    }

    @Test
    fun theKeeperWritesANewLinkReadsAnOldOneAndDropsItOnLeaving() {
        val dir = Files.createTempDirectory("pumplink").toFile()
        try {
            val file = File(dir, PumpBtStore.FILE)
            val store = PumpBtStore(file, null)
            val keeper = PumpServerLinkKeeper({ store.serverLink }, { store.serverLink = it }, { boot })

            // second process: the pump connects anew - the record is on disk before the call returns
            keeper.connected(pump, realAt)
            assertEquals(PumpServerLink(pump, realAt, boot, false), PumpBtStore(file, null).serverLink)

            // third process (a new store on the same file): the link found connected - read, never written
            val store3 = PumpBtStore(file, null)
            val keeper3 = PumpServerLinkKeeper({ store3.serverLink }, { store3.serverLink = it }, { boot })
            assertEquals(Kind.KEPT, keeper3.alreadyConnected(pump, seenAt).kind)
            // a fourth process a little later still counts from the real moment
            val store4 = PumpBtStore(file, null)
            val keeper4 = PumpServerLinkKeeper({ store4.serverLink }, { store4.serverLink = it }, { boot })
            keeper4.alreadyConnected(pump, seenAt + 2_000L).let {
                assertEquals(Kind.KEPT, it.kind)
                assertEquals(realAt, it.fromMs)
            }
            assertEquals(PumpServerLink(pump, realAt, boot, false), PumpBtStore(file, null).serverLink)

            // the link got secured: kept on disk at once
            keeper4.secured(pump, seenAt)
            assertEquals(PumpServerLink(pump, realAt, boot, true), PumpBtStore(file, null).serverLink)

            // another device leaving drops nothing; the pump leaving drops the record
            keeper4.gone(other)
            assertEquals(PumpServerLink(pump, realAt, boot, true), PumpBtStore(file, null).serverLink)
            keeper4.gone(pump)
            assertNull(PumpBtStore(file, null).serverLink)

            // a new link of the pump overwrites; our server closing (Bluetooth off, link stopped) drops it
            keeper4.connected(pump, realAt + 60_000L)
            keeper4.connected(pump, realAt + 90_000L)
            assertEquals(PumpServerLink(pump, realAt + 90_000L, boot, false), PumpBtStore(file, null).serverLink)
            keeper4.gone(null)
            assertNull(PumpBtStore(file, null).serverLink)
            // nothing to drop: no write, no failure
            keeper4.gone(null)
            assertNull(PumpBtStore(file, null).serverLink)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun theRecordLeavesTheRestOfTheLinkStateAlone() {
        val dir = Files.createTempDirectory("pumplink").toFile()
        try {
            val file = File(dir, PumpBtStore.FILE)
            val store = PumpBtStore(file, null)
            store.pumpAddress = pump
            store.paired = true
            store.awaitWrites()
            store.serverLink = PumpServerLink(pump, realAt, -1, false)
            store.serverLink = null
            val again = PumpBtStore(file, null)
            assertEquals(pump, again.pumpAddress)
            assertTrue(again.paired)
            assertNull(again.serverLink)
        } finally {
            dir.deleteRecursively()
        }
    }
}
