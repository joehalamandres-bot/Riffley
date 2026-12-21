package com.riffley.app.data

/** What the Undo list needs to know about a step to tell which backups it relies on. */
interface UndoRef {
    /** Uses the one guitar take backup. */
    val usesTakeBackup: Boolean
    /** The instrument tracks whose backup folder it uses, or whose notes it belongs to. */
    val parts: Set<Int>
    /** Never relies on an instrument track's backup (a cut, a deleted take). */
    val ignoresPartBackups: Boolean
    /**
     * Carries the notes it puts back itself (a note edit or bass write) instead of reading a backup folder: it relies
     * on the performance on its track, not on the backup.
     */
    val ownNotes: Boolean get() = false
}

object UndoHistory {
    /**
     * [steps] without those that rely on a backup that is gone or was replaced: the guitar take's ([take]) and
     * those of instrument tracks [parts]. Everything else is kept, in order: cuts, chart edits, and the steps
     * of tracks whose backups are untouched. [notesStay]: tracks among [parts] whose backup changed while their
     * performance did not (the bass put back by an Undo of added bars): their note steps carry their own notes and stay.
     */
    fun <T : UndoRef> withoutBackedUpBy(steps: Collection<T>, take: Boolean, parts: Set<Int>, notesStay: Set<Int> = emptySet()): List<T> =
        steps.filterNot { step ->
            (take && step.usesTakeBackup) ||
                (!step.ignoresPartBackups && step.parts.any { p -> p in parts && !(step.ownNotes && p in notesStay) })
        }
}
