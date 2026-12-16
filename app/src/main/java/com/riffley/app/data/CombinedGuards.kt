package com.riffley.app.data

/**
 * Where the recovery protections ([RecoveryHold]) and the unsaved-recording protections ([UnsavedTakes]) meet.
 * Each entry point of the app asks both; these are the questions that need both answers at once.
 */
object CombinedGuards {
    /**
     * A recovery of [keys] (what [RecoveryHold.restorableKeys] lists) puts saved copies of the guitar take and of
     * instrument tracks back: never over a recording that only the engine holds.
     */
    fun mayRecover(unsaved: UnsavedTakes, keys: List<Int>): Boolean =
        unsaved.mayUndo(guitarAudio = RecoveryHold.GUITAR in keys, parts = keys.filter { it >= 0 }.toSet())

    /**
     * The instrument-track slots a new track can't take: those with a track, those whose recovery backup is
     * kept, and those holding a hum that exists only in the engine.
     */
    fun slotsInUse(unsaved: UnsavedTakes, tracks: Collection<Int>, hold: RecoveryHold): Set<Int> =
        unsaved.slotsInUse(tracks + hold.held(Slots.parts))
}
