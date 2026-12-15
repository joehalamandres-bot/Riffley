package com.riffley.app.data

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** A note as it was hummed: exact times and pitch with cents. */
data class HumNote(val start: Double, val end: Double, val pitch: Float)

/**
 * A note ready to play: snapped to the key and the grid. [velocity] (0..1) is
 * how hard it is played; every note starts at [DEFAULT_VELOCITY] and only
 * changes when picked and set by hand.
 */
data class PlayedNote(val start: Double, val end: Double, val midi: Int, val velocity: Float = DEFAULT_VELOCITY) {
    companion object {
        /** The level every note is played at unless set by hand (the engine's own default). */
        const val DEFAULT_VELOCITY = 0.8f
        /** The softest a note can be set to: quieter still is better done by deleting it. */
        const val MIN_VELOCITY = 0.1f
    }
}

enum class Scale(val label: String, val degrees: Set<Int>) {
    Major("Major", setOf(0, 2, 4, 5, 7, 9, 11)),
    Minor("Minor", setOf(0, 2, 3, 5, 7, 8, 10)),
    Chromatic("Any note", (0..11).toSet()),
}

/**
 * A track's hand-edited notes as they were when last edited, with the key and
 * octave shift they were edited in: the fixed point that later key changes
 * (from the chords or by hand) are worked out from.
 */
data class KeyBase(val notes: List<PlayedNote>, val keyRoot: Int, val scale: Scale, val octaveShift: Int) {
    /** Plain text: "keyRoot scale octaveShift", then "start end midi velocity" per note. */
    fun encode(): String = "$keyRoot ${scale.ordinal} $octaveShift\n" + notes.joinToString("") {
        "${it.start} ${it.end} ${it.midi} ${it.velocity}\n"
    }

    companion object {
        fun decode(text: String): KeyBase? = runCatching {
            val lines = text.lines().filter { it.isNotBlank() }
            val h = lines[0].split(' ')
            KeyBase(
                notes = lines.drop(1).map { line ->
                    val p = line.split(' ')
                    PlayedNote(p[0].toDouble(), p[1].toDouble(), p[2].toInt(), p.getOrNull(3)?.toFloatOrNull() ?: PlayedNote.DEFAULT_VELOCITY)
                },
                keyRoot = h[0].toInt().coerceIn(0, 11),
                scale = Scale.entries.getOrElse(h[1].toInt()) { Scale.Major },
                octaveShift = h[2].toInt(),
            )
        }.getOrNull()
    }
}

val NOTE_NAMES = listOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")

fun noteName(midi: Int): String = NOTE_NAMES[((midi % 12) + 12) % 12] + (floor(midi / 12.0).toInt() - 1)

/** Quantize choices, in beats (0 = off). */
val QUANTIZE_OPTIONS = listOf(0.0 to "Off", 1.0 to "1/4", 0.5 to "1/8", 0.25 to "1/16")

/** Note lengths the Quantize button offers, in beats. Dragged notes snap to the chosen one. */
val QUANTIZE_LENGTHS = listOf(1.0 to "1/4", 0.5 to "1/8", 0.25 to "1/16", 0.125 to "1/32")

/**
 * Turns hummed notes into playable ones: pitch locked to the nearest note of
 * the key (like autotune), timing snapped to the beat grid, octave shifted.
 */
object NoteShaper {
    /** Nearest MIDI note to [pitch] that is in [scale] with root [keyRoot] (0 = C). */
    fun snap(pitch: Float, keyRoot: Int, scale: Scale): Int {
        val nearest = pitch.roundToInt()
        var best = nearest
        var bestDistance = Float.MAX_VALUE
        for (candidate in nearest - 2..nearest + 2) {
            val degree = ((candidate - keyRoot) % 12 + 12) % 12
            if (degree !in scale.degrees) continue
            val d = abs(candidate - pitch)
            if (d < bestDistance) {
                bestDistance = d
                best = candidate
            }
        }
        return best
    }

    fun shape(
        notes: List<HumNote>,
        keyRoot: Int,
        scale: Scale,
        quantizeBeats: Double,
        bpm: Int,
        octaveShift: Int,
    ): List<PlayedNote> {
        val grid = if (quantizeBeats > 0) quantizeBeats * 60.0 / bpm else 0.0
        val shaped = notes.map { n ->
            var start = n.start
            var end = n.end
            if (grid > 0) {
                start = (start / grid).roundToInt() * grid
                end = (end / grid).roundToInt() * grid
                if (end <= start) end = start + grid
            }
            PlayedNote(start.coerceAtLeast(0.0), end, snap(n.pitch, keyRoot, scale) + 12 * octaveShift)
        }.sortedWith(compareBy<PlayedNote> { it.start }.thenByDescending { it.end - it.start })

        // One note at a time: drop notes that land on the same start, trim overlaps.
        val out = ArrayList<PlayedNote>(shaped.size)
        for (n in shaped) {
            val last = out.lastOrNull()
            if (last != null && n.start <= last.start + 1e-9) continue
            if (last != null && last.end > n.start) out[out.size - 1] = last.copy(end = n.start)
            out.add(n)
        }
        return out
    }

    /**
     * Snaps already-made notes to a grid of [quantizeBeats] beats (the Quantize
     * button on edited notes). A note that would collapse keeps one grid step.
     */
    fun quantize(notes: List<PlayedNote>, quantizeBeats: Double, bpm: Int): List<PlayedNote> {
        if (quantizeBeats <= 0 || bpm <= 0) return notes
        val grid = quantizeBeats * 60.0 / bpm
        return notes.map { n ->
            val start = ((n.start / grid).roundToInt() * grid).coerceAtLeast(0.0)
            var end = (n.end / grid).roundToInt() * grid
            if (end <= start) end = start + grid
            n.copy(start = start, end = end)
        }.sortedBy { it.start }
    }

    /**
     * Edited notes moved into a new key. A note still at the pitch the hum gave
     * it (in the old key) is snapped again from the hum's own pitch, so moving
     * key and back gives the same notes; a note changed by hand goes to the
     * nearest note of the new key. [octaveShift] is the track's current shift.
     */
    fun rekey(
        notes: List<PlayedNote>, hum: List<HumNote>?, octaveShift: Int,
        fromRoot: Int, fromScale: Scale, toRoot: Int, toScale: Scale,
    ): List<PlayedNote> = if (fromRoot == toRoot && fromScale == toScale) notes else notes.map { n ->
        val source = hum?.maxByOrNull { minOf(it.end, n.end) - maxOf(it.start, n.start) }
            ?.takeIf { minOf(it.end, n.end) > maxOf(it.start, n.start) }
        val fromHum = source != null && snap(source.pitch, fromRoot, fromScale) + 12 * octaveShift == n.midi
        n.copy(midi = if (fromHum) snap(source!!.pitch, toRoot, toScale) + 12 * octaveShift else snap(n.midi.toFloat(), toRoot, toScale))
    }

    /**
     * Hand-edited notes moved into a new key, always from [base] (the notes as
     * last edited, in the key they were edited in) and never from the notes as
     * they are now, so changing key many times, or back again, cannot drift.
     */
    fun rekeyFromBase(base: KeyBase, hum: List<HumNote>?, toRoot: Int, toScale: Scale, toOctaveShift: Int): List<PlayedNote> {
        val shifted = base.notes.map { it.copy(midi = (it.midi + 12 * (toOctaveShift - base.octaveShift)).coerceIn(0, 127)) }
        return rekey(shifted, hum, toOctaveShift, base.keyRoot, base.scale, toRoot, toScale)
    }

    /** Edited notes moved into a new key: each note goes to the nearest note of the key. */
    fun snapToKey(notes: List<PlayedNote>, keyRoot: Int, scale: Scale): List<PlayedNote> =
        notes.map { it.copy(midi = snap(it.midi.toFloat(), keyRoot, scale)) }

    /** Best-fitting major or minor key for the notes, weighting by length. Returns (root, scale). */
    fun guessKey(notes: List<HumNote>): Pair<Int, Scale> {
        if (notes.isEmpty()) return 0 to Scale.Major
        val weight = DoubleArray(12)
        for (n in notes) weight[((n.pitch.roundToInt() % 12) + 12) % 12] += n.end - n.start
        var best = 0 to Scale.Major
        var bestScore = -1.0
        for (scale in listOf(Scale.Major, Scale.Minor)) {
            for (root in 0..11) {
                var score = 0.0
                for (pc in 0..11) if (((pc - root + 12) % 12) in scale.degrees) score += weight[pc]
                // Favour keys whose root is actually sung.
                score += 0.3 * weight[root]
                if (score > bestScore + 1e-9) {
                    bestScore = score
                    best = root to scale
                }
            }
        }
        return best
    }

    /** Flattens notes for the native engine: (start, end, midi, velocity) per note. */
    fun toEngine(notes: List<PlayedNote>): FloatArray {
        val out = FloatArray(notes.size * ENGINE_STRIDE)
        notes.forEachIndexed { i, n ->
            out[i * ENGINE_STRIDE] = n.start.toFloat()
            out[i * ENGINE_STRIDE + 1] = n.end.toFloat()
            out[i * ENGINE_STRIDE + 2] = n.midi.toFloat()
            out[i * ENGINE_STRIDE + 3] = n.velocity
        }
        return out
    }

    /** Floats per note in [toEngine]'s array. */
    const val ENGINE_STRIDE = 4
}
