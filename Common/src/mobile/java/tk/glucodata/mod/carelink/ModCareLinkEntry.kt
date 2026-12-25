package tk.glucodata.mod.carelink

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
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
 *
 * Since their 1.3.4 every settings row is an `item` of their list: the hook line is `item(...) { ModCareLinkEntry(rowGapModifier) }`,
 * [modifier] is their gap between rows of a group (before each of our rows), the icon tint their colour of the section.
 */
@Composable
fun ModCareLinkEntry(modifier: Modifier = Modifier) = Column {
    val context = LocalContext.current
    val tint = MaterialTheme.colorScheme.secondary
    val intent = remember(context) { tk.glucodata.mod.pumpbt.PumpBtActivity.intentIfDeclared(context) }
    if (intent != null) {
        SettingsItem(
            title = stringResource(R.string.mod_carelink_title),
            subtitle = stringResource(R.string.mod_carelink_entry_subtitle),
            icon = Symbols.BluetoothFilled,
            iconTint = tint,
            position = CardPosition.MIDDLE,
            modifier = modifier,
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
    tk.glucodata.mod.calreminder.CalReminderEntry(tint, modifier)
}
