package tk.glucodata.mod.snooze

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import tk.glucodata.Log
import tk.glucodata.R
import tk.glucodata.ui.JugglucoTheme
import tk.glucodata.ui.ThemeMode

/** One line of "now on pause": its name, "until 14:30" and the parts its "Turn on" takes off. */
data class SnoozeLine(val name: String, val until: String, val parts: List<PausePart>)

/** What the pause window shows; changed on the main thread only. */
class ModSnoozeState(val labels: List<String>, initialIndex: Int, val excluded: String) {
    var index by mutableIntStateOf(initialIndex)
    var now by mutableLongStateOf(System.currentTimeMillis())
    var lines by mutableStateOf<List<SnoozeLine>>(emptyList())
    var lowNow by mutableStateOf<String?>(null)
}

class ModSnoozeActions(
    /** "до 14:30" for a wheel position at a time. */
    val untilText: (Int, Long) -> String,
    /** The red line under the wheel for a position, null - none. */
    val lowWarning: (Int, Long) -> String?,
    val onIndex: (Int) -> Unit,
    val onPause: (PauseGroup) -> Unit,
    val onResume: (List<PausePart>) -> Unit,
    val onClose: () -> Unit,
)

/**
 * JugglucoNGmod, alert pause: the window - a sheet from the bottom over whatever was on screen. Declared only in the
 * `mod` manifest (not exported): [intentIfDeclared] gives null in upstream's builds and the settings row is not drawn.
 * Opened from our row under "Alerts and alarms" in upstream's settings and from our notification. Closes at once while
 * upstream's restricted mode is locked. The drawing is in ModSnoozeScreen.kt.
 */
class ModSnoozeActivity : ComponentActivity() {

    private lateinit var state: ModSnoozeState
    private var record = PauseRecord()
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            state.now = System.currentTimeMillis()
            val next = record.nextEndMs()
            if (next != null && state.now >= next) refresh()
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (restricted()) {
            finish()
            return
        }
        val labels = SnoozePolicy.STEPS.map { ModSnoozeTexts.duration(this, it) }
        state = ModSnoozeState(
            labels,
            SnoozePolicy.indexOf(ModSnooze.lastMinutes(this)),
            ModSnoozeTexts.about(this),
        )
        try {
            enableEdgeToEdge()
        } catch (_: Throwable) {
        }
        val actions = ModSnoozeActions(
            untilText = { i, now -> ModSnoozeTexts.until(this, now, SnoozePolicy.untilMs(now, minutesAt(i))) },
            lowWarning = { i, now -> ModSnoozeTexts.lowWarningBeforePress(this, now, minutesAt(i)) },
            onIndex = ::choose,
            onPause = ::pause,
            onResume = ::resume,
            onClose = ::finish,
        )
        val themeMode = themeMode()
        setContent {
            JugglucoTheme(themeMode = themeMode) {
                ModSnoozeScreen(state, actions)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::state.isInitialized) return
        refresh()
        handler.postDelayed(tick, TICK_MS)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun minutesAt(index: Int): Int = SnoozePolicy.STEPS[index.coerceIn(SnoozePolicy.STEPS.indices)]

    private fun choose(index: Int) {
        val i = index.coerceIn(SnoozePolicy.STEPS.indices)
        if (i == state.index) return
        state.index = i
        ModSnooze.saveLastMinutes(this, minutesAt(i))
    }

    private fun pause(group: PauseGroup) {
        try {
            record = ModSnooze.pause(this, group, minutesAt(state.index))
            // the state below the buttons may be off screen (small phone, large font): say it at once
            ModSnoozeTexts.summary(this, record, System.currentTimeMillis())?.let {
                Toast.makeText(this, getString(R.string.mod_snooze_toast, it), Toast.LENGTH_SHORT).show()
            }
        } catch (t: Throwable) {
            Log.stack("ModSnooze", "pause", t)
        }
        show()
    }

    private fun resume(parts: List<PausePart>) {
        try {
            record = ModSnooze.resume(this, parts)
        } catch (t: Throwable) {
            Log.stack("ModSnooze", "resume", t)
        }
        show()
    }

    private fun refresh() {
        record = try {
            ModSnooze.reconcile(this, "window")
        } catch (t: Throwable) {
            Log.stack("ModSnooze", "window", t)
            PauseRecord()
        }
        show()
    }

    private fun show() {
        val now = System.currentTimeMillis()
        state.now = now
        state.lines = SnoozePolicy.summary(record).map { (kind, end) ->
            SnoozeLine(ModSnoozeTexts.kindName(this, kind), ModSnoozeTexts.until(this, now, end), SnoozePolicy.partsOf(kind))
        }
        state.lowNow = ModSnoozeTexts.lowWarningNow(this, record, now)
    }

    private fun restricted(): Boolean = try {
        tk.glucodata.RestrictedMode.isLocked()
    } catch (_: Throwable) {
        false
    }

    /** The theme upstream's main window uses, read where it keeps it (as our other windows do). */
    private fun themeMode(): ThemeMode = try {
        val prefs = getSharedPreferences(packageName + "_preferences", Context.MODE_PRIVATE)
        ThemeMode.valueOf(prefs.getString("theme_mode", "SYSTEM") ?: "SYSTEM")
    } catch (_: Throwable) {
        ThemeMode.SYSTEM
    }

    companion object {
        private const val TICK_MS = 20_000L

        /** null in a build without the window in its manifest (upstream's own builds). */
        fun intentIfDeclared(context: Context): Intent? {
            val component = ComponentName(context, ModSnoozeActivity::class.java)
            return try {
                context.packageManager.getActivityInfo(component, 0)
                Intent().setComponent(component)
            } catch (_: Throwable) {
                null
            }
        }
    }
}
