package com.riffley.app.data

/**
 * The key of a song: [root] (0 = C) and a major or minor [scale]. This is the
 * one place that says which notes are "in key", for the melody tracks now and
 * an In Key keyboard later.
 */
data class SongKey(val root: Int, val scale: Scale) {
    /** The pitch classes (0 = C) of the key's scale. */
    val pitchClasses: Set<Int> get() = scale.degrees.map { (root + it) % 12 }.toSet()

    /** True when [midi] is a note of the key, in any octave. */
    fun contains(midi: Int): Boolean = ((midi - root) % 12 + 12) % 12 in scale.degrees

    val name: String get() = "${NOTE_NAMES[root]} ${if (scale == Scale.Minor) "minor" else "major"}"
}

/**
 * The track's settings once the song key changes to [key]: a track left on
 * "Song key" takes it; one whose key was picked by hand is left exactly as it is.
 */
fun HumSettings.followingKey(key: SongKey): HumSettings =
    if (!keyFromChords) this else copy(keyRoot = key.root, scale = key.scale)

/**
 * Works out the key from the chords of a chart, so that fixing a chord can move
 * the song key (and with it the tracks that follow it). Pure and deterministic:
 * the same chords and hint always give the same key.
 *
 * Each of the 24 major and minor keys is scored on how many of the chords'
 * notes belong to it, plus a little credit for the chords that make a key sound
 * like home (the tonic chord, the chart starting and ending on it, the chord a
 * fifth above and a fourth above it). A relative major and minor share their
 * notes, so only that second part tells them apart. The hint (the key the chart
 * already had) wins unless another key is clearly better, so one odd chord
 * does not flip the song to another key.
 */
object ChordKey {
    /** Fewer chord beats than this, or fewer different chords than [MIN_DIFFERENT_CHORDS]: not enough to say. */
    const val MIN_CHORD_BEATS = 4

    /** Two chords fit far too many keys (G and C, Am and G): the chart's key stays until a third one shows up. */
    const val MIN_DIFFERENT_CHORDS = 3

    /** How much better, in beats of evidence plus a share of the song, a key must score to replace the hint. */
    private const val SWITCH_BEATS = 1.0
    private const val SWITCH_SHARE = 0.08

    /**
     * A relative major and minor (C and Am) use the same notes, so only where the
     * chords come home tells them apart: that takes much clearer evidence to
     * override the key the chart already has.
     */
    private const val RELATIVE_BEATS = 3.0
    private const val RELATIVE_SHARE = 0.25

    fun infer(spans: List<ChordSpan>, hint: SongKey? = null): SongKey? {
        val chords = spans.filter { it.chord != null }
        val total = chords.sumOf { it.beats }
        if (total < MIN_CHORD_BEATS || chords.map { it.chord }.toSet().size < MIN_DIFFERENT_CHORDS) return null

        val scores = HashMap<SongKey, Double>()
        for (scale in listOf(Scale.Major, Scale.Minor)) {
            for (root in 0..11) scores[SongKey(root, scale)] = score(chords, SongKey(root, scale))
        }
        // Ties go to the key whose scale and root come first, so the answer never depends on map order.
        val best = scores.entries.sortedWith(
            compareByDescending<Map.Entry<SongKey, Double>> { it.value }
                .thenBy { it.key.scale.ordinal }.thenBy { it.key.root },
        ).first()
        if (hint != null && hint.scale != Scale.Chromatic) {
            val hintScore = scores[hint]
            val relative = best.key.scale != hint.scale && best.key.pitchClasses == hint.pitchClasses
            val margin = if (relative) RELATIVE_BEATS + RELATIVE_SHARE * total else SWITCH_BEATS + SWITCH_SHARE * total
            if (hintScore != null && hintScore >= best.value - margin) return hint
        }
        return best.key
    }

    private fun score(chords: List<ChordSpan>, key: SongKey): Double {
        var s = 0.0
        val minor = key.scale == Scale.Minor
        for (span in chords) {
            val c = span.chord ?: continue
            val w = span.beats.toDouble()
            // How well the chord's notes sit in the key: the root, third and fifth count most.
            var fit = 0.0
            var all = 0.0
            for ((i, t) in c.quality.tones.withIndex()) {
                val weight = if (i < 3) 1.0 else 0.5
                val degree = ((c.root + t) - key.root + 120) % 12
                all += weight
                fit += when {
                    degree in key.scale.degrees -> weight
                    minor && degree == 11 -> weight * 0.5 // the raised seventh of the minor dominant (E7 in A minor)
                    else -> -weight * 0.8
                }
            }
            s += w * fit / all
            // Home chords.
            val rel = (c.root - key.root + 12) % 12
            val tonicQuality = c.quality.isMinor == minor
            if (rel == 0 && tonicQuality) s += w * 0.6
            if (rel == 7 && (minor || !c.quality.isMinor)) s += w * 0.25
            if (rel == 5) s += w * 0.15
        }
        // A chart that starts or ends on the tonic chord is very likely in that key.
        for (edge in listOf(chords.first(), chords.last())) {
            val c = edge.chord ?: continue
            if (c.root == key.root && c.quality.isMinor == minor) s += 1.5
        }
        return s
    }
}
