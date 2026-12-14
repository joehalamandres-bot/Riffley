package com.riffley.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.riffley.app.audio.Transport
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.TextDim

/**
 * Growing an idea: choose whether the next recording starts over or carries
 * on after the take, and repeat a run of bars (every track follows). Hidden
 * behind a button until wanted. Every control says what it will do, with the
 * bar numbers, before it is tapped.
 */
@Composable
fun BarsCard(state: RecorderUiState, actions: RecorderActions) {
    if (!state.take.hasAudio || state.songBars <= 0) return
    var open by rememberSaveable { mutableStateOf(false) }
    val idle = state.transport == Transport.Idle
    val bars = state.songBars
    TextButton(onClick = { open = !open }) {
        Text(if (open) "Hide add & repeat bars" else "Add or repeat bars (song is ${barsText(bars)})")
    }
    if (!open) return
    var fromPick by rememberSaveable { mutableIntStateOf(1) }
    var toPick by rememberSaveable { mutableIntStateOf(bars) }
    var timesPick by rememberSaveable { mutableIntStateOf(2) }
    val from = fromPick.coerceIn(1, bars)
    val to = toPick.coerceIn(from, bars)
    RCard {
        // 1. What the Record button does next.
        Label("When you press Record guitar")
        RecordChoice(
            selected = !state.continueTake,
            enabled = idle,
            title = "Start over from bar 1",
            detail = "Replaces the guitar take (Undo brings it back).",
            onClick = { actions.setContinueTake(false) },
        )
        RecordChoice(
            selected = state.continueTake,
            enabled = idle,
            title = "Keep going from bar ${state.continueFromBar}",
            detail = "Keeps bars 1–$bars and records new bars after them. " +
                "The count-in plays bar $bars so you can come in on time.",
            onClick = { actions.setContinueTake(true) },
        )

        Spacer(Modifier.height(Spacing.l))

        // 2. Repeat a section.
        Label("Repeat a section")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text("Bars", color = TextDim)
            BarStepper(from, { fromPick = it }, 1, bars)
            Text("to", color = TextDim)
            BarStepper(to, { toPick = it }, from, bars)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text("Play it", color = TextDim)
            for (times in listOf(2, 4, 8)) {
                FilterChip(
                    selected = timesPick == times,
                    onClick = { timesPick = times },
                    label = { Text("$times times") },
                )
            }
        }
        val section = if (from == to) "bar $from" else "bars $from–$to"
        val newBars = bars + (to - from + 1) * (timesPick - 1)
        FilledTonalButton(onClick = { actions.repeatBars(from, to, timesPick) }, enabled = idle) {
            Text("Repeat $section × $timesPick")
        }
        Text(
            "Plays $section $timesPick times in a row and pushes later bars back. " +
                "The song goes from ${barsText(bars)} to ${barsText(newBars)}. " +
                "Every track repeats with the guitar. Undo puts it back.",
            color = TextDim, fontSize = FontSizes.small,
        )
    }
}

/** One option of the "When you press Record guitar" choice. */
@Composable
private fun RecordChoice(selected: Boolean, enabled: Boolean, title: String, detail: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = Spacing.xs),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(Spacing.s))
        Column {
            Text(title, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
            Text(detail, color = TextDim, fontSize = FontSizes.small)
        }
    }
}

private fun barsText(n: Int) = if (n == 1) "1 bar" else "$n bars"

@Composable
private fun BarStepper(value: Int, onChange: (Int) -> Unit, min: Int, max: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onChange((value - 1).coerceAtLeast(min)) }) { Text("−") }
        Text("$value", fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.width(Sizes.octaveValueWidth))
        TextButton(onClick = { onChange((value + 1).coerceAtMost(max)) }) { Text("+") }
    }
}
