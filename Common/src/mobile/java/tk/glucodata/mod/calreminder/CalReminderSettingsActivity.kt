package tk.glucodata.mod.calreminder

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import tk.glucodata.R
import tk.glucodata.ui.JugglucoTheme
import tk.glucodata.ui.ThemeMode

/** What the settings window shows; changed on the main thread only. */
class CalReminderSettingsState(initial: CalReminderSettings, val isMmol: Boolean) {
    var settings by mutableStateOf(initial)
    var expanded by mutableStateOf(false)
}

class CalReminderSettingsActions(
    val onChange: (CalReminderSettings) -> Unit,
    val onSample: () -> Unit,
    val onBack: () -> Unit,
)

/**
 * JugglucoNGmod, calibration reminder: the settings window. Declared only in the `mod` manifest (not exported):
 * [intentIfDeclared] gives null in upstream's builds and the settings row is not drawn. Opened from our row next to
 * "Pump" in upstream's settings and from "Settings" on the reminder. Closes at once while upstream's restricted mode is
 * locked. The drawing is in CalReminderSettingsScreen.kt (no preferences there: upstream's ArchitectureGateTests).
 */
class CalReminderSettingsActivity : ComponentActivity() {

    private lateinit var state: CalReminderSettingsState

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (restricted()) {
            finish()
            return
        }
        state = CalReminderSettingsState(CalReminderStore.settings(this), CalReminderInputs.isMmol())
        try {
            enableEdgeToEdge()
        } catch (_: Throwable) {
        }
        val actions = CalReminderSettingsActions(onChange = ::change, onSample = ::sample, onBack = ::finish)
        val themeMode = themeMode()
        setContent {
            JugglucoTheme(themeMode = themeMode) {
                CalReminderSettingsScreen(state, actions)
            }
        }
    }

    private fun change(s: CalReminderSettings) {
        val v = s.sanitized()
        state.settings = v
        try {
            CalReminderStore.saveSettings(this, v)
        } catch (t: Throwable) {
            CalReminderLog.w("settings not saved (${t.javaClass.simpleName})")
        }
    }

    private fun sample() {
        CalReminderWatcher.sample(this) { shown ->
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (shown) R.string.mod_calrem_sample_sent else R.string.mod_calrem_sample_blocked,
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun restricted(): Boolean = try {
        tk.glucodata.RestrictedMode.isLocked()
    } catch (_: Throwable) {
        false
    }

    /** The theme upstream's main window uses, read where it keeps it (as our widget window does). */
    private fun themeMode(): ThemeMode = try {
        val prefs = getSharedPreferences(packageName + "_preferences", Context.MODE_PRIVATE)
        ThemeMode.valueOf(prefs.getString("theme_mode", "SYSTEM") ?: "SYSTEM")
    } catch (_: Throwable) {
        ThemeMode.SYSTEM
    }

    companion object {
        /** null in a build without the window in its manifest (upstream's own builds). */
        fun intentIfDeclared(context: Context): Intent? {
            val component = ComponentName(context, CalReminderSettingsActivity::class.java)
            return try {
                context.packageManager.getActivityInfo(component, 0)
                Intent().setComponent(component)
            } catch (_: Throwable) {
                null
            }
        }
    }
}
