package com.riffley.app.data

import kotlin.math.abs

/** How the written bass line moves. */
enum class BassStyle(val label: String, val hint: String) {
    RootFifth("Root and fifth", "Root on the chord, fifth halfway"),
    Roots("Long notes", "One held root per chord"),
    Eighths("Driving eighths", "Steady eighth notes on the root"),
    Walking("Walking", "Quarter notes that walk into the next chord"),
    FollowKick("Follow the kick", "Root notes on the drum's kick hits"),
    Syncopated("Syncopated", "Pushed off-beat notes, for funk and reggae"),
    PassingNotes("Passing notes", "Root and fifth, walking up into each change"),
    Octaves("Octaves", "Eighth notes bouncing between low and high root"),
}

/**
 * Writes a bass line that follows a chord chart. Notes stay in the bass's
 * low register (E1 to G2) and pick the octave nearest the last note, so the
 * line doesn't jump around.
 */
object BassWriter {
    /** Lowest and highest notes written (E1, G2); the bass sound covers this. */
    const val LOW = 28
    const val HIGH = 43

    /** Gap left at the end of each note, in beats, so repeated notes are heard. */
    private const val GAP = 0.06

    /** Highest note of the Octaves style (its top note is the low root an octave up). */
    const val OCTAVE_HIGH = LOW + 23

    /**
     * Kick hits for [BassStyle.FollowKick] when there are no drums: beats in a
     * 2-bar cycle of 4/4, "one, and-of-two, three" each bar.
     */
    val DEFAULT_KICKS = listOf(0.0, 1.5, 2.0, 4.0, 5.5, 6.0)

    /**
     * [kicks]: for [BassStyle.FollowKick], the drum's kick hits as beats within
     * a cycle of [kickCycleBeats] beats that repeats through the song.
     */
    fun write(
        chart: ChordChart, bpm: Int, style: BassStyle,
        kicks: List<Double> = DEFAULT_KICKS, kickCycleBeats: Double = 8.0,
    ): List<PlayedNote> {
        if (bpm <= 0) return emptyList()
        val beatSec = 60.0 / bpm
        val out = ArrayList<PlayedNote>()
        var last: Int? = null
        val spans = chart.spans
        for ((i, span) in spans.withIndex()) {
            val chord = span.chord ?: continue
            val next = spans.getOrNull(i + 1)?.chord
            val events = when (style) {
                BassStyle.Roots -> listOf(Event(0.0, span.beats.toDouble(), Role.Bass))
                BassStyle.Eighths -> List(span.beats * 2) { Event(it * 0.5, 0.5, Role.Bass) }
                BassStyle.RootFifth -> rootFifth(span.beats)
                BassStyle.Walking -> walking(span.beats, next != null)
                BassStyle.FollowKick -> followKick(span.startBeat, span.beats, kicks, kickCycleBeats)
                BassStyle.Syncopated -> syncopated(span.beats)
                BassStyle.PassingNotes -> passing(span.beats, next != null)
                BassStyle.Octaves -> List(span.beats * 2) { Event(it * 0.5, 0.5, if (it % 2 == 0) Role.Low else Role.High) }
            }
            for (e in events) {
                val midi = when (e.role) {
                    Role.Bass -> place(chord.bassNote, last)
                    Role.Root -> place(chord.root, last)
                    Role.Fifth -> place(chord.root + fifthInterval(chord.quality), last)
                    Role.Third -> place(chord.root + chord.quality.tones[1], last)
                    Role.Approach -> nearestApproach(next ?: chord, last ?: place(chord.bassNote, null))
                    Role.Octave -> place(chord.root, last).let { if (it + 12 <= HIGH) it + 12 else it }
                    Role.Low -> place(chord.root, null)
                    Role.High -> place(chord.root, null) + 12
                    Role.StepBelow2, Role.StepBelow1 -> {
                        val target = walkTarget(next ?: chord, last)
                        target - if (e.role == Role.StepBelow2) 2 else 1
                    }
                }
                val start = (span.startBeat + e.beat) * beatSec
                val end = (span.startBeat + e.beat + e.beats - GAP) * beatSec
                out.add(PlayedNote(start, end, midi))
                last = midi
            }
        }
        return out
    }

    private enum class Role { Bass, Root, Third, Fifth, Approach, Octave, Low, High, StepBelow2, StepBelow1 }
    private data class Event(val beat: Double, val beats: Double, val role: Role)

    private fun fifthInterval(q: ChordQuality) = when (q) {
        ChordQuality.Diminished -> 6
        else -> 7
    }

    /** Root (or slash note) for the first half of the span, the fifth for the rest. */
    private fun rootFifth(beats: Int): List<Event> = when {
        beats <= 2 -> listOf(Event(0.0, beats.toDouble(), Role.Bass))
        beats == 3 -> listOf(Event(0.0, 2.0, Role.Bass), Event(2.0, 1.0, Role.Fifth))
        else -> {
            val half = if (beats % 2 == 0) beats / 2 else (beats + 1) / 2
            listOf(Event(0.0, half.toDouble(), Role.Bass), Event(half.toDouble(), (beats - half).toDouble(), Role.Fifth))
        }
    }

    /** Quarter notes: root, chord tones, and a step into the next chord on the last beat. */
    private fun walking(beats: Int, hasNext: Boolean): List<Event> {
        val roles = when (beats) {
            1 -> listOf(Role.Bass)
            2 -> listOf(Role.Bass, if (hasNext) Role.Approach else Role.Fifth)
            3 -> listOf(Role.Bass, Role.Fifth, if (hasNext) Role.Approach else Role.Root)
            else -> List(beats) { k ->
                when {
                    k == 0 -> Role.Bass
                    k == beats - 1 -> if (hasNext) Role.Approach else Role.Fifth
                    k % 2 == 1 -> Role.Third
                    else -> Role.Fifth
                }
            }
        }
        return roles.mapIndexed { k, r -> Event(k.toDouble(), 1.0, r) }
    }

    /**
     * A note on each kick hit in the span, held until the next kick (at most
     * a beat and a half). A chord that starts without a kick still gets its
     * root on the change.
     */
    private fun followKick(startBeat: Int, beats: Int, kicks: List<Double>, cycle: Double): List<Event> {
        val pattern = kicks.filter { it >= 0 && it < cycle }.sorted().ifEmpty { listOf(0.0) }
        val hits = ArrayList<Double>()
        var base = Math.floor(startBeat / cycle) * cycle
        while (base < startBeat + beats) {
            for (k in pattern) {
                val at = base + k - startBeat
                if (at >= -1e-9 && at < beats - 1e-9) hits += at.coerceAtLeast(0.0)
            }
            base += cycle
        }
        if (hits.isEmpty() || hits.first() > 0.25) hits.add(0, 0.0)
        return hits.mapIndexed { i, at ->
            val until = minOf(hits.getOrNull(i + 1) ?: beats.toDouble(), at + 1.5, beats.toDouble())
            Event(at, until - at, Role.Bass)
        }.filter { it.beats > 0.1 }
    }

    /** One on the beat, then off-beats: root on the and of 2, fifth on the and of 3, octave on the and of 4. */
    private fun syncopated(beats: Int): List<Event> = (0 until beats).map { k ->
        when (k % 4) {
            0 -> Event(k.toDouble(), 0.75, Role.Bass)
            1 -> Event(k + 0.5, 0.5, Role.Root)
            2 -> Event(k + 0.5, 0.5, Role.Fifth)
            else -> Event(k + 0.5, 0.5, Role.Octave)
        }
    }

    /** Root and fifth, with the last beat before a change walking up (whole step, half step) into it. */
    private fun passing(beats: Int, hasNext: Boolean): List<Event> {
        if (!hasNext || beats < 2) return rootFifth(beats)
        val walk = listOf(Event(beats - 1.0, 0.5, Role.StepBelow2), Event(beats - 0.5, 0.5, Role.StepBelow1))
        return rootFifth(beats - 1) + walk
    }

    /** Where the next chord's bass note will land, high enough that a whole step below stays in range. */
    private fun walkTarget(next: Chord, last: Int?): Int {
        val t = place(next.bassNote, last)
        return if (t - 2 < LOW) t + 12 else t
    }

    /** A semitone below or above where the next bass note will land, whichever is nearer the last note. */
    private fun nearestApproach(next: Chord, last: Int): Int {
        val target = place(next.bassNote, last)
        val below = target - 1
        val above = target + 1
        val pick = if (abs(below - last) <= abs(above - last)) below else above
        return if (pick < LOW || pick > HIGH) (if (pick < LOW) above else below) else pick
    }

    /** Pitch class [pc] in the bass register, in the octave nearest [last] (lowest E-to-D# octave first). */
    fun place(pc: Int, last: Int?): Int {
        val candidates = (LOW..HIGH).filter { Math.floorMod(it, 12) == Math.floorMod(pc, 12) }
        if (last == null) return candidates.first()
        return candidates.minByOrNull { abs(it - last) + if (it > 39) 0.5 else 0.0 } ?: candidates.first()
    }
}
