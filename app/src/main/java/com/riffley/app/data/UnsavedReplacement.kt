package com.riffley.app.data

/**
 * A new hum whose save failed partway (usually: the phone's storage was full) after its old hum's files had
 * started to go, and whose old hum couldn't be put back whole either. Then two protections meet on one track:
 *
 * - [RecoveryHold] keeps the track's backup, the only complete copy of the old hum (edited notes included),
 *   and nothing may replace it.
 * - [UnsavedTakes] keeps the new hum, which exists only in the engine, and nothing may be put over it.
 *
 * Neither is weakened. Save carries the interrupted replacement on ([retryPlan]: the backup is already the old
 * hum and stays held, so no new backup is made). Until Save works or the new hum is discarded, the track's hold
 * counts as work in progress: Undo doesn't offer it ([undo]) and no message sends the musician to Undo for it
 * ([heldMessage]). Once the new hum is discarded, the hold is an ordinary leftover again and Undo brings the old
 * hum back whole. Once Save works, the hold lasts until the new hum's analysis is saved, as for any new hum.
 */
object UnsavedReplacement {
    /**
     * What Save does again for the unsaved recording on engine track [track]. [hold]: the idea's recovery hold.
     * A hum on a track whose backup is still held by its own failed save carries on with that held backup.
     */
    fun retryPlan(track: Int, unsaved: UnsavedTakes, hold: RecoveryHold): TakePlan {
        val part = Slots.partOfRaw(track)
        val plan = TakePlan.of(replaced = true, guitar = track == Slots.GUITAR, part = part, continueFrom = 0L)
        if (!heldByItsOwnSave(part, unsaved, hold)) return plan
        return plan.copy(backUpHum = false, holdKept = true)
    }

    /**
     * Track [part] holds an unsaved hum and its backup is held. A recording never starts on a held track (see
     * the VM's startHumRecording), so that hold can only be the one the hum's own save took.
     */
    fun heldByItsOwnSave(part: Int, unsaved: UnsavedTakes, hold: RecoveryHold): Boolean =
        part >= 0 && unsaved.reserves(part) && hold.restorable(listOf(part)).isNotEmpty()

    /** What Undo does first. */
    sealed class UndoChoice {
        /** No change left half done: the newest step of the Undo history. */
        object History : UndoChoice()
        /** Put these keys back from their held backups (a change left half done). */
        data class Recover(val keys: List<Int>) : UndoChoice()
        /** A recovery is due, but it would put saved copies over a recording only the engine holds. */
        data class Blocked(val keys: List<Int>) : UndoChoice()
    }

    /** The held keys Undo should put back: every one except those of work in progress ([inProgress]). */
    fun recoverKeys(hold: RecoveryHold, inProgress: Set<Int>): List<Int> =
        hold.restorableKeys().filter { it !in inProgress }

    /**
     * Undo's first decision. [inProgress]: [AnalysisHold.inProgress], which counts tracks holding an unsaved hum.
     * A recovery never goes over an unsaved recording: then it is [UndoChoice.Blocked], and the history waits too.
     */
    fun undo(hold: RecoveryHold, inProgress: Set<Int>, unsaved: UnsavedTakes): UndoChoice {
        val keys = recoverKeys(hold, inProgress)
        if (keys.isEmpty()) return UndoChoice.History
        return if (CombinedGuards.mayRecover(unsaved, keys)) UndoChoice.Recover(keys) else UndoChoice.Blocked(keys)
    }

    /**
     * Why a change to [keys] has to wait, or null if none of them is held. [inProgress] as for [undo]. Says Undo
     * only when Undo would do it now; otherwise says what has to happen first.
     */
    fun heldMessage(keys: Iterable<Int>, hold: RecoveryHold, inProgress: Set<Int>, unsaved: UnsavedTakes): String? {
        val restorable = hold.restorable(keys)
        if (restorable.isEmpty()) return null
        if (restorable.all { it in inProgress }) {
            // Only held by a new hum on its way: there is nothing to put back.
            return if (restorable.any { unsaved.reserves(it) }) NEW_HUM_NOT_SAVED else AnalysisHold.MESSAGE
        }
        val all = recoverKeys(hold, inProgress)
        val what = if (RecoveryHold.GUITAR in all || RecoveryHold.CHORDS in all) {
            "An edit didn't finish cleanly"
        } else {
            val names = all.filter { it >= 0 }.joinToString(", ") { "track ${it + 1}" }
            "${names.replaceFirstChar { c -> c.uppercase() }} didn't finish changing cleanly"
        }
        if (!CombinedGuards.mayRecover(unsaved, all)) {
            return "$what, and a new recording isn't saved yet. Free some space and tap Save (or Discard the new " +
                "recording), then tap Undo to put the idea back."
        }
        return if (RecoveryHold.GUITAR in all || RecoveryHold.CHORDS in all) {
            "$what. Tap Undo to put the idea back before changing it, so nothing is lost."
        } else {
            "$what. Tap Undo to bring it back before changing it, so nothing is lost."
        }
    }

    /**
     * After a confirmed Discard put the saved version back in the engine: tracks among [discardedParts] whose old
     * hum's files are still held (the failed save had started removing them) are only whole again after Undo.
     */
    fun afterDiscard(discardedParts: Collection<Int>, hold: RecoveryHold): String? =
        if (hold.restorable(discardedParts).isNotEmpty()) DISCARDED_NEEDS_UNDO else null

    const val NEW_HUM_NOT_SAVED =
        "That has to wait: the new hum on this track isn't saved yet. Free some space and tap Save, or Discard it."
    const val DISCARDED_NEEDS_UNDO =
        "Discarded. Tap Undo to put the saved hum back whole, with its notes."
}
