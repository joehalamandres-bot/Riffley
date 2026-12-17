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
     * May the notes of instrument track [part] be edited? Not while a new hum's
     * analysis is under way on it: the analysis replaces them when it ends (an
     * edit would be lost, and its Undo would bring the old hum's notes back
     * onto the new hum).
     */
    fun mayEditNotes(part: Int, analysing: Collection<Int>): Boolean = part !in analysing
}
