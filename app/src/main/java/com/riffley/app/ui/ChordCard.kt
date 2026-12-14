package com.riffley.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.unit.dp
import com.riffley.app.audio.Transport
import com.riffley.app.data.BassStyle
import com.riffley.app.data.Chord
import com.riffley.app.data.ChordQuality
import com.riffley.app.data.GuitarSetup
import com.riffley.app.data.NOTE_NAMES
import com.riffley.app.data.Scale
import com.riffley.app.ui.theme.Accent
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.RiffleyShapes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.SurfaceHigh
import com.riffley.app.ui.theme.TextDim

/**
 * The chords Riffley heard in the guitar take, as a chart of bars. Tap a
 * chord to change it (or split the bar); every fix also teaches Riffley how
 * your guitar sounds, on this phone only. Below it, one button writes a bass
 * line that follows the chart onto its own Bass track.
 */
@Composable
fun ChordCard(state: RecorderUiState, actions: RecorderActions) {
    if (!state.take.hasAudio) return
    val chords = state.chords
    val chart = chords.chart
    val idle = state.transport == Transport.Idle
    var picked by rememberSaveable { mutableIntStateOf(-1) }
    var confirmFind by rememberSaveable { mutableStateOf(false) }
    var confirmForget by rememberSaveable { mutableStateOf(false) }
    var confirmRewrite by rememberSaveable { mutableStateOf(false) }
    var confirmDeleteCopies by rememberSaveable { mutableStateOf(false) }
    RCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Chords", fontWeight = FontWeight.Bold)
                val sub = when {
                    chords.detecting -> "Listening to your guitar for chords…"
                    chart == null -> "No chords yet"
                    chart.isEmpty -> "No clear chords heard. Tap a bar to add one."
                    else -> "Key: ${NOTE_NAMES[chart.keyRoot]} ${if (chart.scale == Scale.Minor) "minor" else "major"}" +
                        " · tap a chord to fix it"
                }
                Text(sub, color = TextDim, fontSize = FontSizes.caption)
                val st = state.settings
                if (st.tuning != com.riffley.app.data.GuitarTuning.Standard || st.detune != 0 || st.capo > 0) {
                    val parts = listOfNotNull(
                        st.tuning.label,
                        com.riffley.app.data.DETUNE_OPTIONS.firstOrNull { it.first == st.detune && st.detune != 0 }?.second,
                        if (st.capo > 0) "capo ${st.capo}" else null,
                    )
                    Text(parts.joinToString(" · "), color = TextDim, fontSize = FontSizes.caption)
                }
            }
            if (chords.detecting) {
                CircularProgressIndicator(Modifier.padding(Spacing.xs), strokeWidth = 2.dp)
            } else {
                TextButton(
                    onClick = { if (chart?.edited == true) confirmFind = true else actions.findChords() },
                    enabled = idle,
                ) { Text("Listen again") }
            }
        }
        if (chart == null) return@RCard

        // The chart: four bars to a row, each bar split into its chords.
        val shownBars = if (state.songBars > 0) minOf(state.songBars, chart.barCount) else chart.barCount
        val bars = chart.bars().take(shownBars)
        val playingBar = if (state.transport == Transport.Playing) state.bar - 1 else -1
        Spacer(Modifier.height(Spacing.s))
        for ((row, group) in bars.chunked(4).withIndex()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                for ((k, spans) in group.withIndex()) {
                    val barIndex = row * 4 + k
                    Row(
                        Modifier
                            .weight(1f)
                            .border(
                                width = if (barIndex == playingBar) 2.dp else 1.dp,
                                color = if (barIndex == playingBar) Accent else SurfaceHigh,
                                shape = RiffleyShapes.panel,
                            )
                            .padding(Spacing.xxs),
                    ) {
                        for (i in spans) {
                            val span = chart.spans[i]
                            val name = span.chord?.name ?: "–"
                            Column(
                                Modifier
                                    .weight(span.beats.toFloat())
                                    .background(if (i == picked) SurfaceHigh else androidx.compose.ui.graphics.Color.Transparent, RiffleyShapes.small)
                                    .clickable(enabled = idle) { picked = if (picked == i) -1 else i }
                                    .padding(vertical = Spacing.s),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(name, fontWeight = FontWeight.Bold, fontSize = FontSizes.body, maxLines = 1)
                                val shape = span.chord?.let { GuitarSetup.shapeName(it, state.settings.tuning, state.settings.detune, state.settings.capo) }
                                if (shape != null) Text("$shape shape", color = TextDim, fontSize = FontSizes.caption, maxLines = 1)
                            }
                        }
                    }
                }
                // Keep bar widths even on the last row.
                repeat(4 - group.size) { Spacer(Modifier.weight(1f)) }
            }
            Text("${row * 4 + 1}", color = TextDim, fontSize = FontSizes.caption)
        }

        if (picked in chart.spans.indices && idle) {
            ChordEditor(
                chord = chart.spans[picked].chord,
                beats = chart.spans[picked].beats,
                canJoin = picked + 1 in chart.spans.indices &&
                    chart.spans[picked + 1].startBeat / chart.beatsPerBar == chart.spans[picked].startBeat / chart.beatsPerBar,
                onChord = { actions.setChord(picked, it) },
                onSplit = { actions.splitChord(picked) },
                onJoin = { actions.joinChord(picked) },
                onDone = { picked = -1 },
            )
        }

        // Bass that follows the chart.
        Spacer(Modifier.height(Spacing.m))
        Text("Bass that follows these chords", fontWeight = FontWeight.Bold)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            for (style in BassStyle.entries) {
                FilterChip(
                    selected = chords.bassStyle == style,
                    onClick = { actions.setBassStyle(style) },
                    enabled = idle,
                    label = { Text(style.label) },
                )
            }
        }
        Text(chords.bassStyle.hint, color = TextDim, fontSize = FontSizes.caption)
        val hasBass = state.bassTrack >= 0
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                // A bass changed by hand is only replaced after asking.
                onClick = { if (hasBass && !state.bassFollowsChords) confirmRewrite = true else actions.writeBass() },
                enabled = idle && !chart.isEmpty,
            ) {
                Text(if (hasBass) "Rewrite the bass" else "Write a bass line")
            }
            Spacer(Modifier.weight(1f))
        }
        if (hasBass) {
            Text(
                if (state.bassFollowsChords) "The Bass track follows chord changes as you fix them."
                else "You've changed the bass by hand, so it stays as it is. Rewrite it to follow the chords again.",
                color = TextDim, fontSize = FontSizes.caption,
            )
        }

        // What Riffley has learned on this phone.
        Spacer(Modifier.height(Spacing.s))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (chords.learnedBeats > 0) "Learned from ${chords.learnedBeats} beats you fixed or confirmed (learned on this phone)"
                else "Every chord you fix teaches Riffley your guitar (learned on this phone)",
                color = TextDim, fontSize = FontSizes.caption, modifier = Modifier.weight(1f),
            )
            if (chords.learnedBeats > 0) TextButton(onClick = { confirmForget = true }) { Text("Forget") }
        }
        // Untouched chords only teach once the player says the whole chart is right.
        if (!chart.isEmpty && !chart.confirmed) {
            TextButton(onClick = actions::confirmChart, enabled = idle) { Text("All chords are right: learn them") }
        }
        // For measuring the detector: copies of fixed takes, off unless switched on.
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilterChip(
                selected = chords.collectTestTakes,
                onClick = { actions.setCollectTestTakes(!chords.collectTestTakes) },
                label = { Text("Keep test copies") },
            )
            Spacer(Modifier.weight(1f))
            if (chords.testTakes > 0) TextButton(onClick = { confirmDeleteCopies = true }) { Text("Delete ${chords.testTakes} copies") }
        }
        if (chords.collectTestTakes) {
            Text(
                "Each fixed take's audio (up to its cut) and charts are copied where a computer can read them over USB.",
                color = TextDim, fontSize = FontSizes.caption,
            )
        }
    }

    if (confirmRewrite) {
        AlertDialog(
            onDismissRequest = { confirmRewrite = false },
            title = { Text("Replace your bass changes?") },
            text = { Text("You changed the bass by hand. Rewriting it follows the chords again and replaces those changes. Undo brings them back.") },
            confirmButton = { TextButton(onClick = { confirmRewrite = false; actions.writeBass() }) { Text("Replace") } },
            dismissButton = { TextButton(onClick = { confirmRewrite = false }) { Text("Keep mine") } },
        )
    }
    if (confirmDeleteCopies) {
        AlertDialog(
            onDismissRequest = { confirmDeleteCopies = false },
            title = { Text("Delete test copies?") },
            text = { Text("Deletes the copied takes and charts kept for testing. What Riffley learned stays (use Forget for that).") },
            confirmButton = { TextButton(onClick = { confirmDeleteCopies = false; actions.deleteTestTakes() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDeleteCopies = false }) { Text("Cancel") } },
        )
    }

    if (confirmFind) {
        AlertDialog(
            onDismissRequest = { confirmFind = false },
            title = { Text("Listen again?") },
            text = { Text("This replaces the chords you fixed with what Riffley hears now. Undo brings your chart back.") },
            confirmButton = { TextButton(onClick = { confirmFind = false; picked = -1; actions.findChords() }) { Text("Listen again") } },
            dismissButton = { TextButton(onClick = { confirmFind = false }) { Text("Keep my chart") } },
        )
    }
    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("Forget what Riffley learned?") },
            text = { Text("Chord detection goes back to how it was out of the box. Your charts stay as they are, and so do any test copies.") },
            confirmButton = { TextButton(onClick = { confirmForget = false; actions.resetChordLearning() }) { Text("Forget") } },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
        )
    }
}

/** Pick a root and a type for one chord, or split / join it. */
@Composable
private fun ChordEditor(
    chord: Chord?,
    beats: Int,
    canJoin: Boolean,
    onChord: (Chord?) -> Unit,
    onSplit: () -> Unit,
    onJoin: () -> Unit,
    onDone: () -> Unit,
) {
    Spacer(Modifier.height(Spacing.s))
    Column(Modifier.background(SurfaceHigh, RiffleyShapes.panel).padding(Spacing.m)) {
        Text("Change ${chord?.name ?: "this beat"} to", fontWeight = FontWeight.Bold)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            for (root in 0..11) {
                FilterChip(
                    selected = chord?.root == root,
                    onClick = { onChord(Chord(root, chord?.quality ?: ChordQuality.Major)) },
                    label = { Text(NOTE_NAMES[root]) },
                )
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            for (q in ChordQuality.entries) {
                FilterChip(
                    selected = chord?.quality == q,
                    onClick = { onChord(Chord(chord?.root ?: 0, q)) },
                    enabled = chord != null,
                    label = { Text(qualityLabel(q)) },
                )
            }
            FilterChip(selected = chord == null, onClick = { onChord(null) }, label = { Text("No chord") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            if (beats >= 2) TextButton(onClick = onSplit) { Text("Split in two") }
            if (canJoin) TextButton(onClick = onJoin) { Text("Join with next") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onDone) { Text("Done") }
        }
    }
}

private fun qualityLabel(q: ChordQuality) = when (q) {
    ChordQuality.Major -> "major"
    ChordQuality.Minor -> "m"
    ChordQuality.Power -> "5"
    else -> q.suffix
}
