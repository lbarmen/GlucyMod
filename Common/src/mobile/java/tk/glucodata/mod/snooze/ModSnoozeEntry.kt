package tk.glucodata.mod.snooze

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import tk.glucodata.R
import tk.glucodata.ui.components.CardPosition
import tk.glucodata.ui.components.SettingsItem
import tk.glucodata.ui.symbols.Symbols

/**
 * JugglucoNGmod, alert pause (build 44): the "Alert pause" row in upstream's settings, right under their "Alerts and
 * alarms" - one line there (hook `snooze-settings` in ExpressiveSettingsScreen.kt). Draws their own [SettingsItem] like
 * its neighbours, with what is on pause now under the title, and opens the pause window ([ModSnoozeActivity]); shown
 * with their alerts switched off too. The text is checked each time the settings come back on screen. In a build
 * without the window (upstream's own builds: it is declared only in the `mod` manifest) nothing is drawn.
 */
@Composable
fun ModSnoozeEntry(everydayColor: Color) {
    val context = LocalContext.current
    val intent = remember(context) { ModSnoozeActivity.intentIfDeclared(context) } ?: return
    var subtitle by remember { mutableStateOf("") }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) subtitle = ModSnooze.rowSubtitle(context)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    SettingsItem(
        title = stringResource(R.string.mod_snooze_title),
        subtitle = subtitle.ifEmpty { null },
        icon = Symbols.SnoozeFilled,
        iconTint = everydayColor,
        position = CardPosition.MIDDLE,
        onClick = {
            try {
                context.startActivity(intent)
            } catch (_: Throwable) {
            }
        },
    )
}
