package com.riffley.app.data

/**
 * Chord qualities. [code] is shared with the native detector
 * (core/ChordDetector.h) for the first four and with saved charts for all:
 * only add to the end.
 */
enum class ChordQuality(val code: Int, val suffix: String, val tones: List<Int>) {
    Major(0, "", listOf(0, 4, 7)),
    Minor(1, "m", listOf(0, 3, 7)),
    Dominant7(2, "7", listOf(0, 4, 7, 10)),
    Minor7(3, "m7", listOf(0, 3, 7, 10)),
    Major7(4, "maj7", listOf(0, 4, 7, 11)),
    Sus2(5, "sus2", listOf(0, 2, 7)),
    Sus4(6, "sus4", listOf(0, 5, 7)),
    Diminished(7, "dim", listOf(0, 3, 6)),
    Power(8, "5", listOf(0, 7));

    val isMinor get() = this == Minor || this == Minor7 || this == Diminished

    companion object {
        fun fromCode(code: Int): ChordQuality = entries.firstOrNull { it.code == code } ?: Major
    }
}

/** A chord: [root] and [bass] are pitch classes (0 = C). [bass] is set only for slash chords (C/E). */
data class Chord(val root: Int, val quality: ChordQuality, val bass: Int? = null) {
    val name: String
        get() = NOTE_NAMES[root] + quality.suffix + (bass?.let { "/" + NOTE_NAMES[it] } ?: "")

    /** The chord's pitch classes, root first. */
    val pitchClasses: List<Int> get() = quality.tones.map { (root + it) % 12 }

    /** The note the bass plays for this chord: the slash note, or the root. */
    val bassNote: Int get() = bass ?: root
}

/** [beats] beats from [startBeat] (beat 0 = bar 1 beat 1) on [chord]; null = no chord (rest). */
data class ChordSpan(val startBeat: Int, val beats: Int, val chord: Chord?) {
    val endBeat get() = startBeat + beats
}

/**
 * What the detector found, before it becomes a chart. [chroma]: what each
 * beat sounded like (12 values), kept so the player's corrections can teach
 * the detector later.
 */
data class DetectedChords(
    val beats: List<Chord?>,
    val keyRoot: Int,
    val minorKey: Boolean,
    val chroma: List<FloatArray> = emptyList(),
)

/**
 * The chords of an idea as a chart: spans of beats that never cross a bar
 * line, so each bar shows its own chords. Spans cover the song with no gaps.
 * Every edit returns a new chart.
 */
data class ChordChart(
    val beatsPerBar: Int,
    val spans: List<ChordSpan>,
    val keyRoot: Int = 0,
    val scale: Scale = Scale.Major,
    /** Changed by hand: a new guitar take asks before replacing it. */
    val edited: Boolean = false,
    /** The player said the whole chart is right, so every beat (not only the ones they changed) teaches the detector. */
    val confirmed: Boolean = false,
    /**
     * The tempo the chart's beats were laid out at (0 = saved before this was kept). Beats are counted, not timed,
     * so a chart fixed by hand does not follow a tempo change: this says when its beats no longer line up with the
     * take (see [ChordContinuation]).
     */
    val bpm: Int = 0,
) {
    val totalBeats: Int get() = spans.lastOrNull()?.endBeat ?: 0
    val barCount: Int get() = (totalBeats + beatsPerBar - 1) / beatsPerBar
    val isEmpty: Boolean get() = spans.none { it.chord != null }

    /** Index of the span playing at [beat], or -1. */
    fun spanAt(beat: Int): Int = spans.indexOfFirst { beat >= it.startBeat && beat < it.endBeat }

    /** Spans by bar (0-based), as indexes into [spans]. */
    fun bars(): List<List<Int>> = List(barCount) { bar ->
        spans.indices.filter { spans[it].startBeat / beatsPerBar == bar }
    }

    /** The chord heard on each beat. */
    fun chordPerBeat(): List<Chord?> = spans.flatMap { s -> List(s.beats) { s.chord } }

    /** The player says every chord is right (or right again after fixing). */
    fun confirm(): ChordChart = copy(confirmed = true, edited = true)

    fun setChord(index: Int, chord: Chord?): ChordChart {
        if (index !in spans.indices) return this
        return copy(spans = spans.toMutableList().also { it[index] = it[index].copy(chord = chord) }, edited = true)
    }

    /**
     * Splits a span in two at [atBeat] (inside it), both keeping the chord: the
     * player then changes one half. Default: the middle, rounded to a beat.
     */
    fun split(index: Int, atBeat: Int? = null): ChordChart {
        if (index !in spans.indices) return this
        val s = spans[index]
        if (s.beats < 2) return this
        val at = (atBeat ?: (s.startBeat + s.beats / 2)).coerceIn(s.startBeat + 1, s.endBeat - 1)
        val list = spans.toMutableList()
        list[index] = s.copy(beats = at - s.startBeat)
        list.add(index + 1, ChordSpan(at, s.endBeat - at, s.chord))
        return copy(spans = list, edited = true)
    }

    /** Joins a span with the next one in the same bar; the first one's chord wins. */
    fun mergeWithNext(index: Int): ChordChart {
        if (index !in spans.indices || index + 1 !in spans.indices) return this
        val a = spans[index]
        val b = spans[index + 1]
        if (a.startBeat / beatsPerBar != b.startBeat / beatsPerBar) return this
        val list = spans.toMutableList()
        list[index] = a.copy(beats = a.beats + b.beats)
        list.removeAt(index + 1)
        return copy(spans = list, edited = true)
    }

    /** Bars [fromBar, toBar] (1-based, inclusive) played [times] times in a row, like the guitar take. */
    fun repeatBars(fromBar: Int, toBar: Int, times: Int): ChordChart {
        if (times < 2 || fromBar > toBar) return this
        val beats = chordPerBeat()
        val a = ((fromBar - 1) * beatsPerBar).coerceIn(0, beats.size)
        val b = (toBar * beatsPerBar).coerceIn(a, beats.size)
        val section = beats.subList(a, b)
        val out = beats.subList(0, b) + List(times - 1) { section }.flatten() + beats.subList(b, beats.size)
        return rebuilt(out, splitsFrom = this, insertAt = a, sectionBeats = b - a, times = times)
    }

    /** Bars [fromBar, toBar] (1-based, inclusive) taken out, like the guitar take. */
    fun deleteBars(fromBar: Int, toBar: Int): ChordChart {
        if (fromBar > toBar) return this
        val a = ((fromBar - 1) * beatsPerBar).coerceIn(0, totalBeats)
        val b = (toBar * beatsPerBar).coerceIn(a, totalBeats)
        val kept = spans.filter { it.endBeat <= a || it.startBeat >= b }
            .map { if (it.startBeat >= b) it.copy(startBeat = it.startBeat - (b - a)) else it }
        return copy(spans = kept)
    }

    /** The chart grown or shortened to [beats] beats (the take got longer or was cut). */
    fun fitTo(beats: Int): ChordChart {
        if (beats == totalBeats) return this
        if (beats < totalBeats) {
            val kept = spans.filter { it.startBeat < beats }.map { if (it.endBeat > beats) it.copy(beats = beats - it.startBeat) else it }
            return copy(spans = kept)
        }
        val list = spans.toMutableList()
        var at = totalBeats
        while (at < beats) {
            val barEnd = (at / beatsPerBar + 1) * beatsPerBar
            val end = minOf(barEnd, beats)
            list.add(ChordSpan(at, end - at, null))
            at = end
        }
        return copy(spans = list)
    }

    private fun rebuilt(perBeat: List<Chord?>, splitsFrom: ChordChart, insertAt: Int, sectionBeats: Int, times: Int): ChordChart {
        // Keep the player's splits: copy the span boundaries along with the chords.
        val starts = HashSet<Int>()
        for (s in splitsFrom.spans) {
            when {
                s.startBeat < insertAt + sectionBeats -> {
                    starts.add(s.startBeat)
                    if (s.startBeat >= insertAt) for (k in 1 until times) starts.add(s.startBeat + k * sectionBeats)
                }
                else -> starts.add(s.startBeat + (times - 1) * sectionBeats)
            }
        }
        return copy(spans = spansFrom(perBeat, beatsPerBar, starts))
    }

    companion object {
        /** Groups equal beats into spans, starting a new span at every bar line and at [forcedStarts]. */
        fun spansFrom(perBeat: List<Chord?>, beatsPerBar: Int, forcedStarts: Set<Int> = emptySet()): List<ChordSpan> {
            val out = ArrayList<ChordSpan>()
            var i = 0
            while (i < perBeat.size) {
                var j = i + 1
                while (j < perBeat.size && j % beatsPerBar != 0 && j !in forcedStarts && perBeat[j] == perBeat[i]) j++
                out.add(ChordSpan(i, j - i, perBeat[i]))
                i = j
            }
            return out
        }

        fun fromDetected(d: DetectedChords, beatsPerBar: Int, bpm: Int = 0): ChordChart {
            val bpb = beatsPerBar.coerceAtLeast(1)
            // A lone odd beat inside a bar is almost always a strum smear: give it
            // to its neighbour so the chart reads like a chart.
            val beats = d.beats.toMutableList()
            for (i in 1 until beats.size - 1) {
                if (beats[i] != beats[i - 1] && beats[i] != beats[i + 1] && i % bpb != 0) beats[i] = beats[i - 1]
            }
            return ChordChart(bpb, spansFrom(beats, bpb), d.keyRoot, if (d.minorKey) Scale.Minor else Scale.Major, bpm = bpm)
        }

        /**
         * A chart fixed by hand ([old]) after bars were added to its take: the take's first [keepBars] bars stayed, so
         * their beats keep the chart's chords and splits (the player's, and the detector's where they didn't change
         * them); every beat after them was recorded anew, so it takes what the detector [found] there, never the old
         * chart's chords for a tail the cut had hidden, nor empty bars added to fill the length. Null if the meters
         * differ: the beats can't be matched (see [ChordContinuation.refusal], which stops that before recording).
         */
        fun continued(old: ChordChart, keepBars: Int, found: ChordChart): ChordChart? {
            if (old.beatsPerBar != found.beatsPerBar) return null
            val keep = (keepBars * found.beatsPerBar).coerceAtLeast(0)
            val oldBeats = old.chordPerBeat()
            val foundBeats = found.chordPerBeat()
            val kept = minOf(keep, oldBeats.size)
            val merged = List(maxOf(kept, foundBeats.size)) { i -> if (i < kept) oldBeats[i] else foundBeats.getOrNull(i) }
            val forced = old.spans.map { it.startBeat }.filter { it < kept }.toSet() + found.spans.map { it.startBeat }.filter { it >= kept }
            // New bars come from the detector, so the chart is no longer all confirmed.
            return old.copy(
                beatsPerBar = found.beatsPerBar, spans = spansFrom(merged, found.beatsPerBar, forced), confirmed = false,
                bpm = if (found.bpm > 0) found.bpm else old.bpm,
            )
        }

        /**
         * Reads the native detector's output: [keyRoot, minorKey, beatCount,
         * then per beat root (-1 none), quality, bass (-1 none), confidence,
         * then per beat 12 chroma values].
         */
        fun parseNative(a: FloatArray): DetectedChords? {
            if (a.size < 3) return null
            val n = a[2].toInt()
            if (n < 0 || a.size < 3 + n * 16) return null
            val beats = List(n) { i ->
                val root = a[3 + i * 4].toInt()
                if (root < 0) null
                else {
                    val bass = a[5 + i * 4].toInt()
                    Chord(root, ChordQuality.fromCode(a[4 + i * 4].toInt()), if (bass in 0..11 && bass != root) bass else null)
                }
            }
            val base = 3 + n * 4
            val chroma = List(n) { i -> a.copyOfRange(base + i * 12, base + i * 12 + 12) }
            return DetectedChords(beats, a[0].toInt().coerceIn(0, 11), a[1] > 0.5f, chroma)
        }

        // --- saving: "riffley-chords 1", "bpb key scale edited confirmed", then "start beats root quality bass" per span ---

        fun encode(c: ChordChart): String = buildString {
            append("riffley-chords 1\n")
            append("${c.beatsPerBar} ${c.keyRoot} ${c.scale.name} ${if (c.edited) 1 else 0} ${if (c.confirmed) 1 else 0} ${c.bpm}\n")
            for (s in c.spans) {
                val ch = s.chord
                append("${s.startBeat} ${s.beats} ${ch?.root ?: -1} ${ch?.quality?.code ?: 0} ${ch?.bass ?: -1}\n")
            }
        }

        fun decode(text: String): ChordChart? {
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size < 2 || lines[0] != "riffley-chords 1") return null
            val h = lines[1].split(" ")
            if (h.size < 4) return null
            val spans = lines.drop(2).mapNotNull { line ->
                val p = line.split(" ").mapNotNull { it.toIntOrNull() }
                if (p.size < 5 || p[1] <= 0) null
                else ChordSpan(p[0], p[1], if (p[2] in 0..11) Chord(p[2], ChordQuality.fromCode(p[3]), p[4].takeIf { it in 0..11 }) else null)
            }
            return ChordChart(
                beatsPerBar = h[0].toIntOrNull()?.coerceAtLeast(1) ?: return null,
                spans = spans,
                keyRoot = h[1].toIntOrNull()?.coerceIn(0, 11) ?: 0,
                scale = Scale.entries.firstOrNull { it.name == h[2] } ?: Scale.Major,
                edited = h[3] == "1",
                confirmed = h.getOrNull(4) == "1",
                bpm = h.getOrNull(5)?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            )
        }
    }
}
