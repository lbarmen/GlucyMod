package mod.pumpbt

import org.junit.After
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
 * process - whether a "connected" reports an earlier link, what it counts from, when the record is written, read and
 * dropped - as chains of processes on one link state file. Made-up addresses and clock values only.
 */
class PumpServerLinkTest {

    private val pump = "AA:BB:CC:DD:EE:01"
    private val other = "AA:BB:CC:DD:EE:02"
    private val boot = 7

    /** A made-up elapsedRealtime of the real connection (17.12: 20:32:47.303). */
    private val realAt = 3_600_000L

    /** The second process opened its server (20:32:41.954). */
    private val open2 = realAt - 5_349L

    /** "Connected" for the link already there, in the third process (20:32:51.768; its server opened 10 ms before). */
    private val seenAt = realAt + 4_465L

    private val dir: File = Files.createTempDirectory("pumplink").toFile()
    private val file = File(dir, PumpBtStore.FILE)

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    /** One process of the app on the link state file: its server's open, its first service, the "connected" reports. */
    private inner class Proc(val bootNow: Int = boot) {
        val store = PumpBtStore(file, null)
        val keeper = PumpServerLinkKeeper({ store.serverLink }, { store.serverLink = it }, { bootNow })
        private var openedAt: Long? = null
        private var opening = false
        private val preListed = mutableSetOf<String>()

        fun open(at: Long, listed: Set<String> = emptySet()) {
            openedAt = at
            opening = true
            preListed.clear()
            preListed += listed
        }

        fun serviceAdded() {
            opening = false
        }

        /** A first "connected" at [at], as PumpLink does it: when the automatic restart is asked, null - not armed. */
        fun connected(address: String, at: Long, bonded: Boolean = true): Long? {
            val earlier = PumpServerLinkRules.earlierLink(preListed.remove(address), opening, openedAt?.let { at - it })
            val c = keeper.connected(earlier, bonded && address == pump, address, at)
            lastLine = c.count?.let { PumpServerLinkRules.line("device-ee01", it) }
            return ModBtHelperRules.autoCheckDelay(at - c.fromMs)?.let { at + it }
        }

        var lastLine: String? = null
    }

    private fun record(): PumpServerLink? = PumpBtStore(file, null).serverLink

    /** Process 2 of 17.12: the pump connects anew - the record is on disk before the call returns. */
    private fun process2(): Proc = Proc().apply {
        open(open2)
        serviceAdded()
        assertEquals(realAt + 25_000L, connected(pump, realAt))
        assertEquals(PumpServerLink(pump, realAt, boot, false), record())
    }

    @Test
    fun the17DecemberChainAsksTheRestartAt25SecondsOfTheRealConnection() {
        process2()
        // process 3: "connected" 10 ms after its server opened, before its first service
        Proc().apply {
            open(seenAt - 10)
            assertEquals(realAt + 25_000L, connected(pump, seenAt))
            assertEquals(
                "GATT server: device-ee01 was connected before our server opened - counted from its connection 4465 ms ago (record)",
                lastLine,
            )
            serviceAdded()
        }
        // read only: the record still holds the real moment
        assertEquals(PumpServerLink(pump, realAt, boot, false), record())
        // process 4, 3 s later: the same moment (as before build 46 it would be its own "connected" + 25 s)
        Proc().apply {
            open(seenAt + 3_000)
            assertEquals(realAt + 25_000L, connected(pump, seenAt + 3_005))
        }
        assertEquals(PumpServerLink(pump, realAt, boot, false), record())
    }

    @Test
    fun theEarlierLinkSign() {
        process2()
        // listed connected just before the open: earlier even after the first service
        Proc().apply {
            open(seenAt - 500, listed = setOf(pump))
            serviceAdded()
            assertEquals(realAt + 25_000L, connected(pump, seenAt))
        }
        // neither listed nor before the first service: a new connection, written anew
        Proc().apply {
            open(seenAt - 500)
            serviceAdded()
            assertEquals(seenAt + 25_000L, connected(pump, seenAt))
        }
        assertEquals(PumpServerLink(pump, seenAt, boot, false), record())
        // the sign holds 2 s after the open at most (services that never got added)
        assertTrue(PumpServerLinkRules.earlierLink(preListed = false, opening = true, sinceOpenMs = 2_000L))
        assertFalse(PumpServerLinkRules.earlierLink(preListed = false, opening = true, sinceOpenMs = 2_001L))
        assertFalse(PumpServerLinkRules.earlierLink(preListed = true, opening = false, sinceOpenMs = 2_001L))
        assertFalse(PumpServerLinkRules.earlierLink(preListed = true, opening = true, sinceOpenMs = null))
        assertFalse(PumpServerLinkRules.earlierLink(preListed = false, opening = false, sinceOpenMs = 10L))
        assertTrue(PumpServerLinkRules.earlierLink(preListed = true, opening = false, sinceOpenMs = 10L))
    }

    @Test
    fun aGhostThatLeavesThenANewLinkWritesAnew() {
        process2()
        Proc().apply {
            open(seenAt - 10)
            assertEquals(realAt + 25_000L, connected(pump, seenAt))
            serviceAdded()
            // the earlier link left
            keeper.gone(pump)
            assertNull(record())
            // the pump comes back on our advertisement: a new link, its own moment
            assertEquals(seenAt + 10_000L + 25_000L, connected(pump, seenAt + 10_000L))
        }
        assertEquals(PumpServerLink(pump, seenAt + 10_000L, boot, false), record())
    }

    @Test
    fun aLinkSecuredEarlierCountsFromNowAsBefore() {
        process2().apply { keeper.secured(pump, realAt) }
        assertEquals(PumpServerLink(pump, realAt, boot, true), record())
        Proc().apply {
            open(seenAt - 10)
            // its SAKE session lived in the dead process: the restart at 25 s may be what helps
            assertEquals(seenAt + 25_000L, connected(pump, seenAt))
            assertEquals(
                "GATT server: device-ee01 was connected before our server opened - secured earlier (connected 4465 ms ago) - counted from now, as before",
                lastLine,
            )
        }
        // read only
        assertEquals(PumpServerLink(pump, realAt, boot, true), record())
    }

    @Test
    fun anotherBootAnOldRecordOrAnotherDeviceCountsFromNow() {
        process2()
        Proc(bootNow = boot + 1).apply {
            open(seenAt - 10)
            assertEquals(seenAt + 25_000L, connected(pump, seenAt))
            assertEquals("GATT server: device-ee01 was connected before our server opened - a record of another boot, counted from now", lastLine)
        }
        // Android erases the pairing at 30 s: a record that old is no help
        val edge = realAt + ModBtHelperRules.BOND_ERASE_MS
        Proc().apply {
            open(edge - 11)
            // 29.999 s: kept - the check goes at once
            assertEquals(edge - 1, connected(pump, edge - 1))
        }
        Proc().apply {
            open(edge - 10)
            assertEquals(edge + 25_000L, connected(pump, edge))
            assertEquals("GATT server: device-ee01 was connected before our server opened - a record 30000 ms old, counted from now", lastLine)
        }
        // another device: nothing read or written, counted from now
        Proc().apply {
            open(seenAt - 10)
            assertEquals(seenAt + 25_000L, connected(other, seenAt))
            assertNull(lastLine)
        }
        assertEquals(PumpServerLink(pump, realAt, boot, false), record())
        // no record at all
        keeperOf().gone(null)
        Proc().apply {
            open(seenAt - 10)
            assertEquals(seenAt + 25_000L, connected(pump, seenAt))
            assertEquals("GATT server: device-ee01 was connected before our server opened - no record, counted from now", lastLine)
        }
        // a record ahead of the phone's clock (another boot without BOOT_COUNT)
        val ahead = PumpServerLinkRules.earlierConnection(PumpServerLink(pump, realAt, -1, false), pump, realAt - 1, -1)
        assertEquals(Kind.NOW, ahead.kind)
        assertEquals(realAt - 1, ahead.fromMs)
        // the address as Android may spell it
        assertEquals(Kind.KEPT, PumpServerLinkRules.earlierConnection(PumpServerLink(pump, realAt, boot, false), pump.lowercase(), seenAt, boot).kind)
    }

    @Test
    fun aDeviceThatIsNotTheBondedPumpWritesNothing() {
        Proc().apply {
            open(open2)
            serviceAdded()
            assertEquals(realAt + 25_000L, connected(pump, realAt, bonded = false))
        }
        assertNull(record())
    }

    private fun keeperOf(): PumpServerLinkKeeper {
        val s = PumpBtStore(file, null)
        return PumpServerLinkKeeper({ s.serverLink }, { s.serverLink = it }, { boot })
    }

    @Test
    fun theSecuredMarkIsWrittenForTheCurrentLink() {
        val old = PumpServerLink(pump, realAt - 600_000L, boot, false)
        // an older record of the same address: replaced by this link's own record
        assertEquals(PumpServerLink(pump, seenAt, boot, true), PumpServerLinkRules.securedRecord(old, pump, seenAt, boot))
        assertEquals(PumpServerLink(pump, seenAt, boot, true), PumpServerLinkRules.securedRecord(old.copy(secured = true), pump, seenAt, boot))
        assertEquals(PumpServerLink(pump, seenAt, boot, true), PumpServerLinkRules.securedRecord(null, pump, seenAt, boot))
        // the same record already: nothing to write
        assertNull(PumpServerLinkRules.securedRecord(PumpServerLink(pump, seenAt, boot, true), pump, seenAt, boot))
        val k = keeperOf()
        k.secured(pump, seenAt)
        assertEquals(PumpServerLink(pump, seenAt, boot, true), record())
    }

    @Test
    fun theRecordGoesWhenThePumpLeavesOrEverythingStops() {
        process2()
        val k = keeperOf()
        k.gone(other)
        assertEquals(PumpServerLink(pump, realAt, boot, false), record())
        k.gone(pump.lowercase())
        assertNull(record())
        process2()
        keeperOf().gone(null)
        assertNull(record())
        // nothing to drop: no write, no failure
        keeperOf().gone(null)
        assertNull(record())
        assertFalse(PumpServerLinkRules.dropsRecord(null, null))
    }

    @Test
    fun theRecordLeavesTheRestOfTheLinkStateAlone() {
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
    }
}
