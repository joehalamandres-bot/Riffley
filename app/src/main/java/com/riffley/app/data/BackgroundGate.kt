package com.riffley.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * Work the app does in the background (installing the drum kit, putting the drum hits on the drum track,
 * setting notes whose sound has just finished loading) changes what the engine plays, so the engine stops the
 * transport first. That must never end a recording (R02). The engine itself refuses such work, changing
 * nothing, from the moment Record is accepted until the run is over (EngineCore::recordingAccepted, checked
 * under the same lock that admits Record). This gate says when refused work is worth trying again: never in a
 * loop, only once a recording is over.
 *
 * Threads: [recordingRequested] and [observe] on the main thread (where Record is pressed and the engine is
 * polled); [runWhenAllowed] from any coroutine.
 */
class BackgroundGate {
    /** [openings]: how many times the gate has opened, so a waiter can tell a new opening from an old one. */
    private data class State(val open: Boolean, val openings: Long)

    private val state = MutableStateFlow(State(open = true, openings = 0))

    /** No recording is on its way as far as the last poll saw: work held back for one may run now. */
    val open: Boolean get() = state.value.open

    /**
     * Call just before asking the engine to record. Closed from here, so work that the engine refuses for this
     * recording always finds the gate closed and waits for it to open again (never spins).
     */
    fun recordingRequested() = state.update { it.copy(open = false) }

    /** Every poll of the engine: opens once the engine is idle with nothing armed and the app has no recording under way. */
    fun observe(engineIdle: Boolean, engineArmedTrack: Int, recordingTrack: Int) {
        val free = mayRun(engineIdle, engineArmedTrack, recordingTrack)
        state.update { s ->
            when {
                free && !s.open -> State(open = true, openings = s.openings + 1)
                !free && s.open -> s.copy(open = false)
                else -> s
            }
        }
    }

    /**
     * Runs [work] (which returns false when the engine refused it, changing nothing) now; while it is refused,
     * waits for the gate's next opening and tries again. Each retry follows the end of the recording that
     * caused the refusal, so it neither spins nor gives up while a recording lasts. Cancellable while waiting.
     */
    suspend fun runWhenAllowed(work: () -> Boolean) {
        while (true) {
            val seen = state.value.openings
            if (work()) return
            state.first { it.open && it.openings > seen }
        }
    }

    /** [runWhenAllowed] for each of [items] in order: each is installed exactly once. */
    suspend fun <T> runEachWhenAllowed(items: List<T>, work: (T) -> Boolean) {
        for (item in items) runWhenAllowed { work(item) }
    }

    companion object {
        /**
         * Nothing that background work could interrupt: the engine (as last polled) is idle with no track armed,
         * and the app has no recording of its own on its way (accepted, maybe not yet seen running, or not yet
         * settled). The engine decides for certain; this only says when to ask it.
         */
        fun mayRun(engineIdle: Boolean, engineArmedTrack: Int, recordingTrack: Int): Boolean =
            engineIdle && engineArmedTrack < 0 && !RecordingStart.underWay(recordingTrack)
    }
}
