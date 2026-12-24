package com.riffley.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.riffley.app.audio.Transport
import com.riffley.app.data.Groove
import com.riffley.app.data.Timeline
import com.riffley.app.ui.theme.Accent
import com.riffley.app.ui.theme.Beat
import com.riffley.app.ui.theme.Cream
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.RecordRed
import com.riffley.app.ui.theme.RiffleyFonts
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.TextDim
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// The compact arrangement: one bar ruler shared by every track row, and the
// read-only strips that sit under each row's heading. Every strip spans the full
// content width and draws with the same window, so bar lines and playheads line up.

/**
 * The window every row of the arrangement draws with. A guitar take being recorded grows in its own view
 * (at least 16 s); otherwise the shared [window], zoomed only while an editor that can zoom is open.
 */
internal fun arrangementWindow(state: RecorderUiState, window: LaneWindow, editing: Boolean): LaneWindow {
    val take = state.take
    return when {
        take.live -> LaneWindow(max(take.seconds, 16.0), max(take.seconds, 16.0))
        editing -> window
        else -> window.fitted()
    }
}

/** Where the playhead is drawn: the song position while playing, else where Play starts. */
internal fun playheadSeconds(state: RecorderUiState): Double =
    if (state.transport == Transport.Playing) state.positionSeconds else state.playFromSeconds

/**
 * The bar ruler over the whole arrangement. Tap a bar number to play from that bar; drag sideways to scroll
 * when zoomed in. The marker shows where Play starts (or the song position while playing).
 */
@Composable
internal fun ArrangementRuler(
    state: RecorderUiState,
    window: LaneWindow,
    onWindow: (LaneWindow) -> Unit,
    onPlayFrom: (Double) -> Unit,
    enabled: Boolean,
) {
    val barSeconds = barSecondsOf(state)
    val bars = max(1, Timeline.barsFor(window.fit, barSeconds))
    val gridBars = Timeline.barsFor(window.extent, barSeconds)
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = TextDim, fontSize = FontSizes.caption, fontFamily = RiffleyFonts.numbers,
        fontWeight = FontWeight.Bold)
    val density = LocalDensity.current
    val sample = remember(measurer, bars, density) { measurer.measure(bars.toString(), labelStyle) }
    val textWidth = sample.size.width + with(density) { Spacing.xs.roundToPx() }
    val target = max(with(density) { Sizes.rulerTarget.roundToPx() }, textWidth * 2)
    val currentView by rememberUpdatedState(window)
    val currentOnView by rememberUpdatedState(onWindow)
    val currentOnPlayFrom by rememberUpdatedState(onPlayFrom)
    val seeking = enabled && !state.take.live

    BoxWithConstraints(
        Modifier.fillMaxWidth().height(Sizes.sharedRuler).clipToBounds()
            .pointerInput(seeking, barSeconds, bars, target, textWidth) {
                if (!seeking) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val width = size.width.toFloat()
                    if (width <= 0f) return@awaitEachGesture
                    val initial = currentView
                    var moving = initial
                    var dragging = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            if (!dragging && (change.position - down.position).getDistance() <= viewConfiguration.touchSlop) {
                                val labels = initial.rulerLabels(size.width, barSeconds, bars, target, textWidth)
                                initial.rulerTap(down.position.x, labels, target, barSeconds)?.let {
                                    currentOnPlayFrom(it)
                                    change.consume()
                                }
                            }
                            break
                        }
                        val dx = change.position.x - down.position.x
                        if (!dragging) {
                            if (abs(dx) > viewConfiguration.touchSlop && initial.zoom > 1f) dragging = true
                            else continue
                        }
                        change.consume()
                        moving = moving.movedTo(moving.start - (change.position.x - change.previousPosition.x) * moving.span / width)
                        currentOnView(moving)
                    }
                }
            },
    ) {
        val labels = window.rulerLabels(constraints.maxWidth, barSeconds, bars, target, textWidth)
        val touchWidth = with(density) { target.toDp() }
        // The parent handles touches once; expose the same rectangles to accessibility services.
        if (seeking) for (label in labels) {
            Box(
                Modifier.absoluteOffset { IntOffset(label.left, 0) }.width(touchWidth).height(Sizes.sharedRuler)
                    .semantics {
                        role = Role.Button
                        contentDescription = "Bar ${label.bar}"
                        onClick(label = "Play from bar ${label.bar}") {
                            onPlayFrom(Timeline.barStart(label.bar, barSeconds))
                            true
                        }
                    },
            )
        }
        Canvas(Modifier.fillMaxSize()) {
            val tick = Sizes.rulerTick.toPx()
            val first = max(0, floor(window.start / barSeconds).toInt())
            val last = min(gridBars, ceil(window.end / barSeconds).toInt())
            for (index in first..last) {
                val x = window.x(Timeline.barStart(index + 1, barSeconds), size.width)
                drawLine(TextDim.copy(alpha = 0.45f), Offset(x, size.height - tick / 2), Offset(x, size.height))
            }
            for (label in labels) {
                val x = label.x.toFloat()
                val text = measurer.measure(label.bar.toString(), labelStyle)
                drawText(text, topLeft = Offset(x + 3f, (size.height - tick - text.size.height) / 2f))
                drawLine(if (label.bar == 1) Accent else TextDim, Offset(x, size.height - tick), Offset(x, size.height), 2f)
            }
            drawLine(TextDim.copy(alpha = 0.3f), Offset(0f, size.height - 1f), Offset(size.width, size.height - 1f))
            if (!state.take.live && state.take.hasAudio) {
                val x = window.x(playheadSeconds(state), size.width)
                if (x in 0f..size.width) {
                    val path = Path().apply {
                        moveTo(max(0f, x - tick * 0.7f), size.height - tick)
                        lineTo(min(size.width, x + tick * 0.7f), size.height - tick)
                        lineTo(x, size.height)
                        close()
                    }
                    drawPath(path, Accent)
                }
            }
        }
    }
}

/**
 * The drum row's strip: the chosen groove is a two-bar loop played from bar 1 to the end of the song, so the strip
 * shows those loops on the shared bar grid. Nothing is drawn where nothing plays.
 */
@Composable
internal fun DrumStrip(state: RecorderUiState, window: LaneWindow) {
    val barSeconds = barSecondsOf(state)
    val bars = state.songBars
    val loops = drumLoops(bars)
    Canvas(Modifier.fillMaxWidth().height(Sizes.drumStrip).clipToBounds()) {
        barLines(window, barSeconds, Timeline.barsFor(window.extent, barSeconds))
        val gap = 2.dp.toPx()
        for (loop in loops) {
            val x0 = window.x(loop.first * barSeconds, size.width) + gap
            val x1 = window.x((loop.last + 1) * barSeconds, size.width) - gap
            if (x1 > 0f && x0 < size.width && x1 > x0) {
                drawRoundRect(Beat.copy(alpha = 0.32f), Offset(x0, size.height * 0.2f), Size(x1 - x0, size.height * 0.6f),
                    CornerRadius(4.dp.toPx()))
                // The loop's bars, divided where each later bar starts.
                for (b in loop.first + 1..loop.last) {
                    val bx = window.x(b * barSeconds, size.width)
                    drawLine(Beat.copy(alpha = 0.55f), Offset(bx, size.height * 0.3f), Offset(bx, size.height * 0.7f))
                }
            }
        }
        playhead(state, window)
    }
}

/**
 * The guitar row's chord names on the shared grid, as far as the take goes (the same bars the chord card shows).
 * Names that would overlap the previous one are left out; the chord card shows them all.
 */
@Composable
internal fun ChordStrip(state: RecorderUiState, window: LaneWindow) {
    val chart = state.chords.chart ?: return
    if (chart.isEmpty || state.chords.detecting) return
    val beatsPerBar = state.settings.beatsPerBar
    if (chart.beatsPerBar != beatsPerBar) return
    val beatSeconds = 60.0 / state.settings.bpm
    val lastBeat = if (state.songBars > 0) state.songBars * beatsPerBar else chart.totalBeats
    val measurer = rememberTextMeasurer()
    val style = TextStyle(color = Cream, fontSize = FontSizes.caption, fontWeight = FontWeight.Bold)
    val marks = chordMarks(chart, lastBeat)
    Canvas(Modifier.fillMaxWidth().height(Sizes.chordStrip).clipToBounds()) {
        var free = Float.NEGATIVE_INFINITY
        for ((beat, name) in marks) {
            val x = window.x(beat * beatSeconds, size.width)
            if (x >= size.width) break
            val text = measurer.measure(name, style, maxLines = 1)
            if (x + text.size.width < 0f || x < free) continue
            drawLine(Accent.copy(alpha = 0.7f), Offset(x, 2f), Offset(x, size.height - 2f), 2f)
            drawText(text, topLeft = Offset(x + 4f, (size.height - text.size.height) / 2f))
            free = x + text.size.width + 12f
        }
    }
}

/**
 * The drum loops on the song's bars, 0-based and inclusive: the groove is [Groove.BARS] bars long and loops from
 * bar 1 to the last bar the song covers (see DrumFinder.hits), the last loop cut short where the song ends.
 */
internal fun drumLoops(songBars: Int): List<IntRange> =
    (0 until songBars.coerceAtLeast(0) step Groove.BARS).map { it until minOf(songBars, it + Groove.BARS) }

/** Where a chord name goes: each chord change (by beat) before [lastBeat]; a repeated chord isn't named again. */
internal fun chordMarks(chart: com.riffley.app.data.ChordChart, lastBeat: Int): List<Pair<Int, String>> {
    val marks = mutableListOf<Pair<Int, String>>()
    var previous: String? = null
    for (span in chart.spans) {
        if (span.startBeat >= lastBeat) break
        val name = span.chord?.name
        if (name == null) { previous = null; continue }
        if (name == previous) continue
        previous = name
        marks += span.startBeat to name
    }
    return marks
}

internal fun androidx.compose.ui.graphics.drawscope.DrawScope.barLines(window: LaneWindow, barSeconds: Double, gridBars: Int) {
    val first = max(0, floor(window.start / barSeconds).toInt())
    var bar = first
    while (bar <= gridBars && bar * barSeconds <= window.end + 1e-9) {
        val x = window.x(Timeline.barStart(bar + 1, barSeconds), size.width)
        drawLine(TextDim.copy(alpha = if (bar % 4 == 0) 0.4f else 0.2f), Offset(x, 0f), Offset(x, size.height))
        bar++
    }
}

internal fun androidx.compose.ui.graphics.drawscope.DrawScope.playhead(state: RecorderUiState, window: LaneWindow) {
    if (!state.take.hasAudio || state.take.live) return
    val playing = state.transport == Transport.Playing
    val x = window.x(playheadSeconds(state), size.width)
    if (x in 0f..size.width) {
        drawLine(if (playing) Accent else Accent.copy(alpha = 0.6f), Offset(x, 0f), Offset(x, size.height),
            if (playing) 4f else 2f)
    }
}

/** The armed track's subtle mark: a coral edge in the margin to the left of the row. */
internal fun Modifier.armedEdge(armed: Boolean): Modifier = if (!armed) this else drawBehind {
    val w = 3.dp.toPx()
    val x = -Spacing.m.toPx()
    drawRoundRect(RecordRed, Offset(x, Spacing.xs.toPx()), Size(w, size.height - 2 * Spacing.xs.toPx()), CornerRadius(w / 2))
}
