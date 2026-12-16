package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** Finding 2: a recovery consumes backups; only the Undo steps that relied on them may go. */
class UndoHistoryTest {
    private class Step(
        val name: String,
        override val usesTakeBackup: Boolean = false,
        override val parts: Set<Int> = emptySet(),
        override val ignoresPartBackups: Boolean = false,
    ) : UndoRef

    private val cut = Step("cut", ignoresPartBackups = true)
    private val chart = Step("chart edit")
    private val deletedTake = Step("undo delete take", usesTakeBackup = true, ignoresPartBackups = true)
    private val bars = Step("undo repeat bars", usesTakeBackup = true, parts = setOf(0, 1, 2, 3))
    private val deleteTrack1 = Step("undo delete track 2", parts = setOf(1))
    private val deleteTrack2 = Step("undo delete track 3", parts = setOf(2))
    private val notes1 = Step("note change on track 2", parts = setOf(1))
    private val notes3 = Step("note change on track 4", parts = setOf(3))

    private fun names(steps: List<Step>) = steps.map { it.name }

    @Test
    fun recoveringATrackDropsOnlyTheStepsThatRelyOnItsBackup() {
        val history = listOf(cut, chart, deleteTrack2, notes3, deleteTrack1, notes1)
        val kept = UndoHistory.withoutBackedUpBy(history, take = false, parts = setOf(1))
        assertEquals(listOf("cut", "chart edit", "undo delete track 3", "note change on track 4"), names(kept))
    }

    @Test
    fun recoveringTheWholeArrangementDropsTheStepsOfItsConsumedBackups() {
        val history = listOf(cut, deletedTake, chart, bars, notes3)
        val kept = UndoHistory.withoutBackedUpBy(history, take = true, parts = setOf(0, 1, 2, 3))
        assertEquals("only what never relied on those backups stays", listOf("cut", "chart edit"), names(kept))
    }

    @Test
    fun aStepLeftOverByAChangeThatSucceededButCouldntReleaseItsHoldIsDropped() {
        // The delete worked (so its own Undo step is on the list) but its marker stayed: the recovery consumes the same backup.
        val history = listOf(chart, deleteTrack1)
        assertEquals(listOf("chart edit"), names(UndoHistory.withoutBackedUpBy(history, take = false, parts = setOf(1))))
    }

    @Test
    fun aRecoveryOfTheGuitarAloneKeepsTheStepsOfTracksWhoseBackupsAreUntouched() {
        val history = listOf(deleteTrack1, deletedTake, notes3, cut)
        val kept = UndoHistory.withoutBackedUpBy(history, take = true, parts = emptySet())
        assertEquals(listOf("undo delete track 2", "note change on track 4", "cut"), names(kept))
    }

    @Test
    fun nothingGoesWhenNoBackupWasConsumed() {
        val history = listOf(cut, chart, deleteTrack1, deletedTake)
        assertEquals(names(history), names(UndoHistory.withoutBackedUpBy(history, take = false, parts = emptySet())))
    }

    @Test
    fun theOrderOfWhatStaysIsKept() {
        val history = listOf(chart, deleteTrack2, cut, deleteTrack1, notes3)
        assertEquals(
            listOf("chart edit", "undo delete track 3", "cut", "note change on track 4"),
            names(UndoHistory.withoutBackedUpBy(history, take = false, parts = setOf(1))),
        )
    }
}
