package tk.glucodata.mod.snooze

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.launch
import tk.glucodata.R

private val ITEM_HEIGHT = 44.dp
private const val VISIBLE_ITEMS = 5

/**
 * JugglucoNGmod, alert pause: the window's drawing (state and actions from [ModSnoozeActivity]). A sheet at the bottom:
 * the wheel of durations with "until 14:30" under it, the red line for a long pause of the lows, three buttons, then
 * what is on pause now with "Turn on". A tap outside the sheet closes it.
 */
@Composable
fun ModSnoozeScreen(state: ModSnoozeState, actions: ModSnoozeActions) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.4f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { actions.onClose() },
    ) {
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                // the sheet keeps its taps: only the dim area outside closes
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(width = 32.dp, height = 4.dp)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), RoundedCornerShape(2.dp)),
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    stringResource(R.string.mod_snooze_title),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.mod_snooze_how_long),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
                Spacer(Modifier.height(8.dp))
                Wheel(state, actions)
                Text(
                    actions.untilText(state.index, state.now),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                // one red line at a time: with the lows already on a long pause the state's line says it
                (if (state.lowNow == null) actions.lowWarning(state.index, state.now) else null)?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    PauseButton(R.string.mod_snooze_pause_low, Modifier.weight(1f)) { actions.onPause(PauseGroup.LOW) }
                    PauseButton(R.string.mod_snooze_pause_high, Modifier.weight(1f)) { actions.onPause(PauseGroup.HIGH) }
                    PauseButton(R.string.mod_snooze_pause_all, Modifier.weight(1f)) { actions.onPause(PauseGroup.ALL) }
                }
                Text(
                    state.excluded,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                Spacer(Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(Modifier.height(12.dp))
                NowPaused(state, actions)
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

/** The wheel: scrolls and snaps to a value, the one in the band is chosen; a tap on a value scrolls to it. */
@Composable
private fun Wheel(state: ModSnoozeState, actions: ModSnoozeActions) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = state.index)
    val fling = rememberSnapFlingBehavior(lazyListState = listState)
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val centered by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val center = (info.viewportStartOffset + info.viewportEndOffset) / 2
            info.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2 - center) }?.index ?: state.index
        }
    }
    LaunchedEffect(centered) {
        if (centered != state.index) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            actions.onIndex(centered)
        }
    }
    val description = state.labels.getOrNull(state.index).orEmpty()
    Box(
        Modifier
            .fillMaxWidth()
            .height(ITEM_HEIGHT * VISIBLE_ITEMS)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(ITEM_HEIGHT)
                .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(12.dp)),
        )
        LazyColumn(
            state = listState,
            flingBehavior = fling,
            contentPadding = PaddingValues(vertical = ITEM_HEIGHT * (VISIBLE_ITEMS / 2)),
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            items(state.labels.size) { i ->
                val distance = abs(i - centered)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(ITEM_HEIGHT)
                        .clickable { scope.launch { listState.animateScrollToItem(i) } },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        state.labels[i],
                        style = if (distance == 0) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                        fontWeight = if (distance == 0) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (distance == 0) MaterialTheme.colorScheme.onSecondaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (distance == 1) 0.8f else 0.5f),
                    )
                }
            }
        }
    }
}

@Composable
private fun PauseButton(text: Int, modifier: Modifier, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
    ) {
        Text(stringResource(text), textAlign = TextAlign.Center, maxLines = 2)
    }
}

/** What is on pause now: a line per part (or "all"), each with "Turn on"; "Turn all on" when there are several. */
@Composable
private fun NowPaused(state: ModSnoozeState, actions: ModSnoozeActions) {
    val lines = state.lines
    Text(
        stringResource(if (lines.isEmpty()) R.string.mod_snooze_now_none else R.string.mod_snooze_now),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    )
    for (line in lines) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Column(Modifier.weight(1f)) {
                Text(line.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(line.until, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { actions.onResume(line.parts) }) {
                Text(stringResource(R.string.mod_snooze_turn_on))
            }
        }
    }
    state.lowNow?.let {
        Text(
            it,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
    }
    if (lines.size > 1) {
        OutlinedButton(
            onClick = { actions.onResume(PausePart.entries) },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        ) {
            Text(stringResource(R.string.mod_snooze_turn_all_on))
        }
    }
}
