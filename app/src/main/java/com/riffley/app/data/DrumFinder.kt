package com.riffley.app.data

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The two tap pads. */
enum class DrumPad(val piece: DrumPiece) { Kick(DrumPiece.Kick), Snare(DrumPiece.Snare) }

/** A pad tap, at a time in the song (seconds from bar 1). */
data class DrumTap(val seconds: Double, val pad: DrumPad)

/** The tapped beat snapped to 16ths, folded onto one or two bars. */
data class TapPattern(val bars: Int, val kick: Set<Int>, val snare: Set<Int>) {
    val steps: Int get() = bars * 16
}

data class GrooveMatch(val groove: Groove, val percent: Int)

/**
 * Finds grooves that match a tapped kick and snare rhythm. All in 4/4 on a
 * 16th-note grid; everything here is plain logic, tested in DrumFinderTest.
 */
object DrumFinder {
    private const val STEPS_PER_BAR = 16

    fun sixteenthSeconds(bpm: Int) = 60.0 / bpm / 4.0

    /**
     * Snaps taps to the grid. Taps over two or more bars make a 2-bar
     * pattern, otherwise 1 bar. When the beat was tapped over and over, a
     * step counts if it was tapped in at least half of the passes.
     */
    fun pattern(taps: List<DrumTap>, bpm: Int): TapPattern? {
        if (taps.isEmpty()) return null
        val sixteenth = sixteenthSeconds(bpm)
        val snapped = taps.map { (it.seconds / sixteenth).roundToInt().coerceAtLeast(0) to it.pad }
        val firstBar = snapped.minOf { it.first } / STEPS_PER_BAR
        val lastBar = snapped.maxOf { it.first } / STEPS_PER_BAR
        val bars = if (lastBar > firstBar) 2 else 1
        val length = bars * STEPS_PER_BAR
        // Which passes (blocks of `bars` bars) had any taps.
        val passes = snapped.map { it.first / length }.toSet().size
        fun on(pad: DrumPad): Set<Int> {
            val counts = HashMap<Int, MutableSet<Int>>()
            for ((step, p) in snapped) if (p == pad) counts.getOrPut(step % length) { HashSet() }.add(step / length)
            return counts.filterValues { it.size * 2 >= passes }.keys
        }
        return TapPattern(bars, on(DrumPad.Kick), on(DrumPad.Snare))
    }

    /** The accented kicks and snares of a groove (ghost notes left out), as steps 0..31. */
    private fun accents(groove: Groove, piece: DrumPiece): Set<Int> {
        val hits = groove.hits.filter { it.piece == piece }
        val loudest = hits.maxOfOrNull { it.velocity } ?: return emptySet()
        return hits.filter { it.velocity * 100 >= loudest * 45 }.map { it.step }.toSet()
    }

    /**
     * How well tapped steps match a groove's steps (both within [length]
     * steps), 0..1: an F-score where a hit on the same 16th counts fully and
     * one a 16th away counts half.
     */
    fun fScore(tapped: Set<Int>, groove: Set<Int>, length: Int): Double {
        if (tapped.isEmpty() && groove.isEmpty()) return 1.0
        if (tapped.isEmpty() || groove.isEmpty()) return 0.0
        val free = groove.toMutableSet()
        var matched = 0.0
        val left = ArrayList<Int>()
        for (t in tapped) if (free.remove(t)) matched += 1.0 else left.add(t)
        for (t in left) {
            val near = listOf((t + 1) % length, (t + length - 1) % length).firstOrNull { it in free }
            if (near != null) { free.remove(near); matched += 0.5 }
        }
        val precision = matched / tapped.size
        val recall = matched / groove.size
        return if (matched == 0.0) 0.0 else 2 * precision * recall / (precision + recall)
    }

    /** 0..1. A pad that wasn't tapped at all is left out of the score. */
    fun score(p: TapPattern, groove: Groove): Double {
        val gKick = accents(groove, DrumPiece.Kick)
        val gSnare = accents(groove, DrumPiece.Snare) + accents(groove, DrumPiece.Sidestick)
        fun scoreBar(kick: Set<Int>, snare: Set<Int>, length: Int): Double {
            var total = 0.0
            var weight = 0.0
            if (p.kick.isNotEmpty()) {
                val w = (p.kick.size + kick.size).toDouble()
                total += w * fScore(p.kick, kick, length); weight += w
            }
            if (p.snare.isNotEmpty()) {
                val w = (p.snare.size + snare.size).toDouble()
                total += w * fScore(p.snare, snare, length); weight += w
            }
            return if (weight == 0.0) 0.0 else total / weight
        }
        return if (p.bars == 2) {
            scoreBar(gKick, gSnare, Groove.STEPS)
        } else {
            // One tapped bar against each bar of the groove.
            fun bar(s: Set<Int>, b: Int) = s.filter { it / 16 == b }.map { it % 16 }.toSet()
            (scoreBar(bar(gKick, 0), bar(gSnare, 0), 16) + scoreBar(bar(gKick, 1), bar(gSnare, 1), 16)) / 2
        }
    }

    /**
     * The best matches, best first: one per recorded performance, so the list
     * shows different drummers and feels. Ties go to grooves played nearer
     * the song's tempo.
     */
    fun rank(library: List<Groove>, p: TapPattern, songBpm: Int, limit: Int = 12): List<GrooveMatch> {
        val bestPerPerformance = HashMap<Int, Pair<Groove, Double>>()
        for (g in library) {
            val s = score(p, g)
            val current = bestPerPerformance[g.performance]
            if (current == null || s > current.second) bestPerPerformance[g.performance] = g to s
        }
        fun tempoDistance(g: Groove) = abs(ln(g.bpm.toDouble() / songBpm))
        return bestPerPerformance.values
            .sortedWith(compareByDescending<Pair<Groove, Double>> { (it.second * 100).roundToInt() }.thenBy { tempoDistance(it.first) })
            .take(limit)
            .map { GrooveMatch(it.first, (it.second * 100).roundToInt().coerceIn(0, 100)) }
    }

    /** The styles in the library, most grooves first, so the common ones (rock, funk, ...) lead. */
    fun styles(library: List<Groove>): List<String> =
        library.groupingBy { it.style }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { it.key }

    /**
     * Grooves of one [style] to browse and preview without tapping: one per
     * recorded performance (different drummers and feels), played nearest the
     * song's tempo first.
     */
    fun browse(library: List<Groove>, style: String, songBpm: Int, limit: Int = 12): List<Groove> {
        fun tempoDistance(g: Groove) = abs(ln(g.bpm.toDouble() / songBpm))
        return library.asSequence()
            .filter { it.style == style }
            .groupBy { it.performance }
            .values
            .map { takes -> takes.minWith(compareBy<Groove> { tempoDistance(it) }.thenBy { it.id }) }
            .sortedWith(compareBy<Groove> { tempoDistance(it) }.thenBy { it.id })
            .take(limit)
    }

    /**
     * The groove looped from bar 1 over [bars] bars at the song's tempo, as
     * (seconds, piece, velocity 0..1) triples for the engine. The drummer's
     * timing is kept, scaled to the song's tempo.
     */
    fun hits(groove: Groove, bpm: Int, bars: Int): FloatArray {
        val sixteenth = sixteenthSeconds(bpm)
        val out = ArrayList<Float>()
        val loops = (bars + Groove.BARS - 1) / Groove.BARS
        val end = bars * STEPS_PER_BAR
        for (loop in 0 until loops) {
            for (h in groove.hits.sortedBy { it.step + it.offset }) {
                val step = loop * Groove.STEPS + h.step
                if (step >= end) continue
                val seconds = max(0.0, (step + h.offset) * sixteenth)
                out += seconds.toFloat()
                out += h.piece.ordinal.toFloat()
                out += min(1f, h.velocity / 127f)
            }
        }
        return out.toFloatArray()
    }
}
