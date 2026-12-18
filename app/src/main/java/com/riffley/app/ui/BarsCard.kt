package com.riffley.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.TextDim

/** Repeating bars is an arrangement edit, independent of the recording destination. */
@Composable
fun BarsCard(state: RecorderUiState, actions: RecorderActions) {
    if (!state.take.hasAudio || state.songBars <= 0) return
    var open by rememberSaveable { mutableStateOf(false) }
    val idle = state.transport == Transport.Idle && state.recordingTrack < 0
    val bars = state.songBars
    TextButton(onClick = { open = !open }) {
        Text(if (open) "Hide repeat" else "Repeat bars")
    }
    if (!open) return
    var fromPick by rememberSaveable(bars) { mutableIntStateOf(1) }
    var toPick by rememberSaveable(bars) { mutableIntStateOf(bars) }
    var timesPick by rememberSaveable { mutableIntStateOf(2) }
    val from = fromPick.coerceIn(1, bars)
    val to = toPick.coerceIn(from, bars)
    RCard {
        Label("Repeat across all tracks")
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text("Bars", color = TextDim)
            BarStepper(from, { fromPick = it }, 1, bars)
            Text("to", color = TextDim)
            BarStepper(to, { toPick = it }, from, bars)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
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
        FilledTonalButton(onClick = { actions.repeatBars(from, to, timesPick) }, enabled = idle) {
            Text("Repeat $section × $timesPick")
        }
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
