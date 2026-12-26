package com.riffley.app.ui

import androidx.compose.ui.geometry.Offset
import com.riffley.app.data.NoteEdit
import com.riffley.app.data.PlayedNote
import com.riffley.app.data.QUANTIZE_LENGTHS
import com.riffley.app.data.noteName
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
 * The note under [p] and what touching it does, or null for empty space. What is drawn decides first, then the
 * extra reach that makes short notes practical:
 *
 *  1. The picked note's handle: the circle drawn on each end of its [touchSpan] ([handleRadius] around it). It is
 *     drawn on top, so it is caught even where it covers a neighbour.
 *  2. A note whose own drawn box is under the finger (within half a row, [rowHalf]). The picked note moves from
 *     here (or stretches from the ends of a note at least [minWidth] wide); any other note is [NoteTouch.Select],
 *     so a tap picks it and a drag from it only scrolls: it is never edited. A visible neighbour is therefore
 *     always reachable, however much extra reach the picked note has.
 *  3. Only in space no note is drawn in: the picked note's extra reach (its end zones reach [edge] beyond its
 *     [touchSpan], never more than a third of the span inside it) and every note's [touchSpan] (a note narrower
 *     than [minWidth] is touched as if [minWidth] wide), within [touchHalf] of the note's row.
 *
 * Where several notes qualify at one step the picked note wins, then the nearest row, then the nearest centre.
 */
internal fun hitNote(
    boxes: List<NoteBox>,
    p: Offset,
    selected: Int,
    rowHalf: Float,
    touchHalf: Float,
    edge: Float,
    handleRadius: Float,
    minWidth: Float,
): Pair<Int, NoteTouch>? {
    boxes.getOrNull(selected)?.let { b ->
        if (abs(p.y - b.cy) <= touchHalf) {
            val (e0, e1) = touchSpan(b.x0, b.x1, minWidth)
            val d0 = abs(p.x - e0)
            val d1 = abs(p.x - e1)
            if (min(d0, d1) <= handleRadius) return selected to (if (d1 <= d0) NoteTouch.End else NoteTouch.Start)
        }
    }
    fun pick(reach: Float, touchOf: (Int, NoteBox) -> NoteTouch?): Pair<Int, NoteTouch>? {
        var best: Pair<Int, NoteTouch>? = null
        var bestScore = Double.MAX_VALUE
        boxes.forEachIndexed { i, b ->
            val dy = abs(p.y - b.cy)
            if (dy > reach) return@forEachIndexed
            val touch = touchOf(i, b) ?: return@forEachIndexed
            val score = (if (i == selected) 0.0 else 1_000_000.0) + dy + abs(p.x - (b.x0 + b.x1) / 2f) * 0.01
            if (score < bestScore) {
                bestScore = score
                best = i to touch
            }
        }
        return best
    }
    // 2. What is drawn under the finger.
    pick(rowHalf) { i, b ->
        if (p.x !in b.x0..b.x1) return@pick null
        if (i != selected) return@pick NoteTouch.Select
        val zone = min(edge, (b.x1 - b.x0) / 3f)
        when {
            b.x1 - b.x0 < minWidth -> NoteTouch.Move
            p.x >= b.x1 - zone -> NoteTouch.End
            p.x <= b.x0 + zone -> NoteTouch.Start
            else -> NoteTouch.Move
        }
    }?.let { return it }
    // 3. Empty space around notes.
    return pick(touchHalf) { i, b ->
        val (e0, e1) = touchSpan(b.x0, b.x1, minWidth)
        if (i == selected) {
            val zone = min(edge, (e1 - e0) / 3f)
            when {
                p.x >= e1 - zone && p.x <= e1 + edge -> NoteTouch.End
                p.x <= e0 + zone && p.x >= e0 - edge -> NoteTouch.Start
                p.x in e0..e1 -> NoteTouch.Move
                else -> null
            }
        } else if (p.x in e0..e1) NoteTouch.Select else null
    }
}

/**
 * The note a plain tap at [p] picks even where the picked note's handle is drawn over it: the nearest other note
 * whose drawn box is under the finger, or null. A drag from there still resizes the picked note by its handle;
 * lifting without moving picks this note, so a short note under a handle is never out of reach.
 */
internal fun noteBehindHandle(boxes: List<NoteBox>, p: Offset, selected: Int, rowHalf: Float): Int? =
    boxes.indices
        .filter { it != selected && p.x in boxes[it].x0..boxes[it].x1 && abs(p.y - boxes[it].cy) <= rowHalf }
        .minByOrNull { abs(p.y - boxes[it].cy) + abs(p.x - (boxes[it].x0 + boxes[it].x1) / 2f) * 0.01f }

/**
 * The note picked in an editor: remembered by the track's identity (its index and its own `partId`) and by the
 * note's value, never by position alone, so what is picked is always the note that was tapped or nothing.
 */
internal data class NoteSelection(val part: Int, val partId: Long, val index: Int, val note: PlayedNote)

/** [hum]'s note at [index] as a selection, or null if there is none. */
internal fun selectionOf(hum: HumUiState, index: Int): NoteSelection? =
    hum.notes.getOrNull(index)?.let { NoteSelection(hum.index, hum.settings.partId, index, it) }

/**
 * The index of the selected note in [hum]'s notes now, or -1. The selection survives edits that shift or re-order
 * the list (the note is found again by its value) but is dropped, never moved to another note, when
 *  - it names another track, or the same slot after the track was replaced (a different `partId`),
 *  - the note's value is gone (it was deleted, edited, quantized, or Undo brought an earlier note back), or
 *  - its place moved and several notes share its exact value, so which one was picked can't be told.
 */
internal fun resolveSelection(selection: NoteSelection?, hum: HumUiState): Int {
    if (selection == null || selection.part != hum.index || selection.partId != hum.settings.partId) return -1
    val notes = hum.notes
    if (notes.getOrNull(selection.index) == selection.note) return selection.index
    return notes.indices.filter { notes[it] == selection.note }.singleOrNull() ?: -1
}

/** [selection] with its place brought up to date, or null once it no longer resolves (so it can't come back later). */
internal fun reconcileSelection(selection: NoteSelection?, hum: HumUiState): NoteSelection? {
    val at = resolveSelection(selection, hum)
    return if (selection == null || at < 0) null else if (at == selection.index) selection else selection.copy(index = at)
}

/** The selection after [edited] replaces the note at [index]: the same note, wherever the time order now puts it. */
internal fun selectionAfterEdit(hum: HumUiState, index: Int, edited: PlayedNote): NoteSelection {
    val ordered = NoteEdit.replace(hum.notes, index, edited)
    val at = ordered.indexOfFirst { it === edited }.takeIf { it >= 0 } ?: ordered.indexOf(edited).coerceAtLeast(0)
    return NoteSelection(hum.index, hum.settings.partId, at, edited)
}

/** What a screen reader says about the grid: it follows the notes as they are now. */
internal fun noteGridDescription(notes: List<PlayedNote>, selected: Int): String =
    "Note grid, ${notes.size} notes" + (notes.getOrNull(selected)?.let { ", ${selectedNoteDescription(it)}" } ?: "")

/** What a screen reader says about the picked note: its pitch as it is now. */
internal fun selectedNoteDescription(note: PlayedNote): String = "Selected note ${noteName(note.midi)}"

/**
 * The editor's grid height in dp: the screen's central area less what the controls under it need, between
 * [least] and [full] (about 300). Controls that are open (Quantize choices, instrument settings) take room from the
 * grid rather than pushing the grid out of view; the page scrolls only when even the least doesn't fit.
 */
internal fun noteGridHeight(
    availableDp: Float,
    fontScale: Float,
    quantizeOpen: Boolean = false,
    settingsOpen: Boolean = false,
    full: Float = 300f,
    least: Float = 168f,
): Float {
    val reserved = 262f + (if (quantizeOpen) 130f else 0f) + (if (settingsOpen) 340f else 0f)
    return (availableDp - reserved * max(1f, fontScale)).coerceIn(least, full)
}

/** Edit notes is offered under a track that has notes, or an analysed hum to look at (even one that found none). */
internal fun editNotesOffered(hum: HumUiState): Boolean = hum.notes.isNotEmpty() || hum.analysis != null

/**
 * The tuner or the ideas list is open: those cards live in the arrangement, which the editor covers, so the editor
 * is not opened over them (and the header can't open them while the editor is up; see `RecorderHeader`).
 */
internal val RecorderUiState.panelsOpenBehind: Boolean get() = tuner.open || ideas.listOpen

/** Offered, and not while a take is recorded or the notes are still being found. Greyed out rather than hidden. */
internal fun editNotesEnabled(state: RecorderUiState, hum: HumUiState): Boolean =
    editNotesOffered(hum) && !state.capturing && !hum.analysing && !state.panelsOpenBehind

/**
 * The track whose editor is showing, or null for the arrangement: the editor needs its track to still exist and have
 * something in it, and closes itself when a recording starts (the arrangement shows the live roll then).
 */
internal fun openEditor(state: RecorderUiState, part: Int): HumUiState? =
    if (part < 0 || state.capturing || state.panelsOpenBehind) null else state.parts.firstOrNull { it.index == part }?.takeIf { it.hasContent }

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
