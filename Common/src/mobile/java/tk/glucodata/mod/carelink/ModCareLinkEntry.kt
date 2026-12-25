package tk.glucodata.mod.carelink

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import tk.glucodata.R
import tk.glucodata.ui.components.CardPosition
import tk.glucodata.ui.components.SettingsItem
import tk.glucodata.ui.symbols.Symbols

/**
 * JugglucoNGmod, CareLink (stage 4e): the "CareLink" row in upstream's settings, sharing section - one line there
 * (hook `carelink-settings` in ExpressiveSettingsScreen.kt, between rows shown always). Draws their own [SettingsItem]
 * like its neighbours and opens the pump window ([tk.glucodata.mod.pumpbt.PumpBtActivity]). In a build without that
 * window (upstream's own builds: it is declared only in the `mod` manifest) nothing is drawn. Upstream's restricted
 * mode does not reach this section (their settings return early), and the window closes itself while locked.
 */
@Composable
fun ModCareLinkEntry(sharingColor: Color) {
    val context = LocalContext.current
    val intent = remember(context) { tk.glucodata.mod.pumpbt.PumpBtActivity.intentIfDeclared(context) }
    if (intent != null) {
        SettingsItem(
            title = stringResource(R.string.mod_carelink_title),
            subtitle = stringResource(R.string.mod_carelink_entry_subtitle),
            icon = Symbols.BluetoothFilled,
            iconTint = sharingColor,
            position = CardPosition.MIDDLE,
            onClick = {
                try {
                    context.startActivity(intent)
                } catch (t: Throwable) {
                    CareLinkLog.w("pump window not opened (${t.javaClass.simpleName})")
                }
            },
        )
    }
    // calibration reminder (06.12, plan variant A): its row right under "Pump", in the same hook - no new hook
    tk.glucodata.mod.calreminder.CalReminderEntry(sharingColor)
}
