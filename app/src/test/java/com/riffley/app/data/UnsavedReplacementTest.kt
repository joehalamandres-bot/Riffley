package com.riffley.app.data

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** PR 69 review: Undo's decision and the recovery messages when held backups meet unsaved recordings. */
class UnsavedReplacementTest {
    private fun hold(vararg keys: Int): RecoveryHold {
        val dir = Files.createTempDirectory("unsrep").toFile()
        val guitarBackup = File(dir, "track0_previous.wav")
        val h = RecoveryHold(dir, guitarBackup, listOf(0, 1, 2, 3))
        for (k in keys) when (k) {
            RecoveryHold.GUITAR -> guitarBackup.writeText("take")
            RecoveryHold.CHORDS -> h.chordsBackupDir().mkdirs()
            else -> h.backupDir(k).mkdirs()
        }
        if (keys.isNotEmpty()) h.begin(keys.toList())
        return h
    }

    private fun inProgress(unsaved: UnsavedTakes) = AnalysisHold.inProgress(emptyList(), PendingTakes(), unsaved)

    @Test
    fun aRecoveryThatWouldGoOverAnUnsavedGuitarIsBlockedAndTheMessageSaysSaveFirst() {
        val h = hold(RecoveryHold.GUITAR)
        val unsaved = UnsavedTakes(guitar = true)
        assertEquals(UnsavedReplacement.UndoChoice.Blocked(listOf(RecoveryHold.GUITAR)), UnsavedReplacement.undo(h, inProgress(unsaved), unsaved))
        val msg = UnsavedReplacement.heldMessage(listOf(RecoveryHold.GUITAR), h, inProgress(unsaved), unsaved)!!
        assertTrue(msg.contains("tap Save"))
        assertFalse(msg.contains("Tap Undo to put"))
    }

    @Test
    fun anOrdinaryLeftoverStillSaysUndo() {
        val h = hold(1)
        val unsaved = UnsavedTakes()
        assertEquals(UnsavedReplacement.UndoChoice.Recover(listOf(1)), UnsavedReplacement.undo(h, inProgress(unsaved), unsaved))
        assertEquals(
            "Track 2 didn't finish changing cleanly. Tap Undo to bring it back before changing it, so nothing is lost.",
            UnsavedReplacement.heldMessage(listOf(1), h, inProgress(unsaved), unsaved),
        )
        assertEquals(null, UnsavedReplacement.heldMessage(listOf(2), h, inProgress(unsaved), unsaved))
    }

    @Test
    fun anotherTracksLeftoverIsRecoveredWithoutTouchingTheUnsavedHum() {
        val h = hold(1, 2)
        val unsaved = UnsavedTakes(parts = setOf(2)) // track 3's new hum, held by its own failed save
        assertEquals(UnsavedReplacement.UndoChoice.Recover(listOf(1)), UnsavedReplacement.undo(h, inProgress(unsaved), unsaved))
        assertEquals(UnsavedReplacement.NEW_HUM_NOT_SAVED, UnsavedReplacement.heldMessage(listOf(2), h, inProgress(unsaved), unsaved))
    }

    @Test
    fun aHumBeingAnalysedStillSaysOneMoment() {
        val h = hold(0)
        val prog = AnalysisHold.inProgress(listOf(0), PendingTakes(), UnsavedTakes())
        assertEquals(AnalysisHold.MESSAGE, UnsavedReplacement.heldMessage(listOf(0), h, prog, UnsavedTakes()))
        assertEquals(UnsavedReplacement.UndoChoice.History, UnsavedReplacement.undo(h, prog, UnsavedTakes()))
    }

    @Test
    fun retryPlanKeepsTheBackupOnlyForAHumHeldByItsOwnSave() {
        val h = hold(0)
        val guitar = UnsavedReplacement.retryPlan(Slots.GUITAR, UnsavedTakes(guitar = true), h)
        assertTrue(guitar.backUpTake)
        assertFalse(guitar.holdKept)
        val held = UnsavedReplacement.retryPlan(Slots.raw(0), UnsavedTakes(parts = setOf(0)), h)
        assertFalse(held.backUpHum)
        assertTrue(held.holdKept)
        assertTrue(held.clearOldNotes)
        val free = UnsavedReplacement.retryPlan(Slots.raw(1), UnsavedTakes(parts = setOf(1)), h)
        assertTrue(free.backUpHum)
        assertFalse(free.holdKept)
    }

    // ---- linked bass style: decided before anything changes ----

    @Test
    fun aFollowingBassStyleChangesOnlyIfTheBassMayBeWritten() {
        var asked = 0
        fun decide(follows: Boolean, styleRefused: Boolean, writeRefused: Boolean) = BassStyleChange.decide(
            BassStyle.RootFifth, BassStyle.Walking, follows, styleRefused,
        ) { asked++; writeRefused }
        assertEquals(BassStyleChange.Unchanged, decide(follows = true, styleRefused = false, writeRefused = true))
        assertEquals(BassStyleChange.StyleAndBass, decide(follows = true, styleRefused = false, writeRefused = false))
        assertEquals(2, asked)
        assertEquals(BassStyleChange.StyleOnly, decide(follows = false, styleRefused = false, writeRefused = true))
        assertEquals(BassStyleChange.Unchanged, decide(follows = true, styleRefused = true, writeRefused = false))
        assertEquals(2, asked) // the write isn't checked when it won't happen
        assertEquals(BassStyleChange.Unchanged, BassStyleChange.decide(BassStyle.Walking, BassStyle.Walking, true, false) { false })
    }
}
