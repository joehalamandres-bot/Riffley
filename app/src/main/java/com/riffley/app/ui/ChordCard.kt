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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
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
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.SurfaceHigh
import com.riffley.app.ui.theme.TextDim

/**
 * The chords Riffley heard in the guitar take, as a chart of bars. Tap a
 * chord to change it (or split the bar); every fix also teaches Riffley how
 * your guitar sounds, on this phone only. The bass that follows the chart is
 * written from [BassCard], in the bass track's place.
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
    var confirmDeleteCopies by rememberSaveable { mutableStateOf(false) }
    val openPref = rememberOpenPref("chords_open")
    var open by rememberSaveable { mutableStateOf(openPref.value) }
    val toggle = {
        open = !open
        openPref.value = open
        picked = -1
    }
    RCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Tap the heading to fold the card down to one line, or open it again.
            Column(Modifier.weight(1f).clickable(role = Role.Button, onClick = toggle)) {
                Text("Chords", fontWeight = FontWeight.Bold)
                val sub = when {
                    chords.detecting -> "Listening to your guitar for chords…"
                    chart == null -> "No chords yet"
                    chart.isEmpty -> "No clear chords heard"
                    !open -> chordSummary(chart)
                    else -> "Key: ${NOTE_NAMES[chart.keyRoot]} ${if (chart.scale == Scale.Minor) "minor" else "major"}"
                }
                Text(sub, color = TextDim, fontSize = FontSizes.caption, maxLines = 1)
                val st = state.settings
                if (open && st.tuning != com.riffley.app.data.GuitarTuning.Standard || st.detune != 0 || st.capo > 0) {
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
            } else if (open) {
                TextButton(
                    onClick = { if (chart?.edited == true) confirmFind = true else actions.findChords() },
                    enabled = idle,
                ) { Text("Listen again") }
            }
            TextButton(onClick = toggle) { Text(if (open) "Hide" else "Show") }
        }
        if (chart == null || !open) return@RCard

        // The chart: four bars to a row, each bar split into its chords.
        val shownBars = if (state.songBars > 0) minOf(state.songBars, chart.barCount) else chart.barCount
        val bars = chart.bars().take(shownBars)
        val playingBar = if (state.transport == Transport.Playing) state.bar - 1 else -1
        // The song's key lives with the guitar: instrument tracks that follow it are snapped to it.
        Spacer(Modifier.height(Spacing.s))
        Label("Key")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            NOTE_NAMES.forEachIndexed { i, name ->
                FilterChip(
                    selected = chart.keyRoot == i,
                    onClick = { actions.setSongKey(i, chart.scale) },
                    enabled = idle,
                    label = { Text(name) },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            for (scale in listOf(Scale.Major, Scale.Minor)) {
                FilterChip(
                    selected = chart.scale == scale,
                    onClick = { actions.setSongKey(chart.keyRoot, scale) },
                    enabled = idle,
                    label = { Text(scale.label) },
                )
            }
        }
        Spacer(Modifier.height(Spacing.s))
        for ((row, group) in bars.chunked(4).withIndex()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                for ((k, spans) in group.withIndex()) {
                    val barIndex = row * 4 + k
                    // Number the bar, not the row or its individual chord spans.
                    Column(Modifier.weight(1f).padding(bottom = Spacing.s)) {
                        Text(
                            (barIndex + 1).toString(),
                            color = if (barIndex == playingBar) Accent else TextDim,
                            fontSize = FontSizes.caption,
                            modifier = Modifier.padding(bottom = Spacing.xxs),
                        )
                        Row(
                            Modifier
                                .fillMaxWidth()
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
                                        .heightIn(min = Sizes.chordTouchHeight)
                                        .padding(vertical = Spacing.s),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Text(name, fontWeight = FontWeight.Bold, fontSize = FontSizes.body, maxLines = 1)
                                    val shape = span.chord?.let { GuitarSetup.shapeName(it, state.settings.tuning, state.settings.detune, state.settings.capo) }
                                    if (shape != null) Text("$shape shape", color = TextDim, fontSize = FontSizes.caption, maxLines = 1)
                                }
                            }
                        }
                    }
                }
                // Keep bar widths even on the last row.
                repeat(4 - group.size) { Spacer(Modifier.weight(1f)) }
            }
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

        // What Riffley has learned on this phone.
        Spacer(Modifier.height(Spacing.s))
        if (chords.learnedBeats > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Learned from ${chords.learnedBeats} beats",
                    color = TextDim, fontSize = FontSizes.caption, modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { confirmForget = true }) { Text("Forget") }
            }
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

/** The chart's chords in order, repeats folded, for the folded card: "G · D · Em · C". */
private fun chordSummary(chart: com.riffley.app.data.ChordChart): String {
    val names = chart.spans.mapNotNull { it.chord?.name }
        .fold(mutableListOf<String>()) { acc, n -> if (acc.lastOrNull() != n) acc.add(n); acc }
    return if (names.size > 8) names.take(8).joinToString(" · ") + " …" else names.joinToString(" · ")
}

/** A card's open or folded state, remembered on this phone between launches. */
private class OpenPref(private val prefs: android.content.SharedPreferences, private val key: String) {
    var value: Boolean
        get() = prefs.getBoolean(key, true)
        set(v) { prefs.edit().putBoolean(key, v).apply() }
}

@Composable
private fun rememberOpenPref(key: String): OpenPref {
    val context = LocalContext.current
    return remember(key) { OpenPref(context.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE), key) }
}

/**
 * Writing the bass that follows the chords: the style (switchable while
 * playing) and Write / Rewrite. Sits under the bass track, or where it will
 * go when there is none yet.
 */
@Composable
fun BassCard(state: RecorderUiState, actions: RecorderActions) {
    val chords = state.chords
    val chart = chords.chart ?: return
    if (!state.take.hasAudio || chart.isEmpty) return
    val idle = state.transport == Transport.Idle
    val playing = state.transport == Transport.Playing
    val hasBass = state.bassTrack >= 0
    var confirmRewrite by rememberSaveable { mutableStateOf(false) }
    RCard {
        Text(if (hasBass) "Bass style" else "Bass that follows the chords", fontWeight = FontWeight.Bold)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            for (style in BassStyle.entries) {
                FilterChip(
                    selected = chords.bassStyle == style,
                    onClick = { actions.setBassStyle(style) },
                    // Switchable while playing: the bass changes on the spot.
                    enabled = idle || playing,
                    label = { Text(style.label) },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                // A bass changed by hand is only replaced after asking.
                onClick = { if (hasBass && !state.bassFollowsChords) confirmRewrite = true else actions.writeBass() },
                enabled = idle || (hasBass && playing),
            ) {
                Text(if (hasBass) "Rewrite the bass" else "Write a bass line")
            }
            Spacer(Modifier.weight(1f))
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
