@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)

package tk.glucodata.mod.pumpbt

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import tk.glucodata.R
import tk.glucodata.ui.components.AppTopBar
import tk.glucodata.ui.components.ExpandableSettingsCard
import tk.glucodata.ui.components.MasterSwitchCard
import tk.glucodata.ui.symbols.Symbols

/**
 * JugglucoNGmod, pump over Bluetooth: the setup screen "Setting up the pump" (window of 02.12, the owner's "fully in
 * the style of JugglucoNG itself": like upstream's sensor wizards - a wavy bar of three steps, a picture, the title and
 * a line under it in the middle, a choice as a card with a check, a big button). The steps and what they show come from
 * [PumpBtWindow.wizardStep], [PumpBtWindow.wizardLines] and [PumpBtWindow.wizardButtons] unchanged; the bar shows
 * [PumpBtWindow.wizardStepNumber]. Before "Got it" nothing is made or written (decision 14): the link journal is
 * offered only after it. PAIRED ends with "Permanent operation" and "Done" (the window, [onDone]).
 */
@Composable
internal fun PumpBtSetupScreen(
    step: PumpBtWizardStep,
    state: PumpBtUiState,
    source: PumpBtSourceState,
    actions: PumpBtScreenActions,
    onTurnOn: () -> Unit,
    onDone: () -> Unit,
    onJournal: () -> Unit,
    onKeys: () -> Unit,
    /** The pairing insurance page (Bluetooth helper): offered while setting up too (the owner's decision 05.12). */
    onInsurance: () -> Unit = {},
) {
    val controls = PumpBtWindow.controls(state, source)
    // every step starts at its top ("Got it" used to land the next step where the warnings were scrolled); a turned
    // screen keeps the step's own place
    val scroll = key(step) { rememberScrollState() }
    Scaffold(
        contentWindowInsets = WindowInsets(0.dp),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.mod_pumpbt_section_wizard),
                onNavigateBack = actions.onBack,
                actions = {
                    // the journal's switch, Share and Clear write the link state: not before the warnings (critic G2, N-2)
                    // the key database page too (download, from a file), as the old diagnostics had it (critic 02.12)
                    if (step != PumpBtWizardStep.WARNINGS) {
                        IconButton(onClick = onKeys) {
                            Icon(
                                Symbols.KeyFilled,
                                contentDescription = stringResource(R.string.mod_pumpbt_wizard_key_title),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = onJournal) {
                            Icon(
                                Symbols.ListFilled,
                                contentDescription = stringResource(R.string.mod_pumpbt_journal_page),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(scroll)
                .padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val n = PumpBtWindow.wizardStepNumber(step)
            LinearWavyProgressIndicator(progress = { n.toFloat() / PumpBtWindow.WIZARD_STEPS }, modifier = Modifier.fillMaxWidth())
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                PumpArt(paired = step == PumpBtWizardStep.PAIRED)
                Spacer(Modifier.height(8.dp))
                Text(stepTitle(step), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                stepSubtitle(step)?.let {
                    Text(
                        it,
                        Modifier.padding(top = 6.dp, start = 8.dp, end = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            if (step == PumpBtWizardStep.WARNINGS) {
                WarningRows()
            } else {
                StepLines(step, state, source)
            }
            if (step == PumpBtWizardStep.PAIRED) {
                MasterSwitchCard(
                    title = stringResource(R.string.mod_pumpbt_permanent),
                    subtitle = stringResource(if (source.enabled) R.string.mod_pumpbt_permanent_short else R.string.mod_pumpbt_permanent_off_short),
                    checked = source.enabled,
                    onCheckedChange = { want -> if (want) onTurnOn() },
                    icon = Symbols.SyncFilled,
                    enabled = controls.canTurnOn,
                )
                BigButton(stringResource(R.string.mod_pumpbt_done), onDone)
                TextButton(
                    onClick = actions.onStartPairing,
                    enabled = controls.canPairAgain,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) { Text(stringResource(R.string.mod_pumpbt_pair_again)) }
            } else {
                StepButtons(step, state, source, controls, actions)
            }
            if (step == PumpBtWizardStep.START && state.keyCrc == null) {
                // the line comes last, under the button, as in the mock-up
                BtHint(stringResource(R.string.mod_pumpbt_key_needs_internet), Modifier.fillMaxWidth().padding(horizontal = 8.dp))
            }
            // pairing insurance at the bottom of every step after the warnings (shown only when this APK carries the helper)
            if (step != PumpBtWizardStep.WARNINGS) Column { ModBtHelperSection(onOpen = onInsurance) }
        }
    }
}

/** The buttons of a wizard step: the first is the step's main one (big), stopping and cancelling never look like it. */
@Composable
private fun ColumnScope.StepButtons(
    step: PumpBtWizardStep,
    state: PumpBtUiState,
    source: PumpBtSourceState,
    controls: PumpBtControls,
    actions: PumpBtScreenActions,
) {
    PumpBtWindow.wizardButtons(step, state, source).forEachIndexed { i, button ->
        val enabled = when (button) {
            PumpBtWizardButton.START -> controls.canPairAgain
            PumpBtWizardButton.RETRY, PumpBtWizardButton.LOAD_FILE -> !state.keyLoading
            PumpBtWizardButton.TURN_ON -> controls.canTurnOn
            PumpBtWizardButton.PAIR_AGAIN -> controls.canPairAgain
            else -> true
        }
        val onClick: () -> Unit = when (button) {
            PumpBtWizardButton.ACCEPT -> actions.onAcceptWarnings
            PumpBtWizardButton.ALLOW -> actions.onAllow
            PumpBtWizardButton.START, PumpBtWizardButton.PAIR_AGAIN -> actions.onStartPairing
            // the start that waited for the key: a pairing, or the journal page's "Wait for the pump"
            PumpBtWizardButton.RETRY -> if (state.pendingStart == false) actions.onWaitForPump else actions.onStartPairing
            PumpBtWizardButton.CANCEL -> actions.onCancelKey
            PumpBtWizardButton.LOAD_FILE -> actions.onLoadKeyFile
            PumpBtWizardButton.OTHER_NAME -> actions.onTryOtherName
            PumpBtWizardButton.STOP -> actions.onStop
            // PAIRED draws its own switch; kept for completeness
            PumpBtWizardButton.TURN_ON -> { {} }
        }
        if (i == 0 && button != PumpBtWizardButton.STOP && button != PumpBtWizardButton.CANCEL) {
            BigButton(
                buttonText(button), onClick, enabled,
                icon = if (button == PumpBtWizardButton.START) Symbols.BluetoothFilled else null,
            )
        } else {
            OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(buttonText(button))
            }
        }
    }
}

/** The big main button of a step, as upstream's wizards have it. */
@Composable
private fun BigButton(text: String, onClick: () -> Unit, enabled: Boolean = true, icon: ImageVector? = null) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        if (icon != null) {
            Icon(icon, contentDescription = null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

/** The pump and phone steps a wizard step shows in its blue card (in [PumpBtWindow.wizardLines] order). */
private val HOWTO_LINES = setOf(
    PumpBtWizardLine.STOP_MINIMED, PumpBtWizardLine.UNPAIR_ON_PUMP, PumpBtWizardLine.PAIR_ON_PUMP, PumpBtWizardLine.CONFIRM_ON_PHONE,
)

/**
 * The lines of a step other than the warnings ([PumpBtWindow.wizardLines]): the steps on the phone and the pump
 * together in one blue card, like upstream's "How to count a pen" (numbered, the pump menu as a path of small plates),
 * the name to pick on the pump as a card with a check under it; the wait, the failures and hints around them.
 */
@Composable
internal fun StepLines(step: PumpBtWizardStep, state: PumpBtUiState, source: PumpBtSourceState) {
    val lines = PumpBtWindow.wizardLines(step, state, source)
    val howto = lines.filter { it in HOWTO_LINES }
    var howtoDrawn = false
    for (line in lines) {
        when (line) {
            in HOWTO_LINES -> if (!howtoDrawn) {
                howtoDrawn = true
                HowtoCard(howto, step)
                if (PumpBtWizardLine.PAIR_ON_PUMP in howto && state.advertisedName.isNotEmpty()) NameCard(state.advertisedName)
            }
            PumpBtWizardLine.PAIR_WAIT -> PairWait(state.pairingStartedAtMs)
            PumpBtWizardLine.PAIRING_FAILED, PumpBtWizardLine.KEY_FAILED, PumpBtWizardLine.FRONT_BLOCKS_PAIRING,
            PumpBtWizardLine.NO_BLUETOOTH, PumpBtWizardLine.BLUETOOTH_OFF, PumpBtWizardLine.NO_PERMISSION,
            PumpBtWizardLine.NO_ADVERTISING -> ProblemCard(lineText(line, state, source))
            PumpBtWizardLine.KEY_LOADING -> Surface(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.width(12.dp))
                    BtBody(lineText(line, state, source))
                }
            }
            // drawn under the button by the screen
            PumpBtWizardLine.KEY_NEEDS_INTERNET -> {}
            // the line under the title says it
            PumpBtWizardLine.PAIRED -> {}
            PumpBtWizardLine.TURN_ON_HINT, PumpBtWizardLine.OTHER_NAME_HINT, PumpBtWizardLine.OTHER_NAME_ON ->
                BtHint(lineText(line, state, source), Modifier.padding(horizontal = 4.dp))
            else -> BtBody(lineText(line, state, source))
        }
    }
}

/** The blue card with the pump and phone steps (upstream's hint card: primary container, a big tile, the text). */
@Composable
private fun HowtoCard(lines: List<PumpBtWizardLine>, step: PumpBtWizardStep) {
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Row(Modifier.padding(16.dp)) {
            Surface(
                Modifier.size(48.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Box(contentAlignment = Alignment.Center) { Icon(Symbols.BluetoothSearchingFilled, contentDescription = null) }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.mod_pumpbt_wiz_howto_title), style = MaterialTheme.typography.titleMedium)
                lines.forEachIndexed { i, line -> NumberedStep(i + 1) { HowtoStep(line, step) } }
            }
        }
    }
}

@Composable
private fun HowtoStep(line: PumpBtWizardLine, step: PumpBtWizardStep) {
    when (line) {
        PumpBtWizardLine.STOP_MINIMED -> HowtoText(stringResource(R.string.mod_pumpbt_stop_minimed_hint))
        PumpBtWizardLine.CONFIRM_ON_PHONE -> HowtoText(stringResource(R.string.mod_pumpbt_step_confirm))
        PumpBtWizardLine.UNPAIR_ON_PUMP -> {
            HowtoText(stringResource(R.string.mod_pumpbt_step_open_on_pump))
            MenuPath(listOf(R.string.mod_pumpbt_menu_options, R.string.mod_pumpbt_menu_device_options, R.string.mod_pumpbt_menu_managed))
            HowtoText(stringResource(R.string.mod_pumpbt_step_unpair_there))
        }
        PumpBtWizardLine.PAIR_ON_PUMP -> if (step == PumpBtWizardStep.START) {
            HowtoText(stringResource(R.string.mod_pumpbt_step_press_start))
            MenuPath(listOf(R.string.mod_pumpbt_menu_pair))
        } else {
            HowtoText(stringResource(R.string.mod_pumpbt_step_open_on_pump))
            MenuPath(
                listOf(
                    R.string.mod_pumpbt_menu_options, R.string.mod_pumpbt_menu_device_options,
                    R.string.mod_pumpbt_menu_managed, R.string.mod_pumpbt_menu_pair,
                ),
            )
        }
        else -> {}
    }
}

@Composable
private fun HowtoText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium)
}

/** A numbered step: the number in a small circle, the step beside it. */
@Composable
private fun NumberedStep(n: Int, content: @Composable ColumnScope.() -> Unit) {
    Row {
        Surface(
            Modifier.size(24.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Box(contentAlignment = Alignment.Center) { Text("$n", style = MaterialTheme.typography.labelLarge) }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
    }
}

/** The pump menu path as small plates with arrows between them ("Options > Device Options > ..."). */
@Composable
private fun MenuPath(items: List<Int>) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items.forEachIndexed { i, id ->
            if (i > 0) {
                Icon(
                    Symbols.ChevronRightFilled,
                    contentDescription = null,
                    Modifier.size(16.dp).align(Alignment.CenterVertically),
                )
            }
            Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)) {
                Text(stringResource(id), Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** The name the person picks on the pump ("Mobile NNNNNN"): a chosen card with a check, as upstream's sensor choice. */
@Composable
private fun NameCard(name: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.mod_pumpbt_wiz_pick_label),
            Modifier.padding(start = 4.dp, top = 4.dp),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Surface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            border = BorderStroke(2.dp, MaterialTheme.colorScheme.primary),
        ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Icon(Symbols.CheckFilled, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/** A problem of a step (the phone not ready, a failed pairing or download): the error container with a mark. */
@Composable
private fun ProblemCard(text: String) {
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(Modifier.padding(14.dp)) {
            Icon(Symbols.WarningFilled, contentDescription = null, Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** A warning before the first pairing: its mark, short title, one line, and the full text when opened. */
private class WarningItem(val icon: ImageVector, val title: Int, val short: Int, val text: Int, val folded: Boolean = false)

private fun warningItem(line: PumpBtWizardLine): WarningItem? = when (line) {
    PumpBtWizardLine.FAMILY -> WarningItem(
        Symbols.DevicesFilled, R.string.mod_pumpbt_warn_family_short_title, R.string.mod_pumpbt_warn_family_short, R.string.mod_pumpbt_warn_family,
    )
    PumpBtWizardLine.NOT_MEDICAL -> WarningItem(
        Symbols.VisibilityFilled, R.string.mod_pumpbt_warn_not_medical_title, R.string.mod_pumpbt_warn_not_medical_short, R.string.mod_pumpbt_warn_not_medical,
    )
    PumpBtWizardLine.UNPAIR_MINIMED_LOSES -> WarningItem(
        Symbols.LinkOffFilled, R.string.mod_pumpbt_warn_unpair_minimed_title, R.string.mod_pumpbt_warn_unpair_minimed_short,
        R.string.mod_pumpbt_warn_unpair_minimed,
    )
    PumpBtWizardLine.NOT_CHECKED -> WarningItem(
        Symbols.InfoFilled, R.string.mod_pumpbt_warn_not_checked_title, R.string.mod_pumpbt_warn_not_checked_short, R.string.mod_pumpbt_warn_not_checked,
    )
    PumpBtWizardLine.GO_BACK -> WarningItem(
        Symbols.HistoryFilled, R.string.mod_pumpbt_warn_go_back_title, R.string.mod_pumpbt_warn_go_back_short, R.string.mod_pumpbt_warn_go_back,
        folded = true,
    )
    else -> null
}

/**
 * The warnings before the first pairing (decision 14) as one group of upstream's expandable rows: open with their full
 * text from the start - "Got it" is pressed after reading them, not after their one-line summaries (critic 02.12); only
 * the way back to MiniMed Mobile starts folded. The same rows under the window's "?".
 */
@Composable
internal fun WarningRows() {
    val items = PumpBtWindow.wizardLines(PumpBtWizardStep.WARNINGS, PumpBtUiState(), PumpBtSourceState()).mapNotNull(::warningItem)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        items.forEachIndexed { i, item ->
            var open by rememberSaveable(item.title) { mutableStateOf(!item.folded) }
            ExpandableSettingsCard(
                title = stringResource(item.title),
                summary = stringResource(item.short),
                icon = item.icon,
                expanded = open,
                onExpandedChange = { open = it },
                position = btPosition(i, items.size),
            ) {
                Text(
                    stringResource(item.text),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * "Pair again" with the source on ([PumpBtWindow.pairAgainShown]: the lost-bond card, the pump card): the wizard's
 * PAIRING lines - the wait, the pump steps, the advice after a failed one - and "Cancel pairing" in sight (critic G2, C-4).
 * The other name is not offered here: with the source on a pairing is always variant A (finding 11).
 */
@Composable
internal fun PairingAgainCard(state: PumpBtUiState, source: PumpBtSourceState, actions: PumpBtScreenActions) {
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.mod_pumpbt_wizard_pairing_title), style = MaterialTheme.typography.titleLarge)
            StepLines(PumpBtWizardStep.PAIRING, state, source)
            OutlinedButton(onClick = actions.onCancelPairing, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.mod_pumpbt_cancel_pairing))
            }
            BtHint(stringResource(R.string.mod_pumpbt_cancel_pairing_hint))
        }
    }
}

@Composable
private fun stepTitle(step: PumpBtWizardStep): String = stringResource(
    when (step) {
        PumpBtWizardStep.WARNINGS -> R.string.mod_pumpbt_wizard_warnings_title
        PumpBtWizardStep.PHONE -> R.string.mod_pumpbt_wizard_phone_title
        PumpBtWizardStep.START -> R.string.mod_pumpbt_wizard_start_title
        PumpBtWizardStep.KEY -> R.string.mod_pumpbt_wizard_key_title
        PumpBtWizardStep.PAIRING -> R.string.mod_pumpbt_wizard_pairing_title
        PumpBtWizardStep.PAIRED, PumpBtWizardStep.NONE -> R.string.mod_pumpbt_wizard_paired_title
    },
)

@Composable
private fun stepSubtitle(step: PumpBtWizardStep): String? = when (step) {
    PumpBtWizardStep.WARNINGS -> stringResource(R.string.mod_pumpbt_wiz_warnings_sub)
    PumpBtWizardStep.PHONE -> stringResource(R.string.mod_pumpbt_wiz_phone_sub)
    PumpBtWizardStep.START -> stringResource(R.string.mod_pumpbt_wiz_start_sub)
    PumpBtWizardStep.KEY -> stringResource(R.string.mod_pumpbt_wiz_key_sub)
    PumpBtWizardStep.PAIRING -> stringResource(R.string.mod_pumpbt_wiz_pairing_sub)
    PumpBtWizardStep.PAIRED -> stringResource(R.string.mod_pumpbt_wiz_paired_sub)
    PumpBtWizardStep.NONE -> null
}

/** The text of a plain line; the warnings, the pump and phone steps and the wait are drawn by themselves. */
@Composable
private fun lineText(line: PumpBtWizardLine, state: PumpBtUiState, source: PumpBtSourceState): String =
    when (line) {
        PumpBtWizardLine.NO_BLUETOOTH -> stringResource(R.string.mod_pumpbt_no_bluetooth)
        PumpBtWizardLine.BLUETOOTH_OFF -> stringResource(R.string.mod_pumpbt_bluetooth_off)
        PumpBtWizardLine.NO_PERMISSION -> stringResource(R.string.mod_pumpbt_no_permissions)
        PumpBtWizardLine.NO_ADVERTISING -> stringResource(R.string.mod_pumpbt_no_advertising)
        PumpBtWizardLine.STOP_MINIMED -> stringResource(R.string.mod_pumpbt_stop_minimed_hint)
        PumpBtWizardLine.CONFIRM_ON_PHONE -> stringResource(R.string.mod_pumpbt_step_confirm)
        PumpBtWizardLine.KEY_NEEDS_INTERNET -> stringResource(R.string.mod_pumpbt_key_needs_internet)
        PumpBtWizardLine.KEY_LOADING -> stringResource(R.string.mod_pumpbt_key_loading)
        PumpBtWizardLine.KEY_FAILED -> stringResource(R.string.mod_pumpbt_key_failed, keyFailureText(state) ?: "—")
        PumpBtWizardLine.FRONT_BLOCKS_PAIRING -> stringResource(R.string.mod_pumpbt_front_pairing)
        PumpBtWizardLine.PAIRING_FAILED -> stringResource(R.string.mod_pumpbt_pairing_failed, state.advertisedName)
        PumpBtWizardLine.OTHER_NAME_HINT -> stringResource(R.string.mod_pumpbt_variant_hint)
        PumpBtWizardLine.OTHER_NAME_ON -> stringResource(R.string.mod_pumpbt_variant_b)
        PumpBtWizardLine.PAIRED -> stringResource(R.string.mod_pumpbt_paired_text)
        PumpBtWizardLine.TURN_ON_HINT -> PumpBtWindow.turnOnHint(state, source)?.let { turnOnHintText(it) } ?: ""
        PumpBtWizardLine.FAMILY, PumpBtWizardLine.NOT_MEDICAL, PumpBtWizardLine.UNPAIR_MINIMED_LOSES,
        PumpBtWizardLine.NOT_CHECKED, PumpBtWizardLine.GO_BACK, PumpBtWizardLine.UNPAIR_ON_PUMP,
        PumpBtWizardLine.PAIR_ON_PUMP, PumpBtWizardLine.PAIR_WAIT -> ""
    }

@Composable
private fun buttonText(button: PumpBtWizardButton): String = stringResource(
    when (button) {
        PumpBtWizardButton.ACCEPT -> R.string.mod_pumpbt_accept
        PumpBtWizardButton.ALLOW -> R.string.mod_pumpbt_allow
        PumpBtWizardButton.START -> R.string.mod_pumpbt_start_pairing
        PumpBtWizardButton.RETRY -> R.string.mod_pumpbt_retry
        PumpBtWizardButton.CANCEL -> R.string.mod_pumpbt_cancel
        PumpBtWizardButton.LOAD_FILE -> R.string.mod_pumpbt_load_key_file
        PumpBtWizardButton.OTHER_NAME -> R.string.mod_pumpbt_other_name
        PumpBtWizardButton.STOP -> R.string.mod_pumpbt_stop
        PumpBtWizardButton.TURN_ON -> R.string.mod_pumpbt_turn_on
        PumpBtWizardButton.PAIR_AGAIN -> R.string.mod_pumpbt_pair_again
    },
)

/**
 * Decision 12: how long the phone has waited for the pump to pair ("usually up to a minute"); it does not stop by
 * itself. Counted from [startedAtMs] (when the window started the pairing), else from when this window first showed
 * the wait - kept over a turned screen (critic B2b, N4).
 */
@Composable
private fun PairWait(startedAtMs: Long?) {
    val firstShown = rememberSaveable { System.currentTimeMillis() }
    val since = startedAtMs ?: firstShown
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    val sec = ((now - since) / 1000).coerceAtLeast(0)
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 3.dp)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    stringResource(
                        R.string.mod_pumpbt_pair_wait,
                        stringResource(R.string.mod_pumpbt_duration, (sec / 60).toInt(), (sec % 60).toInt()),
                    ),
                    style = MaterialTheme.typography.titleSmall,
                )
                BtHint(stringResource(R.string.mod_pumpbt_pair_wait_hint))
            }
        }
    }
}
