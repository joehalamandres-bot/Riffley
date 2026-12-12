package com.riffley.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.riffley.app.audio.Transport
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.TextDim

/**
 * Growing an idea: add bars after the guitar take, or repeat a run of bars
 * (every track follows). Hidden behind a "Bars" button until wanted.
 */
@Composable
fun BarsCard(state: RecorderUiState, actions: RecorderActions) {
    if (!state.take.hasAudio || state.songBars <= 0) return
    var open by rememberSaveable { mutableStateOf(false) }
    val idle = state.transport == Transport.Idle
    TextButton(onClick = { open = !open }) {
        Text(if (open) "Hide bars" else "Bars: continue, repeat (${state.songBars} bars)")
    }
    if (!open) return
    var fromPick by rememberSaveable { mutableIntStateOf(1) }
    var toPick by rememberSaveable { mutableIntStateOf(state.songBars) }
    val from = fromPick.coerceIn(1, state.songBars)
    val to = toPick.coerceIn(from, state.songBars)
    RCard {
        FilterChip(
            selected = state.continueTake,
            onClick = { actions.setContinueTake(!state.continueTake) },
            enabled = idle,
            label = { Text("Record adds bars from bar ${state.continueFromBar}") },
        )
        Text(
            if (state.continueTake) "Record guitar carries on after the take; the count-in plays the bar before."
            else "Record guitar records a new take from bar 1.",
            color = TextDim, fontSize = FontSizes.small,
        )
        Spacer(Modifier.height(Spacing.m))
        Label("Repeat bars")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            BarStepper(from, { fromPick = it }, 1, state.songBars)
            Text("to", color = TextDim)
            BarStepper(to, { toPick = it }, from, state.songBars)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            for (times in listOf(2, 4, 8)) {
                FilledTonalButton(onClick = { actions.repeatBars(from, to, times) }, enabled = idle) { Text("×$times") }
            }
        }
        Text("Every track repeats with the guitar. Undo puts it back.", color = TextDim, fontSize = FontSizes.small)
    }
}

@Composable
private fun BarStepper(value: Int, onChange: (Int) -> Unit, min: Int, max: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onChange((value - 1).coerceAtLeast(min)) }) { Text("−") }
        Text("$value", fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.width(Sizes.octaveValueWidth))
        TextButton(onClick = { onChange((value + 1).coerceAtMost(max)) }) { Text("+") }
    }
}
