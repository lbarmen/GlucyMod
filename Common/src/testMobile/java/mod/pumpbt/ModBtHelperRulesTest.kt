package mod.pumpbt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.mod.pumpbt.ModBtHelperRules
import tk.glucodata.mod.pumpbt.ModBtHelperRules.Button
import tk.glucodata.mod.pumpbt.ModBtHelperRules.Kind
import tk.glucodata.mod.pumpbt.ModBtHelperRules.Parsed
import tk.glucodata.mod.pumpbt.ModBtHelperRules.Restart
import tk.glucodata.mod.pumpbt.ModBtHelperRules.Verdict
import java.io.File

/** Pairing insurance (Bluetooth helper, step 1): the pure decisions and the STATUS format, without Android. */
class ModBtHelperRulesTest {

    // MARK: - item state and button

    @Test
    fun noHelperInsideMeansNoItem() {
        assertEquals(Kind.NONE, ModBtHelperRules.kind(bundled = null, installed = null, ours = false))
        assertEquals(Kind.NONE, ModBtHelperRules.kind(bundled = null, installed = 3, ours = true))
        assertEquals(Button.NONE, ModBtHelperRules.button(Kind.NONE))
    }

    @Test
    fun stateAndButtonFollowInstalledSignatureAndVersions() {
        assertEquals(Kind.NOT_INSTALLED, ModBtHelperRules.kind(1, null, ours = false))
        assertEquals(Button.INSTALL, ModBtHelperRules.button(Kind.NOT_INSTALLED))
        assertEquals(Kind.WORKS, ModBtHelperRules.kind(1, 1, ours = true))
        // a helper newer than the one inside (an older JugglucoNGmod put back) still works
        assertEquals(Kind.WORKS, ModBtHelperRules.kind(1, 2, ours = true))
        assertEquals(Button.NONE, ModBtHelperRules.button(Kind.WORKS))
        assertEquals(Kind.UPDATE, ModBtHelperRules.kind(2, 1, ours = true))
        // the same versionCode with other bytes: a changed helper still has to be offered
        assertEquals(Kind.UPDATE, ModBtHelperRules.kind(1, 1, ours = true, sameContent = false))
        assertEquals(Kind.WORKS, ModBtHelperRules.kind(1, 2, ours = true, sameContent = false))
        assertEquals(Button.UPDATE, ModBtHelperRules.button(Kind.UPDATE))
        // another signature wins over the versions: never used, only removed
        assertEquals(Kind.FOREIGN, ModBtHelperRules.kind(2, 1, ours = false))
        assertEquals(Kind.FOREIGN, ModBtHelperRules.kind(1, 1, ours = false))
        assertEquals(Button.DELETE, ModBtHelperRules.button(Kind.FOREIGN))
    }

    @Test
    fun checkOnlyWithOurInstalledHelperAndBluetoothOn() {
        assertTrue(ModBtHelperRules.canCheck(Kind.WORKS, bluetoothOn = true))
        assertTrue(ModBtHelperRules.canCheck(Kind.UPDATE, bluetoothOn = true))
        assertFalse(ModBtHelperRules.canCheck(Kind.WORKS, bluetoothOn = false))
        for (k in listOf(Kind.NONE, Kind.NOT_INSTALLED, Kind.FOREIGN)) {
            assertFalse(k.name, ModBtHelperRules.canCheck(k, bluetoothOn = true))
        }
    }

    @Test
    fun signersMustBeKnownAndEqual() {
        assertTrue(ModBtHelperRules.sameSigners(setOf("ab"), setOf("ab")))
        assertFalse(ModBtHelperRules.sameSigners(setOf("ab"), setOf("cd")))
        assertFalse(ModBtHelperRules.sameSigners(emptySet(), emptySet()))
        assertFalse(ModBtHelperRules.sameSigners(setOf("ab", "cd"), setOf("ab")))
    }

    // MARK: - update notice once per version

    @Test
    fun updateNoticeOncePerNewVersion() {
        assertTrue(ModBtHelperRules.shouldNotify(Kind.UPDATE, bundled = 2, lastNotified = 0))
        // told about 2 - not again
        assertFalse(ModBtHelperRules.shouldNotify(Kind.UPDATE, bundled = 2, lastNotified = 2))
        // the next version inside is told again
        assertTrue(ModBtHelperRules.shouldNotify(Kind.UPDATE, bundled = 3, lastNotified = 2))
        // nothing to update, not installed, another signature, no helper inside: no notice
        assertFalse(ModBtHelperRules.shouldNotify(Kind.WORKS, bundled = 3, lastNotified = 0))
        assertFalse(ModBtHelperRules.shouldNotify(Kind.NOT_INSTALLED, bundled = 3, lastNotified = 0))
        assertFalse(ModBtHelperRules.shouldNotify(Kind.FOREIGN, bundled = 3, lastNotified = 0))
        assertFalse(ModBtHelperRules.shouldNotify(Kind.NONE, bundled = null, lastNotified = 0))
    }

    // MARK: - STATUS

    private val ok = Restart(1_700_000_000_000L, 1, 812, 1, 3_120, ModBtHelperRules.DONE_OK)
    private val refused = Restart(1_700_000_100_000L, 0, -1, -1, -1, ModBtHelperRules.REFUSED)

    @Test
    fun statusRoundTrip() {
        val parsed = ModBtHelperRules.parseStatus(ModBtHelperRules.encodeStatus(7, running = true, listOf(refused, ok)))
        assertTrue(parsed is Parsed.Ok)
        val s = (parsed as Parsed.Ok).status
        assertEquals(1, s.format)
        assertEquals(7L, s.version)
        assertTrue(s.running)
        assertEquals(listOf(refused, ok), s.restarts)
        val empty = ModBtHelperRules.parseStatus(ModBtHelperRules.encodeStatus(1, running = false, emptyList()))
        assertEquals(Parsed.Ok(ModBtHelperRules.Status(1, 1, false, emptyList())), empty)
    }

    @Test
    fun statusOfANewerHelperIsToldAsNewer() {
        assertEquals(Parsed.Newer(2), ModBtHelperRules.parseStatus(longArrayOf(2, 5, 0, 0)))
        // whatever a newer layout puts after the format number
        assertEquals(Parsed.Newer(9), ModBtHelperRules.parseStatus(longArrayOf(9)))
        assertTrue(ModBtHelperRules.statusLine(Parsed.Newer(2)) { "t" }.contains("update JugglucoNGmod"))
    }

    @Test
    fun brokenStatusIsNotRead() {
        assertEquals(Parsed.Broken, ModBtHelperRules.parseStatus(null))
        assertEquals(Parsed.Broken, ModBtHelperRules.parseStatus(longArrayOf()))
        assertEquals(Parsed.Broken, ModBtHelperRules.parseStatus(longArrayOf(1, 1, 0)))
        // two records announced, one there
        assertEquals(Parsed.Broken, ModBtHelperRules.parseStatus(longArrayOf(1, 1, 0, 2, 1, 1, 1, 1, 1, 1)))
        assertEquals(Parsed.Broken, ModBtHelperRules.parseStatus(longArrayOf(1, 1, 0, -1)))
        assertEquals(Parsed.Broken, ModBtHelperRules.parseStatus(longArrayOf(1, 1, 0, 11) + LongArray(66)))
        assertEquals(Parsed.Broken, ModBtHelperRules.parseStatus(longArrayOf(0, 1, 0, 0)))
    }

    @Test
    fun statusLineNamesVersionAndLastCycle() {
        val line = ModBtHelperRules.statusLine(Parsed.Ok(ModBtHelperRules.Status(1, 3, false, listOf(ok)))) { "12:00:00" }
        assertEquals("helper: version 3, its last cycle 12:00:00: ok, off after 812 ms, on after 3120 ms (1 recorded)", line)
        assertEquals(
            "helper: version 3, no cycle recorded",
            ModBtHelperRules.statusLine(Parsed.Ok(ModBtHelperRules.Status(1, 3, false, emptyList()))) { "x" },
        )
        assertEquals("helper: status not readable", ModBtHelperRules.statusLine(Parsed.Broken) { "x" })
    }

    // MARK: - check verdict and journal line

    @Test
    fun verdictOfACheck() {
        assertEquals(Verdict.OK, ModBtHelperRules.verdict(ModBtHelperRules.OK, 800, 3000, bonded = true))
        // no pump to look for: Bluetooth went off and on, the pairing is not claimed (emulator run 05.12)
        assertEquals(Verdict.OK_NO_PUMP, ModBtHelperRules.verdict(ModBtHelperRules.OK, 800, 3000, bonded = null))
        assertEquals(Verdict.OK_BOND_LOST, ModBtHelperRules.verdict(ModBtHelperRules.OK, 800, 3000, bonded = false))
        assertEquals(Verdict.NOT_OFF, ModBtHelperRules.verdict(ModBtHelperRules.OK, null, null, null))
        assertEquals(Verdict.NOT_ON, ModBtHelperRules.verdict(ModBtHelperRules.OK, 800, null, null))
        assertEquals(Verdict.REFUSED, ModBtHelperRules.verdict(ModBtHelperRules.DISABLE_REFUSED, null, null, null))
        assertEquals(Verdict.BUSY, ModBtHelperRules.verdict(ModBtHelperRules.BUSY, null, null, null))
        assertEquals(Verdict.WAS_OFF, ModBtHelperRules.verdict(ModBtHelperRules.WAS_OFF, null, null, null))
        assertEquals(Verdict.NO_BLUETOOTH, ModBtHelperRules.verdict(ModBtHelperRules.NO_BLUETOOTH, null, null, null))
        assertEquals(Verdict.NOT_OURS, ModBtHelperRules.verdict(ModBtHelperRules.NOT_OURS, null, null, null))
        assertEquals(Verdict.NO_ANSWER, ModBtHelperRules.verdict(null, null, null, null))
        assertEquals(Verdict.NO_ANSWER, ModBtHelperRules.verdict(42, null, null, null))
    }

    @Test
    fun checkLineSaysWhatHappened() {
        assertEquals(
            "helper: check - off after 812 ms, on after 3120 ms, the pump is still bonded",
            ModBtHelperRules.checkLine(ModBtHelperRules.OK, 812, 3120, true, delayed = false),
        )
        assertEquals(
            "helper: check after 60 s - off after 812 ms, not on again within 40 s, pump bond not known",
            ModBtHelperRules.checkLine(ModBtHelperRules.OK, 812, null, null, delayed = true),
        )
        assertEquals(
            "helper: check - disable() refused",
            ModBtHelperRules.checkLine(ModBtHelperRules.DISABLE_REFUSED, null, null, null, delayed = false),
        )
        assertTrue(ModBtHelperRules.checkLine(ModBtHelperRules.OK, 1, 2, false, false).contains("NOT among the bonded"))
        assertTrue(ModBtHelperRules.checkLine(null, null, null, null, false).startsWith("helper: "))
    }

    // MARK: - the helper keeps the same numbers

    /** Protocol.java of mod/bthelper holds the same constants (the helper is Java, built apart: compared as text). */
    @Test
    fun helperProtocolHasTheSameNumbers() {
        var dir: File? = File("").absoluteFile
        var java: File? = null
        while (dir != null && java == null) {
            val f = File(dir, "mod/bthelper/src/main/java/tk/glucodata/ng/mod/bthelper/Protocol.java")
            if (f.isFile) java = f
            dir = dir.parentFile
        }
        val text = java?.readText() ?: error("mod/bthelper Protocol.java not found from ${File("").absolutePath}")
        fun int(name: String): Long = Regex("""\b$name\s*=\s*(?:IBinder\.FIRST_CALL_TRANSACTION(?:\s*\+\s*(\d+))?|(\d+))""")
            .find(text)?.let { m -> if (m.groupValues[2].isNotEmpty()) m.groupValues[2].toLong() else 1 + (m.groupValues[1].toLongOrNull() ?: 0) }
            ?: error("$name not in Protocol.java")
        assertTrue(text.contains("\"${ModBtHelperRules.DESCRIPTOR}\""))
        val ours = mapOf(
            "CODE_RESTART" to ModBtHelperRules.CODE_RESTART, "CODE_STATUS" to ModBtHelperRules.CODE_STATUS,
            "OK" to ModBtHelperRules.OK, "BUSY" to ModBtHelperRules.BUSY, "DISABLE_REFUSED" to ModBtHelperRules.DISABLE_REFUSED,
            "NO_BLUETOOTH" to ModBtHelperRules.NO_BLUETOOTH, "WAS_OFF" to ModBtHelperRules.WAS_OFF, "NOT_OURS" to ModBtHelperRules.NOT_OURS,
            "RUNNING" to ModBtHelperRules.RUNNING, "DONE_OK" to ModBtHelperRules.DONE_OK, "NOT_OFF" to ModBtHelperRules.NOT_OFF,
            "NOT_ON" to ModBtHelperRules.NOT_ON, "REFUSED" to ModBtHelperRules.REFUSED, "ENABLE_REFUSED" to ModBtHelperRules.ENABLE_REFUSED,
            "STATUS_FORMAT" to ModBtHelperRules.STATUS_FORMAT, "RECORD_LONGS" to ModBtHelperRules.RECORD_LONGS,
            "MAX_RECORDS" to ModBtHelperRules.MAX_RECORDS,
        )
        for ((name, value) in ours) assertEquals(name, value.toLong(), int(name))
    }
}
