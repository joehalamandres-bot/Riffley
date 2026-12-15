package com.riffley.app.data

import kotlin.math.ceil
import kotlin.math.max

/**
 * The song's musical timeline in one place, so every lane (guitar waveform,
 * note graph, chords...) can share one duration and one beat/bar grid.
 * Pure arithmetic on what the UI state already holds (bpm, beats per bar,
 * take length): no engine or saved-data change. Bars are 1-based, as shown.
 */
object Timeline {
    /** Slack so a take that ends a hair past a bar line doesn't grow a whole extra bar. */
    private const val BAR_SLACK = 0.01

    fun beatSeconds(bpm: Int): Double = 60.0 / bpm

    fun barSeconds(bpm: Int, beatsPerBar: Int): Double = beatsPerBar * 60.0 / bpm

    /** Whole bars covering [seconds] (at least one). Same rule as the take's bar count. */
    fun barsFor(seconds: Double, barSeconds: Double): Int =
        ceil(seconds / barSeconds - BAR_SLACK).toInt().coerceAtLeast(1)

    /** Start of 1-based [bar], in song seconds (bar 1 = 0). */
    fun barStart(bar: Int, barSeconds: Double): Double = (bar.coerceAtLeast(1) - 1) * barSeconds

    /** The take rounded up to whole bars: the duration every lane should share. */
    fun songSeconds(takeSeconds: Double, barSeconds: Double): Double =
        barsFor(takeSeconds, barSeconds) * barSeconds

    /**
     * What an editable lane spans: the song, or the last note if it was
     * stretched past it (rounded up to a bar), plus one spare bar so notes can
     * still be extended further.
     */
    fun editableSeconds(takeSeconds: Double, notesEnd: Double, barSeconds: Double): Double =
        max(songSeconds(takeSeconds, barSeconds), if (notesEnd > 0.0) barsFor(notesEnd, barSeconds) * barSeconds else 0.0) +
            barSeconds

    /**
     * Where a tap to play-from lands: the nearest beat, wrapping to the start
     * past the end of the take. A bar start is a whole number of beats, so
     * passing [barStart] here seeks exactly to that bar.
     */
    fun snapToBeat(seconds: Double, bpm: Int, takeSeconds: Double): Double {
        val beat = beatSeconds(bpm)
        val snapped = (Math.round(seconds / beat) * beat).coerceAtLeast(0.0)
        return if (takeSeconds > 0 && snapped >= takeSeconds) 0.0 else snapped
    }
}
