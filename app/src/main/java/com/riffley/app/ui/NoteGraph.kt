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
import androidx.compose.ui.unit.IntSize
import com.riffley.app.audio.Transport
import com.riffley.app.data.NoteEdit
import com.riffley.app.data.NoteGrab
import com.riffley.app.data.PlayedNote
import com.riffley.app.data.Timeline
import com.riffley.app.data.noteName
import com.riffley.app.ui.theme.Accent
import com.riffley.app.ui.theme.Beat
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.RiffleyShapes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.SurfaceHigh
import com.riffley.app.ui.theme.TextDim
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Vertical magnification is local to the pitch axis. */
private const val MAX_ZOOM_Y = 4f

/**
 * The melody graph: hummed pitch (dots) and the notes made from it (bars),
 * against the bar grid. Editable like a DAW piano roll:
 *  - drag a note to move it in time and pitch,
 *  - drag either end of a note to make it shorter or longer,
 *  - tap a note to pick it (then it can be deleted), tap empty space to let go
 *    and to play from there (like the guitar waveform: snaps to a beat),
 *  - pinch to zoom (sideways zooms time, up-down zooms pitch), drag empty
 *    space sideways to scroll into the spare editing bar, even at 1×.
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

    // Horizontal zoom and scroll belong to the song. Pitch zoom stays local.
    val currentWindow by rememberUpdatedState(window)
    val changeWindow by rememberUpdatedState(onWindow)
    var area by remember { mutableStateOf(IntSize.Zero) }
    var zoomY by remember { mutableFloatStateOf(1f) }
    var scrollY by remember { mutableFloatStateOf(0f) }
    // The note being dragged, drawn in place of the real one until the finger lifts.
    var dragging by remember { mutableStateOf<Pair<Int, PlayedNote>?>(null) }

    // Pitch range: fixed while a note is dragged, so the graph doesn't jump under the finger.
    val voiced = track.filter { it > 0f }
    val shown = notes.map { (it.midi - octave).toFloat() }
    val lowest = min(voiced.minOrNull() ?: 60f, shown.minOrNull() ?: 60f)
    val highest = max(voiced.maxOrNull() ?: 72f, shown.maxOrNull() ?: 72f)
    val frozenRange = remember { FloatArray(2) }
    if (dragging == null) {
        frozenRange[0] = floor(lowest) - 3f
        frozenRange[1] = max(ceil(highest) + 3f, frozenRange[0] + 14f)
    }
    val low = frozenRange[0]
    val high = frozenRange[1]

    val density = LocalDensity.current
    val edgePx = with(density) { Sizes.noteEdgeGrab.toPx() }
    val touchPx = with(density) { Sizes.noteTouchHeight.toPx() }
    val slopPx = with(density) { Sizes.dragSlop.toPx() }

    val w = area.width.toFloat()
    val h = area.height.toFloat()
    val pxPerSecond = if (w > 0) (w / window.span).toFloat() else 1f
    val pxPerSemitone = if (h > 0) h * zoomY / (high - low) else 1f
    fun x(t: Double) = window.x(t, w)
    fun y(midi: Float) = h * zoomY - (midi - low) * pxPerSemitone - scrollY

    // Gesture code runs in a long-lived coroutine: read the latest values through these.
    val latest by rememberUpdatedState(
        GraphView(notes, octave, window, w, pxPerSecond, pxPerSemitone, scrollY, h * zoomY, low, snapSeconds, edgePx, touchPx),
    )
    val select by rememberUpdatedState(onSelect)
    val edit by rememberUpdatedState(onEdit)
    val playFrom by rememberUpdatedState(onPlayFrom)
    val takeSeconds by rememberUpdatedState(state.take.seconds)

    Box(
        Modifier.fillMaxWidth().height(Sizes.pianoRollHeight).clip(RiffleyShapes.panel).background(SurfaceHigh)
            .onSizeChanged { area = it }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val view = latest
                    val hit = view.hitTest(down.position)
                    if (hit != null) {
                        // A note: move it, or stretch an end. Consume so the page doesn't scroll.
                        down.consume()
                        val (index, grab) = hit
                        val original = view.notes[index]
                        select(index)
                        var moved = false
                        var result = original
                        while (true) {
                            val ev = awaitPointerEvent()
                            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) break
                            val d = c.position - down.position
                            if (!moved && (abs(d.x) > slopPx || abs(d.y) > slopPx)) moved = true
                            if (moved) {
                                c.consume()
                                val semis = if (grab == NoteGrab.Move) (-d.y / view.pxPerSemitone).roundToInt() else 0
                                result = NoteEdit.drag(original, grab, (d.x / view.pxPerSecond).toDouble(), semis, view.snapSeconds)
                                dragging = index to result
                            }
                        }
                        dragging = null
                        if (moved && result != original) edit(index, result)
                    } else {
                        // Empty space: tap lets go of the picked note; two fingers zoom;
                        // a sideways drag scrolls. An up-down drag is left to the page.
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
                                pinching = true
                                pinch(pressed[0], pressed[1]) { zx, zy, centroid, pan ->
                                    horizontal = horizontal.transform(
                                        horizontal.zoom * zx, (centroid.x - pan.x) / width, pan.x / width,
                                    )
                                    changeWindow(horizontal)
                                    val nzy = (zoomY * zy).coerceIn(1f, MAX_ZOOM_Y)
                                    val y = (scrollY + centroid.y - pan.y) * (nzy / zoomY) - centroid.y
                                    scrollY = y.coerceIn(0f, size.height * (nzy - 1f))
                                    zoomY = nzy
                                }
                                ev.changes.forEach { it.consume() }
                                continue
                            }
                            if (pinching || gaveUp) continue
                            val c = pressed[0]
                            val d = c.positionChange()
                            total += d
                            if (!panning) {
                                if (abs(total.x) > slopPx && abs(total.x) > abs(total.y)) panning = true
                                else if (abs(total.y) > slopPx && zoomY > 1.01f) panning = true
                                else if (abs(total.y) > slopPx) gaveUp = true
                            }
                            if (panning) {
                                c.consume()
                                horizontal = horizontal.movedTo(horizontal.start - d.x * horizontal.span / width)
                                changeWindow(horizontal)
                                if (zoomY > 1.01f) {
                                    scrollY = (scrollY - d.y).coerceIn(0f, size.height * (zoomY - 1f))
                                }
                            }
                        }
                        if (!panning && !pinching && !gaveUp) {
                            select(-1)
                            // Only seek inside the recording: the spare editing bar past it must
                            // not turn a stray tap into a jump to the start.
                            view.window.audioTap(down.position.x, view.width, takeSeconds)?.let(playFrom)
                        }
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            if (w <= 0 || h <= 0) return@Canvas
            // Beat and bar lines; beats only once zoomed in far enough to see them.
            val beatPx = beatSeconds * pxPerSecond
            val step = if (beatPx >= 14) beatSeconds else barSeconds
            val beatsPerStep = (step / beatSeconds).roundToInt().coerceAtLeast(1)
            var i = max(0, floor(window.start / step).toInt())
            while (true) {
                val t = if (step == barSeconds) Timeline.barStart(i + 1, barSeconds) else i * step
                val xx = x(t)
                if (xx > size.width.toFloat()) break
                val beat = i * beatsPerStep
                val alpha = when {
                    beat % (state.settings.beatsPerBar * 4) == 0 -> 0.20f
                    beat % state.settings.beatsPerBar == 0 -> 0.10f
                    else -> 0.04f
                }
                drawLine(Color.White.copy(alpha = alpha), Offset(xx, 0f), Offset(xx, size.height))
                i++
            }
            // Pitch rows once they're tall enough to aim at; C lines always, for orientation.
            var m = ceil(low).toInt()
            while (m < high) {
                val yy = y(m.toFloat())
                val isC = ((m % 12) + 12) % 12 == 0
                if (isC) drawLine(Color.White.copy(alpha = 0.12f), Offset(0f, yy), Offset(size.width, yy))
                else if (pxPerSemitone >= 10f) drawLine(Color.White.copy(alpha = 0.03f), Offset(0f, yy), Offset(size.width, yy))
                m++
            }
            // Notes, drawn at the hummed octave so they sit on the dots.
            notes.forEachIndexed { index, note ->
                val n = dragging?.takeIf { it.first == index }?.second ?: note
                val x0 = x(n.start)
                val x1 = x(n.end)
                if (x1 < 0 || x0 > size.width) return@forEachIndexed
                val yy = y((n.midi - octave).toFloat())
                val top = Offset(x0, yy - pxPerSemitone / 2)
                val box = Size(max(2f, x1 - x0 - 1f), max(3f, pxPerSemitone))
                val picked = index == selected
                // Softer notes are fainter, so velocity can be seen at a glance.
                drawRect(Accent.copy(alpha = if (picked) 1f else velocityAlpha(n.velocity)), topLeft = top, size = box)
                if (picked) {
                    drawRect(Color.White, topLeft = top, size = box, style = Stroke(width = 2f))
                    // Grab marks on both ends.
                    val gy = yy - min(pxPerSemitone, 18f) / 2
                    val gh = min(pxPerSemitone, 18f)
                    drawLine(Color.White, Offset(x0 + 3f, gy), Offset(x0 + 3f, gy + gh), strokeWidth = 3f)
                    drawLine(Color.White, Offset(x1 - 4f, gy), Offset(x1 - 4f, gy + gh), strokeWidth = 3f)
                }
            }
            // Hummed pitch.
            track.forEachIndexed { f, p ->
                if (p > 0f) {
                    val xx = x(f * frameSeconds)
                    if (xx >= 0 && xx <= size.width) drawCircle(Beat, radius = 2.2f, center = Offset(xx, y(p)))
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
        if (window.zoom > 1.01f || window.start > 0.0 || zoomY > 1.01f) {
            TextButton(
                onClick = {
                    onWindow(window.fitted())
                    zoomY = 1f
                    scrollY = 0f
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
) {
    /** The note under [p] and which part of it was grabbed, or null for empty space. */
    fun hitTest(p: Offset): Pair<Int, NoteGrab>? {
        var best: Pair<Int, NoteGrab>? = null
        var bestDist = Float.MAX_VALUE
        val half = max(touchPx, pxPerSemitone) / 2
        notes.forEachIndexed { i, n ->
            val x0 = window.x(n.start, width)
            val x1 = window.x(n.end, width)
            val cy = contentHeight - ((n.midi - octave) - low) * pxPerSemitone - scrollY
            val dy = abs(p.y - cy)
            if (dy > half) return@forEachIndexed
            // End zones reach a little past the note, and never take more than a
            // third of a short note, so short notes can still be moved.
            val zone = min(edgePx, (x1 - x0) / 3)
            val grab = when {
                p.x >= x1 - zone && p.x <= x1 + edgePx -> NoteGrab.End
                p.x <= x0 + zone && p.x >= x0 - edgePx -> NoteGrab.Start
                p.x in x0..x1 -> NoteGrab.Move
                else -> return@forEachIndexed
            }
            if (dy < bestDist) {
                bestDist = dy
                best = i to grab
            }
        }
        return best
    }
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
