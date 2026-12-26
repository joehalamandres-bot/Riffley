package com.riffley.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import com.riffley.app.audio.Transport
import com.riffley.app.data.NoteEdit
import com.riffley.app.data.NoteGrab
import com.riffley.app.data.PlayedNote
import com.riffley.app.data.Timeline
import com.riffley.app.data.noteName
import com.riffley.app.ui.theme.Accent
import com.riffley.app.ui.theme.Background
import com.riffley.app.ui.theme.Beat
import com.riffley.app.ui.theme.Cream
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.RiffleyShapes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.SurfaceHigh
import com.riffley.app.ui.theme.TextDim
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/** Vertical magnification is local to the pitch axis. */
private const val MAX_ZOOM_Y = 4f

/**
 * The pitch axis' own zoom and scroll (the time axis belongs to the song's window). Held outside the graph so the
 * editor's zoom buttons and Fit can drive it too.
 */
internal class PitchView {
    var zoom by mutableFloatStateOf(1f)
    var scroll by mutableFloatStateOf(0f)
    /** The graph's height in pixels, as last drawn. */
    var heightPx by mutableFloatStateOf(0f)

    val zoomed get() = zoom > 1.01f

    fun reset() {
        zoom = 1f
        scroll = 0f
    }

    /** Zoom about [anchorY] (pixels from the top of the graph), keeping what is under it where it is. */
    fun zoomBy(factor: Float, anchorY: Float = heightPx / 2f) {
        val next = (zoom * factor).coerceIn(1f, MAX_ZOOM_Y)
        scroll = ((scroll + anchorY) * (next / zoom) - anchorY).coerceIn(0f, heightPx * (next - 1f))
        zoom = next
    }

    fun scrollBy(dy: Float) {
        scroll = (scroll + dy).coerceIn(0f, heightPx * (zoom - 1f))
    }
}

/**
 * The melody graph: the notes made from a hum (bars) against the bar grid, with the hummed pitch (dots) quietly
 * behind them. Editable like a DAW piano roll:
 *  - tap a note to pick it; a picked note shows a handle at each end,
 *  - drag a picked note to move it in time and pitch, or drag a handle to make it shorter or longer,
 *  - dragging a note that is not picked scrolls the grid instead and never changes it,
 *  - tap empty space to let go and to play from there (like the guitar waveform: snaps to a beat),
 *  - pinch to zoom (sideways zooms time, up-down zooms pitch); a second finger put down during an edit cancels it,
 *  - drag empty space sideways to scroll into the spare editing bar, even at 1×.
 * Times snap to [snapSeconds] (0 = free). Edits are reported when the finger lifts.
 */
@Composable
internal fun NoteGraph(
    state: RecorderUiState,
    window: LaneWindow,
    onWindow: (LaneWindow) -> Unit,
    /** The instrument track whose notes are drawn and edited. */
    hum: HumUiState,
    snapSeconds: Double,
    selected: Int,
    onSelect: (Int) -> Unit,
    onEdit: (Int, PlayedNote) -> Unit,
    /** Tapped empty space: Play starts here (song seconds). */
    onPlayFrom: (Double) -> Unit = {},
    height: Dp = Sizes.pianoRollHeight,
    pitch: PitchView = remember { PitchView() },
    /** The Fit button inside the graph (the enlarged editor has its own zoom row). */
    fitButton: Boolean = true,
    /** Said in the middle of the graph when there are no notes to show (for example "No notes found"). */
    emptyLabel: String? = null,
) {
    // Written notes (no hum) have no pitch line to draw under them.
    val analysis = hum.analysis
    val notes = hum.notes
    if (analysis == null && notes.isEmpty()) return
    val track = analysis?.pitchTrack ?: FloatArray(0)
    val frameSeconds = analysis?.frameSeconds ?: 0.01
    val octave = 12 * hum.settings.octaveShift
    val barSeconds = barSecondsOf(state)
    val beatSeconds = Timeline.beatSeconds(state.settings.bpm)

    // Horizontal zoom and scroll belong to the song. Pitch zoom is the graph's own.
    val currentWindow by rememberUpdatedState(window)
    val changeWindow by rememberUpdatedState(onWindow)
    var area by remember { mutableStateOf(IntSize.Zero) }
    // The note being dragged, drawn in place of the real one until the finger lifts.
    var dragging by remember { mutableStateOf<Pair<Int, PlayedNote>?>(null) }
    val measurer = rememberTextMeasurer()

    // Pitch range: fixed while a note is dragged, so the graph doesn't jump under the finger. The notes set it;
    // the hummed pitch only does where there are none.
    val voiced = track.filter { it > 0f }
    val shown = notes.map { (it.midi - octave).toFloat() }
    val frozenRange = remember { FloatArray(2) }
    if (dragging == null) {
        val range = pitchRange(shown, voiced)
        frozenRange[0] = range.first
        frozenRange[1] = range.second
    }
    val low = frozenRange[0]
    val high = frozenRange[1]

    val density = LocalDensity.current
    val edgePx = with(density) { Sizes.noteEdgeGrab.toPx() }
    val touchPx = with(density) { Sizes.noteTouchHeight.toPx() }
    val slopPx = with(density) { Sizes.dragSlop.toPx() }
    val minWidthPx = with(density) { Sizes.noteMinTouchWidth.toPx() }
    val handleR = with(density) { Sizes.noteHandleRadius.toPx() }

    val zoomY = pitch.zoom
    val scrollY = pitch.scroll
    val w = area.width.toFloat()
    val h = area.height.toFloat()
    pitch.heightPx = h
    val pxPerSecond = if (w > 0) (w / window.span).toFloat() else 1f
    val pxPerSemitone = if (h > 0) h * zoomY / (high - low) else 1f
    fun x(t: Double) = window.x(t, w)
    fun y(midi: Float) = h * zoomY - (midi - low) * pxPerSemitone - scrollY

    // Gesture code runs in a long-lived coroutine: read the latest values through these.
    val latest by rememberUpdatedState(
        GraphView(notes, octave, window, w, pxPerSecond, pxPerSemitone, scrollY, h * zoomY, low, snapSeconds, edgePx, touchPx, handleR, minWidthPx),
    )
    val select by rememberUpdatedState(onSelect)
    val edit by rememberUpdatedState(onEdit)
    val playFrom by rememberUpdatedState(onPlayFrom)
    val takeSeconds by rememberUpdatedState(state.take.seconds)
    val pickedNow by rememberUpdatedState(selected)
    val pitchView by rememberUpdatedState(pitch)

    // Said as the notes are now: recomputed whenever a note is edited, not only when the count or pick changes.
    val description = noteGridDescription(notes, selected)
    Box(
        Modifier.fillMaxWidth().height(height).clip(RiffleyShapes.panel).background(SurfaceHigh)
            .onSizeChanged { area = it }
            .semantics {
                contentDescription = description
                // The grid is drawn, not made of controls: let a screen reader step through the notes.
                customActions = listOf(
                    CustomAccessibilityAction("Select next note") {
                        if (notes.isNotEmpty()) select((selected + 1).coerceAtMost(notes.size - 1)); true
                    },
                    CustomAccessibilityAction("Select previous note") {
                        if (notes.isNotEmpty()) select((selected - 1).coerceAtLeast(0)); true
                    },
                )
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val view = latest
                    val hit = view.hitTest(down.position, pickedNow)
                    // A picked note can be moved or stretched. A touch on any other note starts out like a touch
                    // on empty space (and a tap on it picks it).
                    val grab = hit?.takeIf { it.second != NoteTouch.Select }
                    val tappedNote = hit?.takeIf { it.second == NoteTouch.Select }?.first
                    // Consume so the page doesn't scroll while a note is held.
                    if (grab != null) down.consume()
                    val original = grab?.let { view.notes[it.first] }
                    var result = original
                    var moved = false
                    var cancelled = false
                    var horizontal = currentWindow
                    val width = size.width.toFloat().coerceAtLeast(1f)
                    var total = Offset.Zero
                    var panning = false
                    var pinching = false
                    var gaveUp = false
                    while (true) {
                        val ev = awaitPointerEvent()
                        val pressed = ev.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size >= 2) {
                            // A second finger: drop any edit in progress (nothing is changed) and zoom instead.
                            if (grab != null && !cancelled) {
                                cancelled = true
                                dragging = null
                                result = original
                            }
                            pinching = true
                            pinch(pressed[0], pressed[1]) { zx, zy, centroid, pan ->
                                horizontal = horizontal.transform(
                                    horizontal.zoom * zx, (centroid.x - pan.x) / width, pan.x / width,
                                )
                                changeWindow(horizontal)
                                val before = pitchView.zoom
                                pitchView.zoomBy(zy, centroid.y)
                                if (before == pitchView.zoom) pitchView.scrollBy(-pan.y)
                            }
                            ev.changes.forEach { it.consume() }
                            continue
                        }
                        if (pinching || cancelled) continue
                        val c = pressed[0]
                        if (grab != null) {
                            val d = c.position - down.position
                            if (!moved && (abs(d.x) > slopPx || abs(d.y) > slopPx)) moved = true
                            if (moved) {
                                c.consume()
                                val semis = if (grab.second == NoteTouch.Move) (-d.y / view.pxPerSemitone).roundToInt() else 0
                                val kind = when (grab.second) {
                                    NoteTouch.Start -> NoteGrab.Start
                                    NoteTouch.End -> NoteGrab.End
                                    else -> NoteGrab.Move
                                }
                                result = NoteEdit.drag(original!!, kind, (d.x / view.pxPerSecond).toDouble(), semis, view.snapSeconds)
                                dragging = grab.first to result!!
                            }
                            continue
                        }
                        if (gaveUp) continue
                        // Empty space or an unpicked note: a sideways drag scrolls; an up-down drag is left to
                        // the page unless the pitch axis is zoomed.
                        val d = c.positionChange()
                        total += d
                        if (!panning) {
                            if (abs(total.x) > slopPx && abs(total.x) > abs(total.y)) panning = true
                            else if (abs(total.y) > slopPx && pitchView.zoomed) panning = true
                            else if (abs(total.y) > slopPx) gaveUp = true
                        }
                        if (panning) {
                            c.consume()
                            horizontal = horizontal.movedTo(horizontal.start - d.x * horizontal.span / width)
                            changeWindow(horizontal)
                            if (pitchView.zoomed) pitchView.scrollBy(-d.y)
                        }
                    }
                    dragging = null
                    when {
                        grab != null -> {
                            if (moved && !cancelled && result != original) edit(grab.first, result!!)
                            // A handle drawn over a neighbouring short note: a tap that doesn't move picks the neighbour.
                            else if (!moved && !cancelled && grab.second != NoteTouch.Move) {
                                view.behindHandle(down.position, pickedNow)?.let(select)
                            }
                        }
                        pinching || panning || gaveUp -> Unit
                        tappedNote != null -> select(tappedNote)
                        else -> {
                            select(-1)
                            // Only seek inside the recording: the spare editing bar past it must
                            // not turn a stray tap into a jump to the start.
                            view.window.audioTap(down.position.x, view.width, takeSeconds)?.let(playFrom)
                        }
                    }
                }
            },
    ) {
        val rowStyle = remember { TextStyle(color = TextDim.copy(alpha = 0.8f), fontSize = FontSizes.tiny) }
        Canvas(Modifier.fillMaxSize()) {
            if (w <= 0 || h <= 0) return@Canvas
            // Pitch rows: the black keys a shade darker, so the rows read like a keyboard's, the C lines (octave
            // boundaries) named, and every row once it is tall enough to aim at.
            var m = floor(low).toInt()
            while (m < high) {
                val yy = y(m.toFloat())
                if (isBlackKey(m + octave) && pxPerSemitone >= 8f) {
                    drawRect(Color.Black.copy(alpha = 0.14f), Offset(0f, yy - pxPerSemitone / 2), Size(size.width, pxPerSemitone))
                }
                val isC = (((m + octave) % 12) + 12) % 12 == 0
                if (isC) {
                    val line = yy + pxPerSemitone / 2
                    drawLine(Color.White.copy(alpha = 0.22f), Offset(0f, line), Offset(size.width, line), strokeWidth = 1.5f)
                    val label = measurer.measure(noteName(m + octave), rowStyle)
                    drawText(label, topLeft = Offset(3f, line - label.size.height - 1f))
                } else if (pxPerSemitone >= 10f) {
                    drawLine(Color.White.copy(alpha = 0.04f), Offset(0f, yy + pxPerSemitone / 2), Offset(size.width, yy + pxPerSemitone / 2))
                }
                m++
            }
            // The picked note's pitch row, as a quiet band across the grid.
            notes.getOrNull(selected)?.let { n ->
                val yy = y((n.midi - octave).toFloat())
                drawRect(Color.White.copy(alpha = 0.06f), Offset(0f, yy - pxPerSemitone / 2), Size(size.width, pxPerSemitone))
            }
            // Beat and bar lines; beats only once zoomed in far enough to see them, and the snap grid's own
            // divisions once those are wide enough to tell apart.
            val beatPx = beatSeconds * pxPerSecond
            val subPx = if (snapSeconds > 0) snapSeconds * pxPerSecond else 0.0
            if (subPx >= 12.0 && snapSeconds < beatSeconds - 1e-9) {
                var j = max(0, floor(window.start / snapSeconds).toInt())
                while (true) {
                    val xx = x(j * snapSeconds)
                    if (xx > size.width) break
                    drawLine(Color.White.copy(alpha = 0.03f), Offset(xx, 0f), Offset(xx, size.height))
                    j++
                }
            }
            val step = if (beatPx >= 14) beatSeconds else barSeconds
            val beatsPerStep = (step / beatSeconds).roundToInt().coerceAtLeast(1)
            var i = max(0, floor(window.start / step).toInt())
            while (true) {
                val t = if (step == barSeconds) Timeline.barStart(i + 1, barSeconds) else i * step
                val xx = x(t)
                if (xx > size.width.toFloat()) break
                val beat = i * beatsPerStep
                val alpha = when {
                    beat % (state.settings.beatsPerBar * 4) == 0 -> 0.22f
                    beat % state.settings.beatsPerBar == 0 -> 0.12f
                    else -> 0.05f
                }
                drawLine(Color.White.copy(alpha = alpha), Offset(xx, 0f), Offset(xx, size.height))
                i++
            }
            // Hummed pitch, quietly behind the notes: the notes are what plays.
            track.forEachIndexed { f, p ->
                if (p > 0f) {
                    val xx = x(f * frameSeconds)
                    if (xx >= 0 && xx <= size.width) drawCircle(Cream.copy(alpha = 0.3f), radius = 1.8f, center = Offset(xx, y(p)))
                }
            }
            // Notes, drawn at the hummed octave so they sit on the dots.
            var pickedBox: Triple<Float, Float, Float>? = null
            notes.forEachIndexed { index, note ->
                val n = dragging?.takeIf { it.first == index }?.second ?: note
                val x0 = x(n.start)
                val x1 = x(n.end)
                if (x1 < -handleR || x0 > size.width + handleR) return@forEachIndexed
                val yy = y((n.midi - octave).toFloat())
                val top = Offset(x0, yy - pxPerSemitone / 2)
                val box = Size(max(2f, x1 - x0 - 1f), max(3f, pxPerSemitone))
                val picked = index == selected
                // Softer notes are fainter, so velocity can be seen at a glance.
                // Ordinary notes pale green, fainter the softer they are; the picked note yellow.
                drawRect(
                    if (picked) Accent else Beat.copy(alpha = velocityAlpha(n.velocity)),
                    topLeft = top, size = box,
                )
                if (picked) {
                    drawRect(Color.White, topLeft = top, size = box, style = Stroke(width = 2f))
                    pickedBox = Triple(x0, x0 + box.width, yy)
                }
            }
            // Resize handles on the picked note: a round white dot on each end of the span the note is touched by
            // (its own ends, or further out for a note too short to grab), drawn last so no neighbour hides them.
            // Each dot is exactly where it can be caught.
            pickedBox?.let { (x0, x1, yy) ->
                val (e0, e1) = touchSpan(x0, x1, minWidthPx)
                for (edge in listOf(e0, e1)) {
                    drawCircle(Color.White, radius = handleR * 0.65f, center = Offset(edge, yy))
                    drawCircle(Background, radius = handleR * 0.65f, center = Offset(edge, yy), style = Stroke(width = 2f))
                }
            }
            // Where Play starts, marked as on the guitar waveform.
            if (state.transport != Transport.Playing && state.playFromSeconds > 0.0) {
                val xx = x(state.playFromSeconds)
                if (xx in 0f..size.width) {
                    drawLine(Accent.copy(alpha = 0.6f), Offset(xx, 0f), Offset(xx, size.height), strokeWidth = 2f)
                    val s = 9f
                    drawPath(Path().apply { moveTo(xx - s, 0f); lineTo(xx + s, 0f); lineTo(xx, s * 1.4f); close() }, Accent)
                }
            }
            if (state.transport == Transport.Playing) {
                val xx = x(state.positionSeconds)
                if (xx in 0f..size.width) drawLine(Color.White, Offset(xx, 0f), Offset(xx, size.height), strokeWidth = 3f)
            }
        }
        // The dragged or picked note's name, else the melody's range.
        val label = dragging?.second?.let { noteName(it.midi) }
            ?: notes.getOrNull(selected)?.let { "${noteName(it.midi)} · ${(it.velocity * 100).roundToInt()}%" }
            ?: if (notes.isNotEmpty()) "${noteName(notes.minOf { it.midi })}–${noteName(notes.maxOf { it.midi })}" else null
        if (label != null) {
            Text(
                label,
                color = TextDim,
                fontSize = FontSizes.tiny,
                modifier = Modifier.align(Alignment.TopEnd).padding(Spacing.s),
            )
        }
        if (emptyLabel != null && notes.isEmpty()) {
            Text(emptyLabel, color = Cream, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
        }
        if (fitButton && (window.zoom > 1.01f || window.start > 0.0 || pitch.zoomed)) {
            TextButton(
                onClick = {
                    onWindow(window.fitted())
                    pitch.reset()
                },
                modifier = Modifier.align(Alignment.TopStart),
            ) { Text("Fit", fontSize = FontSizes.tiny) }
        }
    }
}

/** Note fill: the default velocity draws as before (0.85), softer notes fade towards 0.3. */
private fun velocityAlpha(velocity: Float): Float =
    (0.3f + 0.55f * (velocity / PlayedNote.DEFAULT_VELOCITY)).coerceIn(0.3f, 1f)

/** A snapshot of the graph's layout, for hit-testing touches. */
private class GraphView(
    val notes: List<PlayedNote>,
    val octave: Int,
    val window: LaneWindow,
    val width: Float,
    val pxPerSecond: Float,
    val pxPerSemitone: Float,
    val scrollY: Float,
    val contentHeight: Float,
    val low: Float,
    val snapSeconds: Double,
    val edgePx: Float,
    val touchPx: Float,
    val handleR: Float,
    val minWidthPx: Float,
) {
    private val boxes = notes.map { n ->
        NoteBox(
            window.x(n.start, width), window.x(n.end, width),
            contentHeight - ((n.midi - octave) - low) * pxPerSemitone - scrollY,
        )
    }
    private val rowHalf = max(3f, pxPerSemitone) / 2

    /** The note under [p] and what touching it does (see [hitNote]), or null for empty space. */
    fun hitTest(p: Offset, selected: Int): Pair<Int, NoteTouch>? =
        hitNote(boxes, p, selected, rowHalf, max(touchPx, pxPerSemitone) / 2, edgePx, handleR, minWidthPx)

    /** The note a tap on a handle picks instead, where the handle is drawn over another note (see [noteBehindHandle]). */
    fun behindHandle(p: Offset, selected: Int): Int? = noteBehindHandle(boxes, p, selected, rowHalf)
}

/**
 * One step of a two-finger pinch: zoom across from how the fingers' sideways
 * gap changed, zoom up-down from the up-down gap (so the graph can be zoomed
 * in time or pitch alone), plus how far the fingers moved together.
 */
private fun pinch(
    a: PointerInputChange,
    b: PointerInputChange,
    apply: (zoomX: Float, zoomY: Float, centroid: Offset, pan: Offset) -> Unit,
) {
    fun ratio(now: Float, before: Float) = if (before > 40f && now > 40f) now / before else 1f
    val zx = ratio(abs(a.position.x - b.position.x), abs(a.previousPosition.x - b.previousPosition.x))
    val zy = ratio(abs(a.position.y - b.position.y), abs(a.previousPosition.y - b.previousPosition.y))
    val centroid = (a.position + b.position) / 2f
    val before = (a.previousPosition + b.previousPosition) / 2f
    apply(zx, zy, centroid, centroid - before)
}
