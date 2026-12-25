package tk.glucodata.mod.pumpbt

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import tk.glucodata.R
import tk.glucodata.mod.carelink.CareLinkNotifier
import tk.glucodata.mod.carelink.NotifyRepeatRules
import tk.glucodata.ui.components.CardPosition
import tk.glucodata.ui.components.ExpandableSettingsCard
import tk.glucodata.ui.components.SectionLabel
import tk.glucodata.ui.components.SettingsItem
import tk.glucodata.ui.components.SettingsSwitchItem
import tk.glucodata.ui.symbols.Symbols
import tk.glucodata.ui.util.ConnectedButtonGroup

/**
 * JugglucoNGmod, pump over Bluetooth: the settings of the pump window ([PumpBtSettingsModel]) as upstream's groups of
 * rows (window of 02.12). "Pump data": the insulin type of pump boluses, the active insulin row of the active insulin
 * part ([tk.glucodata.mod.iob.ModIobModeRow] - its texts and logic, our place: second), the calculator's carbs,
 * Nightscout. "Warnings": "No pump data" opening to the threshold 20/30/60 min and why not less (the Bluetooth floor,
 * [CareLinkNotifier.BLUETOOTH_MIN_WARN_MIN]), "Repeat notification" (07.12: off, 15 min - 4 h), battery optimization, notifications and our channel only when needed, the
 * sound of our channel; and that the pump's own alarms do not come to the phone. The insulin dialog as before.
 */
@Composable
internal fun SettingsSection(state: PumpBtSettingsState, actions: PumpBtScreenActions) {
    var pickInsulin by rememberSaveable { mutableStateOf(false) }
    if (pickInsulin) {
        InsulinDialog(state, onPick = {
            pickInsulin = false
            actions.onInsulin(it)
        }, onDismiss = { pickInsulin = false })
    }
    SectionLabel(stringResource(R.string.mod_pumpbt_section_pump_data))
    SettingsItem(
        title = stringResource(R.string.mod_carelink_insulin),
        subtitle = state.insulinName ?: stringResource(R.string.mod_carelink_insulin_none),
        icon = Symbols.ScienceFilled,
        iconTint = MaterialTheme.colorScheme.primary,
        position = CardPosition.SINGLE,
        onClick = if (state.insulinChoices.isEmpty()) null else ({ pickInsulin = true }),
    )
    // the active insulin part's row as it is (a card of its own: its corners are its own)
    Spacer(Modifier.padding(top = 8.dp))
    tk.glucodata.mod.iob.ModIobModeRow()
    Spacer(Modifier.padding(top = 8.dp))
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        SettingsSwitchItem(
            title = stringResource(R.string.mod_carelink_write_carbs),
            subtitle = stringResource(R.string.mod_carelink_write_carbs_hint),
            checked = state.writeCarbs,
            onCheckedChange = actions.onWriteCarbs,
            icon = Symbols.RestaurantFilled,
            iconTint = MaterialTheme.colorScheme.primary,
            position = CardPosition.TOP,
        )
        SettingsSwitchItem(
            title = stringResource(R.string.mod_carelink_nightscout),
            subtitle = stringResource(R.string.mod_carelink_nightscout_hint),
            checked = state.sendToNightscout,
            onCheckedChange = actions.onNightscout,
            icon = Symbols.CloudUploadFilled,
            iconTint = MaterialTheme.colorScheme.primary,
            position = CardPosition.BOTTOM,
        )
    }
    SectionLabel(stringResource(R.string.mod_pumpbt_section_warnings))
    var warnOpen by rememberSaveable { mutableStateOf(false) }
    var repeatOpen by rememberSaveable { mutableStateOf(false) }
    val phone = phoneRows(state, actions)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        ExpandableSettingsCard(
            title = stringResource(R.string.mod_pumpbt_no_data_row),
            summary = stringResource(R.string.mod_pumpbt_no_data_after, state.warnAfterMin),
            icon = Symbols.TimerFilled,
            expanded = warnOpen,
            onExpandedChange = { warnOpen = it },
            position = CardPosition.TOP,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.mod_carelink_warn_after),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                ConnectedButtonGroup(
                    options = state.warnChoices,
                    selectedOption = state.warnAfterMin,
                    onOptionSelected = actions.onWarnAfter,
                    label = { Text(stringResource(R.string.mod_carelink_minutes, it)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                BtHint(stringResource(R.string.mod_carelink_warn_after_hint))
                BtHint(stringResource(R.string.mod_pumpbt_warn_min, CareLinkNotifier.BLUETOOTH_MIN_WARN_MIN))
            }
        }
        // 07.12: the important pump notifications again while their cause holds ([NotifyRepeatRules])
        ExpandableSettingsCard(
            title = stringResource(R.string.mod_pumpbt_repeat_row),
            summary = if (state.repeatMin == NotifyRepeatRules.OFF) stringResource(R.string.mod_pumpbt_repeat_off)
            else stringResource(R.string.mod_pumpbt_repeat_every, repeatLabel(state.repeatMin)),
            icon = Symbols.NotificationsFilled,
            expanded = repeatOpen,
            onExpandedChange = { repeatOpen = it },
            position = CardPosition.MIDDLE,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ConnectedButtonGroup(
                    options = state.repeatChoices,
                    selectedOption = state.repeatMin,
                    onOptionSelected = actions.onRepeat,
                    label = { Text(repeatLabel(it)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                BtHint(stringResource(R.string.mod_pumpbt_repeat_hint))
            }
        }
        phone.forEachIndexed { i, r ->
            SettingsItem(
                title = r.title, subtitle = r.hint, icon = r.icon, iconTint = MaterialTheme.colorScheme.primary,
                position = if (i == phone.size - 1) CardPosition.BOTTOM else CardPosition.MIDDLE, onClick = r.onClick,
            )
        }
    }
    BtHint(stringResource(R.string.mod_pumpbt_no_pump_alerts), Modifier.padding(top = 8.dp, start = 4.dp, end = 4.dp))
}

/** A repeat interval as a button and in the summary: "off", "15 min", "1 h". */
@Composable
private fun repeatLabel(min: Int): String = when {
    min == NotifyRepeatRules.OFF -> stringResource(R.string.mod_pumpbt_repeat_off_short)
    min < 60 -> stringResource(R.string.mod_carelink_minutes, min)
    else -> stringResource(R.string.mod_pumpbt_hours, min / 60)
}

private class PhoneRow(val title: String, val hint: String, val icon: ImageVector, val onClick: () -> Unit)

/** Battery optimization, notifications and our channel - only while they need doing; the sound always (last). */
@Composable
private fun phoneRows(state: PumpBtSettingsState, actions: PumpBtScreenActions): List<PhoneRow> {
    val rows = ArrayList<PhoneRow>(3)
    if (!state.batteryExempt) {
        rows += PhoneRow(
            stringResource(R.string.mod_carelink_battery_exempt), stringResource(R.string.mod_carelink_battery_exempt_hint),
            Symbols.BatterySaverFilled, actions.onBattery,
        )
    }
    if (!state.notificationsAllowed) {
        rows += PhoneRow(
            stringResource(R.string.mod_carelink_notifications),
            stringResource(R.string.mod_carelink_notifications_hint, state.warnAfterMin),
            Symbols.NotificationsFilled, actions.onNotifications,
        )
    } else if (state.channelOff) {
        // the app may notify, our channel is off: Android drops the warnings silently (critic 4d, N6)
        rows += PhoneRow(
            stringResource(R.string.mod_carelink_channel_off), stringResource(R.string.mod_carelink_channel_off_hint),
            Symbols.NotificationsFilled, actions.onSound,
        )
    }
    rows += PhoneRow(
        stringResource(R.string.mod_carelink_sound), stringResource(R.string.mod_carelink_sound_hint),
        Symbols.VolumeUpFilled, actions.onSound,
    )
    return rows
}

@Composable
private fun InsulinDialog(state: PumpBtSettingsState, onPick: (Long) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mod_carelink_insulin)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(R.string.mod_carelink_insulin_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.padding(top = 8.dp))
                state.insulinChoices.forEach { c ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected = c.id == state.insulinId, role = Role.RadioButton, onClick = { onPick(c.id) }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = c.id == state.insulinId, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(c.name, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            // a tap on a type already chooses it: the only button closes (critic of the texts 4d, N4)
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.mod_carelink_close)) }
        },
    )
}
