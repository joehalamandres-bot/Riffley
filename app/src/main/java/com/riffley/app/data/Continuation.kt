package com.riffley.app.data

/**
 * What a guitar recording was started with, kept unchanged until it has been saved and shown. The transport can
 * be idle long before that (the save runs on its own queue), so nothing that finishes the recording may read the
 * tempo, meter or bars-to-record as they are by then: they are these.
 */
data class TakeStart(
    val bpm: Int,
    val beatsPerBar: Int,
    val sampleRate: Int,
    /** Bars asked for (0 = until stopped). Counted from where the recording starts. */
    val recordBars: Int,
    /** Song frame the recording starts at (0 = a new take). */
    val startFrame: Long,
    /** The end of the old take as shown and played, when continuing (0 = a new take). */
    val keepUntil: Long,
    /** Bars of the old take that stay, when continuing (0 = a new take). */
    val keepBars: Int,
) {
    val barFrames: Double get() = TakeGrid.barFrames(beatsPerBar, bpm, sampleRate)

    /** The frame the engine stops an N-bar recording at, counted from its start (-1 = until stopped). */
    val stopFrame: Long get() = if (recordBars > 0) TakeGrid.barLine(recordBars, barFrames) else -1L

    /** The cut for the take just recorded, from this recording's own grid and settings. */
    fun cutFor(peaks: FloatArray, framesPerPeak: Long, fullFrames: Long): Long? =
        TakeGrid.cutForNewTake(peaks, framesPerPeak, barFrames, fullFrames, recordBars, keepBars)

    /** The same recording seen as a new take (what a retried save of a take that was never saved finishes with). */
    fun asNewTake(): TakeStart = copy(startFrame = 0L, keepUntil = 0L, keepBars = 0)
}

/** When the tempo and meter may not change: they set where bar lines fall, which a recording being finished relies on. */
object GridLock {
    /**
     * [transportBusy]: anything but idle (or only the click) is running. [guitarFinishing]: a guitar recording was
     * accepted and its save and follow-up (cut, chords) haven't finished.
     */
    fun locked(transportBusy: Boolean, guitarFinishing: Boolean): Boolean = transportBusy || guitarFinishing
}

object ChordContinuation {
    const val REFUSAL =
        "Your chord changes were made for a different tempo or time signature than this song has now, " +
            "so new bars can't be added without moving them. Change it back to add bars, " +
            "or tap Find chords first (Undo brings your changes back)."

    /**
     * Null if bars can be added to a take of [keptBars] bars (under the tempo [bpm] and [beatsPerBar]) without
     * putting a chart fixed by hand out of line with the music; otherwise [REFUSAL], to be shown before recording
     * starts. A chart that wasn't fixed by hand is simply listened for again, so it never blocks.
     *
     * A chart knows its meter and, once saved by this version, the tempo it was laid out at: both must be the
     * song's now, and it must cover the bars that stay. A chart from before the tempo was kept can only be trusted
     * when it covers exactly the bars that stay.
     */
    fun refusal(chart: ChordChart?, bpm: Int, beatsPerBar: Int, keptBars: Int): String? {
        if (chart == null || !chart.edited) return null
        if (chart.beatsPerBar != beatsPerBar) return REFUSAL
        if (chart.bpm > 0) {
            if (chart.bpm != bpm || chart.barCount < keptBars) return REFUSAL
        } else if (chart.barCount != keptBars) {
            return REFUSAL
        }
        return null
    }
}

/** The bass that followed the chords when a continuation started, as Undo must put it back. */
data class FollowingBass(val partId: Long, val notes: List<PlayedNote>)

object BassContinuation {
    /** What to remember before bars are added: the bass track and its notes, if it still plays what the chords wrote. */
    fun before(meta: ChordMeta, parts: List<PartIdentity>): FollowingBass? {
        if (!BassLink.follows(meta, parts)) return null
        val i = BassLink.bassTrack(meta, parts)
        val p = parts.first { it.index == i }
        return FollowingBass(p.partId, p.notes)
    }

    /**
     * The notes Undo puts back on the bass track, or null to leave it alone. Only the bass the continuation itself
     * wrote may be rolled back: the track must still be the same one ([FollowingBass.partId]) and still play
     * exactly what the continuation wrote ([writtenAfter], the chart's memory of it at the time of the Undo). A
     * bass the player has played or edited since is theirs and stays as it is.
     */
    fun toRestore(saved: FollowingBass?, writtenAfter: List<PlayedNote>, current: PartIdentity?): List<PlayedNote>? {
        if (saved == null || current == null || current.partId != saved.partId) return null
        if (writtenAfter.isEmpty() || current.notes != writtenAfter) return null
        return saved.notes
    }
}
