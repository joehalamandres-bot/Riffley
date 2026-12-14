package com.riffley.app.data

/**
 * One take the player corrected: what each beat sounded like (chroma, from
 * the detector) and the chord they say it is. [tuningKey]: see GuitarSetup.key.
 */
data class LabelledTake(val tuningKey: String, val beats: List<Pair<Chord, FloatArray>>)

/**
 * On-phone learning. Every chart the player fixes becomes a labelled take;
 * the detector is then given all of them, so it learns how chords sound on
 * this guitar through this phone, the shapes this player uses (even chords it
 * can't find on its own, like sus4) and which chords they play most. Nothing
 * leaves the phone.
 */
object ChordLearning {
    /** Takes in another tuning still teach a little (same guitar, same mic). */
    const val OTHER_TUNING_WEIGHT = 0.3f
    /** The newest takes kept; older ones are dropped. */
    const val MAX_TAKES = 200

    /**
     * The labelled beats of a corrected chart. Only what the player actually
     * said is taught: beats whose chord differs from what the detector found
     * ([detected]). The detector's own untouched guesses are not labels (they
     * would teach it its own mistakes), unless the player confirmed the whole
     * chart ([ChordChart.confirmed]); then every beat with a chord is.
     * Beats with no chord (rests) are never labels. Splitting or joining
     * alone changes no beat's chord, so it teaches nothing.
     */
    fun labelled(chart: ChordChart, detected: ChordChart?, chroma: List<FloatArray>, tuningKey: String): LabelledTake {
        val per = chart.chordPerBeat()
        val found = detected?.chordPerBeat()
        val beats = per.indices.mapNotNull { i ->
            val c = per[i] ?: return@mapNotNull null
            if (!chart.confirmed && (found == null || found.getOrNull(i) == c)) return@mapNotNull null
            val x = chroma.getOrNull(i) ?: return@mapNotNull null
            if (x.size != 12) null else c to x
        }
        return LabelledTake(tuningKey, beats)
    }

    /** All takes flattened for the native detector: per beat [weight, root, quality, 12 chroma]. */
    fun forDetector(takes: List<LabelledTake>, tuningKey: String): FloatArray {
        val out = ArrayList<Float>()
        for (t in takes) {
            val w = if (t.tuningKey == tuningKey) 1f else OTHER_TUNING_WEIGHT
            for ((chord, x) in t.beats) {
                out.add(w)
                out.add(chord.root.toFloat())
                out.add(chord.quality.code.toFloat())
                for (v in x) out.add(v)
            }
        }
        return out.toFloatArray()
    }

    fun encode(t: LabelledTake): String = buildString {
        append("riffley-labels 1 ${t.tuningKey}\n")
        for ((c, x) in t.beats) {
            append("${c.root} ${c.quality.code} ")
            append(x.joinToString(" ") { "%.4f".format(java.util.Locale.ROOT, it) })
            append('\n')
        }
    }

    fun decode(text: String): LabelledTake? {
        val lines = text.lines().filter { it.isNotBlank() }
        val head = lines.firstOrNull()?.split(" ") ?: return null
        if (head.size < 3 || head[0] != "riffley-labels" || head[1] != "1") return null
        val beats = lines.drop(1).mapNotNull { line ->
            val p = line.trim().split(" ")
            if (p.size != 14) return@mapNotNull null
            val root = p[0].toIntOrNull()?.takeIf { it in 0..11 } ?: return@mapNotNull null
            val q = p[1].toIntOrNull() ?: return@mapNotNull null
            val x = FloatArray(12) { p[2 + it].toFloatOrNull() ?: 0f }
            Chord(root, ChordQuality.fromCode(q)) to x
        }
        return LabelledTake(head[2], beats)
    }
}

