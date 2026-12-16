package com.riffley.app.data

/** What the Undo list needs to know about a step to tell which backups it relies on. */
interface UndoRef {
    /** Uses the one guitar take backup. */
    val usesTakeBackup: Boolean
    /** The instrument tracks whose backup folder it uses, or whose notes it belongs to. */
    val parts: Set<Int>
    /** Never relies on an instrument track's backup (a cut, a deleted take). */
    val ignoresPartBackups: Boolean
}

object UndoHistory {
    /**
     * [steps] without those that rely on a backup that is gone or was replaced: the guitar take's ([take]) and
     * those of instrument tracks [parts]. Everything else is kept, in order: cuts, chart edits, and the steps
     * of tracks whose backups are untouched.
     */
    fun <T : UndoRef> withoutBackedUpBy(steps: Collection<T>, take: Boolean, parts: Set<Int>): List<T> =
        steps.filterNot { (take && it.usesTakeBackup) || (!it.ignoresPartBackups && it.parts.any { p -> p in parts }) }
}
