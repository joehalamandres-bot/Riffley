package com.riffley.app.data

/**
 * Why chords are being listened for, which decides, once the detector answers, what the chart becomes and whether
 * Undo gets a step. [bpm] and [beatsPerBar]: the grid the take is listened to on (a new take's own grid, see
 * [TakeStart], never the settings as they are by the time it is finished).
 */
sealed class ChordRequest {
    abstract val bpm: Int
    abstract val beatsPerBar: Int

    /** A new guitar take: what is found replaces the chart (the take's Undo step keeps the old one). */
    data class NewTake(override val bpm: Int, override val beatsPerBar: Int) : ChordRequest()

    /** Bars were added to a take: [original] is the chart when Record was pressed, [keepBars] the bars that stayed. */
    data class Continued(
        override val bpm: Int,
        override val beatsPerBar: Int,
        val original: ChordChart?,
        val keepBars: Int,
    ) : ChordRequest()

    /** The player tapped Listen again: replaces the chart; one fixed by hand gets an Undo step once it is replaced. */
    data class ListenAgain(override val bpm: Int, override val beatsPerBar: Int) : ChordRequest()

    /** The detector's own chart follows the take or the grid (a cut undone, a new tempo, an old idea): never one fixed by hand. */
    data class Follow(override val bpm: Int, override val beatsPerBar: Int) : ChordRequest()

    /** Part of finishing a guitar take: the take's grid stays put until it has answered. */
    val finishesTake: Boolean get() = this is NewTake || this is Continued
}

/**
 * What an answered detection does: shows and saves [chart]; [undoChart], if set, is the chart an Undo step brings back.
 * [heardBeats] (only when nothing new was found for added bars): what the detector last heard, and the sound of each
 * beat it learns from, is kept for these first beats only; the rest was recorded over (see [ChordFollowUp.keepHeard]).
 */
data class ChordOutcome(val chart: ChordChart?, val undoChart: ChordChart? = null, val heardBeats: Int = -1)

object ChordFollowUp {
    const val UNDO_LABEL = "Undo Listen again"
    const val STOPPED = "Listen again was stopped. Your chords are as they were."

    /**
     * What the chart becomes once the detector has answered [request] with [found] (null: it found nothing or
     * failed). [current]: the chart as it is now; [songBeats]: the beats the song plays. Null: leave the chart as it
     * is (and add no Undo step: a detection that changes nothing must not use one up).
     */
    fun outcome(request: ChordRequest, found: ChordChart?, current: ChordChart?, songBeats: Int): ChordOutcome? = when (request) {
        is ChordRequest.NewTake -> found?.let { ChordOutcome(it) }
        is ChordRequest.Follow -> if (found == null || current?.edited == true) null else ChordOutcome(found)
        is ChordRequest.ListenAgain -> found?.let { ChordOutcome(it, undoChart = current?.takeIf { c -> c.edited }) }
        is ChordRequest.Continued -> continued(request, found, songBeats)
    }

    private fun continued(r: ChordRequest.Continued, found: ChordChart?, songBeats: Int): ChordOutcome? {
        val original = r.original
        val keep = r.keepBars * r.beatsPerBar
        if (found != null) {
            // The detector's chart is simply heard again; a fixed one keeps the bars that stayed.
            if (original == null || !original.edited) return ChordOutcome(found)
            ChordChart.continued(original, r.keepBars, found)?.let { return ChordOutcome(it) }
        }
        // Nothing was found (or it can't be matched): the bars that stayed keep their chords; the bars recorded over
        // the old take's hidden end, and the new ones, are left without chords rather than showing the old ones.
        if (original == null) return null
        val kept = original.fitTo(minOf(keep, original.totalBeats))
        val chart = if (original.beatsPerBar == r.beatsPerBar) kept.fitTo(maxOf(songBeats, kept.totalBeats)) else kept
        return ChordOutcome(chart, heardBeats = kept.totalBeats)
    }

    /**
     * The detector's chart for a take whose new bars weren't heard ([ChordOutcome.heardBeats]): its first [beats]
     * stay, the rest is empty to [length] beats, like the chart, so no chord of the old, recorded-over audio is
     * taken for what the detector heard in the new bars (or for a change the player made there).
     */
    fun keepHeard(detected: ChordChart?, beats: Int, length: Int): ChordChart? {
        if (detected == null) return null
        val kept = detected.fitTo(minOf(beats, detected.totalBeats))
        return kept.fitTo(maxOf(length, kept.totalBeats))
    }

    /**
     * The tempo, time signature or tuning changed while [running] was being listened for: a Listen again is
     * started again on the new grid (its old answer is then dropped, see [ChordJobs]); null for anything else.
     */
    fun restartListenAgain(running: ChordRequest?, bpm: Int, beatsPerBar: Int): ChordRequest? =
        if (running is ChordRequest.ListenAgain) ChordRequest.ListenAgain(bpm, beatsPerBar) else null

    /**
     * The tempo, time signature, tuning, detune or capo changed while [running] was being listened for: what to
     * listen for now, or null to leave it to the ordinary follow-up. A take's own chords ([ChordRequest.finishesTake])
     * are listened for again as the same request (same grid, same chart and boundary), so the take keeps its claim on
     * the grid and on the idea until they are found; never downgraded to a background follow-up. A Listen again
     * starts again on the new grid ([restartListenAgain]).
     */
    fun restartOnSettings(running: ChordRequest?, bpm: Int, beatsPerBar: Int): ChordRequest? =
        if (running != null && running.finishesTake) running else restartListenAgain(running, bpm, beatsPerBar)

    /**
     * Whether an answer to [request] may still be applied with the song on [bpm] and [beatsPerBar]: a take's own
     * chords always (they are on the take's grid by design, see [relistenOnSongGrid]); anything else only on the
     * song's grid as it is now.
     */
    fun onSongGrid(request: ChordRequest, bpm: Int, beatsPerBar: Int): Boolean =
        request.finishesTake || (request.bpm == bpm && request.beatsPerBar == beatsPerBar)

    /** After a take's chords were found on its own grid: a chart the detector owns is heard again on the song's grid, if that moved. */
    fun relistenOnSongGrid(chart: ChordChart?, request: ChordRequest, bpm: Int, beatsPerBar: Int): Boolean =
        (request.bpm != bpm || request.beatsPerBar != beatsPerBar) && (chart == null || !chart.edited)

    /** What the chart does when the take's length changed (a cut moved, a take reloaded). */
    sealed class Length {
        object Keep : Length()
        data class Fit(val chart: ChordChart) : Length()
        object Listen : Length()
    }

    /**
     * [songBars] on the song's grid ([beatsPerBar]). [busy]: chords are being listened for, or a guitar take is being
     * finished: that work decides the chart, and nothing is padded or listened for under it (padding added then would
     * otherwise count as the player's own chart and hide the new bars' chords).
     */
    fun afterLength(chart: ChordChart?, songBars: Int, beatsPerBar: Int, busy: Boolean): Length {
        if (chart == null || busy) return Length.Keep
        if (chart.totalBeats >= songBars * beatsPerBar) return Length.Keep
        if (!chart.edited) return Length.Listen
        // A fixed chart only gets empty bars added in its own time signature.
        if (chart.beatsPerBar != beatsPerBar) return Length.Keep
        return Length.Fit(chart.fitTo(songBars * beatsPerBar))
    }
}

/**
 * The chord detection under way, if any. Each start, and each [cancel], makes the earlier one stale: its answer is
 * dropped ([finish] false), so a detection that was set aside can never write over what came after it.
 */
class ChordJobs {
    private var generation = 0L

    /** The request being listened for (null: none). */
    var running: ChordRequest? = null
        private set

    val busy: Boolean get() = running != null

    /** A guitar take's own chords are being found: its grid stays put and the idea may not be left until they are. */
    val finishingTake: Boolean get() = running?.finishesTake == true

    /** Starts [request]; the ticket its answer must show. */
    fun start(request: ChordRequest): Long {
        generation++
        running = request
        return generation
    }

    /** True if the answer for [ticket] may be applied (nothing started or cancelled since); it is no longer running. */
    fun finish(ticket: Long): Boolean {
        if (ticket != generation || running == null) return false
        running = null
        return true
    }

    /** Sets the detection under way aside (its answer will be dropped). Returns what it was for. */
    fun cancel(): ChordRequest? {
        val r = running
        running = null
        generation++
        return r
    }

    /**
     * Undo was pressed. A step that puts back the chart or the guitar take ([touchesChart]) sets any detection aside
     * first, since its answer belongs to what is being undone; other steps leave it running. Returns the request set
     * aside, if any.
     */
    fun onUndo(touchesChart: Boolean): ChordRequest? = if (touchesChart && busy) cancel() else null
}
