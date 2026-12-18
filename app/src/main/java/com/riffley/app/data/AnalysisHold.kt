package com.riffley.app.data

/**
 * While a new hum's notes are being found, nothing may start Record, Play, the
 * click, drum tapping or a groove preview: installing the analysis when it
 * ends would otherwise stop them (the engine refuses those starts meanwhile,
 * see core/HumTake; this is the friendly side of it). It lasts from the moment
 * a hum recording is accepted ([PendingTakes]) through its save and its
 * analysis, usually a few seconds. Stop, editing, mixing and the tuner aren't
 * affected.
 */
object AnalysisHold {
    const val MESSAGE = "Finding the notes in your hum. One moment."

    /**
     * Must a start wait? [analysing]: instrument tracks whose hum is being
     * analysed (or waiting to be, until the transport is idle); [pending]:
     * recordings whose save hasn't answered yet.
     */
    fun blocksStart(analysing: Collection<Int>, pending: PendingTakes): Boolean =
        analysing.isNotEmpty() || pending.tracks.any { Slots.partOfRaw(it) >= 0 }

    /**
     * Is instrument track [part]'s musical data about to be replaced? From the moment a new hum on it
     * is accepted, through its save (or, if that failed, until it is saved again or discarded), to the
     * end of its analysis. Anything that would write its notes meanwhile (an edit, a key or octave
     * change, a written bass, a chord change the bass follows) must wait: the new hum's notes replace
     * them, and their Undo would put the old hum's notes onto the new hum. Other tracks, and sound and
     * mix changes on this one, are unaffected.
     */
    fun trackBusy(part: Int, analysing: Collection<Int>, pending: PendingTakes, unsaved: UnsavedTakes): Boolean =
        part >= 0 && (part in analysing || pending.reserves(part) || unsaved.reserves(part))

    /**
     * Instrument tracks with a new hum in progress: saving, being analysed, or held unsaved in the engine after
     * its save failed ([unsaved]; Save carries on with it, Discard ends it). Their recovery hold is not a
     * leftover: Undo doesn't offer it, and nothing tells the musician to use Undo for it.
     */
    fun inProgress(analysing: Collection<Int>, pending: PendingTakes, unsaved: UnsavedTakes): Set<Int> =
        analysing.toSet() + pending.tracks.map { Slots.partOfRaw(it) }.filter { it >= 0 } + unsaved.parts

    /** Does going from [before] to [next] change (or rewrite) the track's notes, rather than only its sound or mix? */
    fun changesNotes(before: HumSettings, next: HumSettings): Boolean =
        before.keyRoot != next.keyRoot || before.scale != next.scale || before.octaveShift != next.octaveShift ||
            before.quantizeBeats != next.quantizeBeats || before.chords != next.chords ||
            before.chordShape != next.chordShape || before.removeEcho != next.removeEcho ||
            before.keyFromChords != next.keyFromChords
}
