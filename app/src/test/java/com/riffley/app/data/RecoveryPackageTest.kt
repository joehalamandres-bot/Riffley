package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The recovery package: backups of a half-done Delete or arrangement edit are held durably (one marker file,
 * changed whole or not at all), recovery is always on offer, releases are reliable and sequenced after the
 * last essential write, and a failed multi-track rollback keeps the whole recovery set.
 * Deterministic: real files in a temp folder, injected failures, no threads.
 */
class RecoveryPackageTest {
    private val parts = listOf(0, 1, 2, 3)
    private val editKeys = listOf(RecoveryHold.GUITAR, RecoveryHold.CHORDS) + parts

    private class Idea(val root: File) {
        val guitar = File(root, "track1.wav").apply { writeText("guitar after the edit") }
        val guitarBackup = File(root, "track1_previous.wav").apply { writeText("guitar before the edit") }
        val chords = ChordStore(root).apply {
            saveMeta(ChordMeta())
            saveChroma(listOf(floatArrayOf(1f, 0f)))
        }
        val hold = RecoveryHold(root, guitarBackup, listOf(0, 1, 2, 3))
        val marker = File(root, "recovery.incomplete")
        /** Makes any change to the marker fail (the new copy is written next to it first). */
        fun blockMarkerWrites() = File(root, "recovery.incomplete.tmp").apply { mkdirs(); File(this, "x").writeText("x") }
        fun unblockMarkerWrites() { File(root, "recovery.incomplete.tmp").deleteRecursively() }
        init {
            for (p in 0..3) hold.backupDir(p).also { it.mkdirs(); File(it, "track.wav").writeText("part $p before") }
            // the backup of the chord files, as an edit takes it before it starts
            SafeFiles.copyIntoDir(chords.files(), hold.chordsBackupDir())
        }
        fun reopened() = RecoveryHold(root, guitarBackup, listOf(0, 1, 2, 3)) // a new app run: nothing remembered
    }

    private fun idea() = Idea(Files.createTempDirectory("recovery").toFile())

    /** What the edit does around its change (as the app runs it): held until [persist] has saved everything. */
    private fun runEdit(i: Idea, rolledBackCompletely: Boolean, fail: Boolean = true, persist: () -> Unit = {}) =
        runCatching {
            val edited = i.hold.guarded(editKeys, rollBack = { rolledBackCompletely }, releaseWhenDone = false) {
                if (fail) throw IOException("track 3 couldn't be saved")
                "edited"
            }
            persist()
            i.hold.releaseOrThrow(editKeys)
            edited
        }

    // ---- durable protection: written first, one file, failing to write it stops the change ----

    @Test
    fun aMarkerThatCantBeWrittenStopsTheChangeBeforeAnythingIsTouched() {
        val i = idea()
        i.blockMarkerWrites()
        var started = false
        val e = runCatching { i.hold.guarded(editKeys, rollBack = { true }) { started = true } }.exceptionOrNull()
        assertTrue(e is IOException)
        assertFalse("the change never started", started)
        assertFalse("and nothing is half held", i.marker.exists())
        assertEquals("guitar before the edit", i.guitarBackup.readText())
    }

    @Test
    fun anIncompleteRecoverySurvivesTheAppClosing() {
        val i = idea()
        runEdit(i, rolledBackCompletely = false)
        assertEquals(editKeys, i.reopened().heldKeys()) // nothing remembered in memory
        assertTrue(File(i.reopened().backupDir(2), "track.wav").exists())
    }

    @Test
    fun aChangeThatDiesMidwayLeavesItsHoldBehind() {
        val i = idea()
        i.hold.begin(editKeys) // the app is killed here: nothing is released
        assertEquals(editKeys, i.reopened().heldKeys())
    }

    @Test
    fun theRecoveryOnOfferComesFromTheHeldBackupsNotFromTheUndoHistory() {
        val i = idea()
        runEdit(i, rolledBackCompletely = false)
        val history = ArrayDeque<String>()
        repeat(60) { history.addLast("step $it"); while (history.size > 20) history.removeFirst() }
        history.clear()
        assertEquals(editKeys, i.reopened().heldKeys())
    }

    // ---- finding 1: a release is all or nothing ----

    @Test
    fun aReleaseThatCantBeWrittenReleasesNothingAndStaysThatWayAfterARestart() {
        val i = idea()
        i.hold.begin(editKeys)
        i.blockMarkerWrites()
        val stuck = i.hold.release(listOf(RecoveryHold.GUITAR, 1))
        assertEquals("both are still held, not just one of them", listOf(RecoveryHold.GUITAR, 1), stuck)
        assertEquals(editKeys, i.hold.heldKeys())
        assertTrue(runCatching { i.hold.requireFree(RecoveryHold.GUITAR) }.isFailure)
        assertEquals("a restart sees the same", editKeys, i.reopened().heldKeys())
    }

    @Test
    fun aRetryOnceTheObstacleIsGoneReleasesExactlyWhatWasAsked() {
        val i = idea()
        i.hold.begin(editKeys)
        i.blockMarkerWrites()
        assertEquals(2, i.hold.release(listOf(RecoveryHold.GUITAR, 1)).size)
        i.unblockMarkerWrites()
        assertTrue(i.hold.release(listOf(RecoveryHold.GUITAR, 1)).isEmpty())
        assertEquals(listOf(RecoveryHold.CHORDS, 0, 2, 3), i.reopened().heldKeys())
    }

    @Test
    fun aMarkerThatCantBeReadHoldsEverythingThatHasABackup() {
        val i = idea()
        i.marker.writeText("not a list of keys")
        assertEquals(editKeys, i.hold.heldKeys())
    }

    @Test
    fun aMarkerThatCantBeRemovedDropsNothingAndTheRetryWorks() {
        val i = idea()
        i.hold.begin(listOf(1))
        // The marker turns into something that can't be removed or replaced (a folder with a file in it).
        i.marker.delete(); i.marker.mkdirs(); File(i.marker, "x").writeText("x")
        var dropped = false
        val e = runCatching { i.hold.finishRecovery(listOf(1)) { dropped = true } }.exceptionOrNull()
        assertTrue(e is IOException)
        assertFalse("the backup is still there for the retry", dropped)
        assertTrue(i.hold.backupDir(1).exists())
        assertTrue("and everything stays held (it can't be read)", i.hold.isHeld(1))
        i.marker.deleteRecursively() // the obstacle goes away
        i.hold.begin(listOf(1))
        i.hold.finishRecovery(listOf(1)) { i.hold.backupDir(1).deleteRecursively() }
        assertFalse(i.hold.isHeld(1))
    }

    @Test
    fun aMarkerWhoseBackupIsGoneNeverBlocksAnything() {
        val i = idea()
        i.hold.begin(listOf(2, 3))
        i.hold.backupDir(2).deleteRecursively()
        assertFalse("nothing left to protect", i.hold.isHeld(2))
        assertTrue("the other one still is", i.hold.isHeld(3))
        i.hold.requireFree(2)
        assertEquals("the stale key is gone from the marker", listOf(3), i.reopened().heldKeys())
    }

    // ---- recovery that fails and is retried ----

    @Test
    fun aRepeatedRecoveryFailureKeepsEverythingAndALaterSuccessReleasesIt() {
        val i = idea()
        val notes = File(i.root, "track3.wav")
        val raw = File(i.root, "track4.wav")
        val backup = i.hold.backupDir(1)
        File(backup, "track3.wav").writeText("notes before")
        File(backup, "track4.wav").writeText("hum before")
        val part = PartFiles(3, notes, 4, raw, File(i.root, "track4_playback.wav"), listOf(notes, raw, File(i.root, "track4_playback.wav")))
        var failLoads = true
        val slots = HashMap<Int, String>()
        val ops = TrackOps(
            load = { slot, path -> if (failLoads) false else { slots[slot] = File(path).readText(); true } },
            loadReference = { _, _ -> true },
            clear = { slots.remove(it) },
        )
        i.hold.begin(listOf(1)) // a half-done delete of track 1
        repeat(2) {
            assertTrue("recovery fails: ${it + 1}", runCatching { Restoration.restorePart(ops, part, backup) }.isFailure)
            assertTrue(i.reopened().isHeld(1))
            assertEquals("hum before", File(backup, "track4.wav").readText())
        }
        failLoads = false
        Restoration.restorePart(ops, part, backup)
        assertEquals("hum before", raw.readText())
        i.hold.finishRecovery(listOf(1)) { backup.deleteRecursively() }
        assertFalse(i.hold.isHeld(1))
        assertFalse(backup.exists())
    }

    // ---- finding 3: the whole arrangement stays held until its last essential write is saved ----

    @Test
    fun theHoldOutlivesTheEditItselfUntilItsCutAndChordsAreSaved() {
        val i = idea()
        val seen = ArrayList<String>()
        i.hold.guarded(editKeys, rollBack = { true }, releaseWhenDone = false) { seen += "audio edited" }
        seen += if (i.hold.heldKeys() == editKeys) "still held" else "released too early"
        seen += "cut and chords saved"
        i.hold.releaseOrThrow(editKeys)
        seen += if (i.hold.heldKeys().isEmpty()) "released" else "still held"
        assertEquals(listOf("audio edited", "still held", "cut and chords saved", "released"), seen)
    }

    @Test
    fun aFailureWhileSavingTheChordsKeepsTheWholeSetHeldAndRecoveryRestoresThem() {
        val i = idea()
        val chordsBefore = i.chords.files().filter { it.exists() }.associate { it.name to it.readText() }
        val r = runEdit(i, rolledBackCompletely = true, fail = false) {
            i.chords.saveMeta(ChordMeta()) // some of the new chord files are written...
            i.chords.saveChroma(listOf(floatArrayOf(0f, 9f)))
            throw IOException("storage full") // ...and then it fails
        }
        assertTrue(r.isFailure)
        assertEquals("every track, the guitar and the chords are still held", editKeys, i.reopened().heldKeys())
        // The recovery puts everything back from the backups, chords included, and only then lets go.
        SafeFiles.restoreFromDir(i.chords.files(), i.hold.chordsBackupDir())
        assertEquals(chordsBefore, i.chords.files().filter { it.exists() }.associate { it.name to it.readText() })
        i.hold.finishRecovery(editKeys) {
            i.guitarBackup.delete(); i.hold.chordsBackupDir().deleteRecursively()
            for (p in parts) i.hold.backupDir(p).deleteRecursively()
        }
        assertTrue(i.hold.heldKeys().isEmpty())
    }

    @Test
    fun aFailureWhileSavingTheCutKeepsTheWholeSetHeld() {
        val i = idea()
        val r = runEdit(i, rolledBackCompletely = true, fail = false) { throw IOException("Couldn't save the cut") }
        assertTrue(r.isFailure)
        assertEquals(editKeys, i.hold.heldKeys())
        assertEquals("guitar before the edit", i.guitarBackup.readText())
    }

    @Test
    fun aFinalReleaseThatFailsIsAFailureNotASilentSuccess() {
        val i = idea()
        val r = runEdit(i, rolledBackCompletely = true, fail = false) {
            i.marker.delete(); i.marker.mkdirs(); File(i.marker, "x").writeText("x") // the final release can't succeed
        }
        assertTrue(r.exceptionOrNull() is IOException)
        assertTrue("the backups stay protected", i.hold.isHeld(RecoveryHold.GUITAR))
    }

    @Test
    fun aSuccessfulEditReleasesEverythingAfterItsPersistenceAndKeepsTheOrdinaryBackups() {
        val i = idea()
        assertEquals("edited", runEdit(i, rolledBackCompletely = true, fail = false).getOrNull())
        assertTrue(i.hold.heldKeys().isEmpty())
        assertEquals("guitar before the edit", i.guitarBackup.readText())
    }

    // ---- an incomplete rollback holds the whole set ----

    @Test
    fun anIncompleteRollbackHoldsTheGuitarTheChordsAndEveryTrack() {
        val i = idea()
        assertTrue(runEdit(i, rolledBackCompletely = false).isFailure)
        for (key in editKeys) {
            assertTrue("key $key", i.hold.isHeld(key))
            assertTrue(runCatching { i.hold.requireFree(key) }.isFailure)
        }
    }

    @Test
    fun aCompleteRollbackReleasesEverything() {
        val i = idea()
        assertTrue(runEdit(i, rolledBackCompletely = true).isFailure)
        assertTrue(i.hold.heldKeys().isEmpty())
    }

    @Test
    fun noBackupOfAHeldTrackTheChordsOrTheGuitarCanBeReplaced() {
        val i = idea()
        runEdit(i, rolledBackCompletely = false)
        val guitarErr = runCatching {
            i.hold.requireFree(RecoveryHold.GUITAR)
            SafeFiles.copyReplacing(i.guitar, i.guitarBackup)
        }.exceptionOrNull()
        val partErr = runCatching {
            i.hold.requireFree(3)
            SafeFiles.copyIntoDir(listOf(i.guitar), i.hold.backupDir(3))
        }.exceptionOrNull()
        val chordsErr = runCatching {
            i.hold.requireFree(RecoveryHold.CHORDS)
            SafeFiles.copyIntoDir(i.chords.files(), i.hold.chordsBackupDir())
        }.exceptionOrNull()
        assertTrue(guitarErr is IOException && partErr is IOException && chordsErr is IOException)
        assertEquals("guitar before the edit", i.guitarBackup.readText())
        assertEquals("part 3 before", File(i.hold.backupDir(3), "track.wav").readText())
    }

    @Test
    fun afterASuccessfulRecoveryEveryOperationIsAllowedAgain() {
        val i = idea()
        runEdit(i, rolledBackCompletely = false)
        i.hold.finishRecovery(editKeys) {
            i.guitarBackup.delete(); i.hold.chordsBackupDir().deleteRecursively()
            for (p in parts) i.hold.backupDir(p).deleteRecursively()
        }
        for (key in editKeys) i.hold.requireFree(key)
        SafeFiles.copyReplacing(i.guitar, i.guitarBackup)
        assertEquals("guitar after the edit", i.guitarBackup.readText())
        assertEquals("edited", runEdit(i, rolledBackCompletely = true, fail = false).getOrNull())
    }
}
