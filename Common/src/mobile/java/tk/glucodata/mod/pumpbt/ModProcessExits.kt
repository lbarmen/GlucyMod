package tk.glucodata.mod.pumpbt

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The fields of one ApplicationExitInfo the pump journal writes ([trace] - the head of its trace, or null). */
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
 * JugglucoNGmod, pump over Bluetooth (build 46): at every process start the pump journal says which version runs and,
 * on Android 11+, why the earlier processes of the app ended (ActivityManager.getHistoricalProcessExitReasons). 17.12
 * the process ended twice within 10 s while the pump was connecting, and the journal could not tell why; the version
 * had to be guessed from the lines the code writes.
 *
 * Every record newer than the mark (`noBackupFilesDir/mod-pumpbt/process-exits.mark`, the newest time written),
 * oldest first, without the current process; the first look (no mark) writes all records Android keeps. Reasons by
 * our own table of numbers (a newer reason is written as its number). A native crash and an ANR add the first lines of
 * their trace. Read on a thread of its own; nothing here throws.
 */
internal object ModProcessExits {

    const val MARK_FILE = "process-exits.mark"
    const val TRACE_LINES = 3
    const val TRACE_CHARS = 300
    private const val TRACE_READ_BYTES = 16 * 1024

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

    private val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /** The reason's name; null - a number our table does not know. */
    fun reasonName(code: Int): String? = reasons[code]

    fun startLine(versionName: String?, versionCode: Long?, pid: Int): String =
        "app process started: version ${versionName ?: "?"} (${versionCode ?: "?"}), pid $pid"

    fun line(e: ProcessExit, zone: ZoneId = ZoneId.systemDefault()): String {
        val reason = reasonName(e.reason)?.let { "$it (${e.reason})" } ?: "${e.reason}"
        val description = e.description?.replace('\n', ' ')?.trim()?.takeIf { it.isNotEmpty() } ?: "-"
        return "previous app process ended ${dateFormat.format(Instant.ofEpochMilli(e.timestampMs).atZone(zone))}: " +
            "reason $reason, status ${e.status}, importance ${e.importance}, process ${e.processName ?: "-"}, pid ${e.pid}, " +
            "description $description" + (e.trace?.let { ", trace: $it" } ?: "")
    }

    /** The records to write: newer than [mark] (null - all), not of [currentPid], oldest first. */
    fun pick(exits: List<ProcessExit>, mark: Long?, currentPid: Int): List<ProcessExit> =
        exits.filter { it.pid != currentPid && (mark == null || it.timestampMs > mark) }.sortedBy { it.timestampMs }

    /** The mark after this look: the newest time seen, never older than [mark]. */
    fun newMark(exits: List<ProcessExit>, mark: Long?): Long = maxOf(exits.maxOfOrNull { it.timestampMs } ?: 0L, mark ?: 0L)

    fun wantsTrace(reason: Int): Boolean = reason == REASON_CRASH_NATIVE || reason == REASON_ANR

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

    fun writeMark(file: File, mark: Long) {
        file.parentFile?.mkdirs()
        file.writeText(mark.toString(), Charsets.UTF_8)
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
            PumpBtJournal.add(startLine(name, code, pid))
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
            Thread({ readExits(app, pid) }, "ModProcessExits").apply { isDaemon = true }.start()
        } catch (t: Throwable) {
            PumpBtLog.w("process start not reported (${t.javaClass.simpleName})")
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun readExits(app: Context, pid: Int) {
        try {
            val am = app.getSystemService(ActivityManager::class.java)
            if (am == null) {
                PumpBtJournal.add("previous app process exits not read (no activity manager)")
                return
            }
            val file = File(File(app.noBackupFilesDir, PumpBtStore.DIR), MARK_FILE)
            val mark = readMark(file)
            val infos = am.getHistoricalProcessExitReasons(app.packageName, 0, 0)
            val pairs = infos.map { it to exitOf(it) }
            val chosen = pick(pairs.map { it.second }, mark, pid).toSet()
            val shown = pairs.filter { it.second in chosen }.sortedBy { it.second.timestampMs }
            if (mark == null) PumpBtJournal.add("previous app process exits: first look - all ${infos.size} records Android keeps")
            if (shown.isEmpty()) PumpBtJournal.add("previous app process exits: no new record")
            for ((info, e) in shown) {
                val trace = if (wantsTrace(e.reason)) traceOf(info) else null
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
    private fun traceOf(i: ApplicationExitInfo): String? = try {
        i.traceInputStream?.use { traceHead(String(readUpTo(it, TRACE_READ_BYTES), Charsets.UTF_8)) }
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
