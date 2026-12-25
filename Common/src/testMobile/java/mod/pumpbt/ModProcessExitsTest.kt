package mod.pumpbt

import android.app.ActivityManager.RunningAppProcessInfo
import android.app.ApplicationExitInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.mod.pumpbt.ModProcessExits
import tk.glucodata.mod.pumpbt.ProcessExit
import java.io.File
import java.nio.file.Files
import java.time.ZoneOffset

/**
 * JugglucoNGmod, pump over Bluetooth (build 46): the journal's lines at a process start - the version line with the
 * boot and the time up, why the earlier processes ended (which records, in what order, how they read), what a trace
 * tells and the mark. Made-up values only.
 */
class ModProcessExitsTest {

    private val utc = ZoneOffset.UTC

    /** 2026-12-17 20:32:49 UTC. */
    private val t = 1_797_539_569_000L

    private fun exit(at: Long, pid: Int, reason: Int = 1, description: String? = null, importance: Int = 125) =
        ProcessExit(at, reason, 0, importance, "tk.example.app", pid, description)

    @Test
    fun theStartLine() {
        val up = ((2 * 24 + 3) * 60 + 14) * 60_000L + 59_000L
        assertEquals(
            "app process started: version 1.2.3-mod46 (46), pid 4321, boot 57, phone up 2 d 03:14",
            ModProcessExits.startLine("1.2.3-mod46", 46L, 4321, 57, up),
        )
        assertEquals("app process started: version ? (?), pid 4321, boot ?, phone up 00:05", ModProcessExits.startLine(null, null, 4321, -1, 5 * 60_000L))
        assertEquals("1 d 00:00", ModProcessExits.upTime(24 * 3_600_000L))
        assertEquals("23:59", ModProcessExits.upTime(24 * 3_600_000L - 1))
    }

    @Test
    fun anExitLine() {
        assertEquals(
            "previous app process ended 2026-12-17 20:32:49: reason EXIT_SELF (1), status 0, importance FOREGROUND_SERVICE (125), " +
                "process tk.example.app, pid 1234, description -",
            ModProcessExits.line(exit(t, 1234), utc),
        )
        assertEquals(
            "previous app process ended 2026-12-17 20:32:49: reason USER_REQUESTED (10), status 0, importance CACHED (400), " +
                "process tk.example.app, pid 1234, description remove task stop",
            ModProcessExits.line(exit(t, 1234, 10, "remove task\nstop", importance = 400), utc),
        )
        // a reason and an importance our tables do not know: their numbers
        assertEquals(
            "previous app process ended 2026-12-17 20:32:49: reason 99, status 0, importance 170, " +
                "process -, pid 1234, description -, trace: a | b",
            ModProcessExits.line(exit(t, 1234, 99, importance = 170).copy(processName = null, trace = "a | b"), utc),
        )
    }

    @Test
    fun theTablesMatchAndroid() {
        val reasons = mapOf(
            ApplicationExitInfo.REASON_UNKNOWN to "UNKNOWN",
            ApplicationExitInfo.REASON_EXIT_SELF to "EXIT_SELF",
            ApplicationExitInfo.REASON_SIGNALED to "SIGNALED",
            ApplicationExitInfo.REASON_LOW_MEMORY to "LOW_MEMORY",
            ApplicationExitInfo.REASON_CRASH to "CRASH",
            ApplicationExitInfo.REASON_CRASH_NATIVE to "CRASH_NATIVE",
            ApplicationExitInfo.REASON_ANR to "ANR",
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE to "INITIALIZATION_FAILURE",
            ApplicationExitInfo.REASON_PERMISSION_CHANGE to "PERMISSION_CHANGE",
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE to "EXCESSIVE_RESOURCE_USAGE",
            ApplicationExitInfo.REASON_USER_REQUESTED to "USER_REQUESTED",
            ApplicationExitInfo.REASON_USER_STOPPED to "USER_STOPPED",
            ApplicationExitInfo.REASON_DEPENDENCY_DIED to "DEPENDENCY_DIED",
            ApplicationExitInfo.REASON_OTHER to "OTHER",
            ApplicationExitInfo.REASON_FREEZER to "FREEZER",
            ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE to "PACKAGE_STATE_CHANGE",
            ApplicationExitInfo.REASON_PACKAGE_UPDATED to "PACKAGE_UPDATED",
        )
        reasons.forEach { (code, name) -> assertEquals(name, ModProcessExits.reasonName(code)) }
        assertNull(ModProcessExits.reasonName(99))
        @Suppress("DEPRECATION")
        val importances = mapOf(
            RunningAppProcessInfo.IMPORTANCE_FOREGROUND to "FOREGROUND",
            RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE to "FOREGROUND_SERVICE",
            RunningAppProcessInfo.IMPORTANCE_VISIBLE to "VISIBLE",
            RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE to "PERCEPTIBLE",
            RunningAppProcessInfo.IMPORTANCE_SERVICE to "SERVICE",
            RunningAppProcessInfo.IMPORTANCE_TOP_SLEEPING to "TOP_SLEEPING",
            RunningAppProcessInfo.IMPORTANCE_CANT_SAVE_STATE to "CANT_SAVE_STATE",
            RunningAppProcessInfo.IMPORTANCE_CACHED to "CACHED",
            RunningAppProcessInfo.IMPORTANCE_GONE to "GONE",
        )
        importances.forEach { (code, name) -> assertEquals(name, ModProcessExits.importanceName(code)) }
        assertNull(ModProcessExits.importanceName(170))
        assertTrue(ModProcessExits.wantsTrace(ApplicationExitInfo.REASON_ANR))
        assertTrue(ModProcessExits.wantsTrace(ApplicationExitInfo.REASON_CRASH_NATIVE))
        assertFalse(ModProcessExits.wantsTrace(ApplicationExitInfo.REASON_CRASH))
    }

    @Test
    fun whichRecordsAndInWhatOrder() {
        // Android gives the newest first; three processes within 10 s (17.12)
        val all = listOf(exit(t + 10_000, 300), exit(t + 5_000, 200), exit(t, 100), exit(t - 60_000, 50))
        // the first look: all of them, oldest first
        assertEquals(listOf(50, 100, 200, 300), ModProcessExits.pick(all, null, 999).map { it.pid })
        // newer than the mark only; a record at the mark itself was written before
        assertEquals(listOf(200, 300), ModProcessExits.pick(all, t, 999).map { it.pid })
        // the current process never
        assertEquals(listOf(50, 100, 200), ModProcessExits.pick(all, null, 300).map { it.pid })
        assertTrue(ModProcessExits.pick(all, t + 10_000, 999).isEmpty())
        assertTrue(ModProcessExits.pick(emptyList(), null, 999).isEmpty())
        // the mark: the newest time seen, never back
        assertEquals(t + 10_000, ModProcessExits.newMark(all, t))
        assertEquals(t + 20_000, ModProcessExits.newMark(all, t + 20_000))
        assertEquals(0L, ModProcessExits.newMark(emptyList(), null))
        // the second look a minute later: the record Android made late, once
        val late = all + exit(t + 11_000, 400)
        assertEquals(listOf(400), ModProcessExits.pick(late, ModProcessExits.newMark(all, null), 999).map { it.pid })
    }

    @Test
    fun whatATraceTells() {
        val native = ApplicationExitInfo.REASON_CRASH_NATIVE
        val anr = ApplicationExitInfo.REASON_ANR
        // Android 12+: a protobuf tombstone - only its ASCII runs of 8 or more
        val proto = byteArrayOf(0x0a, 0x05) + "arm64".toByteArray() + byteArrayOf(0x12, 0x20) +
            "build/fingerprint:14".toByteArray() + byteArrayOf(0x00, 0x1a, 0x0a) + "short".toByteArray() +
            byteArrayOf(0x22, 0x10) + "SIGSEGV in libx.so".toByteArray()
        assertEquals("build/fingerprint:14 | SIGSEGV in libx.so", ModProcessExits.traceSummary(native, 34, proto, capped = false))
        // nothing readable: the size
        assertEquals("4 bytes", ModProcessExits.traceSummary(native, 34, byteArrayOf(1, 2, 3, 4), capped = false))
        assertEquals("more than 16384 bytes", ModProcessExits.traceSummary(native, 34, ByteArray(16384), capped = true))
        // Android 11: a text tombstone - its first lines
        assertEquals("*** *** *** | Build fingerprint: x", ModProcessExits.traceSummary(native, 30, "*** *** ***\nBuild fingerprint: x\n".toByteArray(), false))
        // an ANR: its Subject line
        val text = "\n----- pid 1234 at 2026-12-17 -----\nCmd line: tk.example.app\nSubject: Input dispatching timed out\nmore\n"
        assertEquals("Subject: Input dispatching timed out", ModProcessExits.traceSummary(anr, 34, text.toByteArray(), false))
        assertEquals("12 bytes", ModProcessExits.traceSummary(anr, 34, "no subject\n\n".toByteArray(), false))
        // long runs are cut
        assertEquals(ModProcessExits.TRACE_CHARS, ModProcessExits.asciiRuns(ByteArray(500) { 'x'.code.toByte() })!!.length)
        assertEquals("one | two | three", ModProcessExits.traceHead("\n  one \n\n two\nthree\nfour\n"))
        assertNull(ModProcessExits.traceHead("\n \n"))
        assertEquals("ab | cd", ModProcessExits.traceHead("a\u0001b\u0000\ncd�"))
    }

    @Test
    fun theMarkFile() {
        val dir = Files.createTempDirectory("exits").toFile()
        try {
            val f = File(File(dir, "mod-pumpbt"), ModProcessExits.MARK_FILE)
            assertNull(ModProcessExits.readMark(f))
            ModProcessExits.writeMark(f, t)
            assertEquals(t, ModProcessExits.readMark(f))
            ModProcessExits.writeMark(f, t + 1)
            assertEquals(t + 1, ModProcessExits.readMark(f))
            assertFalse(File(f.parentFile, f.name + ".tmp").exists())
            f.writeText("not a number")
            assertNull(ModProcessExits.readMark(f))
        } finally {
            dir.deleteRecursively()
        }
    }
}
