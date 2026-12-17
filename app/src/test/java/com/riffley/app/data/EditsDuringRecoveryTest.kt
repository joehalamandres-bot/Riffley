package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * While a recovery is pending, a recovery would put saved notes, chords or the cut back over any later edit of
 * them, so those edits are refused (the VM asks [MusicEdits] which keys an edit writes, and the hold which of
 * them are pending). Everything the recovery wouldn't touch stays usable. Deterministic: real files, no threads.
 */
class EditsDuringRecoveryTest {
    private val parts = listOf(0, 1, 2, 3)
    private val all = listOf(RecoveryHold.GUITAR, RecoveryHold.CHORDS) + parts

    private class Idea(val root: File) {
        val guitarBackup = File(root, "track1_previous.wav").apply { writeText("older guitar") }
        val hold = RecoveryHold(root, guitarBackup, listOf(0, 1, 2, 3))
        init {
            for (p in 0..3) hold.backupDir(p).also { it.mkdirs(); File(it, "track.wav").writeText("older part $p") }
            hold.chordsBackupDir().mkdirs(); File(hold.chordsBackupDir(), "chords.txt").writeText("older chords")
        }
        fun reopened() = RecoveryHold(root, guitarBackup, listOf(0, 1, 2, 3))
    }

    private fun idea() = Idea(Files.createTempDirectory("edits").toFile())

    /** The VM's rule: refused if a recovery is pending for any of the keys the edit writes. */
    private fun blocked(h: RecoveryHold, keys: List<Int>) = h.restorable(keys).isNotEmpty()

    private fun failedDeleteOfTrack2(i: Idea) {
        runCatching { i.hold.guarded(listOf(1), rollBack = { false }) { throw IOException("couldn't put it back") } }
    }

    private fun failedArrangementEdit(i: Idea) {
        runCatching { i.hold.guarded(all, rollBack = { false }, releaseWhenDone = false) { throw IOException("track 3 couldn't be saved") } }
    }

    // ---- what a failed Delete of one track blocks ----

    @Test
    fun aPendingTrackRecoveryBlocksEveryEditOfThatTracksNotes() {
        val i = idea(); failedDeleteOfTrack2(i)
        // note editing, quantising, even-out, key follow, a bass rewrite onto that track: all write its saved notes
        assertTrue(blocked(i.hold, MusicEdits.notes(1)))
        assertTrue("a chord change makes the bass follow", blocked(i.hold, MusicEdits.chart(true, listOf(1))))
        assertTrue("bass style, listening again, writing the bass", blocked(i.hold, MusicEdits.chordFiles(listOf(1))))
    }

    @Test
    fun unrelatedEditsStayAvailableWhileOneTracksRecoveryIsPending() {
        val i = idea(); failedDeleteOfTrack2(i)
        assertFalse("another track's notes", blocked(i.hold, MusicEdits.notes(0)))
        assertFalse(blocked(i.hold, MusicEdits.notes(2)))
        assertFalse("a chord change when the bass is elsewhere", blocked(i.hold, MusicEdits.chart(true, listOf(3))))
        assertFalse("a chord change when no bass follows it", blocked(i.hold, MusicEdits.chart(false, listOf(1))))
        assertFalse("the chord files", blocked(i.hold, MusicEdits.chordFiles(listOf(0))))
        assertFalse("the cut", blocked(i.hold, MusicEdits.CUT))
    }

    // ---- what a failed arrangement edit blocks ----

    @Test
    fun aPendingArrangementRecoveryBlocksEveryMusicalEdit() {
        val i = idea(); failedArrangementEdit(i)
        for (p in parts) assertTrue(blocked(i.hold, MusicEdits.notes(p)))
        assertTrue(blocked(i.hold, MusicEdits.chart(false, emptyList())))
        assertTrue(blocked(i.hold, MusicEdits.chordFiles(emptyList())))
        assertTrue(blocked(i.hold, MusicEdits.CUT))
    }

    @Test
    fun theBlockSurvivesRestartsAndRecoveriesThatDidNotFinish() {
        val i = idea(); failedArrangementEdit(i)
        val keys = i.hold.restorableKeys()
        // each "app run" starts a recovery that doesn't reach its end (the hold is only released at the end)
        repeat(3) {
            val run = i.reopened()
            assertTrue(blocked(run, MusicEdits.notes(2)))
            assertTrue(blocked(run, MusicEdits.CUT))
            assertEquals(keys, run.restorableKeys())
        }
    }

    @Test
    fun aSuccessfulRecoveryLiftsTheBlockEverywhere() {
        val i = idea(); failedArrangementEdit(i)
        i.hold.finishRecovery(i.hold.restorableKeys()) {
            i.guitarBackup.delete(); i.hold.chordsBackupDir().deleteRecursively()
            for (p in parts) i.hold.backupDir(p).deleteRecursively()
        }
        for (p in parts) assertFalse(blocked(i.reopened(), MusicEdits.notes(p)))
        assertFalse(blocked(i.reopened(), MusicEdits.chordFiles(listOf(1))))
        assertFalse(blocked(i.reopened(), MusicEdits.CUT))
    }

    @Test
    fun aRecoveryThatCouldntReleaseItsHoldKeepsTheBlock() {
        val i = idea(); failedArrangementEdit(i) // the marker lists everything: releasing only track 2 means rewriting it
        File(i.root, "recovery.incomplete.tmp").apply { mkdirs(); File(this, "x").writeText("x") } // the marker can't be changed
        val e = runCatching { i.hold.finishRecovery(listOf(1)) { i.hold.backupDir(1).deleteRecursively() } }.exceptionOrNull()
        assertTrue(e is IOException)
        assertTrue("the backup is still there and edits stay blocked", blocked(i.hold, MusicEdits.notes(1)))
        assertTrue(i.hold.backupDir(1).exists())
    }

    // ---- unverified state: edits are not blocked (nothing will be restored over them), replacing backups is ----

    @Test
    fun anUnreadableMarkerNeverBlocksEditsBecauseNothingWillBeRestoredOverThem() {
        val i = idea()
        File(i.root, "recovery.incomplete").writeText("garbage")
        assertTrue(i.hold.unverified())
        for (p in parts) assertFalse(blocked(i.hold, MusicEdits.notes(p)))
        assertFalse(blocked(i.hold, MusicEdits.chordFiles(parts)))
        assertFalse(blocked(i.hold, MusicEdits.CUT))
        for (k in all) assertTrue("while every backup stays protected", i.hold.isHeld(k))
    }

    @Test
    fun anEditOfAnUnrelatedNewerPerformanceIsNotBlockedByAnotherTracksRecovery() {
        val i = idea(); failedDeleteOfTrack2(i)
        File(i.root, "part4.wav").writeText("a newer performance on another track")
        assertFalse(blocked(i.hold, MusicEdits.notes(3)))
        assertEquals(listOf(1), i.hold.restorableKeys())
    }
}
