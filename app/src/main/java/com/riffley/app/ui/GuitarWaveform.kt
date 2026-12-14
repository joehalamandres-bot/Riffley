package com.riffley.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import com.riffley.app.audio.Transport
import com.riffley.app.ui.theme.Accent
import com.riffley.app.ui.theme.Beat
import com.riffley.app.ui.theme.CutHandle
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.RecordRed
import com.riffley.app.ui.theme.RiffleyFonts
import com.riffley.app.ui.theme.RiffleyShapes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.TextDim
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** How far the guitar waveform zooms in. */
internal const val MAX_WAVE_ZOOM = 16f

/** Bar-number steps the ruler can label (every bar, every 2, every 4...). */
private val RULER_STEPS = intArrayOf(1, 2, 4, 8, 16, 32, 64)

internal fun barSecondsOf(state: RecorderUiState) = state.settings.beatsPerBar * 60.0 / state.settings.bpm

/** Bars the whole take spans, cut-off part included. */
internal fun takeBars(state: RecorderUiState) = ceil(state.take.seconds / barSecondsOf(state) - 0.01).toInt().coerceAtLeast(1)

/**
 * What part of the take the waveform shows: [zoom] 1 = all of it, 2 = half...,
 * starting [start] seconds in. Kept by the track so the zoom buttons can change it.
 */
internal data class WaveView(val zoom: Float = 1f, val start: Double = 0.0) {
    /** Keeps the view inside a take [total] seconds long. */
    fun clamped(total: Double): WaveView {
        val z = zoom.coerceIn(1f, MAX_WAVE_ZOOM)
        return WaveView(z, start.coerceIn(0.0, max(0.0, total - total / z)))
    }

    /** Zooms to [newZoom], keeping the time at fraction [anchor] (0..1) of the width where it is. */
    fun zoomedTo(newZoom: Float, total: Double, anchor: Float = 0.5f): WaveView {
        val span = total / zoom
        val at = start + anchor * span
        val z = newZoom.coerceIn(1f, MAX_WAVE_ZOOM)
        return WaveView(z, at - anchor * total / z).clamped(total)
    }
}

/**
 * The guitar take's waveform. The full view (not [compact]) has a bar ruler on
 * top and can zoom ([view]). Touches on it:
 *  - tap: play from there (and let go of picked bars);
 *  - drag the orange handle: move the cut (snaps to a bar line);
 *  - drag elsewhere on the wave: pick whole bars;
 *  - drag the ruler, or two fingers: scroll when zoomed in; pinch: zoom.
 */
@Composable
internal fun GuitarWaveform(
    state: RecorderUiState,
    onTrimAt: (Double) -> Unit,
    compact: Boolean = false,
    picked: IntRange? = null,
    onPick: (IntRange?) -> Unit = {},
    view: WaveView = WaveView(),
    onView: (WaveView) -> Unit = {},
    onPlayFrom: (Double) -> Unit = {},
) {
    val take = state.take
    val barSeconds = barSecondsOf(state)
    val editable = !compact && take.hasAudio && !take.live && state.transport != Transport.Recording &&
        state.transport != Transport.CountIn
    // While recording, the view grows from a 16-second window; zoom is for a finished take.
    val zoomable = !compact && !take.live
    val totalSeconds = when {
        compact -> max(0.001, take.trimSeconds ?: take.seconds)
        take.live -> max(take.seconds, 16.0)
        else -> max(take.seconds, 0.001)
    }
    val shown = if (zoomable) view.clamped(totalSeconds) else WaveView()
    val span = totalSeconds / shown.zoom
    val start = shown.start
    val showRuler = !compact && take.hasAudio
    val playing = state.transport == Transport.Playing

    // Zoomed in while playing: keep the playhead in sight.
    LaunchedEffect(state.positionSeconds, playing, shown.zoom) {
        if (!playing || shown.zoom <= 1f) return@LaunchedEffect
        val p = state.positionSeconds
        if (p < start || p > start + span * 0.95) onView(WaveView(shown.zoom, p - span * 0.05).clamped(totalSeconds))
    }

    val currentState by rememberUpdatedState(state)
    val currentView by rememberUpdatedState(shown)
    val currentTotal by rememberUpdatedState(totalSeconds)
    val currentOnTrim by rememberUpdatedState(onTrimAt)
    val currentOnPick by rememberUpdatedState(onPick)
    val currentOnView by rememberUpdatedState(onView)
    val currentOnPlayFrom by rememberUpdatedState(onPlayFrom)
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = TextDim, fontSize = FontSizes.tiny, fontFamily = RiffleyFonts.numbers)

    Column(
        Modifier
            .fillMaxWidth()
            .pointerInput(editable) {
                if (!editable) return@pointerInput
                val grab = Sizes.trimHandleGrab.toPx()
                val rulerPx = if (showRuler) Sizes.barRuler.toPx() else 0f
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val v0 = currentView
                    val total0 = currentTotal
                    fun pxPerSecond(v: WaveView) = size.width / (total0 / v.zoom)
                    fun secondsAt(x: Float, v: WaveView = currentView) = v.start + x / pxPerSecond(v)
                    fun barAt(x: Float): Int =
                        (floor(secondsAt(x) / barSecondsOf(currentState)).toInt() + 1).coerceIn(1, takeBars(currentState))
                    val t = currentState.take
                    val handleX = (((t.trimSeconds ?: t.seconds) - v0.start) * pxPerSecond(v0)).toFloat()
                    val inRuler = down.position.y < rulerPx
                    val onHandle = !inRuler && abs(down.position.x - handleX) <= grab
                    // Only a drag that starts on the handle moves it, so a stray swipe
                    // across the waveform can't cut most of the take away.
                    var mode = 0 // 0 = not yet, 1 = handle, 2 = pick, 3 = scroll, 4 = pinch
                    var anchorBar = 0
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            // A tap: play from here.
                            if (mode == 0) {
                                currentOnPick(null)
                                currentOnPlayFrom(secondsAt(down.position.x).coerceAtLeast(0.0))
                            }
                            break
                        }
                        if (pressed.size >= 2) {
                            // Two fingers: pinch to zoom, move to scroll.
                            mode = 4
                            val v = currentView
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = true)
                            val anchor = (centroid.x / size.width).coerceIn(0f, 1f)
                            var next = v.zoomedTo(v.zoom * zoom, total0, anchor)
                            next = next.copy(start = next.start - pan.x / pxPerSecond(next)).clamped(total0)
                            currentOnView(next)
                            event.changes.forEach { it.consume() }
                            continue
                        }
                        if (mode == 4) { event.changes.forEach { it.consume() }; continue }
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (mode == 0) {
                            val dx = abs(change.position.x - down.position.x)
                            val dy = abs(change.position.y - down.position.y)
                            if (dx > viewConfiguration.touchSlop && dx >= dy) {
                                mode = when {
                                    onHandle -> 1
                                    inRuler && currentView.zoom > 1f -> 3
                                    else -> 2
                                }
                                if (mode == 2) {
                                    anchorBar = barAt(down.position.x)
                                    currentOnPick(anchorBar..anchorBar)
                                }
                            } else if (dy > viewConfiguration.touchSlop) {
                                break // an up-down drag scrolls the page
                            } else {
                                continue
                            }
                        }
                        change.consume()
                        when (mode) {
                            1 -> currentOnTrim(secondsAt(change.position.x).coerceIn(0.0, t.seconds))
                            2 -> {
                                val bar = barAt(change.position.x)
                                currentOnPick(min(anchorBar, bar)..max(anchorBar, bar))
                            }
                            3 -> {
                                val v = currentView
                                val dx = change.position.x - change.previousPosition.x
                                currentOnView(v.copy(start = v.start - dx / pxPerSecond(v)).clamped(total0))
                            }
                        }
                    }
                }
            },
    ) {
        if (showRuler) {
            // Bar numbers over the wave, centred in their bar: every bar when there's
            // room, else every 2nd, 4th... (and bar 1). Taller ticks end each group.
            Canvas(Modifier.fillMaxWidth().height(Sizes.barRuler)) {
                val pxPerSecond = size.width / span
                val barPx = (barSeconds * pxPerSecond).toFloat()
                val minGap = Sizes.barLabelGap.toPx()
                val step = RULER_STEPS.firstOrNull { it * barPx >= minGap } ?: RULER_STEPS.last()
                val bars = ceil(totalSeconds / barSeconds - 0.01).toInt().coerceAtLeast(1)
                val first = max(0, floor(start / barSeconds).toInt())
                val last = min(bars, ceil((start + span) / barSeconds).toInt())
                for (b in first..last) {
                    val x = ((b * barSeconds - start) * pxPerSecond).toFloat()
                    val major = b % step == 0
                    val tick = if (major) size.height * 0.45f else size.height * 0.2f
                    drawLine(
                        Color.White.copy(alpha = if (major) 0.35f else 0.15f),
                        Offset(x, size.height - tick), Offset(x, size.height),
                        strokeWidth = if (major) 2f else 1f,
                    )
                    val bar = b + 1
                    if (bar <= bars && (bar % step == 0 || bar == 1)) {
                        val text = measurer.measure(bar.toString(), labelStyle)
                        val cx = x + barPx / 2f - text.size.width / 2f
                        if (cx + text.size.width > 0f && cx < size.width) {
                            drawText(text, topLeft = Offset(cx, (size.height - text.size.height) / 2f - 1f))
                        }
                    }
                }
                // Where Play starts.
                if (!take.live && state.playFromSeconds > 0.0) {
                    val x = ((state.playFromSeconds - start) * pxPerSecond).toFloat()
                    if (x in -8f..size.width + 8f) {
                        val s = size.height * 0.45f
                        val path = Path().apply {
                            moveTo(x - s * 0.6f, size.height - s); lineTo(x + s * 0.6f, size.height - s)
                            lineTo(x, size.height); close()
                        }
                        drawPath(path, Accent)
                    }
                }
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(if (compact) Sizes.noteStrip else Sizes.waveformHeight)
                .clip(RiffleyShapes.panel),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                // A blank ruled lane gives the first take a home without implying tab detection.
                if (take.peaks.isEmpty()) {
                    repeat(6) { line ->
                        val y = size.height * (line + 0.5f) / 6f
                        drawLine(Beat.copy(alpha = 0.42f), Offset(0f, y), Offset(size.width, y))
                    }
                }
                val pxPerSecond = size.width / span
                fun x(seconds: Double) = ((seconds - start) * pxPerSecond).toFloat()

                // Bar lines, so the take reads against the grid (bars 1, 5, 9... stronger).
                if (take.hasAudio) {
                    val first = max(0, floor(start / barSeconds).toInt())
                    var bar = first
                    while (bar * barSeconds <= min(totalSeconds, start + span) + 1e-9) {
                        val bx = x(bar * barSeconds)
                        val strong = bar % 4 == 0
                        drawLine(
                            color = Color.White.copy(alpha = if (strong) 0.18f else 0.07f),
                            start = Offset(bx, 0f),
                            end = Offset(bx, size.height),
                            strokeWidth = if (strong) 2f else 1f,
                        )
                        bar++
                    }
                }

                val n = take.peaks.size
                if (n > 0) {
                    val bucketSeconds = take.seconds / n
                    val mid = size.height / 2f
                    val color = if (take.live) RecordRed else Beat
                    val from = floor(start / bucketSeconds).toInt().coerceIn(0, n)
                    val to = ceil((start + span) / bucketSeconds).toInt().coerceIn(0, n)
                    val step = max(1, ((to - from) / size.width).toInt()) // at most one bar per pixel
                    var i = from
                    while (i < to) {
                        var peak = 0f
                        for (j in i until min(n, i + step)) peak = max(peak, take.peaks[j])
                        val h = (peak.coerceIn(0f, 1f) * (size.height * 0.48f)).coerceAtLeast(1f)
                        drawRect(
                            color = color,
                            topLeft = Offset(x(i * bucketSeconds), mid - h),
                            size = Size(max(1f, (step * bucketSeconds * pxPerSecond).toFloat() - 0.5f), h * 2),
                        )
                        i += step
                    }
                }

                // Picked bars are highlighted.
                if (picked != null && editable) {
                    val x0 = x((picked.first - 1) * barSeconds)
                    val x1 = x(min(picked.last * barSeconds, totalSeconds))
                    drawRect(Accent.copy(alpha = 0.28f), topLeft = Offset(x0, 0f), size = Size(x1 - x0, size.height))
                }

                // The part cut off is dimmed, with a handle at the cut.
                val trim = take.trimSeconds
                if (!compact && take.hasAudio && !take.live) {
                    val atEnd = trim == null || trim >= take.seconds
                    var hx = x(trim ?: take.seconds)
                    // The take's own end stays in reach at the right edge.
                    if (atEnd && hx in size.width - 6f..size.width + 1f) hx = size.width - 6f
                    if (trim != null && hx < size.width) {
                        val dimFrom = max(0f, hx)
                        drawRect(Color.Black.copy(alpha = 0.55f), topLeft = Offset(dimFrom, 0f), size = Size(size.width - dimFrom, size.height))
                    }
                    if (hx in -12f..size.width + 12f) {
                        drawLine(CutHandle, Offset(hx, 0f), Offset(hx, size.height), strokeWidth = 5f)
                        drawCircle(CutHandle, radius = 11f, center = Offset(hx, size.height / 2f))
                    }
                }

                // Where Play starts (a faint line), and the playhead while playing.
                if (!take.live && take.hasAudio && !playing && state.playFromSeconds > 0.0) {
                    val px = x(state.playFromSeconds)
                    drawLine(Accent.copy(alpha = 0.6f), Offset(px, 0f), Offset(px, size.height), strokeWidth = 2f)
                }
                if (playing && take.hasAudio) {
                    val px = x(state.positionSeconds)
                    if (px in 0f..size.width) drawLine(Accent, Offset(px, 0f), Offset(px, size.height), strokeWidth = 4f)
                }
            }
        }
    }
}
