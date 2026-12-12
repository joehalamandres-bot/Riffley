@file:OptIn(ExperimentalMaterial3Api::class)

package com.riffley.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.riffley.app.audio.Transport
import com.riffley.app.data.HumSettings
import com.riffley.app.data.Lane
import com.riffley.app.data.NOTE_NAMES
import com.riffley.app.data.QUANTIZE_OPTIONS
import com.riffley.app.data.Scale
import com.riffley.app.data.noteName
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import com.riffley.app.ui.theme.Background
import com.riffley.app.ui.theme.Accent
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.RiffleyFonts
import com.riffley.app.ui.theme.RiffleyShapes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.data.ChordShape
import com.riffley.app.data.SOUND_CREDITS
import com.riffley.app.data.Sound
import com.riffley.app.ui.theme.Beat
import com.riffley.app.ui.theme.RecordRed
import com.riffley.app.ui.theme.SurfaceHigh
import com.riffley.app.ui.theme.TextDim
import kotlin.math.max
import kotlin.math.min

/**
 * Test-quality card for the headphone-free hum test: hum over the guitar
 * playing out loud, see the notes that come out, snap and quantize them, and
 * compare what the mic heard with the cleaned hum and the notes.
 */
@Composable
fun HumTestCard(
    state: RecorderUiState,
    onArm: () -> Unit,
    onChange: ((HumSettings) -> HumSettings) -> Unit,
    onGuessKey: () -> Unit,
    onDelete: () -> Unit,
    onMute: (Lane) -> Unit,
    onSolo: (Lane) -> Unit,
    onVolume: (Lane, Float) -> Unit,
) {
    val hum = state.hum
    val s = hum.settings
    val analysis = hum.analysis
    val recordingHum = state.recordingHum
    val idle = state.transport == Transport.Idle || state.transport == Transport.ClickOnly

    var editNotes by rememberSaveable { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (analysis != null) MuteSoloButtons(state.mix, Lane.Melody, onMute, onSolo)
            Spacer(Modifier.weight(1f))
            if (hum.hasTake && idle && !hum.analysing) TextButton(onClick = onDelete) { Text("Delete") }
        }
        if (analysis != null) VolumeRow(state.mix, Lane.Melody, onVolume)
        Spacer(Modifier.height(Spacing.ml))

        Row(verticalAlignment = Alignment.CenterVertically) {
            // Recording goes through the main Record button, onto the armed track.
            if (state.armed != Lane.Melody && idle && state.take.hasAudio) {
                Button(
                    onClick = onArm,
                    colors = ButtonDefaults.buttonColors(containerColor = RecordRed, contentColor = Background),
                ) { Text("Arm melody") }
                Spacer(Modifier.width(Spacing.l))
            }
            when {
                hum.analysing -> {
                    CircularProgressIndicator(Modifier.size(Sizes.progress), strokeWidth = Sizes.progressStroke)
                    Spacer(Modifier.width(Spacing.m))
                    Text("Finding the notes…", color = TextDim, fontSize = FontSizes.small)
                }
                !state.take.hasAudio -> Text("Record a guitar take first.", color = TextDim, fontSize = FontSizes.small)
                recordingHum -> Text("Hum along, then tap Stop.", color = TextDim, fontSize = FontSizes.small)
                state.armed == Lane.Melody && idle -> Text(
                    if (hum.hasTake) "Armed. Record hums a new melody (Undo brings this one back)."
                    else "Armed. Press Record and hum over the guitar.",
                    color = TextDim, fontSize = FontSizes.small,
                )
                analysis != null -> {
                    val echo = if (analysis.echoCancelled) {
                        "  ·  guitar ${"%.0f".format(analysis.echoReductionDb)} dB quieter"
                    } else ""
                    Text(
                        "${hum.notes.size} notes$echo",
                        color = TextDim,
                        fontSize = FontSizes.small,
                    )
                }
            }
        }

        if (analysis != null) {
            Spacer(Modifier.height(Spacing.ml))
            PianoRoll(state)
            Spacer(Modifier.height(Spacing.ml))

            TextButton(onClick = { editNotes = !editNotes }) {
                Text(if (editNotes) "Hide note settings" else "Key, timing and sound")
            }
            if (editNotes) {
                Label("Key")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    FilterChip(selected = false, onClick = onGuessKey, label = { Text("Guess") })
                    NOTE_NAMES.forEachIndexed { i, name ->
                        FilterChip(
                            selected = s.keyRoot == i,
                            onClick = { onChange { it.copy(keyRoot = i) } },
                            label = { Text(name) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Scale.entries.forEach { scale ->
                        FilterChip(
                            selected = s.scale == scale,
                            onClick = { onChange { it.copy(scale = scale) } },
                            label = { Text(scale.label) },
                        )
                    }
                }
                Spacer(Modifier.height(Spacing.xs))
                Label("Quantize")
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    QUANTIZE_OPTIONS.forEach { (beats, label) ->
                        FilterChip(
                            selected = s.quantizeBeats == beats,
                            onClick = { onChange { it.copy(quantizeBeats = beats) } },
                            label = { Text(label) },
                        )
                    }
                }
                Spacer(Modifier.height(Spacing.xs))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Label("Octave")
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FilledTonalButton(onClick = { onChange { it.copy(octaveShift = max(-2, it.octaveShift - 1)) } }) { Text("−") }
                            Text(
                                if (s.octaveShift > 0) "+${s.octaveShift}" else "${s.octaveShift}",
                                modifier = Modifier.width(Sizes.octaveValueWidth),
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                            )
                            FilledTonalButton(onClick = { onChange { it.copy(octaveShift = min(2, it.octaveShift + 1)) } }) { Text("+") }
                        }
                    }
                }
                Spacer(Modifier.height(Spacing.xs))
                Label("Sound")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Sound.entries.forEach { sound ->
                        FilterChip(
                            selected = s.sound == sound,
                            onClick = { onChange { it.copy(sound = sound) } },
                            label = { Text(sound.label) },
                        )
                    }
                }
                if (s.sound.canChord) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        FilterChip(
                            selected = s.chords,
                            onClick = { onChange { it.copy(chords = !it.chords) } },
                            label = { Text("Chords") },
                        )
                        if (s.chords) {
                            ChordShape.entries.forEach { shape ->
                                FilterChip(
                                    selected = s.chordShape == shape,
                                    onClick = { onChange { it.copy(chordShape = shape) } },
                                    label = { Text(shape.label) },
                                )
                            }
                        }
                    }
                }
                Text(SOUND_CREDITS, color = TextDim, fontSize = FontSizes.tiny)
                Spacer(Modifier.height(Spacing.xs))
            }
        }
        TextButton(onClick = { advanced = !advanced }) {
            Text(if (advanced) "Hide recording options" else "Recording options")
        }
        if (advanced) {
            if (analysis != null) {
                Label("Test only: also play under the notes")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    FilterChip(selected = s.hearCleanHum, onClick = { onChange { it.copy(hearCleanHum = !it.hearCleanHum) } }, label = { Text("Cleaned hum") })
                    FilterChip(selected = s.hearRawHum, onClick = { onChange { it.copy(hearRawHum = !it.hearRawHum) } }, label = { Text("What the mic heard") })
                }
            }

            Spacer(Modifier.height(Spacing.m))
            SwitchRow(
                title = "Remove the guitar from the mic",
                caption = "Riffley's own echo removal. Turn off to compare (the hum is analysed again).",
                checked = s.removeEcho,
                onChange = { on -> onChange { it.copy(removeEcho = on) } },
            )
            SwitchRow(
                title = "Phone's echo canceller too",
                caption = "Records in voice-call mode. Try a hum with this on and off. Affects new takes only.",
                checked = s.phoneEchoCancel,
                onChange = { on -> onChange { it.copy(phoneEchoCancel = on) } },
            )
        }
    }
}

/** Hummed pitch (dots) and the notes made from it (bars), against the bar grid. */
@Composable
private fun PianoRoll(state: RecorderUiState) {
    val hum = state.hum
    val analysis = hum.analysis ?: return
    val notes = hum.notes
    val track = analysis.pitchTrack
    val voiced = track.filter { it > 0f }
    val octave = 12 * hum.settings.octaveShift
    val lowest = min(voiced.minOrNull() ?: 60f, (notes.minOfOrNull { it.midi } ?: 60).toFloat() - octave)
    val highest = max(voiced.maxOrNull() ?: 72f, (notes.maxOfOrNull { it.midi } ?: 72).toFloat() - octave)
    val low = lowest - 2f
    val high = max(highest + 2f, low + 12f)
    val seconds = max(track.size * analysis.frameSeconds, notes.maxOfOrNull { it.end } ?: 1.0)
    val barSeconds = state.settings.beatsPerBar * 60.0 / state.settings.bpm

    Box(
        Modifier.fillMaxWidth().height(Sizes.pianoRollHeight).clip(RiffleyShapes.panel).background(SurfaceHigh),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val pxPerSecond = size.width / seconds.toFloat()
            val pxPerSemitone = size.height / (high - low)
            fun y(midi: Float) = size.height - (midi - low) * pxPerSemitone

            // Bar lines.
            var t = 0.0
            var bar = 0
            while (t <= seconds) {
                val x = (t * pxPerSecond).toFloat()
                drawLine(Color.White.copy(alpha = if (bar % 4 == 0) 0.18f else 0.07f), Offset(x, 0f), Offset(x, size.height))
                bar++
                t = bar * barSeconds
            }
            // C lines, for orientation.
            var c = (kotlin.math.ceil(low / 12f) * 12f)
            while (c < high) {
                drawLine(Color.White.copy(alpha = 0.10f), Offset(0f, y(c)), Offset(size.width, y(c)))
                c += 12f
            }
            // Notes, drawn at the hummed octave so they sit on the dots.
            for (n in notes) {
                val x0 = (n.start * pxPerSecond).toFloat()
                val x1 = (n.end * pxPerSecond).toFloat()
                val yy = y((n.midi - octave).toFloat())
                drawRect(
                    Accent.copy(alpha = 0.85f),
                    topLeft = Offset(x0, yy - pxPerSemitone / 2),
                    size = Size(max(2f, x1 - x0 - 1f), max(3f, pxPerSemitone)),
                )
            }
            // Hummed pitch.
            track.forEachIndexed { i, p ->
                if (p > 0f) {
                    drawCircle(Beat, radius = 2.2f, center = Offset((i * analysis.frameSeconds * pxPerSecond).toFloat(), y(p)))
                }
            }
            if (state.transport == Transport.Playing) {
                val x = (state.positionSeconds * pxPerSecond).toFloat().coerceAtMost(size.width)
                drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), strokeWidth = 3f)
            }
        }
        if (notes.isNotEmpty()) {
            Text(
                "${noteName(notes.minOf { it.midi })}–${noteName(notes.maxOf { it.midi })}",
                color = TextDim,
                fontSize = FontSizes.tiny,
                modifier = Modifier.align(Alignment.TopEnd).padding(Spacing.s),
            )
        }
    }
}

