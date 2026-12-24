package com.riffley.app.ui

import com.riffley.app.data.Timeline
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

internal const val MAX_WAVE_ZOOM = 16f

internal fun barSecondsOf(state: RecorderUiState) =
    Timeline.barSeconds(state.settings.bpm, state.settings.beatsPerBar)

internal fun takeBars(state: RecorderUiState) =
    Timeline.barsFor(state.take.seconds, barSecondsOf(state))

/**
 * One horizontal window for both full-width lanes. Fit includes the uncut
 * recording (so the trim is reversible) and any longer part. The extra bar
 * is scroll space only. Neither duration replaces the audio's actual length.
 */
internal class LaneWindow(
    val fit: Double,
    val extent: Double,
    zoom: Float = 1f,
    start: Double = 0.0,
) {
    val zoom = zoom.coerceIn(1f, MAX_WAVE_ZOOM)
    val span = fit / this.zoom
    val start = start.coerceIn(0.0, max(0.0, extent - span))
    val end get() = start + span

    fun x(seconds: Double, width: Float) = ((seconds - start) * width / span).toFloat()
    fun secondsAt(x: Float, width: Float) = start + x * span / width

    /** The start of the bar whose number was tapped, or null where there is none or [allowed] refuses the bar. */
    fun rulerTap(x: Float, labels: List<RulerLabel>, target: Int, bar: Double, allowed: (Int) -> Boolean = { true }): Double? {
        val hit = labels.firstOrNull { x >= it.left && x < it.left + target } ?: return null
        if (!allowed(hit.bar)) return null
        return Timeline.barStart(hit.bar, bar)
    }

    fun fitted() = LaneWindow(fit, extent)

    fun movedTo(seconds: Double) = LaneWindow(fit, extent, zoom, seconds)

    /** Anchor is the old focal point. Pan and anchor are fractions of lane width. */
    fun transform(newZoom: Float, anchor: Float = 0.5f, pan: Float = 0f): LaneWindow {
        val z = newZoom.coerceIn(1f, MAX_WAVE_ZOOM)
        val focus = start + anchor * span
        return LaneWindow(fit, extent, z, focus - (anchor + pan) * (fit / z))
    }

    /** Never turn the blank rounded tail or spare editing space into a seek to zero. */
    fun audioTap(x: Float, width: Float, takeSeconds: Double): Double? =
        secondsAt(x, width).takeIf { it >= 0.0 && it < takeSeconds }

    companion object {
        fun forSong(take: Double, notesEnd: Double, pitchEnd: Double, bar: Double): LaneWindow {
            // Timeline allows a small rounding tolerance. Still show every last sample.
            val last = max(take, notesEnd)
            val fit = max(last, Timeline.songSeconds(last, bar))
            val editableEnd = max(notesEnd, pitchEnd)
            val extent = if (editableEnd > 0.0) Timeline.editableSeconds(take, editableEnd, bar) else fit
            return LaneWindow(fit, max(fit, extent))
        }
    }
}

internal data class RulerLabel(val bar: Int, val x: Int, val left: Int)

/** Tick, number and accessibility target are derived from the same one-based bar. */
internal fun LaneWindow.rulerLabels(
    width: Int,
    barSeconds: Double,
    bars: Int,
    target: Int,
    textWidth: Int,
): List<RulerLabel> {
    if (width < target || target <= 0) return emptyList()
    val barWidth = barSeconds * width / span
    var stride = 1
    while (stride * barWidth < target && stride < bars) stride *= 2
    val first = max(0, floor(start / barSeconds).toInt())
    val last = minOf(bars - 1, ceil(end / barSeconds).toInt())
    val labels = mutableListOf<RulerLabel>()
    var free = 0
    for (index in first..last) {
        if (index % stride != 0) continue
        val x = x(Timeline.barStart(index + 1, barSeconds), width.toFloat()).roundToInt()
        if (x !in 0 until width) continue
        // Reserve a complete target. Omit a crowded edge label instead of clipping it.
        val left = max(free, minOf(x - target / 4, width - target))
        if (left > x || left + target > width || x + textWidth > left + target) continue
        labels.add(RulerLabel(index + 1, x, left))
        free = left + target
    }
    return labels
}
