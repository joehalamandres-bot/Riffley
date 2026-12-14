package com.riffley.app.data

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.roundToInt

/** One reading of the pitch heard while humming: when in the song, and the pitch as a MIDI number (fractional). */
data class LivePitch(val seconds: Double, val midi: Float)

/** A note made on the fly from the live pitch, for the piano roll while humming. */
data class LiveNote(val start: Double, val end: Double, val midi: Int)

/**
 * The live piano roll shown while a hum is recorded. It is only a preview:
 * the guitar playing out loud is not removed here, so the proper notes still
 * come from the full analysis once recording stops.
 */
object LiveHum {
    /** Seconds between readings. */
    const val STEP_SECONDS = 0.04

    /** How far (semitones) the pitch may drift from a note before a new one starts. */
    private const val HOLD_SEMITONES = 0.75f

    /** A gap longer than this (seconds) ends a note. */
    private const val MAX_GAP = 0.13

    /** Notes shorter than this (seconds) are left out as blips. */
    const val MIN_NOTE_SECONDS = 0.09

    fun midiOf(hz: Float): Float = if (hz <= 0f) 0f else (69.0 + 12.0 * log2(hz / 440.0)).toFloat()

    /** Groups steady stretches of pitch into notes. Readings must be in time order. */
    fun notes(points: List<LivePitch>, minSeconds: Double = MIN_NOTE_SECONDS): List<LiveNote> {
        val out = ArrayList<LiveNote>()
        val run = ArrayList<Float>()
        var start = 0.0
        var last = 0.0
        var centre = 0

        fun close() {
            if (run.isEmpty()) return
            val end = last + STEP_SECONDS
            if (end - start >= minSeconds) {
                out += LiveNote(start, end, run.sorted()[run.size / 2].roundToInt())
            }
            run.clear()
        }

        for (p in points) {
            if (p.midi <= 0f) continue
            val joins = run.isNotEmpty() && p.seconds - last <= MAX_GAP && abs(p.midi - centre) <= HOLD_SEMITONES
            if (!joins) {
                close()
                start = p.seconds
                centre = p.midi.roundToInt()
            }
            run += p.midi
            last = p.seconds
        }
        close()
        return out
    }
}
