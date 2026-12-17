package com.riffley.app.data

/**
 * Engine tracks whose recording was accepted (Record pressed and taken) and whose save hasn't
 * answered yet. From the moment Record is accepted until that answer, the transport can already
 * be idle while nothing on screen shows the recording: a first hum has no notes, no analysis and
 * no saved file until its save and analysis finish. Its instrument track must not be removed as
 * empty meanwhile, or the hum would land (saved, or held unsaved in the engine) in a slot the
 * screen no longer shows and a new track could take.
 *
 * Settled when the save answers, either way: a saved hum shows as a take, a failed one is held
 * by [UnsavedTakes] (until Save or a confirmed Discard), and a recording that replaced nothing
 * (cancelled, no usable audio, never started) leaves the track as empty as it was.
 */
data class PendingTakes(val tracks: Set<Int> = emptySet()) {
    /** A recording onto engine track [track] was accepted. */
    fun accepted(track: Int): PendingTakes = if (track < 0) this else copy(tracks = tracks + track)

    /** The save of the recording on [track] answered (or there was nothing to save). */
    fun settled(track: Int): PendingTakes = copy(tracks = tracks - track)

    /** Instrument track [part]'s recording is accepted or still being saved. */
    fun reserves(part: Int): Boolean = part >= 0 && Slots.raw(part) in tracks
}

/** Why an empty instrument track can't be removed (Cancel on its card), or [Allowed]. */
enum class PartRemoval {
    Allowed,
    /** It holds something (a take, notes, an analysis under way): never removed as empty. */
    HasContent,
    /** Playing or recording: Stop first. */
    NotIdle,
    /** A recording was accepted and the engine hasn't yet said how it ended. */
    RecordingUnderWay,
    /** A recording on this track is still being saved: what it holds isn't known yet. */
    Saving,
    /** It holds a hum that exists only in the engine (see [UnsavedTakes.reserves]). */
    Unsaved;

    companion object {
        /**
         * May instrument track [part] be removed as empty? [hasContent]: what the screen shows it
         * holds; [idle]: the transport is idle; [underWay]: [RecordingStart.underWay] for the
         * recording track. Checked in this order, so the most useful reason is the one given.
         */
        fun check(
            part: Int, hasContent: Boolean, idle: Boolean, underWay: Boolean,
            pending: PendingTakes, unsaved: UnsavedTakes,
        ): PartRemoval = when {
            hasContent -> HasContent
            !idle -> NotIdle
            underWay -> RecordingUnderWay
            pending.reserves(part) -> Saving
            unsaved.reserves(part) -> Unsaved
            else -> Allowed
        }

        /** Dropped by anything else (an Undo that leaves it empty): only while nothing reserves it. */
        fun mayDrop(part: Int, pending: PendingTakes, unsaved: UnsavedTakes): Boolean =
            !pending.reserves(part) && !unsaved.reserves(part)
    }
}
