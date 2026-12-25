package tk.glucodata.mod.pumpbt

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import tk.glucodata.R
import tk.glucodata.mod.carelink.IntakeOutcome
import tk.glucodata.mod.carelink.PumpNow
import tk.glucodata.mod.iob.ModIobMode
import tk.glucodata.mod.iob.ModIobNow
import tk.glucodata.ui.components.AppTopBar
import tk.glucodata.ui.components.CardPosition
import tk.glucodata.ui.components.MasterSwitchCard
import tk.glucodata.ui.components.SectionLabel
import tk.glucodata.ui.components.SettingsItem
import tk.glucodata.ui.components.SettingsSwitchItem
import tk.glucodata.ui.symbols.Symbols
import java.text.DecimalFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What the pump window asks of its activity. */
internal class PumpBtScreenActions(
    val onBack: () -> Unit,
    val onAllow: () -> Unit,
    /** The wizard's warnings: "Got it" ([PumpBtTrial.acceptWarnings]). */
    val onAcceptWarnings: () -> Unit,
    /** "Start pairing", "Retry" of the KEY step and "Pair again" (with the source on a running link switches to pairing). */
    val onStartPairing: () -> Unit,
    val onWaitForPump: () -> Unit,
    /** With the source on, during a pairing: back to waiting for the paired pump ([PumpBtSource.cancelPairing]). */
    val onCancelPairing: () -> Unit,
    /** The KEY step's "Cancel" ([PumpBtTrial.cancelPendingStart]). */
    val onCancelKey: () -> Unit,
    /** The PAIRING step's other name ([PumpBtTrial.tryOtherName]). */
    val onTryOtherName: () -> Unit,
    val onStop: () -> Unit,
    val onReadAgain: () -> Unit,
    val onLoadKeyFile: () -> Unit,
    /** The key page's "Download key database" ([PumpBtTrial.loadKeyFromInternet]; critic G2, N-9). */
    val onDownloadKey: () -> Unit,
    val onShareJournal: () -> Unit,
    val onClearJournal: () -> Unit,
    /** "Permanent operation": true - [PumpBtSource.enable] (after the screen's confirmation), false - [PumpBtSource.disable]. */
    val onPermanent: (Boolean) -> Unit,
    /** The first catch-up card's "Write" with the keys of exactly the list shown. */
    val onWriteBackfill: (List<String>) -> Unit,
    val onDeclineBackfill: () -> Unit,
    val onVerbose: (Boolean) -> Unit,
    /** The screen stays on ([PumpBtWindow.keepScreenOn]). */
    val onKeepScreenOn: (Boolean) -> Unit,
    /** The source read the pump: the kept snapshot is read again. */
    val onPumpRead: () -> Unit,
    // settings ([PumpBtSettingsModel]) and the phone ([PumpBtActivity])
    val onWarnAfter: (Int) -> Unit,
    /** "Repeat notification", minutes (0 - off; 07.12). */
    val onRepeat: (Int) -> Unit,
    val onInsulin: (Long) -> Unit,
    val onWriteCarbs: (Boolean) -> Unit,
    val onNightscout: (Boolean) -> Unit,
    val onBattery: () -> Unit,
    val onNotifications: () -> Unit,
    val onSound: () -> Unit,
    /** "Call the pump anyway" with another app's server in front of ours ([PumpBtSource.acceptFront], build 17). */
    val onAcceptFront: () -> Unit,
    /** The phone's Bluetooth settings (turn Bluetooth off and on). */
    val onBluetoothSettings: () -> Unit,
)

/**
 * A page inside the pump window: the window itself, the link journal, the key database, the warnings under "?", the
 * pairing insurance (Bluetooth helper, [ModBtHelperPage]).
 */
private enum class PumpBtPage { MAIN, JOURNAL, KEYS, HELP, INSURANCE }

/**
 * JugglucoNGmod, pump over Bluetooth: the drawing of the one pump window (window of 02.12, the owner's "fully in the
 * style of JugglucoNG itself"; the owner chose the mock-up of the pump card on top). Until the pump is
 * paired - the setup screen ([PumpBtSetupScreen], [PumpBtWindow.setupScreen]). Then, top to bottom, like upstream's
 * settings screens: the urgent cards (another app's server, the lost bond, the pairing again), "Permanent operation"
 * as upstream's master switch, the notices, the first catch-up card, the pump card (like upstream's sensor card: name,
 * model, the link state in colour, the Bluetooth mark, the numbers as a table, "Read" and "Pair again"), the groups
 * "Pump data" and "Warnings" ([PumpBtSettingsSection]), "Diagnostics" with the link journal and the key database as
 * pages of their own; "?" in the bar shows the warnings before the first pairing. State - [PumpBtTrial] (phone checks,
 * key, wizard), [PumpBtSource.state] (the source and its link), the settings model and the kept pump snapshot; what is
 * pressable - [PumpBtWindow]. Nothing read or written here except the computed active insulin ([ModIobNow], memory).
 */
@Composable
internal fun PumpBtScreen(
    stateFlow: StateFlow<PumpBtUiState>,
    sourceFlow: StateFlow<PumpBtSourceState>,
    journalFlow: StateFlow<List<String>>,
    settingsFlow: StateFlow<PumpBtSettingsState>,
    pumpNowFlow: StateFlow<PumpNow?>,
    actions: PumpBtScreenActions,
) {
    val state by stateFlow.collectAsStateWithLifecycle()
    val source by sourceFlow.collectAsStateWithLifecycle()
    val journal by journalFlow.collectAsStateWithLifecycle()
    val settings by settingsFlow.collectAsStateWithLifecycle()
    val pumpNow by pumpNowFlow.collectAsStateWithLifecycle()
    val controls = PumpBtWindow.controls(state, source)
    val step = PumpBtWindow.wizardStep(state, source)
    val keepOn = PumpBtWindow.keepScreenOn(source)
    LaunchedEffect(keepOn) { actions.onKeepScreenOn(keepOn) }
    LaunchedEffect(source.lastCycleAtMs) { actions.onPumpRead() }
    var askOn by rememberSaveable { mutableStateOf(false) }
    var page by rememberSaveable { mutableStateOf(PumpBtPage.MAIN) }
    var windowSeen by rememberSaveable { mutableStateOf(PumpBtWindow.windowSeenAtOpen(state.pairingStartedAtMs, System.currentTimeMillis())) }
    var lastStep by rememberSaveable { mutableStateOf(step) }
    LaunchedEffect(step) {
        windowSeen = PumpBtWindow.windowSeenAfter(step, windowSeen)
        // a start from the journal page ("Wait for the pump") or a pairing begun: the setup screen shows its step, the
        // journal page does not hide it (critic 02.12); a turned screen (same step) keeps the page
        if (step != lastStep && (step == PumpBtWizardStep.KEY || step == PumpBtWizardStep.PAIRING)) page = PumpBtPage.MAIN
        lastStep = step
    }
    BackHandler(enabled = page != PumpBtPage.MAIN) { page = PumpBtPage.MAIN }
    // a notice of the pairing insurance asked for its page
    val insuranceAsked by ModBtHelper.openInsurance.collectAsStateWithLifecycle()
    LaunchedEffect(insuranceAsked) {
        if (insuranceAsked) {
            page = PumpBtPage.INSURANCE
            ModBtHelper.openInsurance.value = false
        }
    }
    // one clock for the data ages and the wait, moving while the window is on screen (critic G2, C-1)
    val lifecycleOwner = LocalLifecycleOwner.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = System.currentTimeMillis()
                delay(PumpBtWindow.CLOCK_TICK_MS)
            }
        }
    }
    // the window keeps its place while a page of it is open (back from the key page used to land at the top)
    val mainScroll = rememberScrollState()
    val toMain = { page = PumpBtPage.MAIN }
    when {
        page == PumpBtPage.JOURNAL -> JournalPage(step, state, source, controls, journal, actions, toMain)
        page == PumpBtPage.KEYS -> KeysPage(state, actions, toMain)
        page == PumpBtPage.HELP -> HelpPage(toMain)
        page == PumpBtPage.INSURANCE -> ModBtHelperPage(toMain)
        PumpBtWindow.setupScreen(step, windowSeen) -> PumpBtSetupScreen(
            step, state, source, actions,
            onTurnOn = { askOn = true },
            onDone = { windowSeen = true },
            onJournal = { page = PumpBtPage.JOURNAL },
            onKeys = { page = PumpBtPage.KEYS },
            onInsurance = { page = PumpBtPage.INSURANCE },
        )
        else -> MainWindow(
            state, source, controls, settings, pumpNow, now, actions, mainScroll,
            onTurnOn = { askOn = true },
            onPage = { page = it },
        )
    }
    if (askOn) {
        AlertDialog(
            onDismissRequest = { askOn = false },
            title = { Text(stringResource(R.string.mod_pumpbt_permanent_ask_title)) },
            text = { Text(stringResource(R.string.mod_pumpbt_permanent_ask_text)) },
            confirmButton = {
                TextButton(onClick = {
                    askOn = false
                    actions.onPermanent(true)
                }) { Text(stringResource(R.string.mod_pumpbt_permanent_ask_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { askOn = false }) { Text(stringResource(R.string.mod_pumpbt_cancel)) }
            },
        )
    }
}

/** A page of the window: upstream's top bar with the back arrow, the content scrolling under it. */
@Composable
internal fun PumpBtPageScaffold(
    title: String,
    onBack: () -> Unit,
    barActions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    scroll: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        contentWindowInsets = WindowInsets(0.dp),
        topBar = { AppTopBar(title, onBack, actions = barActions) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(scroll)
                .padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 32.dp),
            content = content,
        )
    }
}

/** The window once paired (the source on, or off after "Done"). */
@Composable
private fun MainWindow(
    state: PumpBtUiState,
    source: PumpBtSourceState,
    controls: PumpBtControls,
    settings: PumpBtSettingsState,
    pumpNow: PumpNow?,
    now: Long,
    actions: PumpBtScreenActions,
    scroll: ScrollState,
    onTurnOn: () -> Unit,
    onPage: (PumpBtPage) -> Unit,
) {
    PumpBtPageScaffold(
        title = stringResource(R.string.mod_pumpbt_title),
        onBack = actions.onBack,
        scroll = scroll,
        barActions = {
            IconButton(onClick = { onPage(PumpBtPage.HELP) }) {
                Icon(
                    Symbols.Help,
                    contentDescription = stringResource(R.string.mod_pumpbt_wizard_warnings_title),
                    Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // the urgent things first: they are what to do now
            val front by PumpFrontCall.look.collectAsStateWithLifecycle()
            if (PumpBtWindow.frontCard(source, front)) {
                val look = front ?: FrontLook()
                // build 48: nothing to do while the helper does it
                if (look.byItself) NoticeCard(stringResource(R.string.mod_pumpbt_front_by_itself)) else ForeignServerCard(look, actions)
            }
            if (PumpBtWindow.pairAgainShown(source)) {
                PairingAgainCard(state, source, actions)
            } else if (PumpBtWindow.bondAdvice(source)) {
                BondLostCard(state, source, controls, actions, now)
            }
            Column {
                MasterSwitchCard(
                    title = stringResource(R.string.mod_pumpbt_permanent),
                    subtitle = stringResource(if (source.enabled) R.string.mod_pumpbt_permanent_short else R.string.mod_pumpbt_permanent_off_short),
                    checked = source.enabled,
                    onCheckedChange = { want -> if (want) onTurnOn() else actions.onPermanent(false) },
                    icon = Symbols.SyncFilled,
                    enabled = source.enabled || controls.canTurnOn,
                )
                PumpBtWindow.turnOnHint(state, source)?.let {
                    BtHint(turnOnHintText(it), Modifier.padding(top = 8.dp, start = 4.dp, end = 4.dp))
                }
            }
            if (source.enabled && !source.sensorBluetooth) NoticeCard(stringResource(R.string.mod_pumpbt_sensor_bluetooth_off))
            if (source.memoryLoadFailed) NoticeCard(stringResource(R.string.mod_pumpbt_memory_load_failed))
            // the urgent card already names the deep sleeping apps (build 19)
            if (PumpBtWindow.foreignAppHint(source) && !PumpBtWindow.frontCard(source, front)) {
                NoticeCard(stringResource(R.string.mod_pumpbt_foreign_app_hint))
            }
            for (w in PumpBtWindow.warnings(source.warnings)) NoticeCard(warningText(w))
            PumpBtWindow.card(source)?.let { Column { BackfillSection(it, actions) } }
            DeviceCard(state, source, controls, pumpNow, now, actions)
        }
        SettingsSection(settings, actions)
        // pairing insurance: the Bluetooth helper (shown only when this APK carries it - the `mod` build)
        ModBtHelperSection(onOpen = { onPage(PumpBtPage.INSURANCE) })
        SectionLabel(stringResource(R.string.mod_pumpbt_section_diagnostics))
        val helperCheck = modBtHelperDelayedShown()
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val last = source.link.returns.firstOrNull()
            SettingsItem(
                title = stringResource(R.string.mod_pumpbt_journal_page),
                subtitle = if (last != null) returnedText(last) else stringResource(R.string.mod_pumpbt_journal_page_none),
                icon = Symbols.ListFilled,
                position = CardPosition.TOP,
                onClick = { onPage(PumpBtPage.JOURNAL) },
                trailingContent = { Chevron() },
            )
            SettingsItem(
                title = stringResource(R.string.mod_pumpbt_wizard_key_title),
                subtitle = keyShortText(state),
                icon = Symbols.KeyFilled,
                position = if (helperCheck) CardPosition.MIDDLE else CardPosition.BOTTOM,
                onClick = { onPage(PumpBtPage.KEYS) },
                trailingContent = { Chevron() },
            )
            if (helperCheck) ModBtHelperDelayedItem(CardPosition.BOTTOM)
        }
    }
}

@Composable
internal fun Chevron() {
    Icon(Symbols.ChevronRightFilled, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun keyShortText(state: PumpBtUiState): String = when {
    state.keyLoading -> stringResource(R.string.mod_pumpbt_key_loading)
    state.keyCrc != null -> stringResource(R.string.mod_pumpbt_key_short_loaded)
    else -> stringResource(R.string.mod_pumpbt_key_short_none)
}

@Composable
private fun returnedText(r: PumpBtReturn): String {
    val sec = r.afterMs / 1000
    return stringResource(
        R.string.mod_pumpbt_returned,
        btTime(r.lostAtMs),
        stringResource(R.string.mod_pumpbt_duration, (sec / 60).toInt(), (sec % 60).toInt()),
    )
}

/** The colour of a state line or a notice. */
private enum class BtTone { OK, WAIT, ERROR, PAIRING, NEUTRAL }

/**
 * Background and text colour of a [tone]: green and amber are our own pairs (Material has none), light or dark by the
 * app's surface; red, blue and grey come from the theme.
 */
@Composable
private fun toneColors(tone: BtTone): Pair<Color, Color> {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    return when (tone) {
        BtTone.OK -> if (dark) Color(0xFF1F4A2A) to Color(0xFF9AD7A6) else Color(0xFFCDEFD4) to Color(0xFF2E6B3E)
        BtTone.WAIT -> if (dark) Color(0xFF4A3A00) to Color(0xFFF4C35A) else Color(0xFFFFE4A0) to Color(0xFF6E5200)
        BtTone.ERROR -> scheme.errorContainer to scheme.onErrorContainer
        BtTone.PAIRING -> scheme.primaryContainer to scheme.onPrimaryContainer
        BtTone.NEUTRAL -> scheme.surfaceContainerHighest to scheme.onSurfaceVariant
    }
}

/** The colour of the pump card's state line on the card itself. */
@Composable
private fun toneText(tone: BtTone): Color = when (tone) {
    BtTone.OK, BtTone.WAIT -> toneColors(tone).second
    BtTone.ERROR -> MaterialTheme.colorScheme.error
    BtTone.PAIRING -> MaterialTheme.colorScheme.primary
    BtTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
}

/**
 * The pump card (like upstream's sensor card): "MiniMed pump" with the model and firmware as read (no 740G/780G name:
 * the code has no table of model numbers), the link state as coloured text (connected - green; waiting N min - amber;
 * Bluetooth off, paused, error - red; pairing - blue; not running - grey) and the Bluetooth mark with arcs lit while
 * connected (no signal level: not read); what to do while waiting; the pump's numbers as a table - faded while not
 * connected ([PumpBtWindow.valuesFaded]); "Read" and "Pair again".
 */
@Composable
private fun DeviceCard(
    state: PumpBtUiState,
    source: PumpBtSourceState,
    controls: PumpBtControls,
    pump: PumpNow?,
    now: Long,
    actions: PumpBtScreenActions,
) {
    val status = PumpBtWindow.linkStatus(state, source)
    var askPair by rememberSaveable { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.mod_pumpbt_device_name),
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
                val v = source.link.values
                val model = listOfNotNull(v.model, v.firmware).joinToString(" · ")
                if (model.isNotEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color.Transparent,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    ) {
                        Text(
                            model,
                            Modifier.padding(horizontal = 7.dp, vertical = 1.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
            val (text, tone) = statusLine(status, state, source, now)
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    color = toneText(tone),
                )
                LinkPill(status == PumpBtLinkStatus.CONNECTED)
            }
            when (status) {
                PumpBtLinkStatus.WAITING -> {
                    CardHint(stringResource(R.string.mod_pumpbt_link_waiting_hint))
                    // build 15: the pump came only after 4 min and the person removed the pairing
                    if (source.enabled) CardHint(stringResource(R.string.mod_pumpbt_link_keep_bond))
                }
                PumpBtLinkStatus.BLUETOOTH_OFF -> CardHint(stringResource(R.string.mod_pumpbt_link_bluetooth_off))
                PumpBtLinkStatus.ERROR -> Text(
                    stringResource(R.string.mod_pumpbt_link_error, source.link.error ?: "—"),
                    Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                // PAUSED - the urgent card above says it; PAIRING - the pairing card above
                else -> {}
            }
            if (pump != null) {
                PumpTable(pump, source.link.values, now, PumpBtWindow.valuesFaded(status))
            } else {
                CardHint(stringResource(R.string.mod_carelink_data_none))
            }
            Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = actions.onReadAgain, enabled = controls.canReadAgain, modifier = Modifier.weight(1f)) {
                    Icon(Symbols.RefreshFilled, contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.mod_pumpbt_read_now), maxLines = 1)
                }
                FilledTonalButton(
                    onClick = { if (PumpBtWindow.pairAgainAsks(source)) askPair = true else actions.onStartPairing() },
                    enabled = controls.canPairAgain,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                ) {
                    Icon(Symbols.LinkFilled, contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.mod_pumpbt_pair_again), maxLines = 1)
                }
            }
        }
    }
    if (askPair) {
        AlertDialog(
            onDismissRequest = { askPair = false },
            title = { Text(stringResource(R.string.mod_pumpbt_pair_again)) },
            text = { Text(stringResource(R.string.mod_pumpbt_pair_again_ask)) },
            confirmButton = {
                TextButton(onClick = {
                    askPair = false
                    actions.onStartPairing()
                }) { Text(stringResource(R.string.mod_pumpbt_pair_again)) }
            },
            dismissButton = {
                TextButton(onClick = { askPair = false }) { Text(stringResource(R.string.mod_pumpbt_cancel)) }
            },
        )
    }
}

@Composable
private fun CardHint(text: String) {
    Text(
        text,
        Modifier.padding(top = 8.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun statusLine(status: PumpBtLinkStatus, state: PumpBtUiState, source: PumpBtSourceState, now: Long): Pair<String, BtTone> =
    when (status) {
        PumpBtLinkStatus.CONNECTED -> stringResource(R.string.mod_pumpbt_chip_connected) to BtTone.OK
        PumpBtLinkStatus.WAITING -> {
            val since = PumpBtWindow.waitShownSince(source.waitingSinceMs, state.bluetoothBackAtMs)
            val min = since?.let { PumpBtWindow.waitingMinutes(it, now) } ?: 0
            stringResource(R.string.mod_pumpbt_status_waiting, min) to BtTone.WAIT
        }
        PumpBtLinkStatus.BLUETOOTH_OFF -> stringResource(R.string.mod_pumpbt_chip_bluetooth_off) to BtTone.ERROR
        PumpBtLinkStatus.PAUSED -> stringResource(R.string.mod_pumpbt_chip_paused) to BtTone.ERROR
        PumpBtLinkStatus.PAIRING -> stringResource(R.string.mod_pumpbt_chip_pairing) to BtTone.PAIRING
        PumpBtLinkStatus.ERROR -> stringResource(R.string.mod_pumpbt_chip_error) to BtTone.ERROR
        PumpBtLinkStatus.OFF -> stringResource(R.string.mod_pumpbt_chip_off) to BtTone.NEUTRAL
    }

/** The Bluetooth mark of the pump card: the glyph and three arcs, lit while the pump is connected. */
@Composable
private fun LinkPill(lit: Boolean) {
    val label = stringResource(R.string.mod_pumpbt_link_shown)
    Surface(
        Modifier.semantics { contentDescription = label },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (lit) Symbols.BluetoothConnectedFilled else Symbols.BluetoothFilled,
                contentDescription = null,
                Modifier.size(16.dp),
                tint = if (lit) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(2.dp))
            LinkWaves(lit)
        }
    }
}

/** One row of the pump card's table: a [value] with its [unit], an optional [note] after it. */
private class PumpRow(val label: String, val value: String, val unit: String = "", val note: String? = null)

/**
 * The pump's numbers from the kept snapshot (`pump.json`: what the status bar and the watch show) as a table: when
 * read (time and age); active insulin - "as on the pump": the phone's computed number ([ModIobNow], what the always-on
 * display, the widget and the watch show, with the pump's last reading time once it is old), else the snapshot's by
 * [PumpBtWindow.iobShown] (older than 30 min - no number); "by the app's insulin": always the pump's own number (the
 * snapshot's) and under it the journal's on a row of its own "by the app" (02.12); reservoir in units (no percent over Bluetooth - window
 * decision 6), battery, basal or "delivery stopped"; a temporary basal only while it runs, the one the snapshot cannot
 * give a value for (another IDD type) - "running, type N" from the link's values.
 */
@Composable
private fun PumpTable(pump: PumpNow, values: PumpBtValues, now: Long, faded: Boolean) {
    val units = stringResource(R.string.mod_pumpbt_unit_units)
    val rows = ArrayList<PumpRow>(6)
    rows += PumpRow(stringResource(R.string.mod_pumpbt_row_read), btClock(pump.dataAtMs), note = btAge(now, pump.dataAtMs))
    val iobLabel = stringResource(R.string.mod_pumpbt_iob)
    val (iobMode, computed) = remember(now, pump.dataAtMs) {
        // read once: the mode and the number of the same moment
        val inputs = ModIobNow.inputs
        inputs?.mode to inputs?.let { ModIobNow.at(it, now) }
    }
    if (computed != null && iobMode != ModIobMode.APP) {
        rows += PumpRow(iobLabel, btUnits(computed.units), units, note = if (computed.stale) btClock(computed.lastReadAtMs) else null)
    } else {
        // the pump's own number; "by the app's insulin" - the journal's number on a row of its own under it (02.12)
        PumpBtWindow.iobShown(pump, now)?.let { iob ->
            rows += when {
                iob.units == null -> PumpRow(iobLabel, stringResource(R.string.mod_pumpbt_iob_old, btAge(now, iob.atMs)))
                iob.ownAge -> PumpRow(iobLabel, btUnits(iob.units), units, note = btAge(now, iob.atMs))
                else -> PumpRow(iobLabel, btUnits(iob.units), units)
            }
        }
        if (computed != null) {
            rows += PumpRow(
                stringResource(R.string.mod_pumpbt_iob_app), btUnits(computed.units), units,
                note = if (computed.stale) btClock(computed.lastReadAtMs) else null,
            )
        }
    }
    pump.reservoirUnits?.let { rows += PumpRow(stringResource(R.string.mod_pumpbt_reservoir), btUnits(it), units) }
    pump.batteryPercent?.let { rows += PumpRow(stringResource(R.string.mod_pumpbt_battery), "$it", "%") }
    if (pump.suspended == true) {
        rows += PumpRow(stringResource(R.string.mod_pumpbt_basal_now), stringResource(R.string.mod_pumpbt_delivery_stopped))
    } else {
        pump.basalRate?.let {
            rows += PumpRow(stringResource(R.string.mod_pumpbt_basal_now), btUnits(it), stringResource(R.string.mod_pumpbt_unit_units_per_hour))
        }
    }
    val tempPercent = pump.tempBasal?.percent
    val tempRate = pump.tempBasal?.rate
    val tempLeft = pump.tempBasal?.minutesLeft
    val tempText = when {
        tempPercent != null -> tempValue(stringResource(R.string.mod_pumpbt_percent, tempPercent), tempLeft)
        tempRate != null -> tempValue(stringResource(R.string.mod_pumpbt_units_per_hour, btUnits(tempRate)), tempLeft)
        values.tempBasalType != null -> stringResource(R.string.mod_pumpbt_temp_basal_type, "0x%02X".format(values.tempBasalType))
        else -> null
    }
    tempText?.let { rows += PumpRow(stringResource(R.string.mod_pumpbt_temp_basal), it) }
    Column(
        Modifier.padding(top = 12.dp).alpha(if (faded) 0.55f else 1f),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (r in rows) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    r.label,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
                Text(rowValue(r), textAlign = TextAlign.End, style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

/** "1,35 U", "12:03 · 2 min ago": the number in the title style, the unit and the note quieter. */
@Composable
private fun rowValue(r: PumpRow): AnnotatedString {
    val quiet = SpanStyle(
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = FontWeight.Normal,
        fontSize = MaterialTheme.typography.bodySmall.fontSize,
    )
    return buildAnnotatedString {
        append(r.value)
        if (r.unit.isNotEmpty()) withStyle(quiet) { append(" " + r.unit) }
        r.note?.let { withStyle(quiet) { append(" · $it") } }
    }
}

/** A notice: amber with a warning mark - seen, but not alarming. */
@Composable
private fun NoticeCard(text: String) {
    val (bg, fg) = toneColors(BtTone.WAIT)
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = bg, contentColor = fg) {
        Row(Modifier.padding(14.dp)) {
            Icon(Symbols.WarningFilled, contentDescription = null, Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** The urgent red card: a warning mark, its title, the text with the first sentence bold, a red main button. */
@Composable
private fun UrgentCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Symbols.WarningFilled, contentDescription = null, Modifier.size(24.dp))
                Spacer(Modifier.width(10.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            content()
        }
    }
}

/** The first sentence bold: what is at stake comes first. */
private fun firstSentenceBold(text: String): AnnotatedString {
    val cut = text.indexOf(". ")
    if (cut <= 0) return AnnotatedString(text)
    return buildAnnotatedString {
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(text.substring(0, cut + 1)) }
        append(text.substring(cut + 1))
    }
}

@Composable
private fun UrgentButton(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
        ),
    ) { Text(text) }
}

/**
 * "Turn Bluetooth off and on now" (build 17, texts of build 19): another app's Bluetooth server lies in front of ours,
 * the paired pump is not called - but it may still connect any minute (the phone's own connectable advertisement, 28.11)
 * and the phone would erase the pairing, so the card says that honestly. Bluetooth settings (off and on clears it), or -
 * after a warning - call the pump anyway. At the top of the window: it is the first thing to do.
 * Build 48: the same words and button as the notification ([PumpFrontCall.look]) - the Bluetooth helper restarts it when
 * it is there, and after restarts that did not help the other app has to be stopped first.
 */
@Composable
private fun ForeignServerCard(look: FrontLook, actions: PumpBtScreenActions) {
    var ask by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    UrgentCard(stringResource(if (look.notHelped) R.string.mod_pumpbt_front_failed_title else R.string.mod_pumpbt_front_title)) {
        Text(
            firstSentenceBold(stringResource(if (look.notHelped) PumpBtNotifier.frontFailedText(look) else R.string.mod_pumpbt_front_text)),
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(4.dp))
        if (look.canRestart) {
            UrgentButton(
                stringResource(if (look.restarting) R.string.mod_pumpbt_front_restarting else R.string.mod_pumpbt_notify_front_restart),
                { PumpFrontCall.restartPressed(context) },
                enabled = !look.restarting,
            )
        } else {
            UrgentButton(stringResource(R.string.mod_pumpbt_front_settings), actions.onBluetoothSettings)
        }
        TextButton(
            onClick = { ask = true },
            modifier = Modifier.align(Alignment.CenterHorizontally),
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer),
        ) { Text(stringResource(R.string.mod_pumpbt_front_anyway)) }
    }
    if (ask) {
        AlertDialog(
            onDismissRequest = { ask = false },
            title = { Text(stringResource(R.string.mod_pumpbt_front_anyway)) },
            text = { Text(stringResource(R.string.mod_pumpbt_front_anyway_ask)) },
            confirmButton = {
                TextButton(onClick = {
                    ask = false
                    actions.onAcceptFront()
                }) { Text(stringResource(R.string.mod_pumpbt_front_anyway_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { ask = false }) { Text(stringResource(R.string.mod_pumpbt_cancel)) }
            },
        )
    }
}

@Composable
internal fun turnOnHintText(hint: PumpBtTurnOnHint): String = when (hint) {
    PumpBtTurnOnHint.NO_BLUETOOTH -> stringResource(R.string.mod_pumpbt_permanent_needs_bluetooth)
    PumpBtTurnOnHint.BLUETOOTH_OFF -> stringResource(R.string.mod_pumpbt_permanent_needs_bluetooth_on)
    PumpBtTurnOnHint.NO_ADVERTISING -> stringResource(R.string.mod_pumpbt_permanent_needs_advertising)
    PumpBtTurnOnHint.NO_KEY -> stringResource(R.string.mod_pumpbt_permanent_needs_key)
    PumpBtTurnOnHint.PAIRING -> stringResource(R.string.mod_pumpbt_permanent_wait_pairing)
}

/**
 * "The phone forgot the pump" (BOND_LOST, journal 14): what to do and the pairing button (not pressable during a
 * pairing). Build 17: first why it went (Android removed it after the pump hung on another app's server; build 24: or,
 * with our services the first ones, after the pump's check of the phone did not finish in 30 s) or, while another
 * app's server lies in front, to turn Bluetooth off and on before pairing.
 */
@Composable
private fun BondLostCard(state: PumpBtUiState, source: PumpBtSourceState, controls: PumpBtControls, actions: PumpBtScreenActions, now: Long) {
    UrgentCard(stringResource(R.string.mod_pumpbt_bond_lost_title)) {
        if (PumpBtWindow.heldBondLoss(source, now)) {
            val why = if (source.link.heldBondLossOurFirst) R.string.mod_pumpbt_bond_lost_slow else R.string.mod_pumpbt_bond_lost_held
            Text(firstSentenceBold(stringResource(why)), style = MaterialTheme.typography.bodyMedium)
        } else if (source.link.front != null) {
            Text(stringResource(R.string.mod_pumpbt_front_pairing), style = MaterialTheme.typography.bodyMedium)
        }
        Text(stringResource(R.string.mod_pumpbt_bond_lost_text, state.advertisedName), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(4.dp))
        UrgentButton(stringResource(R.string.mod_pumpbt_pair_again), actions.onStartPairing, enabled = controls.canPair)
    }
}

/** The shown list of the card in the window's saved state (a turned screen keeps what the person was reading). */
private val shownSaver = listSaver<List<BackfillItem>, Any>(
    save = { PumpBtWindow.packItems(it) },
    restore = { PumpBtWindow.unpackItems(it) },
)

/**
 * The first catch-up card (decision 5): "Write" passes the keys of exactly the list shown. The shown list stays while
 * the person reads it; a new list from the source is shown only after "Show the new list" (critic B2b, C3). An answer
 * the source did not take is said, not left silent.
 */
@Composable
private fun BackfillSection(card: BackfillCard, actions: PumpBtScreenActions) {
    SectionLabel(stringResource(R.string.mod_pumpbt_section_backfill), topPadding = 4.dp)
    val current = remember(card) { PumpBtWindow.cardItems(card) }
    var shown by rememberSaveable(stateSaver = shownSaver) { mutableStateOf(current) }
    // the press waiting for the source: when (wall clock), and the keys "Write" passed (null - "Do not write old ones")
    var pendingAt by rememberSaveable { mutableStateOf<Long?>(null) }
    var pendingWrite by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var note by rememberSaveable { mutableStateOf<PumpBtAnswer?>(null) }
    var askDecline by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(pendingAt, current) {
        while (true) {
            val at = pendingAt ?: break
            val answer = PumpBtWindow.answer(at, pendingWrite, current, System.currentTimeMillis())
            if (answer == PumpBtAnswer.WAITING) {
                delay((at + PumpBtWindow.ANSWER_WAIT_MS - System.currentTimeMillis()).coerceAtLeast(100L))
                continue
            }
            note = answer
            pendingAt = null
            pendingWrite = null
        }
    }
    val answer = if (pendingAt != null) PumpBtAnswer.WAITING else PumpBtAnswer.NONE
    val changed = PumpBtWindow.listChanged(shown, current)
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BtBody(stringResource(R.string.mod_pumpbt_backfill_found, card.bolusesBefore, card.mealsBefore))
                BtBody(stringResource(R.string.mod_pumpbt_backfill_in_journal, card.alreadyInJournal))
                if (shown.isEmpty()) {
                    BtBody(stringResource(R.string.mod_pumpbt_backfill_nothing))
                } else {
                    BtBody(stringResource(R.string.mod_pumpbt_backfill_to_write, shown.size))
                    Column(Modifier.padding(start = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        for (item in shown) {
                            val amounts = listOfNotNull(
                                item.units?.let { stringResource(R.string.mod_pumpbt_units, btUnits(it)) },
                                item.grams?.let { stringResource(R.string.mod_pumpbt_grams, btUnits(it)) },
                            )
                            Text(
                                (listOf(btDateTime(item.atMs)) + amounts).joinToString("  "),
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
                if (card.oldNotFound > 0) BtBody(stringResource(R.string.mod_pumpbt_backfill_old_not_found, card.oldNotFound))
                if (card.mealsNotWritten > 0) BtBody(stringResource(R.string.mod_pumpbt_backfill_meals_not_written, card.mealsNotWritten))
                BtHint(stringResource(R.string.mod_pumpbt_backfill_hint))
            }
            if (note == PumpBtAnswer.REJECTED) BtWarning(stringResource(R.string.mod_pumpbt_backfill_rejected))
            if (note == PumpBtAnswer.NOT_TAKEN) BtWarning(stringResource(R.string.mod_pumpbt_backfill_not_taken))
            if (changed) {
                BtWarning(stringResource(R.string.mod_pumpbt_backfill_changed))
                Spacer(Modifier.padding(top = 4.dp))
                OutlinedButton(onClick = {
                    shown = current
                    note = null
                }) { Text(stringResource(R.string.mod_pumpbt_backfill_show_new)) }
            }
            Spacer(Modifier.padding(top = 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val keys = PumpBtWindow.shownKeys(shown)
                        note = null
                        pendingWrite = ArrayList(keys)
                        pendingAt = System.currentTimeMillis()
                        actions.onWriteBackfill(keys)
                    },
                    enabled = PumpBtWindow.canWrite(shown, current, answer),
                ) { Text(stringResource(R.string.mod_pumpbt_backfill_write)) }
                OutlinedButton(onClick = { askDecline = true }, enabled = answer != PumpBtAnswer.WAITING) {
                    Text(stringResource(R.string.mod_pumpbt_backfill_decline))
                }
            }
        }
    }
    if (askDecline) {
        AlertDialog(
            onDismissRequest = { askDecline = false },
            title = { Text(stringResource(R.string.mod_pumpbt_backfill_decline_title)) },
            text = { Text(stringResource(R.string.mod_pumpbt_backfill_decline_text)) },
            confirmButton = {
                TextButton(onClick = {
                    askDecline = false
                    note = null
                    pendingWrite = null
                    pendingAt = System.currentTimeMillis()
                    actions.onDeclineBackfill()
                }) { Text(stringResource(R.string.mod_pumpbt_backfill_decline)) }
            },
            dismissButton = {
                TextButton(onClick = { askDecline = false }) { Text(stringResource(R.string.mod_pumpbt_cancel)) }
            },
        )
    }
}

@Composable
private fun warningText(w: PumpWarning): String = when (w) {
    PumpWarning.CLOCK_DRIFT -> stringResource(R.string.mod_pumpbt_warning_clock_drift)
    PumpWarning.FUTURE_EVENT -> stringResource(R.string.mod_pumpbt_warning_future)
    PumpWarning.NO_RESULT_BOLUS -> stringResource(R.string.mod_pumpbt_warning_no_result)
    PumpWarning.HELD_BOLUS -> stringResource(R.string.mod_pumpbt_warning_held)
    PumpWarning.UNPAIRED_MEAL -> stringResource(R.string.mod_pumpbt_warning_unpaired_meal)
}

/** The warnings before the first pairing under the window's "?" (the same rows; nothing written). */
@Composable
private fun HelpPage(onBack: () -> Unit) {
    PumpBtPageScaffold(stringResource(R.string.mod_pumpbt_wizard_warnings_title), onBack) {
        Text(
            stringResource(R.string.mod_pumpbt_wiz_warnings_sub),
            Modifier.padding(start = 4.dp, bottom = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        WarningRows()
    }
}

/**
 * The key database page: loaded (CRC) or not, the last failure, "Download key database" and "Load from file" (the
 * wizard downloads it by itself).
 */
@Composable
private fun KeysPage(state: PumpBtUiState, actions: PumpBtScreenActions, onBack: () -> Unit) {
    PumpBtPageScaffold(stringResource(R.string.mod_pumpbt_wizard_key_title), onBack) {
        val crc = state.keyCrc
        val line = when {
            state.keyLoading -> stringResource(R.string.mod_pumpbt_key_loading)
            crc != null -> stringResource(R.string.mod_pumpbt_key_loaded, crc)
            else -> stringResource(R.string.mod_pumpbt_key_not_loaded)
        }
        SettingsItem(title = line, icon = Symbols.KeyFilled, iconTint = MaterialTheme.colorScheme.primary, position = CardPosition.SINGLE)
        keyFailureText(state)?.let { BtWarning(it) }
        Spacer(Modifier.height(16.dp))
        Button(onClick = actions.onDownloadKey, enabled = !state.keyLoading, modifier = Modifier.fillMaxWidth()) {
            Icon(Symbols.DownloadFilled, contentDescription = null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.mod_pumpbt_download_key))
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = actions.onLoadKeyFile, enabled = !state.keyLoading, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.mod_pumpbt_load_key_file))
        }
        BtHint(stringResource(R.string.mod_pumpbt_key_needs_internet), Modifier.padding(top = 12.dp, start = 4.dp, end = 4.dp))
    }
}

/**
 * The link journal page: the status card (like upstream's Nightscout status: the stage, the name on the pump, the last
 * problem, the last returns, the journal data and counters), the link's own buttons by [PumpBtControls] (the trial's
 * "Wait for the pump" and "Stop" with the source off, "Cancel pairing", "Read again"), the values the link read without
 * repeating the pump card (model, firmware, serial number, the last history records), the detailed journal, Share,
 * Clear, and the journal's last lines at the bottom, newest first.
 */
@Composable
private fun JournalPage(
    step: PumpBtWizardStep,
    state: PumpBtUiState,
    source: PumpBtSourceState,
    controls: PumpBtControls,
    lines: List<String>,
    actions: PumpBtScreenActions,
    onBack: () -> Unit,
) {
    PumpBtPageScaffold(stringResource(R.string.mod_pumpbt_journal_page), onBack) {
        StatusCard(state, source)
        // before the warnings are accepted nothing starts a link (decision 14)
        if (step != PumpBtWizardStep.WARNINGS) LinkButtons(controls, actions)
        ValuesSection(source.link.values)
        // the journal's switch, Share and Clear write the link state: not before the warnings (critic G2, N-2)
        if (step != PumpBtWizardStep.WARNINGS) JournalSection(lines, source, actions)
    }
}

/** The status card of the journal page. */
@Composable
private fun StatusCard(state: PumpBtUiState, source: PumpBtSourceState) {
    val link = source.link
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.mod_pumpbt_status), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.mod_pumpbt_stage, stageText(link.stage, link)), style = MaterialTheme.typography.titleMedium)
            val rows = ArrayList<String>(16)
            if (state.advertisedName.isNotEmpty()) rows += stringResource(R.string.mod_pumpbt_name_on_pump, state.advertisedName)
            link.lastProblem?.let { problem ->
                rows += stringResource(R.string.mod_pumpbt_last_problem, listOfNotNull(link.lastProblemAtMs?.let(::btTime), problem).joinToString(" "))
            }
            link.furthestStage?.let { rows += stringResource(R.string.mod_pumpbt_furthest_stage, stageText(it, link)) }
            if (link.returns.isNotEmpty()) {
                rows += stringResource(R.string.mod_pumpbt_returns_title)
                for (r in link.returns) rows += returnedText(r)
            }
            if (PumpBtWindow.dataShown(source)) rows += dataRows(source)
            for (r in rows) StatusLine(r)
            if (link.stage == PumpBtStage.LOST) StatusLine(stringResource(R.string.mod_pumpbt_lost_hint))
        }
    }
}

@Composable
private fun StatusLine(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The source's status: last reading and what the journal did with it, the history memory, counters. */
@Composable
private fun dataRows(source: PumpBtSourceState): List<String> {
    val rows = ArrayList<String>(10)
    val at = source.lastCycleAtMs
    rows += if (at == null) {
        stringResource(R.string.mod_pumpbt_last_reading_none)
    } else {
        val outcome = when {
            !source.enabled -> null
            source.lastCycleNoSerial -> stringResource(R.string.mod_pumpbt_outcome_no_serial)
            source.lastIntake == IntakeOutcome.WRITTEN -> stringResource(R.string.mod_pumpbt_outcome_written)
            source.lastIntake == IntakeOutcome.SKIPPED -> stringResource(R.string.mod_pumpbt_outcome_skipped)
            source.lastIntake == IntakeOutcome.FAILED -> stringResource(R.string.mod_pumpbt_outcome_failed)
            else -> null
        }
        if (outcome == null) stringResource(R.string.mod_pumpbt_last_reading, btDateTimeSeconds(at))
        else stringResource(R.string.mod_pumpbt_last_reading_outcome, btDateTimeSeconds(at), outcome)
    }
    if (source.records > 0) rows += stringResource(R.string.mod_pumpbt_records_saved, source.records)
    if (source.enabled && source.backfill == BackfillState.NOT_READY) rows += stringResource(R.string.mod_pumpbt_first_read_pending)
    for ((count, n) in PumpBtWindow.counts(source.counters)) rows += countText(count, n)
    return rows
}

@Composable
private fun countText(count: PumpBtCount, n: Long): String = when (count) {
    PumpBtCount.UNPARSED -> stringResource(R.string.mod_pumpbt_count_unparsed, n)
    PumpBtCount.GAPS -> stringResource(R.string.mod_pumpbt_count_gaps, n)
    PumpBtCount.UNPAIRED_MEALS -> stringResource(R.string.mod_pumpbt_count_unpaired_meals, n)
    PumpBtCount.NO_RESULT -> stringResource(R.string.mod_pumpbt_count_no_result, n)
    PumpBtCount.FUTURE -> stringResource(R.string.mod_pumpbt_count_future, n)
    PumpBtCount.HELD -> stringResource(R.string.mod_pumpbt_count_held, n)
    PumpBtCount.UNDATED -> stringResource(R.string.mod_pumpbt_count_undated, n)
}

/** The link's own buttons on the journal page, by [PumpBtControls] as before. */
@Composable
private fun LinkButtons(controls: PumpBtControls, actions: PumpBtScreenActions) {
    Spacer(Modifier.height(12.dp))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (controls.trialButtons) {
            OutlinedButton(onClick = actions.onWaitForPump, enabled = controls.canStart, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.mod_pumpbt_wait))
            }
            BtHint(stringResource(R.string.mod_pumpbt_wait_hint))
        } else {
            // the watchdog would start a stopped link again: the link stops only with permanent operation off
            BtHint(stringResource(R.string.mod_pumpbt_stop_by_switch))
        }
        if (controls.canCancelPairing) {
            OutlinedButton(onClick = actions.onCancelPairing, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.mod_pumpbt_cancel_pairing))
            }
            BtHint(stringResource(R.string.mod_pumpbt_cancel_pairing_hint))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (controls.trialButtons) {
                OutlinedButton(onClick = actions.onStop, enabled = controls.canStop) { Text(stringResource(R.string.mod_pumpbt_stop)) }
            }
            OutlinedButton(onClick = actions.onReadAgain, enabled = controls.canReadAgain) { Text(stringResource(R.string.mod_pumpbt_read_again)) }
        }
    }
}

/** A temporary basal's value, with the minutes left only when the pump gave them (critic G2, N-6). */
@Composable
private fun tempValue(value: String, minutesLeft: Int?): String =
    if (minutesLeft == null || minutesLeft < 0) value else stringResource(R.string.mod_pumpbt_temp_basal_value, value, minutesLeft)

@Composable
internal fun keyFailureText(state: PumpBtUiState): String? = when (state.keyFailure) {
    null -> null
    PumpBtKey.Failure.NO_NETWORK -> stringResource(R.string.mod_pumpbt_key_error_network)
    PumpBtKey.Failure.HTTP -> stringResource(R.string.mod_pumpbt_key_error_http, state.keyFailureCode)
    PumpBtKey.Failure.NOT_FOUND -> stringResource(R.string.mod_pumpbt_key_error_not_found)
    PumpBtKey.Failure.CRC -> stringResource(R.string.mod_pumpbt_key_error_crc)
    PumpBtKey.Failure.WRONG_TYPE -> stringResource(R.string.mod_pumpbt_key_error_wrong_type)
    PumpBtKey.Failure.FILE_NOT_READ -> stringResource(R.string.mod_pumpbt_key_error_file)
}

@Composable
private fun stageText(stage: PumpBtStage, link: PumpBtLinkState): String = when (stage) {
    PumpBtStage.NOT_STARTED -> stringResource(R.string.mod_pumpbt_stage_not_started)
    PumpBtStage.ADVERTISING_PAIR -> stringResource(R.string.mod_pumpbt_stage_advertising)
    PumpBtStage.WAITING -> stringResource(R.string.mod_pumpbt_stage_waiting)
    PumpBtStage.PUMP_CONNECTED -> stringResource(R.string.mod_pumpbt_stage_connected)
    PumpBtStage.PAIRING -> stringResource(R.string.mod_pumpbt_stage_pairing)
    PumpBtStage.HANDSHAKE -> stringResource(R.string.mod_pumpbt_stage_handshake)
    PumpBtStage.READING -> stringResource(R.string.mod_pumpbt_stage_reading)
    PumpBtStage.DATA_READ -> stringResource(R.string.mod_pumpbt_stage_data_read)
    PumpBtStage.LOST -> stringResource(R.string.mod_pumpbt_stage_lost, link.lostAtMs?.let(::btTime) ?: "—")
    PumpBtStage.ERROR -> stringResource(R.string.mod_pumpbt_stage_error, link.error ?: "—")
    PumpBtStage.STOPPED -> stringResource(R.string.mod_pumpbt_stage_stopped)
}

/**
 * What the link read (process memory) and the pump card does not show: model, firmware, serial number, the last
 * history records.
 */
@Composable
private fun ValuesSection(v: PumpBtValues) {
    val none = stringResource(R.string.mod_pumpbt_not_read)
    SectionLabel(stringResource(R.string.mod_pumpbt_section_values, v.readAtMs?.let(::btTime) ?: none))
    val rows = listOf(
        stringResource(R.string.mod_pumpbt_model) to (v.model ?: none),
        stringResource(R.string.mod_pumpbt_firmware) to (v.firmware ?: none),
        stringResource(R.string.mod_pumpbt_serial) to (v.serial ?: none),
    )
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        rows.forEachIndexed { i, (title, value) ->
            SettingsItem(title = title, subtitle = value, position = btPosition(i, rows.size))
        }
    }
    Spacer(Modifier.padding(top = 12.dp))
    Text(stringResource(R.string.mod_pumpbt_history), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
    if (v.history.isEmpty()) {
        Text(none, style = MaterialTheme.typography.bodyMedium)
    } else {
        Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (h in v.history) {
                Text(
                    listOf(h.timeMs?.let(::btDateTime) ?: none, h.kind, h.value).filter { it.isNotEmpty() }.joinToString("  "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun JournalSection(lines: List<String>, source: PumpBtSourceState, actions: PumpBtScreenActions) {
    SectionLabel(stringResource(R.string.mod_pumpbt_section_journal))
    // decision 13: the detailed journal, off by default; a warning when shared while the file holds detailed lines
    SettingsSwitchItem(
        title = stringResource(R.string.mod_pumpbt_verbose),
        subtitle = stringResource(R.string.mod_pumpbt_verbose_hint),
        checked = source.verbose,
        onCheckedChange = actions.onVerbose,
        icon = Symbols.BugReportFilled,
    )
    var askClear by rememberSaveable { mutableStateOf(false) }
    var askShare by rememberSaveable { mutableStateOf(false) }
    Spacer(Modifier.height(12.dp))
    FilledTonalButton(
        onClick = { if (PumpBtWindow.shareWarning(source)) askShare = true else actions.onShareJournal() },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Symbols.ShareFilled, contentDescription = null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.mod_pumpbt_share_journal))
    }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = { askClear = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.mod_pumpbt_clear_journal)) }
    Spacer(Modifier.height(12.dp))
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            if (lines.isEmpty()) {
                Text(stringResource(R.string.mod_pumpbt_journal_empty), style = MaterialTheme.typography.bodyMedium)
            } else {
                // newest first, as in the mock-up: what just happened sits right under the buttons
                for (line in lines.asReversed()) {
                    Text(line, fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (askShare) {
        AlertDialog(
            onDismissRequest = { askShare = false },
            title = { Text(stringResource(R.string.mod_pumpbt_share_verbose_title)) },
            text = { Text(stringResource(R.string.mod_pumpbt_share_verbose_text)) },
            confirmButton = {
                TextButton(onClick = {
                    askShare = false
                    actions.onShareJournal()
                }) { Text(stringResource(R.string.mod_pumpbt_share_verbose_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { askShare = false }) { Text(stringResource(R.string.mod_pumpbt_cancel)) }
            },
        )
    }
    // the journal is the only record of the link: clearing only after a confirmation
    if (askClear) {
        AlertDialog(
            onDismissRequest = { askClear = false },
            title = { Text(stringResource(R.string.mod_pumpbt_clear_title)) },
            text = { Text(stringResource(R.string.mod_pumpbt_clear_text)) },
            confirmButton = {
                TextButton(onClick = {
                    askClear = false
                    actions.onClearJournal()
                }) { Text(stringResource(R.string.mod_pumpbt_clear_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { askClear = false }) { Text(stringResource(R.string.mod_pumpbt_cancel)) }
            },
        )
    }
}

// MARK: - Helpers of the window's sections

@Composable
internal fun BtHint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun BtBody(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
internal fun BtWarning(text: String) {
    Text(text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
}

internal fun btPosition(i: Int, n: Int): CardPosition = when {
    n == 1 -> CardPosition.SINGLE
    i == 0 -> CardPosition.TOP
    i == n - 1 -> CardPosition.BOTTOM
    else -> CardPosition.MIDDLE
}

private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss")
private val clockFormat = DateTimeFormatter.ofPattern("HH:mm")
private val dateTimeFormat = DateTimeFormatter.ofPattern("dd.MM HH:mm")
private val dateTimeSecondsFormat = DateTimeFormatter.ofPattern("dd.MM HH:mm:ss")

private fun btTime(ms: Long): String = timeFormat.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

private fun btClock(ms: Long): String = clockFormat.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

private fun btDateTime(ms: Long): String = dateTimeFormat.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

private fun btDateTimeSeconds(ms: Long): String = dateTimeSecondsFormat.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

/** 1.25 - "1.25", 150.0 - "150"; the phone's decimal mark. */
internal fun btUnits(v: Double): String = DecimalFormat("0.##").format(v)

/** "just now", "12 min ago", "2 h 5 min ago", "over a day ago". */
@Composable
private fun btAge(nowMs: Long, atMs: Long): String {
    val min = ((nowMs - atMs).coerceAtLeast(0L) / 60_000L).toInt()
    return when {
        min < 1 -> stringResource(R.string.mod_carelink_age_now)
        min < 60 -> stringResource(R.string.mod_carelink_age_min, min)
        min < 24 * 60 -> stringResource(R.string.mod_carelink_age_hours, min / 60, min % 60)
        else -> stringResource(R.string.mod_carelink_age_day)
    }
}
