package tk.glucodata.mod.pumpbt

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The fields of one ApplicationExitInfo the pump journal writes ([trace] - what its trace tells, or null). */
internal data class ProcessExit(
    val timestampMs: Long,
    val reason: Int,
    val status: Int,
    val importance: Int,
    val processName: String?,
    val pid: Int,
    val description: String?,
    val trace: String? = null,
)

/**
 * JugglucoNGmod, pump over Bluetooth (build 46): at every process start the pump journal says which version runs, the
 * phone's boot number and time up (a reboot tells itself) and, on Android 11+, why the earlier processes of the app
 * ended (ActivityManager.getHistoricalProcessExitReasons). 17.12 the process ended twice within 10 s while the pump was
 * connecting, and the journal could not tell why; the version had to be guessed from the lines the code writes.
 *
 * Every record newer than the mark (`noBackupFilesDir/mod-pumpbt/process-exits.mark`, the newest time written),
 * oldest first, without the current process; the first look (no mark) writes all records Android keeps. Read at the
 * start and once more [SECOND_LOOK_MS] later (Android may record the end of the last process after the new one
 * started: a restart from the settings starts the new process before the old one exits). Reasons and importance by our
 * own tables of numbers (a newer value is written as its number). A native crash and an ANR add what their trace
 * tells. Read on a thread of its own; nothing here throws.
 */
internal object ModProcessExits {

    const val MARK_FILE = "process-exits.mark"
    const val TRACE_LINES = 3
    const val TRACE_CHARS = 300
    const val TRACE_READ_BYTES = 16 * 1024
    const val SECOND_LOOK_MS = 60_000L

    /** Printable ASCII runs this long or longer are what a binary (protobuf) tombstone shows. */
    const val ASCII_RUN = 8

    /** ApplicationExitInfo.REASON_* by number (as of Android 14). */
    private val reasons = mapOf(
        0 to "UNKNOWN",
        1 to "EXIT_SELF",
        2 to "SIGNALED",
        3 to "LOW_MEMORY",
        4 to "CRASH",
        5 to "CRASH_NATIVE",
        6 to "ANR",
        7 to "INITIALIZATION_FAILURE",
        8 to "PERMISSION_CHANGE",
        9 to "EXCESSIVE_RESOURCE_USAGE",
        10 to "USER_REQUESTED",
        11 to "USER_STOPPED",
        12 to "DEPENDENCY_DIED",
        13 to "OTHER",
        14 to "FREEZER",
        15 to "PACKAGE_STATE_CHANGE",
        16 to "PACKAGE_UPDATED",
    )
    private const val REASON_CRASH_NATIVE = 5
    private const val REASON_ANR = 6

    /** ActivityManager.RunningAppProcessInfo.IMPORTANCE_* by number. */
    private val importances = mapOf(
        100 to "FOREGROUND",
        125 to "FOREGROUND_SERVICE",
        200 to "VISIBLE",
        230 to "PERCEPTIBLE",
        300 to "SERVICE",
        325 to "TOP_SLEEPING",
        350 to "CANT_SAVE_STATE",
        400 to "CACHED",
        1000 to "GONE",
    )

    /** Android 12 (API 31): the trace of a native crash is a tombstone in protobuf. */
    private const val PROTO_TOMBSTONE_SDK = 31

    private val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /** The reason's name; null - a number our table does not know. */
    fun reasonName(code: Int): String? = reasons[code]

    /** The importance's name; null - a number our table does not know. */
    fun importanceName(code: Int): String? = importances[code]

    /** The phone's time up: "2 d 03:14", under a day "03:14" (hours:minutes). */
    fun upTime(ms: Long): String {
        val min = (ms.coerceAtLeast(0L) / 60_000L)
        val days = min / (24 * 60)
        val hm = String.format(java.util.Locale.ROOT, "%02d:%02d", min / 60 % 24, min % 60)
        return if (days > 0) "$days d $hm" else hm
    }

    fun startLine(versionName: String?, versionCode: Long?, pid: Int, boot: Int, upMs: Long): String =
        "app process started: version ${versionName ?: "?"} (${versionCode ?: "?"}), pid $pid, " +
            "boot ${if (boot >= 0) boot.toString() else "?"}, phone up ${upTime(upMs)}"

    private fun named(name: String?, code: Int): String = name?.let { "$it ($code)" } ?: "$code"

    fun line(e: ProcessExit, zone: ZoneId = ZoneId.systemDefault()): String {
        val description = e.description?.replace('\n', ' ')?.trim()?.takeIf { it.isNotEmpty() } ?: "-"
        return "previous app process ended ${dateFormat.format(Instant.ofEpochMilli(e.timestampMs).atZone(zone))}: " +
            "reason ${named(reasonName(e.reason), e.reason)}, status ${e.status}, " +
            "importance ${named(importanceName(e.importance), e.importance)}, process ${e.processName ?: "-"}, pid ${e.pid}, " +
            "description $description" + (e.trace?.let { ", trace: $it" } ?: "")
    }

    /** The records to write: newer than [mark] (null - all), not of [currentPid], oldest first. */
    fun pick(exits: List<ProcessExit>, mark: Long?, currentPid: Int): List<ProcessExit> =
        exits.filter { it.pid != currentPid && (mark == null || it.timestampMs > mark) }.sortedBy { it.timestampMs }

    /** The mark after this look: the newest time seen, never older than [mark]. */
    fun newMark(exits: List<ProcessExit>, mark: Long?): Long = maxOf(exits.maxOfOrNull { it.timestampMs } ?: 0L, mark ?: 0L)

    fun wantsTrace(reason: Int): Boolean = reason == REASON_CRASH_NATIVE || reason == REASON_ANR

    /**
     * What the trace of [reason] tells from its first [bytes] ([capped] - the trace was longer): a native crash on
     * Android 12+ ([sdk]) - its printable ASCII runs of [ASCII_RUN] or more (a protobuf tombstone); earlier - its first
     * lines; an ANR - its "Subject:" line; nothing readable - the size. At most [TRACE_CHARS].
     */
    fun traceSummary(reason: Int, sdk: Int, bytes: ByteArray, capped: Boolean): String {
        val told = when (reason) {
            REASON_CRASH_NATIVE ->
                if (sdk >= PROTO_TOMBSTONE_SDK) asciiRuns(bytes) else traceHead(String(bytes, Charsets.UTF_8))
            REASON_ANR -> anrSubject(String(bytes, Charsets.UTF_8))
            else -> traceHead(String(bytes, Charsets.UTF_8))
        }
        return told ?: ((if (capped) "more than " else "") + "${bytes.size} bytes")
    }

    /** Printable ASCII runs of [ASCII_RUN] characters or more, joined by " | "; null - none. */
    fun asciiRuns(bytes: ByteArray): String? {
        val runs = ArrayList<String>()
        val run = StringBuilder()
        fun close() {
            if (run.length >= ASCII_RUN) runs += run.toString().trim()
            run.setLength(0)
        }
        for (b in bytes) {
            val c = b.toInt() and 0xff
            if (c in 0x20..0x7e) run.append(c.toChar()) else close()
        }
        close()
        val kept = runs.filter { it.isNotEmpty() }
        if (kept.isEmpty()) return null
        return kept.joinToString(" | ").take(TRACE_CHARS)
    }

    /** The "Subject:" line of an ANR trace; null - none. */
    fun anrSubject(text: String): String? =
        text.lineSequence().map { printable(it).trim() }.firstOrNull { it.startsWith("Subject:") }?.take(TRACE_CHARS)

    /** Up to [TRACE_LINES] first non-empty lines, printable characters only, at most [TRACE_CHARS]; null - nothing. */
    fun traceHead(text: String): String? {
        val lines = text.lineSequence().map { printable(it).trim() }.filter { it.isNotEmpty() }.take(TRACE_LINES).toList()
        if (lines.isEmpty()) return null
        return lines.joinToString(" | ").take(TRACE_CHARS)
    }

    private fun printable(s: String): String = buildString {
        for (c in s) if (c >= ' ' && c != '\u007f' && c != '�') append(c)
    }

    fun readMark(file: File): Long? = try {
        if (file.isFile) file.readText(Charsets.UTF_8).trim().toLongOrNull() else null
    } catch (_: Throwable) {
        null
    }

    /** The mark through a temporary file and a rename: a cut write leaves the old mark, not a broken one. */
    fun writeMark(file: File, mark: Long) {
        val dir = file.parentFile ?: return
        dir.mkdirs()
        val tmp = File(dir, file.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(mark.toString().toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    /** Process start (main thread): the start line now, the earlier exits on a thread of their own. Never throws. */
    fun report(app: Context) {
        try {
            val pid = Process.myPid()
            var name: String? = null
            var code: Long? = null
            try {
                val info = app.packageManager.getPackageInfo(app.packageName, 0)
                name = info.versionName
                code = PackageInfoCompat.getLongVersionCode(info)
            } catch (_: Throwable) {
            }
            val boot = try {
                Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)
            } catch (_: Throwable) {
                -1
            }
            PumpBtJournal.add(startLine(name, code, pid, boot, SystemClock.elapsedRealtime()))
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
            Thread({
                readExits(app, pid, quietIfNone = false)
                try {
                    Thread.sleep(SECOND_LOOK_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                readExits(app, pid, quietIfNone = true)
            }, "ModProcessExits").apply { isDaemon = true }.start()
        } catch (t: Throwable) {
            PumpBtLog.w("process start not reported (${t.javaClass.simpleName})")
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun readExits(app: Context, pid: Int, quietIfNone: Boolean) {
        try {
            val am = app.getSystemService(ActivityManager::class.java)
            if (am == null) {
                if (!quietIfNone) PumpBtJournal.add("previous app process exits not read (no activity manager)")
                return
            }
            val file = File(File(app.noBackupFilesDir, PumpBtStore.DIR), MARK_FILE)
            val mark = readMark(file)
            val infos = am.getHistoricalProcessExitReasons(app.packageName, 0, 0)
            val pairs = infos.map { it to exitOf(it) }
            val chosen = pick(pairs.map { it.second }, mark, pid).toSet()
            val shown = pairs.filter { it.second in chosen }.sortedBy { it.second.timestampMs }
            if (mark == null) PumpBtJournal.add("previous app process exits: first look - all ${infos.size} records Android keeps")
            if (shown.isEmpty() && !quietIfNone) PumpBtJournal.add("previous app process exits: no new record")
            for ((info, e) in shown) {
                val trace = if (wantsTrace(e.reason)) traceOf(info, e.reason) else null
                PumpBtJournal.add(line(e.copy(trace = trace)))
            }
            writeMark(file, newMark(pairs.map { it.second }, mark))
        } catch (t: Throwable) {
            PumpBtJournal.add("previous app process exits not read (${t.javaClass.simpleName})")
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun exitOf(i: ApplicationExitInfo): ProcessExit =
        ProcessExit(i.timestamp, i.reason, i.status, i.importance, i.processName, i.pid, i.description)

    @RequiresApi(Build.VERSION_CODES.R)
    private fun traceOf(i: ApplicationExitInfo, reason: Int): String? = try {
        i.traceInputStream?.use {
            val bytes = readUpTo(it, TRACE_READ_BYTES)
            traceSummary(reason, Build.VERSION.SDK_INT, bytes, capped = bytes.size == TRACE_READ_BYTES && it.read() >= 0)
        }
    } catch (t: Throwable) {
        "not read (${t.javaClass.simpleName})"
    }

    private fun readUpTo(input: InputStream, max: Int): ByteArray {
        val buf = ByteArray(max)
        var n = 0
        while (n < max) {
            val r = input.read(buf, n, max - n)
            if (r < 0) break
            n += r
        }
        return buf.copyOf(n)
    }
}
