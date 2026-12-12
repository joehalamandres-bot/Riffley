package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TakeTrimTest {
    // 120 BPM, 4/4 at 48 kHz: a bar is 96000 frames = 200 peaks of 480 frames.
    private val bar = 96000.0
    private val perPeak = 480L

    private fun take(bars: Double, playedBars: Double, ringBars: Double = 0.0): FloatArray {
        val n = (bars * 200).toInt()
        return FloatArray(n) { i ->
            val b = i / 200.0
            when {
                b < playedBars -> 0.6f
                b < playedBars + ringBars -> 0.6f * (1 - ((b - playedBars) / ringBars).toFloat()) * 0.3f
                else -> 0.004f // room noise
            }
        }
    }

    @Test
    fun cutsTheSilenceAfterAnEightBarPhrase() {
        // Played 8 bars, then half a bar of noise before tapping Stop.
        val peaks = take(8.5, 8.0)
        assertEquals((8 * bar).toLong(), TakeTrim.autoTrim(peaks, perPeak, bar, peaks.size * perPeak))
    }

    @Test
    fun letsTheLastChordRingIntoTheNextBar() {
        // The last chord rings a quarter of a bar past bar 8: still cut at bar 8.
        val peaks = take(9.0, 8.0, ringBars = 0.25)
        assertEquals((8 * bar).toLong(), TakeTrim.autoTrim(peaks, perPeak, bar, peaks.size * perPeak))
    }

    @Test
    fun keepsATakeThatEndsOnTheBarLine() {
        val peaks = take(8.0, 8.0)
        assertNull(TakeTrim.autoTrim(peaks, perPeak, bar, peaks.size * perPeak))
    }

    @Test
    fun snapsDragToNearestBar() {
        val full = (9.5 * bar).toLong()
        assertEquals((4 * bar).toLong(), TakeTrim.snapToBar(4.4 * bar, bar, full))
        assertEquals((5 * bar).toLong(), TakeTrim.snapToBar(4.6 * bar, bar, full))
        assertEquals(bar.toLong(), TakeTrim.snapToBar(0.1 * bar, bar, full)) // at least one bar
        assertNull(TakeTrim.snapToBar(9.6 * bar, bar, full)) // past the end: keep it all
    }
}
