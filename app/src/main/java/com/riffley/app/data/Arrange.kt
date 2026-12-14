package com.riffley.app.data

/**
 * Arranging an idea in bars. Every track is kept in song time, so an edit
 * such as repeating bars changes all of them the same way (the engine does
 * the audio; this does the notes).
 */
object Arrange {
    /**
     * Notes after repeating [start, end) seconds [times] times in a row: notes
     * in the range are copied, notes after it move later. A note crossing the
     * end of the range is cut there.
     */
    fun repeatNotes(notes: List<HumNote>, start: Double, end: Double, times: Int): List<HumNote> {
        if (times < 2 || end <= start) return notes
        val len = end - start
        val shift = len * (times - 1)
        val out = ArrayList<HumNote>()
        for (n in notes) {
            when {
                n.end <= start -> out.add(n)
                n.start >= end -> out.add(n.copy(start = n.start + shift, end = n.end + shift))
                else -> {
                    // In (or across) the range: keep the first pass, copy the part inside.
                    out.add(if (n.end > end) n.copy(end = end) else n)
                    val s = maxOf(n.start, start)
                    val e = minOf(n.end, end)
                    for (k in 1 until times) out.add(HumNote(s + len * k, e + len * k, n.pitch))
                }
            }
        }
        return out.sortedBy { it.start }
    }

    /** The same repeat for notes that were edited by hand. */
    fun repeatPlayed(notes: List<PlayedNote>, start: Double, end: Double, times: Int): List<PlayedNote> {
        if (times < 2 || end <= start) return notes
        val len = end - start
        val shift = len * (times - 1)
        val out = ArrayList<PlayedNote>()
        for (n in notes) {
            when {
                n.end <= start -> out.add(n)
                n.start >= end -> out.add(n.copy(start = n.start + shift, end = n.end + shift))
                else -> {
                    out.add(if (n.end > end) n.copy(end = end) else n)
                    val s = maxOf(n.start, start)
                    val e = minOf(n.end, end)
                    for (k in 1 until times) out.add(n.copy(start = s + len * k, end = e + len * k))
                }
            }
        }
        return out.sortedBy { it.start }
    }

    /** The same delete for notes that were edited by hand. */
    fun deletePlayed(notes: List<PlayedNote>, start: Double, end: Double): List<PlayedNote> {
        if (end <= start) return notes
        return notes.mapNotNull { n ->
            val s = afterDelete(n.start, start, end)
            val e = afterDelete(n.end, start, end)
            if (e - s < 1e-6) null else n.copy(start = s, end = e)
        }.sortedBy { it.start }
    }

    /** A per-frame track (e.g. the hum's pitch line) after the same repeat. */
    fun repeatFrames(values: FloatArray, frameSeconds: Double, start: Double, end: Double, times: Int): FloatArray {
        if (times < 2 || end <= start || frameSeconds <= 0) return values
        val a = (start / frameSeconds).toInt().coerceIn(0, values.size)
        val b = (end / frameSeconds).toInt().coerceIn(a, values.size)
        val out = ArrayList<Float>(values.size + (b - a) * (times - 1))
        for (i in 0 until b) out.add(values[i])
        repeat(times - 1) { for (i in a until b) out.add(values[i]) }
        for (i in b until values.size) out.add(values[i])
        return out.toFloatArray()
    }

    /** Where time [t] lands after [start, end) is taken out: later times move earlier. */
    fun afterDelete(t: Double, start: Double, end: Double): Double = when {
        t <= start -> t
        t >= end -> t - (end - start)
        else -> start
    }

    /**
     * Notes after taking [start, end) seconds out: notes in the range go, notes
     * after it move earlier, and a note crossing the range keeps only the parts
     * outside it.
     */
    fun deleteNotes(notes: List<HumNote>, start: Double, end: Double): List<HumNote> {
        if (end <= start) return notes
        return notes.mapNotNull { n ->
            val s = afterDelete(n.start, start, end)
            val e = afterDelete(n.end, start, end)
            if (e - s < 1e-6) null else n.copy(start = s, end = e)
        }.sortedBy { it.start }
    }

    /** A per-frame track (e.g. the hum's pitch line) after the same delete. */
    fun deleteFrames(values: FloatArray, frameSeconds: Double, start: Double, end: Double): FloatArray {
        if (end <= start || frameSeconds <= 0) return values
        val a = (start / frameSeconds).toInt().coerceIn(0, values.size)
        val b = (end / frameSeconds).toInt().coerceIn(a, values.size)
        return values.copyOfRange(0, a) + values.copyOfRange(b, values.size)
    }

    /** A per-beat list after repeating beats [a, b) [times] times in a row. */
    fun <T> repeatBeats(list: List<T>, a: Int, b: Int, times: Int): List<T> {
        val from = a.coerceIn(0, list.size)
        val to = b.coerceIn(from, list.size)
        if (times < 2 || to <= from) return list
        val section = list.subList(from, to)
        return list.subList(0, to) + List(times - 1) { section }.flatten() + list.subList(to, list.size)
    }

    /** A per-beat list after taking beats [a, b) out. */
    fun <T> deleteBeats(list: List<T>, a: Int, b: Int): List<T> {
        val from = a.coerceIn(0, list.size)
        val to = b.coerceIn(from, list.size)
        return list.subList(0, from) + list.subList(to, list.size)
    }
}
