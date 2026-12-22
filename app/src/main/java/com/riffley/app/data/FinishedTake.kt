package com.riffley.app.data

/** The bass notes a finished take writes, and the track they go on. */
class FinishedBass(val part: Int, val notes: List<PlayedNote>)

/**
 * Saving the result of finishing a take whose bars were joined but never shown (W1-A): the chords of the new bars, the
 * bass that follows them, and the end of the finishing. One ordered sequence, so the marker that makes the next opening
 * finish again is removed only once everything it stands for is on disk.
 */
object FinishedTake {
    /**
     * The bass to write for the finished chart, or null if none follows it. The bass follows when its track plays what
     * the chords last wrote ([ChordMeta.written]), or what a finishing that was cut short already wrote:
     * [fromSavedChart] is the bass the chart that was saved with the take makes (a stop between the bass and its link
     * leaves the new bass beside the old link, and that is still the chords' own bass). Notes that are neither were
     * changed by hand: they stay as they are. [bassBusy]: a new hum for that track is on its way.
     */
    fun bassToWrite(
        meta: ChordMeta, parts: List<PartIdentity>, newNotes: List<PlayedNote>?, fromSavedChart: List<PlayedNote>?,
        bassBusy: Boolean,
    ): FinishedBass? {
        if (newNotes == null || bassBusy) return null
        val part = BassLink.bassTrack(meta, parts)
        if (part < 0 || meta.written.isEmpty()) return null
        val playing = parts.first { it.index == part }.notes
        val generated = playing == meta.written || (fromSavedChart != null && playing == fromSavedChart)
        return if (generated) FinishedBass(part, newNotes) else null
    }

    /**
     * Writes, in this order: the chart, what it was heard from, the bass notes (if any follow), the bass's link
     * ([meta], which holds the notes written), and last the marker. A write that fails stops the sequence by throwing:
     * what comes after it is not written, so the marker stays whenever any of the rest is missing. Every state in
     * between is one the next finishing recognises ([bassToWrite]) and completes. Returns whether the marker was removed
     * (it stays, harmlessly, if it can't be: the next opening finishes the same way again).
     */
    fun persist(
        store: ChordStore, chart: ChordChart?, detected: ChordChart?, chroma: List<FloatArray>, meta: ChordMeta,
        bass: FinishedBass?, writeNotes: (Int, List<PlayedNote>) -> Unit, clearMarker: () -> Boolean,
    ): Boolean {
        store.saveChart(chart)
        store.saveDetected(detected)
        store.saveChroma(chroma)
        bass?.let { writeNotes(it.part, it.notes) }
        store.saveMeta(meta)
        return clearMarker()
    }
}
