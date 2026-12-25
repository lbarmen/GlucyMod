package tk.glucodata.mod.calreminder

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt
import tk.glucodata.R
import tk.glucodata.ui.components.AppTopBar
import tk.glucodata.ui.components.CardPosition
import tk.glucodata.ui.components.SectionLabel
import tk.glucodata.ui.components.SettingsItem
import tk.glucodata.ui.components.SettingsSwitchItem
import tk.glucodata.ui.symbols.Symbols
import tk.glucodata.ui.util.ConnectedButtonGroup

/**
 * JugglucoNGmod, calibration reminder: the row in upstream's settings, sharing section, under "Pump" (drawn by our
 * ModCareLinkEntry, inside the existing hook `carelink-settings` - no new hook). Nothing in a build without the window.
 */
@Composable
fun CalReminderEntry(tint: Color, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val intent = remember(context) { CalReminderSettingsActivity.intentIfDeclared(context) } ?: return
    SettingsItem(
        title = stringResource(R.string.mod_calrem_settings_title),
        subtitle = stringResource(R.string.mod_calrem_entry_subtitle),
        icon = Symbols.BloodtypeFilled,
        iconTint = tint,
        position = CardPosition.MIDDLE,
        modifier = modifier,
        onClick = {
            try {
                context.startActivity(Intent(intent))
            } catch (t: Throwable) {
                CalReminderLog.w("settings window not opened (${t.javaClass.simpleName})")
            }
        },
    )
}

/** The settings window's drawing: five settings in view, nine under "More". State and actions from the activity. */
@Composable
fun CalReminderSettingsScreen(state: CalReminderSettingsState, actions: CalReminderSettingsActions) {
    val s = state.settings
    val change = actions.onChange
    Scaffold(
        topBar = { AppTopBar(stringResource(R.string.mod_calrem_settings_title), actions.onBack) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 32.dp),
        ) {
            Text(
                stringResource(R.string.mod_calrem_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            SettingsSwitchItem(
                title = stringResource(R.string.mod_calrem_opt_enabled),
                checked = s.enabled,
                onCheckedChange = { change(s.copy(enabled = it)) },
                position = CardPosition.SINGLE,
            )
            Choice(stringResource(R.string.mod_calrem_opt_check), stringResource(R.string.mod_calrem_opt_check_hint)) {
                ConnectedButtonGroup(
                    options = CalReminderSettings.CHECK_DAYS,
                    selectedOption = s.checkDays,
                    onOptionSelected = { change(s.copy(checkDays = it)) },
                    label = { Text(if (it == 0) stringResource(R.string.mod_calrem_off) else it.toString()) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SettingsSwitchItem(
                title = stringResource(R.string.mod_calrem_opt_level),
                subtitle = stringResource(R.string.mod_calrem_opt_level_hint, level(s.lowMaxTenths, state.isMmol),
                    level(s.highMinTenths, state.isMmol)),
                checked = s.levelPoint,
                onCheckedChange = { change(s.copy(levelPoint = it)) },
                position = CardPosition.SINGLE,
                modifier = Modifier.padding(top = 12.dp),
            )
            Choice(stringResource(R.string.mod_calrem_opt_window), stringResource(R.string.mod_calrem_opt_window_hint)) {
                HourStepper(stringResource(R.string.mod_calrem_from), s.startHour) { change(s.copy(startHour = it)) }
                HourStepper(stringResource(R.string.mod_calrem_to), s.endHour) { change(s.copy(endHour = it)) }
            }
            SettingsItem(
                title = stringResource(R.string.mod_calrem_sample),
                subtitle = stringResource(R.string.mod_calrem_sample_hint),
                icon = Symbols.NotificationsFilled,
                position = CardPosition.SINGLE,
                onClick = actions.onSample,
                modifier = Modifier.padding(top = 16.dp),
            )
            SettingsItem(
                title = stringResource(if (state.expanded) R.string.mod_calrem_less else R.string.mod_calrem_more),
                subtitle = stringResource(R.string.mod_calrem_more_hint),
                icon = Symbols.TuneFilled,
                position = CardPosition.SINGLE,
                onClick = { state.expanded = !state.expanded },
                modifier = Modifier.padding(top = 8.dp),
            )
            if (state.expanded) More(s, state.isMmol, change)
        }
    }
}

@Composable
private fun More(s: CalReminderSettings, isMmol: Boolean, change: (CalReminderSettings) -> Unit) {
    SectionLabel(stringResource(R.string.mod_calrem_section_more))
    Choice(stringResource(R.string.mod_calrem_opt_gap)) {
        ConnectedButtonGroup(
            options = CalReminderSettings.MIN_GAP_HOURS,
            selectedOption = s.minGapHours,
            onOptionSelected = { change(s.copy(minGapHours = it)) },
            label = { Text(stringResource(R.string.mod_calrem_hours, it)) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    // 07.12: a reminder swiped or gone by itself comes again ([CalReminderRepeat])
    Choice(stringResource(R.string.mod_calrem_opt_repeat), stringResource(R.string.mod_calrem_opt_repeat_hint)) {
        ConnectedButtonGroup(
            options = CalReminderSettings.REPEAT_MINUTES,
            selectedOption = s.repeatMinutes,
            onOptionSelected = { change(s.copy(repeatMinutes = it)) },
            label = {
                Text(
                    when {
                        it == 0 -> stringResource(R.string.mod_calrem_off)
                        it < 60 -> stringResource(R.string.mod_calrem_minutes, it)
                        else -> stringResource(R.string.mod_calrem_hours, it / 60)
                    },
                )
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    // the owner's 07.12: how many repeats; hidden while the repeat is off
    if (s.repeatMinutes > 0) {
        Choice(stringResource(R.string.mod_calrem_opt_repeats), stringResource(R.string.mod_calrem_opt_repeats_hint)) {
            ConnectedButtonGroup(
                options = CalReminderSettings.MAX_REPEATS,
                selectedOption = s.maxRepeats,
                onOptionSelected = { change(s.copy(maxRepeats = it)) },
                label = { Text(if (it == 0) stringResource(R.string.mod_calrem_no_limit) else it.toString()) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    Choice(stringResource(R.string.mod_calrem_opt_low)) {
        Levels(CalReminderSettings.LOW_MAX, s.lowMaxTenths, isMmol) { change(s.copy(lowMaxTenths = it)) }
    }
    Choice(stringResource(R.string.mod_calrem_opt_high)) {
        Levels(CalReminderSettings.HIGH_MIN, s.highMinTenths, isMmol) { change(s.copy(highMinTenths = it)) }
    }
    Choice(stringResource(R.string.mod_calrem_opt_floor)) {
        Levels(CalReminderSettings.FLOOR, s.floorTenths, isMmol) { change(s.copy(floorTenths = it)) }
    }
    Choice(stringResource(R.string.mod_calrem_opt_ceil)) {
        Levels(CalReminderSettings.CEIL, s.ceilTenths, isMmol) { change(s.copy(ceilTenths = it)) }
    }
    Choice(stringResource(R.string.mod_calrem_opt_quiet)) {
        ConnectedButtonGroup(
            options = CalReminderSettings.QUIET_HOURS,
            selectedOption = s.quietSensorHours,
            onOptionSelected = { change(s.copy(quietSensorHours = it)) },
            label = { Text(if (it == 0) stringResource(R.string.mod_calrem_off) else stringResource(R.string.mod_calrem_hours, it)) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Choice(stringResource(R.string.mod_calrem_opt_steady), stringResource(R.string.mod_calrem_opt_steady_hint)) {
        ConnectedButtonGroup(
            options = CalReminderSettings.STABLE_MINUTES,
            selectedOption = s.stableMinutes,
            onOptionSelected = { change(s.copy(stableMinutes = it)) },
            label = { Text(stringResource(R.string.mod_calrem_minutes, it)) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Choice(stringResource(R.string.mod_calrem_opt_ok), stringResource(R.string.mod_calrem_opt_ok_hint)) {
        ConnectedButtonGroup(
            options = CalReminderSettings.OK_TENTHS,
            selectedOption = s.okTenths,
            onOptionSelected = { change(s.copy(okTenths = it)) },
            label = { Text(if (it == 0) stringResource(R.string.mod_calrem_ok_meter) else "≤ " + level(it, isMmol)) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    SettingsSwitchItem(
        title = stringResource(R.string.mod_calrem_opt_second),
        subtitle = stringResource(R.string.mod_calrem_opt_second_hint),
        checked = s.secondPoint,
        onCheckedChange = { change(s.copy(secondPoint = it)) },
        position = CardPosition.SINGLE,
        modifier = Modifier.padding(top = 12.dp),
    )
    Choice(stringResource(R.string.mod_calrem_opt_valid), stringResource(R.string.mod_calrem_opt_valid_hint)) {
        ConnectedButtonGroup(
            options = CalReminderSettings.LEVEL_VALID_DAYS,
            selectedOption = s.levelValidDays,
            onOptionSelected = { change(s.copy(levelValidDays = it)) },
            label = { Text(stringResource(R.string.mod_calrem_days, it)) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun Levels(options: List<Int>, selected: Int, isMmol: Boolean, onPick: (Int) -> Unit) {
    ConnectedButtonGroup(
        options = options,
        selectedOption = selected,
        onOptionSelected = onPick,
        label = { Text(level(it, isMmol)) },
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Tenths of mmol/L shown in the person's unit: 6,0 or 108. */
private fun level(tenths: Int, isMmol: Boolean): String =
    if (isMmol) String.format(Locale.getDefault(), "%.1f", tenths / 10.0)
    else (tenths / 10.0 * CalReminderPolicy.MGDL_PER_MMOL).roundToInt().toString()

@Composable
private fun HourStepper(label: String, hour: Int, onPick: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = { onPick(Math.floorMod(hour - 1, 24)) }) { Text("−") }
        Text(String.format(Locale.getDefault(), "%02d:00", hour), style = MaterialTheme.typography.titleMedium)
        OutlinedButton(onClick = { onPick(Math.floorMod(hour + 1, 24)) }) { Text("+") }
    }
}

@Composable
private fun Choice(title: String, hint: String? = null, content: @Composable () -> Unit) {
    Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        if (hint != null) {
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        content()
    }
}
