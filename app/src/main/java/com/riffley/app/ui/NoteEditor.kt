@file:OptIn(ExperimentalLayoutApi::class)

package com.riffley.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.riffley.app.data.NOTE_NAMES
import com.riffley.app.data.NoteEdit
import com.riffley.app.data.PlayedNote
import com.riffley.app.data.QUANTIZE_LENGTHS
import com.riffley.app.data.Scale
import com.riffley.app.data.noteName
import com.riffley.app.ui.theme.Cream
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.RiffleyShapes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.SurfaceHigh
import com.riffley.app.ui.theme.TextDim

/**
 * Where the editor starts: closed unless [part] is a track, plus the note picked, the grid and whether the instrument
 * settings are unfolded. Only previews and screenshots set this; the app starts with the arrangement.
 */
data class NoteEditorStart(
    val part: Int = -1,
    val selected: Int = -1,
    val grid: Double = 0.0,
    val instrumentOpen: Boolean = false,
    /** The arrangement's horizontal zoom and scroll (seconds) to begin with. */
    val zoom: Float = 1f,
    val windowStart: Double = 0.0,
)

/**
 * The enlarged note editor. It takes the central area of the arrangement screen; the fixed top (beat lights and bar
 * ruler) and bottom (Play, Record or Stop, Undo and any recovery warning) stay as they are, and it draws with the
 * arrangement's own window, so its bar lines sit under the ruler's numbers. It only shows the track's notes and
 * reports edits through the same actions as the track card; opening or closing it changes nothing.
 */
@Composable
internal fun NoteEditor(
    state: RecorderUiState,
    actions: RecorderActions,
    hum: HumUiState,
    window: LaneWindow,
    onWindow: (LaneWindow) -> Unit,
    selection: NoteSelection?,
    onSelection: (NoteSelection?) -> Unit,
    grid: Double,
    onGrid: (Double) -> Unit,
    instrumentOpen: Boolean,
    onInstrumentOpen: (Boolean) -> Unit,
    onDone: () -> Unit,
) {
    val part = hum.index
    val notes = hum.notes
    val selected = resolveSelection(selection, part, notes)
    val pitch = remember { PitchView() }
    val name = state.partNames[part] ?: hum.settings.sound.label
    val following = part == state.bassTrack && state.bassFollowsChords
    val empty = noteEditorEmptyState(hum)
    val snapSeconds = grid * 60.0 / state.settings.bpm
    val onEdit: (Int, PlayedNote) -> Unit = { i, n ->
        actions.editNote(part, i, n)
        onSelection(selectionAfterEdit(part, notes, i, n))
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val gridHeight = noteGridHeight(maxHeight.value, LocalDensity.current.fontScale).dp
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            // Done sits next to the title, in reach at the top; Android Back does the same.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Edit notes", fontWeight = FontWeight.Bold, fontSize = FontSizes.body)
                    Text(
                        if (following) "$name · Follows chords" else name,
                        color = TextDim, fontSize = FontSizes.caption, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                Button(onClick = onDone, modifier = Modifier.heightIn(min = 48.dp)) { Text("Done") }
            }

            // The song's chords above the notes, on the same window, for musical context.
            ChordStrip(state, window)

            when {
                hum.analysing -> Box(Modifier.fillMaxWidth().height(gridHeight).clip(RiffleyShapes.panel).background(SurfaceHigh),
                    contentAlignment = Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(Sizes.progress), strokeWidth = Sizes.progressStroke)
                        Spacer(Modifier.width(Spacing.m))
                        Text(empty ?: "", color = TextDim, fontSize = FontSizes.small)
                    }
                }
                hum.analysis == null && notes.isEmpty() -> Box(
                    Modifier.fillMaxWidth().height(gridHeight).clip(RiffleyShapes.panel).background(SurfaceHigh),
                    contentAlignment = Alignment.Center,
                ) { Text(empty ?: "", color = Cream, fontWeight = FontWeight.Bold) }
                else -> NoteGraph(
                    state = state,
                    window = window,
                    onWindow = onWindow,
                    hum = hum,
                    snapSeconds = snapSeconds,
                    selected = selected,
                    onSelect = { i -> onSelection(if (i in notes.indices) NoteSelection(part, i, notes[i]) else null) },
                    onEdit = onEdit,
                    onPlayFrom = actions::setPlayFrom,
                    height = gridHeight,
                    pitch = pitch,
                    fitButton = false,
                    emptyLabel = empty,
                )
            }

            if (notes.isNotEmpty()) {
                SelectedNote(
                    note = notes.getOrNull(selected),
                    anySoftOrLoud = notes.any { it.velocity != PlayedNote.DEFAULT_VELOCITY },
                    onDelete = {
                        actions.deleteNote(part, selected)
                        onSelection(null)
                    },
                    onVelocity = { v ->
                        val note = notes[selected]
                        onEdit(selected, NoteEdit.withVelocity(note, v))
                    },
                    onEven = { actions.evenNoteVelocities(part) },
                )
                ZoomRow(window, onWindow, pitch)
                QuantizeSection(grid, onGrid, onApply = { actions.quantizeNotes(part, grid) })
            }
            InstrumentSection(state, actions, hum, instrumentOpen, onInstrumentOpen)
            Spacer(Modifier.height(Spacing.m))
        }
    }
}

/** The picked note's pitch and Delete, and its Velocity. Always there, greyed out with nothing picked, so nothing jumps. */
@Composable
private fun SelectedNote(
    note: PlayedNote?,
    anySoftOrLoud: Boolean,
    onDelete: () -> Unit,
    onVelocity: (Float) -> Unit,
    onEven: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (note != null) {
                Text(noteName(note.midi), fontWeight = FontWeight.Bold, fontSize = FontSizes.title,
                    modifier = Modifier.semantics { contentDescription = "Selected note ${noteName(note.midi)}" })
            } else {
                Text("No note selected", color = TextDim, fontSize = FontSizes.small)
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onDelete, enabled = note != null, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Delete note")
            }
        }
        VelocityRow(note, onVelocity)
        if (anySoftOrLoud) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Some notes are louder or softer.", color = TextDim, fontSize = FontSizes.caption,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = onEven) { Text("Even out") }
            }
        }
    }
}

/** − and + zoom both axes about the middle of the view; Fit shows the whole song and every pitch again. */
@Composable
private fun ZoomRow(window: LaneWindow, onWindow: (LaneWindow) -> Unit, pitch: PitchView) {
    val zoomed = window.zoom > 1.01f || window.start > 0.0 || pitch.zoomed
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text("Zoom", color = TextDim, fontSize = FontSizes.caption, modifier = Modifier.width(Sizes.sliderLabelWidth))
        FilledTonalButton(
            onClick = {
                onWindow(window.transform(window.zoom / ZOOM_STEP))
                pitch.zoomBy(1f / ZOOM_STEP)
            },
            enabled = window.zoom > 1.01f || pitch.zoomed,
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Zoom out" },
        ) { Text("−") }
        FilledTonalButton(
            onClick = {
                onWindow(window.transform(window.zoom * ZOOM_STEP))
                pitch.zoomBy(ZOOM_STEP)
            },
            enabled = window.zoom < MAX_WAVE_ZOOM - 0.01f,
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Zoom in" },
        ) { Text("+") }
        TextButton(
            onClick = {
                onWindow(window.fitted())
                pitch.reset()
            },
            enabled = zoomed,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("Fit") }
    }
}

/**
 * The grid (also what dragged notes snap to) and the one action that rewrites every note. Picking a grid changes
 * only the snapping; the notes stay as they are until Quantize is pressed, and the button names the grid it will use.
 */
@Composable
private fun QuantizeSection(grid: Double, onGrid: (Double) -> Unit, onApply: () -> Unit) {
    RCard {
        Label("Quantize grid")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            QUANTIZE_LENGTHS.forEach { (beats, label) ->
                FilterChip(selected = grid == beats, onClick = { onGrid(beats) }, label = { Text(label) })
            }
        }
        Spacer(Modifier.height(Spacing.xs))
        FilledTonalButton(onClick = onApply, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(quantizeActionLabel(grid))
        }
    }
}

/** The track's voice, key and octave (and the bass style), folded away so the grid keeps the room. */
@Composable
private fun InstrumentSection(
    state: RecorderUiState,
    actions: RecorderActions,
    hum: HumUiState,
    open: Boolean,
    onOpen: (Boolean) -> Unit,
) {
    val part = hum.index
    RCard {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(role = Role.Button) { onOpen(!open) }
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Instrument and key", fontWeight = FontWeight.Bold)
                Text(instrumentSummary(hum), color = TextDim, fontSize = FontSizes.caption)
            }
            Text(if (open) "−" else "⌄", color = TextDim, fontSize = FontSizes.title)
        }
        if (open) {
            Spacer(Modifier.height(Spacing.s))
            InstrumentChoices(state, hum, { change -> actions.updateHum(part, change) }, { actions.guessKey(part) })
            Spacer(Modifier.height(Spacing.s))
            OctaveStepper(hum.settings) { change -> actions.updateHum(part, change) }
        }
    }
    // The bass's style and Write / Rewrite belong to the bass track, wherever its notes are edited.
    if (open && part == state.bassTrack) BassCard(state, actions)
}

/** "Strings · G minor · Octave +1": what the folded instrument section says. */
internal fun instrumentSummary(hum: HumUiState): String {
    val s = hum.settings
    val key = if (s.scale == Scale.Chromatic) "Any note" else "${NOTE_NAMES[s.keyRoot]} ${s.scale.label.lowercase()}"
    val octave = if (s.octaveShift == 0) "" else " · Octave ${if (s.octaveShift > 0) "+" else ""}${s.octaveShift}"
    return "${s.sound.label} · $key$octave"
}

/** Saves the picked note across a recreated screen (the editor reopens on the same note). */
internal val NoteSelectionSaver = androidx.compose.runtime.saveable.listSaver<NoteSelection?, Any>(
    save = { s -> if (s == null) emptyList() else listOf(s.part, s.index, s.note.start, s.note.end, s.note.midi, s.note.velocity) },
    restore = { l ->
        if (l.size < 6) null
        else NoteSelection(l[0] as Int, l[1] as Int, PlayedNote(l[2] as Double, l[3] as Double, l[4] as Int, l[5] as Float))
    },
)

/** "Edit notes", directly under a track's preview. Greyed out rather than hidden while a take is recorded. */
@Composable
internal fun EditNotesButton(title: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Edit notes, $title" },
        contentPadding = PaddingValues(horizontal = Spacing.xs, vertical = Spacing.m),
    ) { Text("Edit notes ›") }
}
