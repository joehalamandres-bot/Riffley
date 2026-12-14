package com.riffley.app.data

import kotlin.math.max
import kotlin.math.roundToInt

/** What a drag on a note in the melody graph does. */
enum class NoteGrab { Move, Start, End }

/**
 * The maths behind dragging notes in the melody graph: move a note in time and
 * pitch, or drag either end to make it shorter or longer. Times snap to a grid
 * of [snapSeconds] (0 = no snapping); a note never gets shorter than [MIN_SECONDS]
 * or one grid step.
 */
object NoteEdit {
    const val MIN_SECONDS = 0.05

    private fun snap(t: Double, grid: Double) = if (grid > 0) (t / grid).roundToInt() * grid else t

    /**
     * [note] after a drag of [dSeconds] across and [dSemitones] up, holding it by
     * [grab]. Moving keeps the length and snaps the start; dragging an end snaps that end.
     */
    fun drag(note: PlayedNote, grab: NoteGrab, dSeconds: Double, dSemitones: Int, snapSeconds: Double): PlayedNote {
        val minLen = max(MIN_SECONDS, snapSeconds)
        return when (grab) {
            NoteGrab.Move -> {
                val len = note.end - note.start
                val start = snap(note.start + dSeconds, snapSeconds).coerceAtLeast(0.0)
                note.copy(start = start, end = start + len, midi = (note.midi + dSemitones).coerceIn(0, 127))
            }
            NoteGrab.End -> note.copy(end = max(snap(note.end + dSeconds, snapSeconds), note.start + minLen))
            NoteGrab.Start -> {
                val start = snap(note.start + dSeconds, snapSeconds).coerceIn(0.0, max(0.0, note.end - minLen))
                note.copy(start = start)
            }
        }
    }

    /** [notes] with the note at [index] replaced, kept in time order. */
    fun replace(notes: List<PlayedNote>, index: Int, note: PlayedNote): List<PlayedNote> =
        if (index !in notes.indices) notes
        else notes.toMutableList().also { it[index] = note }.sortedBy { it.start }

    /** [note] played at [velocity], kept between [PlayedNote.MIN_VELOCITY] and 1. */
    fun withVelocity(note: PlayedNote, velocity: Float): PlayedNote =
        note.copy(velocity = velocity.coerceIn(PlayedNote.MIN_VELOCITY, 1f))

    /** Every note back at the same level ([PlayedNote.DEFAULT_VELOCITY]). */
    fun evenVelocities(notes: List<PlayedNote>): List<PlayedNote> =
        notes.map { if (it.velocity == PlayedNote.DEFAULT_VELOCITY) it else it.copy(velocity = PlayedNote.DEFAULT_VELOCITY) }

    fun remove(notes: List<PlayedNote>, index: Int): List<PlayedNote> =
        if (index !in notes.indices) notes else notes.filterIndexed { i, _ -> i != index }
}
