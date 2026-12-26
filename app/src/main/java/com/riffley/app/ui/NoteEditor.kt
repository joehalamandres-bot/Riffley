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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.riffley.app.data.NOTE_NAMES
import com.riffley.app.data.NoteEdit
import com.riffley.app.data.PlayedNote
import com.riffley.app.data.QUANTIZE_LENGTHS
import com.riffley.app.data.Scale
import com.riffley.app.data.noteName
import com.riffley.app.ui.theme.Accent
import com.riffley.app.ui.theme.Cream
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.RiffleyShapes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.Surface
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
    /** Whether the Quantize choices are unfolded. */
    val quantizeOpen: Boolean = false,
)

/**
 * The enlarged note editor. It takes the central area of the arrangement screen; the fixed top (beat lights and bar
 * ruler) and bottom (Play, Record or Stop, Undo and any recovery warning) stay as they are, and it draws with the
 * arrangement's own window, so its bar lines sit under the ruler's numbers. It only shows the track's notes and
 * reports edits through the same actions as the track card; opening or closing it changes nothing.
 *
 * The heading (instrument and Done) stays put; everything under it scrolls only if the screen is too short for the
 * grid and its controls together. The grid takes whatever height the open panels leave it (see [noteGridHeight]).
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
    quantizeOpen: Boolean,
    onQuantizeOpen: (Boolean) -> Unit,
    onDone: () -> Unit,
) {
    val part = hum.index
    val notes = hum.notes
    val selected = resolveSelection(selection, hum)
    DropStaleSelection(hum, selection, onSelection)
    val pitch = remember { PitchView() }
    val name = state.partNames[part] ?: hum.settings.sound.label
    val following = part == state.bassTrack && state.bassFollowsChords
    val empty = noteEditorEmptyState(hum)
    val snapSeconds = grid * 60.0 / state.settings.bpm
    val onEdit: (Int, PlayedNote) -> Unit = { i, n ->
        actions.editNote(part, i, n)
        onSelection(selectionAfterEdit(hum, i, n))
    }

    Column(Modifier.fillMaxSize()) {
        // Always in reach: which instrument is being edited, and Done (Android Back does the same).
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            InstrumentArt(Instrument.Melody, Cream, Modifier.size(Sizes.trackBadge))
            Spacer(Modifier.width(Spacing.m))
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                Text(name, fontWeight = FontWeight.Bold, fontSize = FontSizes.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    if (following) "Edit notes · Follows chords" else "Edit notes",
                    color = TextDim, fontSize = FontSizes.caption,
                )
            }
            TextButton(onClick = onDone, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Done", color = Accent, fontWeight = FontWeight.Bold, fontSize = FontSizes.body)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val gridHeight = noteGridHeight(
                maxHeight.value, LocalDensity.current.fontScale,
                quantizeOpen = quantizeOpen && notes.isNotEmpty(), settingsOpen = instrumentOpen,
            ).dp
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.s),
            ) {
                InstrumentBar(hum, instrumentOpen, onInstrumentOpen)
                if (instrumentOpen) InstrumentPanel(state, actions, hum)

                // The song's chords above the notes, on the same window, for musical context.
                ChordStrip(state, window)

                when {
                    hum.analysing -> Box(
                        Modifier.fillMaxWidth().height(gridHeight).clip(RiffleyShapes.panel).background(SurfaceHigh),
                        contentAlignment = Alignment.Center,
                    ) {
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
                        onSelect = { i -> onSelection(selectionOf(hum, i)) },
                        onEdit = onEdit,
                        onPlayFrom = actions::setPlayFrom,
                        height = gridHeight,
                        pitch = pitch,
                        fitButton = false,
                        emptyLabel = empty,
                    )
                }

                if (notes.isNotEmpty()) {
                    EditorToolbar(window, onWindow, pitch, quantizeOpen, onQuantizeOpen)
                    if (quantizeOpen) QuantizePanel(grid, onGrid, onApply = { actions.quantizeNotes(part, grid) })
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
                }
                // The bass's style and Write / Rewrite belong to the bass track, wherever its notes are edited.
                if (instrumentOpen && part == state.bassTrack) BassCard(state, actions)
                Spacer(Modifier.height(Spacing.s))
            }
        }
    }
}

/**
 * Lets go of the picked note once it no longer names a note of this track (Undo, Quantize, an edit made elsewhere,
 * the track replaced), so it can neither stay picked on another note nor come back when a matching note reappears.
 */
@Composable
internal fun DropStaleSelection(hum: HumUiState, selection: NoteSelection?, onSelection: (NoteSelection?) -> Unit) {
    val current by rememberUpdatedState(selection)
    val set by rememberUpdatedState(onSelection)
    LaunchedEffect(hum.notes, hum.index, hum.settings.partId) {
        val kept = reconcileSelection(current, hum)
        if (kept != current) set(kept)
    }
}

/** The mock-up's compact bar: the voice and the key, each opening the same folded settings. */
@Composable
private fun InstrumentBar(hum: HumUiState, open: Boolean, onOpen: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        BarCell("Instrument", hum.settings.sound.label, open, onOpen, Modifier.weight(1f))
        BarCell("Key", keyLabel(hum), open, onOpen, Modifier.weight(1f))
    }
}

@Composable
private fun BarCell(label: String, value: String, open: Boolean, onOpen: (Boolean) -> Unit, modifier: Modifier) {
    Row(
        modifier.heightIn(min = 48.dp).clip(RiffleyShapes.panel).background(Surface)
            .clickable(role = Role.Button) { onOpen(!open) }
            .semantics(mergeDescendants = true) {
                contentDescription = "$label $value"
                stateDescription = if (open) "Expanded" else "Collapsed"
            }
            .padding(horizontal = Spacing.m, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // "Instrument Strings": the name dim, its value bold, on one line where there is room.
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = TextDim)) { append(label) }
                append("  ")
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(value) }
            },
            fontSize = FontSizes.small,
            modifier = Modifier.weight(1f),
        )
        Text(if (open) "▴" else "▾", color = TextDim, fontSize = FontSizes.small)
    }
}

/** The track's voice, harmony, key and octave: unfolded from the bar above the grid. */
@Composable
private fun InstrumentPanel(state: RecorderUiState, actions: RecorderActions, hum: HumUiState) {
    val part = hum.index
    RCard {
        InstrumentChoices(state, hum, { change -> actions.updateHum(part, change) }, { actions.guessKey(part) })
        Spacer(Modifier.height(Spacing.s))
        OctaveStepper(hum.settings) { change -> actions.updateHum(part, change) }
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
                // Read out again whenever the pitch changes (a drag, or Quantize).
                Text(noteName(note.midi), fontWeight = FontWeight.Bold, fontSize = FontSizes.title,
                    modifier = Modifier.semantics {
                        contentDescription = selectedNoteDescription(note)
                        liveRegion = LiveRegionMode.Polite
                    })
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

/** Zoom out, Fit and zoom in on the left; Quantize, which folds its choices open below, on the right. */
@Composable
private fun EditorToolbar(
    window: LaneWindow,
    onWindow: (LaneWindow) -> Unit,
    pitch: PitchView,
    quantizeOpen: Boolean,
    onQuantizeOpen: (Boolean) -> Unit,
) {
    val zoomed = window.zoom > 1.01f || window.start > 0.0 || pitch.zoomed
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(
                onClick = {
                    onWindow(window.transform(window.zoom / ZOOM_STEP))
                    pitch.zoomBy(1f / ZOOM_STEP)
                },
                enabled = window.zoom > 1.01f || pitch.zoomed,
                contentPadding = PaddingValues(horizontal = Spacing.m),
                modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).semantics { contentDescription = "Zoom out" },
            ) { Text("−") }
            TextButton(
                onClick = {
                    onWindow(window.fitted())
                    pitch.reset()
                },
                enabled = zoomed,
                contentPadding = PaddingValues(horizontal = Spacing.m),
                modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp),
            ) { Text("Fit") }
            FilledTonalButton(
                onClick = {
                    onWindow(window.transform(window.zoom * ZOOM_STEP))
                    pitch.zoomBy(ZOOM_STEP)
                },
                enabled = window.zoom < MAX_WAVE_ZOOM - 0.01f,
                contentPadding = PaddingValues(horizontal = Spacing.m),
                modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).semantics { contentDescription = "Zoom in" },
            ) { Text("+") }
        }
        TextButton(
            onClick = { onQuantizeOpen(!quantizeOpen) },
            modifier = Modifier.heightIn(min = 48.dp).semantics {
                stateDescription = if (quantizeOpen) "Expanded" else "Collapsed"
            },
        ) { Text(if (quantizeOpen) "Quantize ⌄" else "Quantize ›", color = Accent, fontWeight = FontWeight.Bold) }
    }
}

/**
 * The grid (also what dragged notes snap to) and the one action that rewrites every note. Picking a grid changes
 * only the snapping; the notes stay as they are until the named button is pressed, and it names the grid it will use.
 */
@Composable
private fun QuantizePanel(grid: Double, onGrid: (Double) -> Unit, onApply: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RiffleyShapes.panel).background(Surface).padding(horizontal = Spacing.m, vertical = Spacing.xs),
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            QUANTIZE_LENGTHS.forEach { (beats, label) ->
                FilterChip(selected = grid == beats, onClick = { onGrid(beats) }, label = { Text(label) })
            }
        }
        FilledTonalButton(onClick = onApply, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(quantizeActionLabel(grid))
        }
    }
}

/** "A minor": the track's key as the bar above the grid says it. */
internal fun keyLabel(hum: HumUiState): String {
    val s = hum.settings
    return if (s.scale == Scale.Chromatic) "Any note" else "${NOTE_NAMES[s.keyRoot]} ${s.scale.label.lowercase()}"
}

/** "Strings · G minor · Octave +1". */
internal fun instrumentSummary(hum: HumUiState): String {
    val s = hum.settings
    val octave = if (s.octaveShift == 0) "" else " · Octave ${if (s.octaveShift > 0) "+" else ""}${s.octaveShift}"
    return "${s.sound.label} · ${keyLabel(hum)}$octave"
}

/** Saves the picked note across a recreated screen (the editor reopens on the same note). */
internal val NoteSelectionSaver = androidx.compose.runtime.saveable.listSaver<NoteSelection?, Any>(
    save = { s ->
        if (s == null) emptyList()
        else listOf(s.part, s.partId, s.index, s.note.start, s.note.end, s.note.midi, s.note.velocity)
    },
    restore = { l ->
        if (l.size < 7) null
        else NoteSelection(
            l[0] as Int, l[1] as Long, l[2] as Int,
            PlayedNote(l[3] as Double, l[4] as Double, l[5] as Int, l[6] as Float),
        )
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
