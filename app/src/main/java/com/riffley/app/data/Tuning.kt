package com.riffley.app.data

import kotlin.math.log2
import kotlin.math.roundToInt

/** The nearest note to a pitch, and how far off it is. */
data class TunerReading(
    /** MIDI note number of the nearest note. */
    val midi: Int,
    /** "E", "F#", ... */
    val name: String,
    val octave: Int,
    /** -50..50: below or above the note, in hundredths of a semitone. */
    val cents: Int,
    val hz: Float,
) {
    val inTune: Boolean get() = cents in -IN_TUNE_CENTS..IN_TUNE_CENTS

    companion object {
        const val IN_TUNE_CENTS = 5
    }
}

/** Chromatic tuner maths, A4 = 440 Hz. */
object Tuning {
    /** Standard guitar strings, low to high: E2 A2 D3 G3 B3 E4. */
    val GUITAR_STRINGS = listOf(40, 45, 50, 55, 59, 64)

    /** The in-tune band as a share of the -50..+50 cent meter. */
    const val IN_TUNE_BAND = 2f * TunerReading.IN_TUNE_CENTS / 100f

    fun reading(hz: Float): TunerReading? {
        if (hz <= 0f) return null
        val exact = 69 + 12 * log2(hz / 440.0)
        val midi = exact.roundToInt()
        val cents = ((exact - midi) * 100).roundToInt().coerceIn(-50, 50)
        return TunerReading(midi, NOTE_NAMES[((midi % 12) + 12) % 12], midi / 12 - 1, cents, hz)
    }

    /** Index (0 = lowest) of the guitar string this note is nearest to, in [strings] (standard by default). */
    fun nearestString(midi: Int, strings: List<Int> = GUITAR_STRINGS): Int =
        strings.indices.minBy { kotlin.math.abs(strings[it] - midi) }

    /** Median of the last few pitches, so one wobbly reading doesn't jump the needle. */
    fun smooth(recent: List<Float>): Float {
        val voiced = recent.filter { it > 0f }
        if (voiced.size * 2 < recent.size || voiced.isEmpty()) return 0f
        return voiced.sorted()[voiced.size / 2]
    }
}
