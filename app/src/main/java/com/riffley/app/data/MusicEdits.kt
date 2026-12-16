package com.riffley.app.data

/**
 * Which saved musical data each kind of edit writes, as [RecoveryHold] keys. While a recovery is pending, a
 * recovery would put the saved copy back over whatever such an edit writes, so the edit is refused until the
 * recovery has run. Only the keys an edit really writes are listed, so everything else stays usable.
 */
object MusicEdits {
    /** Moving, deleting, evening out or quantising notes, rewriting a track's notes (a bass write, a key follow): that track's saved notes. */
    fun notes(part: Int): List<Int> = listOf(part)

    /** A chord change by hand: the chord files, and the bass track's notes when the bass follows the chords. */
    fun chart(bassFollowsChords: Boolean, bassParts: List<Int>): List<Int> =
        listOf(RecoveryHold.CHORDS) + if (bassFollowsChords) bassParts else emptyList()

    /** Anything that rewrites the chord files and the written bass: listening again, bass style, writing or re-timing the bass. */
    fun chordFiles(bassParts: List<Int>): List<Int> = listOf(RecoveryHold.CHORDS) + bassParts

    /** Moving the guitar take's cut: the cut kept with the take. */
    val CUT: List<Int> = listOf(RecoveryHold.GUITAR)
}
