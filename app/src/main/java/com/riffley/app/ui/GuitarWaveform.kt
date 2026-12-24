package com.riffley.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import com.riffley.app.audio.Transport
import com.riffley.app.data.Timeline
import com.riffley.app.ui.theme.Accent
import com.riffley.app.ui.theme.Beat
import com.riffley.app.ui.theme.CutHandle
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.RecordRed
import com.riffley.app.ui.theme.RiffleyFonts
import com.riffley.app.ui.theme.RiffleyShapes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.TextDim
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The guitar take's waveform. The full view (not [compact]) has a bar ruler on
 * top and can zoom ([window]). Touches on it:
 *  - tap a number for its bar start, or the wave for a beat;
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
    window: LaneWindow,
    onWindow: (LaneWindow) -> Unit = {},
    onPlayFrom: (Double) -> Unit = {},
    /** Draws its own bar ruler. Off in the arrangement, which has one ruler over every track. */
    ruler: Boolean = true,
) {
    val take = state.take
    val barSeconds = barSecondsOf(state)
    val editable = !compact && take.hasAudio && !take.live && state.transport != Transport.Recording &&
        state.transport != Transport.CountIn
    // A live recording has its own growing view (the arrangement's ruler uses the same one).
    val shown = when {
        take.live -> LaneWindow(max(take.seconds, 16.0), max(take.seconds, 16.0))
        else -> window
    }
    val span = shown.span
    val start = shown.start
    val showRuler = ruler && !compact && take.hasAudio
    val playing = state.transport == Transport.Playing
    val bars = takeBars(state)
    val gridBars = Timeline.barsFor(shown.extent, barSeconds)

    val currentState by rememberUpdatedState(state)
    val currentView by rememberUpdatedState(shown)
    val currentOnTrim by rememberUpdatedState(onTrimAt)
    val currentOnPick by rememberUpdatedState(onPick)
    val currentOnView by rememberUpdatedState(onWindow)
    val currentOnPlayFrom by rememberUpdatedState(onPlayFrom)
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = TextDim, fontSize = FontSizes.caption, fontFamily = RiffleyFonts.numbers)
    val density = LocalDensity.current
    val sample = remember(measurer, bars, density) { measurer.measure(bars.toString(), labelStyle) }
    val textWidth = sample.size.width + with(density) { Spacing.xs.roundToPx() }
    val target = max(with(density) { Sizes.barRuler.roundToPx() }, textWidth * 2)
    val rulerHeight = if (!showRuler) 0.dp else with(density) {
        maxOf(Sizes.barRuler, sample.size.height.toDp() + Sizes.rulerTick + Spacing.s)
    }
    val seek: (Double) -> Unit = { seconds ->
        onPick(null)
        onPlayFrom(seconds)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .pointerInput(editable, rulerHeight, target, textWidth, barSeconds, bars) {
                if (!editable) return@pointerInput
                val grab = Sizes.trimHandleGrab.toPx()
                val rulerPx = rulerHeight.roundToPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val width = size.width.toFloat()
                    if (width <= 0f) return@awaitEachGesture
                    // Freeze the tapped time at DOWN even if playback scrolls before UP.
                    val initial = currentView
                    var moving = initial
                    val t = currentState.take
                    val handleX = initial.x(t.trimSeconds ?: t.seconds, width)
                    val inRuler = down.position.y < rulerPx
                    val onHandle = !inRuler && handleX in 0f..width && abs(down.position.x - handleX) <= grab
                    fun barAt(x: Float): Int =
                        (floor(initial.secondsAt(x, width) / barSeconds).toInt() + 1).coerceIn(1, bars)
                    // Only a drag that starts on the handle moves it, so a stray swipe
                    // across the waveform can't cut most of the take away.
                    var mode = 0 // 0 = not yet, 1 = handle, 2 = pick, 3 = scroll, 4 = pinch
                    var anchorBar = 0
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            val up = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (mode == 0 && !up.isConsumed &&
                                (up.position - down.position).getDistance() <= viewConfiguration.touchSlop
                            ) {
                                val x = down.position.x
                                val time = if (inRuler) {
                                    val labels = initial.rulerLabels(size.width, barSeconds, bars, target, textWidth)
                                    initial.rulerTap(x, labels, target, barSeconds)
                                } else initial.audioTap(x, width, t.seconds)
                                if (time != null) {
                                    currentOnPick(null)
                                    currentOnPlayFrom(time)
                                    up.consume()
                                }
                            }
                            break
                        }
                        if (mode == 0 && event.changes.any { it.isConsumed }) break
                        if (pressed.size >= 2) {
                            // Two fingers: pinch to zoom, move to scroll.
                            mode = 4
                            val centroid = event.calculateCentroid(useCurrent = false)
                            if (centroid != Offset.Unspecified) {
                                moving = moving.transform(
                                    moving.zoom * event.calculateZoom(), centroid.x / width, event.calculatePan().x / width,
                                )
                                currentOnView(moving)
                            }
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
                                    inRuler -> 3
                                    initial.audioTap(down.position.x, width, t.seconds) != null -> 2
                                    else -> break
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
                            1 -> currentOnTrim(initial.secondsAt(change.position.x, width).coerceIn(0.0, t.seconds))
                            2 -> {
                                val bar = barAt(change.position.x)
                                currentOnPick(min(anchorBar, bar)..max(anchorBar, bar))
                            }
                            3 -> {
                                val dx = change.position.x - change.previousPosition.x
                                moving = moving.movedTo(moving.start - dx * moving.span / width)
                                currentOnView(moving)
                            }
                        }
                    }
                }
            },
    ) {
        if (showRuler) {
            BoxWithConstraints(Modifier.fillMaxWidth().height(rulerHeight).clipToBounds()) {
                val labels = shown.rulerLabels(constraints.maxWidth, barSeconds, bars, target, textWidth)
                val touchWidth = with(density) { target.toDp() }
                // Touch gestures are handled once by the parent, including drags across labels.
                // Expose the same non-overlapping rectangles to accessibility services.
                if (editable) for (label in labels) {
                    Box(
                        Modifier.absoluteOffset { IntOffset(label.left, 0) }.width(touchWidth).height(rulerHeight)
                            .semantics {
                                role = Role.Button
                                contentDescription = "Bar ${label.bar}"
                                onClick(label = "Play from bar ${label.bar}") {
                                    seek(Timeline.barStart(label.bar, barSeconds))
                                    true
                                }
                            },
                    )
                }
                Canvas(Modifier.fillMaxSize()) {
                    val tick = Sizes.rulerTick.toPx()
                    val first = max(0, floor(start / barSeconds).toInt())
                    val last = min(gridBars, ceil(shown.end / barSeconds).toInt())
                    for (index in first..last) {
                        val x = shown.x(Timeline.barStart(index + 1, barSeconds), size.width)
                        drawLine(TextDim.copy(alpha = 0.45f), Offset(x, size.height - tick / 2), Offset(x, size.height))
                    }
                    for (label in labels) {
                        val x = label.x.toFloat()
                        val text = measurer.measure(label.bar.toString(), labelStyle)
                        drawText(text, topLeft = Offset(x, (size.height - tick - text.size.height) / 2f))
                        drawLine(
                            if (label.bar == 1) Accent else TextDim,
                            Offset(x, size.height - tick), Offset(x, size.height), strokeWidth = 2f,
                        )
                    }
                    // Keep the tip on the selected beat, even at zero.
                    if (!take.live) {
                        val x = shown.x(state.playFromSeconds, size.width)
                        if (x in 0f..size.width) {
                            val path = Path().apply {
                                moveTo(max(0f, x - tick * 0.6f), size.height - tick)
                                lineTo(min(size.width, x + tick * 0.6f), size.height - tick)
                                lineTo(x, size.height)
                                close()
                            }
                            drawPath(path, Accent)
                        }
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
                fun x(seconds: Double) = shown.x(seconds, size.width)

                // Bar lines, so the take reads against the grid (bars 1, 5, 9... stronger).
                if (take.hasAudio) {
                    val first = max(0, floor(start / barSeconds).toInt())
                    var bar = first
                    while (bar <= gridBars && bar * barSeconds <= shown.end + 1e-9) {
                        val bx = x(Timeline.barStart(bar + 1, barSeconds))
                        val strong = bar % 4 == 0
                        drawLine(
                            color = Color.White.copy(alpha = if (strong) 0.42f else 0.22f),
                            start = Offset(bx, 0f),
                            end = Offset(bx, size.height),
                            strokeWidth = if (strong) 2f else 1f,
                        )
                        bar++
                    }
                }

                val n = take.peaks.size
                if (n > 0 && take.seconds > 0.0) {
                    val bucketSeconds = take.seconds / n
                    val mid = size.height / 2f
                    val color = if (take.live) RecordRed else Beat
                    val from = floor(start / bucketSeconds).toInt().coerceIn(0, n)
                    val stop = if (compact) take.trimSeconds ?: take.seconds else take.seconds
                    val to = ceil(min(shown.end, stop) / bucketSeconds).toInt().coerceIn(0, n)
                    val step = max(1, ((to - from) / size.width).toInt()) // at most one bar per pixel
                    var i = from
                    while (i < to) {
                        var peak = 0f
                        for (j in i until min(to, i + step)) peak = max(peak, take.peaks[j])
                        val h = (peak.coerceIn(0f, 1f) * (size.height * 0.48f)).coerceAtLeast(1f)
                        drawRect(
                            color = color,
                            topLeft = Offset(x(i * bucketSeconds), mid - h),
                            size = Size(
                                min(x(stop) - x(i * bucketSeconds), max(1f, (step * bucketSeconds * pxPerSecond).toFloat() - 0.5f)),
                                h * 2,
                            ),
                        )
                        i += step
                    }
                }

                // Picked bars are highlighted.
                if (picked != null && editable) {
                    val x0 = x((picked.first - 1) * barSeconds)
                    val x1 = x(min(picked.last * barSeconds, take.seconds))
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
                        val dimTo = x(take.seconds).coerceIn(dimFrom, size.width)
                        drawRect(Color.Black.copy(alpha = 0.55f), topLeft = Offset(dimFrom, 0f), size = Size(dimTo - dimFrom, size.height))
                    }
                    if (hx in -12f..size.width + 12f) {
                        drawLine(CutHandle, Offset(hx, 0f), Offset(hx, size.height), strokeWidth = 5f)
                        drawCircle(CutHandle, radius = 11f, center = Offset(hx, size.height / 2f))
                    }
                }

                // Where Play starts (a faint line), and the playhead while playing.
                if (!take.live && take.hasAudio && !playing) {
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
