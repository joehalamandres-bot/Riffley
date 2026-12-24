package com.riffley.app.ui

import androidx.compose.ui.geometry.Offset
import com.riffley.app.data.NoteEdit
import com.riffley.app.data.PlayedNote
import com.riffley.app.data.QUANTIZE_LENGTHS
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// The decisions behind the enlarged note editor that are not drawing: what a touch on a note means, which note
// stays selected, how big the grid is, and what the Quantize button says. Kept apart from the composables so they
// can be tested without a screen. Nothing here changes a note; edits still go through NoteEdit and the actions.

/** What a touch that lands on a note does. [Select] is any touch on a note that is not selected yet. */
internal enum class NoteTouch { Select, Move, Start, End }

/** A note's box on screen, in pixels: its left and right edge, and the vertical centre of its pitch row. */
internal data class NoteBox(val x0: Float, val x1: Float, val cy: Float)

/**
 * The span (left, right) a note is touched by: its own box, or [minWidth] wide, centred on it, when it is narrower.
 * The resize handles are drawn on these ends, so what is drawn is what can be grabbed.
 */
internal fun touchSpan(x0: Float, x1: Float, minWidth: Float): Pair<Float, Float> {
    val grow = max(0f, minWidth - (x1 - x0)) / 2f
    return (x0 - grow) to (x1 + grow)
}

/**
 * The note under [p] and what touching it does, or null for empty space.
 *
 *  - Only the [selected] note can be moved or stretched. A touch on any other note is [NoteTouch.Select]: a tap
 *    selects it, a drag navigates the grid and leaves it alone, so a swipe that happens to start on a note never
 *    changes it.
 *  - A note narrower than [minWidth] is touched as if it were [minWidth] wide (grown evenly each side), so the
 *    shortest notes can still be picked, moved and stretched.
 *  - On the selected note the two end zones are [edge] wide inside the note and also reach [edge] beyond it, never
 *    taking more than a third of the touched width, so there is always a body left to move it by.
 *  - Where several notes are under the finger, the selected note wins (it is the one being worked on), then the
 *    nearest pitch row, then the nearest centre.
 */
internal fun hitNote(
    boxes: List<NoteBox>,
    p: Offset,
    selected: Int,
    halfHeight: Float,
    edge: Float,
    minWidth: Float,
): Pair<Int, NoteTouch>? {
    var best: Pair<Int, NoteTouch>? = null
    var bestScore = Float.MAX_VALUE
    boxes.forEachIndexed { i, b ->
        val dy = abs(p.y - b.cy)
        if (dy > halfHeight) return@forEachIndexed
        val (e0, e1) = touchSpan(b.x0, b.x1, minWidth)
        val touch = if (i == selected) {
            val zone = min(edge, (e1 - e0) / 3f)
            when {
                p.x >= e1 - zone && p.x <= e1 + edge -> NoteTouch.End
                p.x <= e0 + zone && p.x >= e0 - edge -> NoteTouch.Start
                p.x in e0..e1 -> NoteTouch.Move
                else -> return@forEachIndexed
            }
        } else if (p.x in e0..e1) NoteTouch.Select else return@forEachIndexed
        val score = (if (i == selected) 0f else 1_000_000f) + dy + abs(p.x - (e0 + e1) / 2f) * 0.01f
        if (score < bestScore) {
            bestScore = score
            best = i to touch
        }
    }
    return best
}

/** The note picked in the editor, remembered by value as well as place so it survives edits that re-order the notes. */
internal data class NoteSelection(val part: Int, val index: Int, val note: PlayedNote)

/**
 * The index of the selected note in [notes] now, or -1 if it is no longer there. The note is found by its value, the
 * nearest one if several are identical, so a selection survives Undo, other edits that shift the list, and closing
 * and reopening the editor, and is dropped once the note it names is gone or belongs to another track.
 */
internal fun resolveSelection(selection: NoteSelection?, part: Int, notes: List<PlayedNote>): Int {
    if (selection == null || selection.part != part) return -1
    if (notes.getOrNull(selection.index) == selection.note) return selection.index
    return notes.indices.filter { notes[it] == selection.note }.minByOrNull { abs(it - selection.index) } ?: -1
}

/** The selection after [edited] replaces the note at [index]: the same note, wherever the time order now puts it. */
internal fun selectionAfterEdit(part: Int, notes: List<PlayedNote>, index: Int, edited: PlayedNote): NoteSelection {
    val ordered = NoteEdit.replace(notes, index, edited)
    val at = ordered.indexOfFirst { it === edited }.takeIf { it >= 0 } ?: ordered.indexOf(edited).coerceAtLeast(0)
    return NoteSelection(part, at, edited)
}

/** The editor's grid height in dp: [Sizes.noteGridHeight] where the central area has room, less on a small screen. */
internal fun noteGridHeight(availableDp: Float, fontScale: Float, full: Float = 300f, least: Float = 168f): Float =
    (availableDp - 156f * max(1f, fontScale)).coerceIn(least, full)

/** Edit notes is offered under a track that has notes, or an analysed hum to look at (even one that found none). */
internal fun editNotesOffered(hum: HumUiState): Boolean = hum.notes.isNotEmpty() || hum.analysis != null

/** Offered, and not while a take is recorded or the notes are still being found. Greyed out rather than hidden. */
internal fun editNotesEnabled(state: RecorderUiState, hum: HumUiState): Boolean =
    editNotesOffered(hum) && !state.capturing && !hum.analysing

/**
 * The track whose editor is showing, or null for the arrangement: the editor needs its track to still exist and have
 * something in it, and closes itself when a recording starts (the arrangement shows the live roll then).
 */
internal fun openEditor(state: RecorderUiState, part: Int): HumUiState? =
    if (part < 0 || state.capturing) null else state.parts.firstOrNull { it.index == part }?.takeIf { it.hasContent }

/** What the editor says in place of the notes: null when there are notes to show. */
internal fun noteEditorEmptyState(hum: HumUiState): String? = when {
    hum.analysing -> "Finding the notes…"
    hum.notes.isNotEmpty() -> null
    hum.analysis != null -> "No notes found"
    else -> "No notes yet"
}

/** The grid the editor starts on: the track's own Quantize grid if it has one, else eighth notes. */
internal fun startingGrid(hum: HumUiState): Double =
    if (hum.settings.quantizeBeats > 0 && QUANTIZE_LENGTHS.any { it.first == hum.settings.quantizeBeats }) hum.settings.quantizeBeats else 0.5

/** The Quantize button says what it will do, grid included: choosing a grid alone changes nothing. */
internal fun quantizeActionLabel(beats: Double): String =
    "Quantize all notes to ${QUANTIZE_LENGTHS.firstOrNull { it.first == beats }?.second ?: "the grid"}"

/** The pitch rows the grid shows: the notes' range, or the hummed pitch's range when there are no notes. */
internal fun pitchRange(shown: List<Float>, voiced: List<Float>): Pair<Float, Float> {
    val basis = if (shown.isNotEmpty()) shown else voiced
    val low = floor(basis.minOrNull() ?: 60f) - 3f
    val high = max(ceil(basis.maxOrNull() ?: 72f) + 3f, low + 14f)
    return low to high
}

/** A semitone (0 = C) that is a black key on a piano. */
internal fun isBlackKey(midi: Int): Boolean = ((midi % 12) + 12) % 12 in setOf(1, 3, 6, 8, 10)

/** Zoom steps for the editor's − and + buttons. */
internal const val ZOOM_STEP = 1.5f
