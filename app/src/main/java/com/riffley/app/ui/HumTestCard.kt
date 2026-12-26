@file:OptIn(ExperimentalMaterial3Api::class)

package com.riffley.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.riffley.app.audio.Transport
import com.riffley.app.data.HumSettings
import com.riffley.app.data.Lane
import com.riffley.app.data.TrackFx
import com.riffley.app.data.NOTE_NAMES
import com.riffley.app.data.QUANTIZE_LENGTHS
import com.riffley.app.data.NoteEdit
import com.riffley.app.data.PlayedNote
import com.riffley.app.data.Scale
import com.riffley.app.data.noteName
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.RiffleyFonts
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.data.ChordShape
import com.riffley.app.data.Sound
import com.riffley.app.ui.theme.TextDim
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One instrument track's card: its sound, hum over the song playing out loud
 * (headphone-free), see the notes that come out, then edit, snap and
 * quantize them. Also edits notes written for the track instead of hummed.
 */
@Composable
internal fun HumTestCard(
    state: RecorderUiState,
    window: LaneWindow,
    onWindow: (LaneWindow) -> Unit,
    /** The instrument track shown. The callbacks act on it. */
    hum: HumUiState,
    onChange: ((HumSettings) -> HumSettings) -> Unit,
    onGuessKey: () -> Unit,
    onDelete: () -> Unit,
    /** Close an empty melody track without humming. */
    onCancel: () -> Unit,
    onVolume: (Lane, Float) -> Unit,
    onFx: (Lane, TrackFx) -> Unit,
    onResetFx: (Lane) -> Unit,
    onEditNote: (Int, PlayedNote) -> Unit,
    onDeleteNote: (Int) -> Unit,
    /** All notes back at one velocity. */
    onEvenVelocities: () -> Unit,
    onQuantize: (Double) -> Unit,
    /** Tap empty space on the note graph: Play starts there. */
    onPlayFrom: (Double) -> Unit = {},
) {
    val s = hum.settings
    val analysis = hum.analysis
    val recordingHum = state.recordingPart == hum.index
    // Notes to show and edit: from a hum, or written for the track.
    val hasNotes = analysis != null || hum.notes.isNotEmpty()
    val idle = state.transport == Transport.Idle || state.transport == Transport.ClickOnly

    var editNotes by rememberSaveable { mutableStateOf(false) }
    // The note picked in the graph (-1: none) and the length chosen for Quantize
    // (also the grid that dragged notes snap to).
    // The picked note is remembered by the track and the note itself (see NoteSelection), so Undo, Quantize or an
    // edit that re-orders the notes can never leave another note picked.
    var pickedNote by rememberSaveable(stateSaver = NoteSelectionSaver) { mutableStateOf<NoteSelection?>(null) }
    val selected = resolveSelection(pickedNote, hum)
    DropStaleSelection(hum, pickedNote) { pickedNote = it }
    var quantizeBeats by rememberSaveable { mutableDoubleStateOf(if (s.quantizeBeats > 0) s.quantizeBeats else 0.5) }
    Column(Modifier.fillMaxWidth()) {
        InstrumentChoices(state, hum, onChange, onGuessKey)
        if (hasNotes) {
            VolumeRow(state.mix, hum.lane, onVolume)
            SoundRow(state, hum.lane, state.partNames[hum.index] ?: hum.settings.sound.label, onFx, onResetFx)
        }
        Spacer(Modifier.height(Spacing.ml))

        // Recording goes through the main Record button, onto the track whose
        // red dot is lit in its header; no "armed" wording here.
        Row(verticalAlignment = Alignment.CenterVertically) {
            when {
                hum.analysing -> {
                    CircularProgressIndicator(Modifier.size(Sizes.progress), strokeWidth = Sizes.progressStroke)
                    Spacer(Modifier.width(Spacing.m))
                    Text("Finding the notes…", color = TextDim, fontSize = FontSizes.small)
                }
                !state.take.hasAudio -> Text("Record a guitar take first.", color = TextDim, fontSize = FontSizes.small)
                recordingHum -> Text("Hum along, then tap Stop.", color = TextDim, fontSize = FontSizes.small)
                state.recordingHum -> Text("Recording another track.", color = TextDim, fontSize = FontSizes.small)
                !hasNotes && idle -> Text("Press Record and hum over the song.", color = TextDim, fontSize = FontSizes.small)
                hasNotes -> {
                    Text(
                        if (analysis != null) "Found ${hum.notes.size} notes" else "${hum.notes.size} notes",
                        color = TextDim,
                        fontSize = FontSizes.small,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            // Greyed out while playing rather than hidden, so the card keeps its height.
            if (!hum.analysing) {
                if (hasNotes || hum.hasTake) TextButton(onClick = onDelete, enabled = idle) { Text("Delete") }
                else TextButton(onClick = onCancel, enabled = idle) { Text("Cancel") }
            }
        }

        if (hasNotes) {
            Spacer(Modifier.height(Spacing.ml))
            NoteGraph(
                state = state,
                window = window,
                onWindow = onWindow,
                hum = hum,
                snapSeconds = if (quantizeBeats > 0) quantizeBeats * 60.0 / state.settings.bpm else 0.0,
                selected = selected,
                onSelect = { pickedNote = selectionOf(hum, it) },
                onEdit = { i, n ->
                    onEditNote(i, n)
                    pickedNote = selectionAfterEdit(hum, i, n)
                },
                onPlayFrom = onPlayFrom,
            )
            if (selected >= 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Picked ${noteName(hum.notes[selected].midi)}",
                        color = TextDim,
                        fontSize = FontSizes.small,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        onDeleteNote(selected)
                        pickedNote = null
                    }) { Text("Delete note") }
                }
                VelocityRow(hum.notes[selected]) { v ->
                    val edited = NoteEdit.withVelocity(hum.notes[selected], v)
                    onEditNote(selected, edited)
                    pickedNote = selectionAfterEdit(hum, selected, edited)
                }
            }
            if (hum.notes.any { it.velocity != PlayedNote.DEFAULT_VELOCITY }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Some notes are set louder or softer.",
                        color = TextDim,
                        fontSize = FontSizes.small,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onEvenVelocities) { Text("Even out") }
                }
            }
            Spacer(Modifier.height(Spacing.s))
            // Timing: pick a note length, then Quantize lines every note up to it.
            Label("Quantize")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                ) {
                    QUANTIZE_LENGTHS.forEach { (beats, label) ->
                        FilterChip(
                            selected = quantizeBeats == beats,
                            onClick = { quantizeBeats = beats },
                            label = { Text(label) },
                        )
                    }
                }
                FilledTonalButton(onClick = { onQuantize(quantizeBeats) }) { Text("Quantize") }
            }
            Spacer(Modifier.height(Spacing.ml))

            TextButton(onClick = { editNotes = !editNotes }) {
                Text(if (editNotes) "Hide note fixes" else "Fix the notes")
            }
            if (editNotes) {
                Spacer(Modifier.height(Spacing.xs))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { OctaveStepper(s, onChange) }
                }
                Spacer(Modifier.height(Spacing.xs))
            }
        }
    }
}

/**
 * How hard the picked note is played. The slider moves freely; the note
 * changes (one undo step) when the finger lifts. With no note picked ([note] null) it shows the default, greyed out,
 * so the editor's controls stay where they are.
 */
@Composable
internal fun VelocityRow(note: PlayedNote?, onSet: (Float) -> Unit) {
    var value by remember(note) { mutableFloatStateOf(note?.velocity ?: PlayedNote.DEFAULT_VELOCITY) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Velocity", color = TextDim, fontSize = FontSizes.caption, modifier = Modifier.width(Sizes.sliderLabelWidth))
        Slider(
            value = value,
            onValueChange = { value = it },
            onValueChangeFinished = { if (note != null && value != note.velocity) onSet(value) },
            valueRange = PlayedNote.MIN_VELOCITY..1f,
            enabled = note != null,
            modifier = Modifier.weight(1f),
        )
        Text("${(value * 100).roundToInt()}%", fontSize = FontSizes.caption, modifier = Modifier.width(Sizes.sliderValueWidth))
    }
}

/**
 * The track's Instrument (voice), Harmony (piano and strings) and Key choices: the same chips in the track card and
 * in the enlarged note editor. The key comes before humming too: the notes are snapped to it as they come in.
 */
@Composable
internal fun InstrumentChoices(
    state: RecorderUiState,
    hum: HumUiState,
    onChange: ((HumSettings) -> HumSettings) -> Unit,
    onGuessKey: () -> Unit,
) {
    val s = hum.settings
    val analysis = hum.analysis
    Column(Modifier.fillMaxWidth()) {
        // The instrument voice is the first choice, before or after humming.
        Label("Instrument")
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
            // Harmony: each note becomes a chord in the key. Below tune keeps the
            // hummed note on top (chord under it); Above tune builds up from it.
            Label("Harmony")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                FilterChip(
                    selected = !s.chords,
                    onClick = { onChange { it.copy(chords = false) } },
                    label = { Text("Off") },
                )
                FilterChip(
                    selected = s.chords && s.chordShape == ChordShape.OnTop,
                    onClick = { onChange { it.copy(chords = true, chordShape = ChordShape.OnTop) } },
                    label = { Text("Below tune") },
                )
                FilterChip(
                    selected = s.chords && s.chordShape == ChordShape.Root,
                    onClick = { onChange { it.copy(chords = true, chordShape = ChordShape.Root) } },
                    label = { Text("Above tune") },
                )
            }
        }
        // The key comes before humming too: the notes are snapped to it as they come in.
        Label("Key")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            // The key heard in the guitar's chords; the default, until a key is picked by hand.
            val chart = state.chords.chart
            if (chart != null && !chart.isEmpty && hum.index != state.bassTrack) {
                val songKey = "${NOTE_NAMES[chart.keyRoot]} ${if (chart.scale == Scale.Minor) "minor" else "major"}"
                FilterChip(
                    selected = s.keyFromChords,
                    onClick = { onChange { it.copy(keyFromChords = true, keyRoot = chart.keyRoot, scale = chart.scale) } },
                    label = { Text("Song key: $songKey") },
                )
            }
            if (analysis != null) FilterChip(selected = false, onClick = onGuessKey, label = { Text("Guess") })
            NOTE_NAMES.forEachIndexed { i, name ->
                FilterChip(
                    selected = s.keyRoot == i,
                    onClick = { onChange { it.copy(keyRoot = i, keyFromChords = false) } },
                    label = { Text(name) },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Scale.entries.forEach { scale ->
                FilterChip(
                    selected = s.scale == scale,
                    onClick = { onChange { it.copy(scale = scale, keyFromChords = false) } },
                    label = { Text(scale.label) },
                )
            }
        }
    }
}

/** Shift the track's notes an octave down or up (the "Fix the notes" control, also in the note editor). */
@Composable
internal fun OctaveStepper(s: HumSettings, onChange: ((HumSettings) -> HumSettings) -> Unit) {
    Column {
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
