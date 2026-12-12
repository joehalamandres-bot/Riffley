package com.riffley.app.data

/** Where the hummed note sits in its chord. */
enum class ChordShape(val label: String) {
    /** The hummed note is the top of the chord: the tune stays on top. */
    OnTop("Tune on top"),
    /** The hummed note is the chord's root. */
    Root("Note is root"),
}

/**
 * Turns each note of a melody into a three-note chord from the key (diatonic
 * triads), for the Chords toggle on piano and strings.
 */
object Chords {
    private val MAJOR = listOf(0, 2, 4, 5, 7, 9, 11)
    private val MINOR = listOf(0, 2, 3, 5, 7, 8, 10)

    /** How much we like each chord degree (I, ii, iii, IV, V, vi, vii°). Lower is better. */
    private val MAJOR_COST = doubleArrayOf(0.0, 0.6, 0.9, 0.2, 0.2, 0.4, 2.0)
    /** Minor: i, ii°, III, iv, v, VI, VII. */
    private val MINOR_COST = doubleArrayOf(0.0, 2.0, 0.4, 0.2, 0.4, 0.3, 0.4)

    fun build(notes: List<PlayedNote>, keyRoot: Int, scale: Scale, shape: ChordShape): List<PlayedNote> {
        val steps = if (scale == Scale.Minor) MINOR else MAJOR
        val cost = if (scale == Scale.Minor) MINOR_COST else MAJOR_COST
        val out = ArrayList<PlayedNote>(notes.size * 3)
        var previous: List<Int>? = null
        for (n in notes) {
            val voicing = chordFor(n.midi, keyRoot, steps, cost, shape, previous)
            previous = voicing
            for (p in voicing) out.add(PlayedNote(n.start, n.end, p))
        }
        return out
    }

    /** The three pitches (low to high) of the chord for one melody note. */
    fun chordFor(
        melody: Int,
        keyRoot: Int,
        steps: List<Int>,
        cost: DoubleArray,
        shape: ChordShape,
        previous: List<Int>?,
    ): List<Int> {
        val pc = ((melody - keyRoot) % 12 + 12) % 12
        val degree = steps.indexOf(pc)
        if (degree < 0) {
            // Not in the key: a plain major triad on the note.
            return if (shape == ChordShape.Root) listOf(melody, melody + 4, melody + 7)
            else listOf(melody - 8, melody - 5, melody)
        }
        // Pitch of scale step k above (or below) the melody note's step.
        fun stepPitch(k: Int): Int {
            val d = degree + k
            val octave = Math.floorDiv(d, 7)
            return melody - steps[degree] + steps[Math.floorMod(d, 7)] + 12 * octave
        }
        if (shape == ChordShape.Root) return listOf(melody, stepPitch(2), stepPitch(4))
        // Melody on top: it is the root, third or fifth of the chord; the
        // other two tones go just below it.
        val options = listOf(
            0 to listOf(stepPitch(-5), stepPitch(-3), melody),  // melody is the root (5th and 3rd below)
            2 to listOf(stepPitch(-5), stepPitch(-2), melody),  // melody is the third (5th and root below)
            4 to listOf(stepPitch(-4), stepPitch(-2), melody),  // melody is the fifth (root and 3rd below)
        )
        var best = options[0].second
        var bestScore = Double.MAX_VALUE
        for ((role, voicing) in options) {
            val chordDegree = Math.floorMod(degree - role, 7)
            var score = cost[chordDegree]
            if (previous != null) {
                // Smooth voice-leading: inner voices move as little as possible.
                score += 0.08 * (kotlin.math.abs(voicing[0] - previous[0]) + kotlin.math.abs(voicing[1] - previous[1]))
            }
            if (score < bestScore) {
                bestScore = score
                best = voicing
            }
        }
        return best
    }
}
