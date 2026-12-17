package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The recovery package: backups of a half-done Delete or arrangement edit are held durably, recovery is
 * always on offer, releases are reliable, and a failed multi-track rollback keeps the whole recovery set.
 * Deterministic: real files in a temp folder, injected failures, no threads.
 */
class RecoveryPackageTest {
    private val parts = listOf(0, 1, 2, 3)

    private class Idea(val root: File) {
        val guitar = File(root, "track1.wav").apply { writeText("guitar after the edit") }
        val guitarBackup = File(root, "track1_previous.wav").apply { writeText("guitar before the edit") }
        val hold = RecoveryHold(root, guitarBackup)
        init { for (p in 0..3) hold.backupDir(p).also { it.mkdirs(); File(it, "track.wav").writeText("part $p before") } }
        fun reopened() = RecoveryHold(root, guitarBackup) // a new app run: nothing remembered
    }

    private fun idea() = Idea(Files.createTempDirectory("recovery").toFile())

    /** What the edit does around its change (as the app runs it). */
    private fun runEdit(i: Idea, rolledBackCompletely: Boolean, fail: Boolean = true) =
        runCatching {
            i.hold.guarded(listOf(RecoveryHold.GUITAR) + parts, rollBack = { rolledBackCompletely }) {
                if (fail) throw IOException("track 3 couldn't be saved")
                "edited"
            }
        }

    // ---- 1. durable protection: the marker is written first, and failing to write it stops the change ----

    @Test
    fun aMarkerThatCantBeWrittenStopsTheChangeBeforeAnythingIsTouched() {
        val i = idea()
        File(i.root, "hum_previous_p2.incomplete").mkdirs() // a folder in the way: that marker can't be written
        var started = false
        val e = runCatching {
            i.hold.guarded(listOf(RecoveryHold.GUITAR) + parts, rollBack = { true }) { started = true }
        }.exceptionOrNull()
        assertTrue(e is IOException)
        assertFalse("the change never started", started)
        assertFalse("markers written before the failing one are taken back", File(i.root, "take_previous.incomplete").exists())
        assertFalse(File(i.root, "hum_previous.incomplete").exists())
        assertEquals("guitar before the edit", i.guitarBackup.readText())
    }

    @Test
    fun anIncompleteRecoverySurvivesTheAppClosing() {
        val i = idea()
        runEdit(i, rolledBackCompletely = false)
        val afterRestart = i.reopened() // nothing remembered in memory
        assertEquals(listOf(RecoveryHold.GUITAR) + parts, afterRestart.heldKeys(parts))
        assertTrue(File(afterRestart.backupDir(2), "track.wav").exists())
    }

    @Test
    fun aChangeThatDiesMidwayLeavesItsHoldBehind() {
        val i = idea()
        i.hold.begin(listOf(RecoveryHold.GUITAR) + parts) // the app is killed here: nothing is released
        assertEquals(listOf(RecoveryHold.GUITAR) + parts, i.reopened().heldKeys(parts))
    }

    // ---- 2. recovery access doesn't depend on Undo history ----

    @Test
    fun theRecoveryOnOfferComesFromTheHeldBackupsNotFromTheUndoHistory() {
        val i = idea()
        runEdit(i, rolledBackCompletely = false)
        // A history that is pushed out as it grows (the cap is 20) and cleared on reopening can't touch it.
        val history = ArrayDeque<String>()
        repeat(60) { history.addLast("step $it"); while (history.size > 20) history.removeFirst() }
        history.clear()
        val plan = i.reopened().heldKeys(parts)
        assertTrue(RecoveryHold.GUITAR in plan)
        assertEquals(parts, plan.filter { it >= 0 })
    }

    // ---- 3. reliable release, retry route ----

    @Test
    fun aRepeatedRecoveryFailureKeepsEverythingAndALaterSuccessReleasesIt() {
        val i = idea()
        // Track 1's files and its backup (what Undo restores from).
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
            assertTrue(i.hold.isHeld(1))
            assertEquals("hum before", File(backup, "track4.wav").readText()) // the complete copy is untouched
        }
        failLoads = false // storage and the engine are fine again
        Restoration.restorePart(ops, part, backup)
        assertEquals("hum before", raw.readText())
        i.hold.finishRecovery(listOf(1)) { backup.deleteRecursively() }
        assertFalse(i.hold.isHeld(1))
        assertFalse(backup.exists())
    }

    @Test
    fun aMarkerThatCantBeRemovedDropsNothingAndTheRetryWorks() {
        val i = idea()
        i.hold.begin(listOf(1))
        // The marker is replaced by something that can't be deleted (a folder with a file in it).
        val marker = File(i.root, "hum_previous_p1.incomplete")
        marker.delete(); marker.mkdirs(); File(marker, "x").writeText("x")
        var dropped = false
        val e = runCatching { i.hold.finishRecovery(listOf(1)) { dropped = true } }.exceptionOrNull()
        assertTrue(e is IOException)
        assertFalse("the backup is still there for the retry", dropped)
        assertTrue(i.hold.backupDir(1).exists())
        // The obstacle goes away; the retry works.
        marker.deleteRecursively()
        i.hold.begin(listOf(1))
        i.hold.finishRecovery(listOf(1)) { i.hold.backupDir(1).deleteRecursively() }
        assertFalse(i.hold.isHeld(1))
    }

    @Test
    fun aMarkerThatCantBeRemovedAfterASuccessfulChangeOnlyLeavesTheRecoveryOnOffer() {
        val i = idea()
        val marker = File(i.root, "hum_previous_p1.incomplete")
        val result = i.hold.guarded(listOf(1), rollBack = { true }) {
            marker.delete(); marker.mkdirs(); File(marker, "x").writeText("x") // what the release will now fail on
            "deleted"
        }
        assertEquals("the change itself is not undone or reported failed", "deleted", result)
        assertTrue(i.hold.isHeld(1)) // Undo can still bring the track back
    }

    @Test
    fun aMarkerWhoseBackupIsGoneNeverBlocksAnything() {
        val i = idea()
        i.hold.begin(listOf(2))
        i.hold.backupDir(2).deleteRecursively()
        assertFalse("nothing left to protect", i.hold.isHeld(2))
        assertFalse("and the stale marker is cleared", File(i.root, "hum_previous_p2.incomplete").exists())
        i.hold.requireFree(2)
    }

    // ---- 4. failed arrangement edit: the whole set is held ----

    @Test
    fun anIncompleteRollbackHoldsTheGuitarAndEveryTrack() {
        val i = idea()
        val r = runEdit(i, rolledBackCompletely = false)
        assertTrue(r.isFailure)
        for (key in listOf(RecoveryHold.GUITAR) + parts) {
            assertTrue("key $key", i.hold.isHeld(key))
            assertTrue(runCatching { i.hold.requireFree(key) }.isFailure)
        }
    }

    @Test
    fun aCompleteRollbackReleasesEverything() {
        val i = idea()
        assertTrue(runEdit(i, rolledBackCompletely = true).isFailure)
        assertTrue(i.hold.heldKeys(parts).isEmpty())
    }

    @Test
    fun aSuccessfulEditReleasesEverythingAndKeepsTheOrdinaryBackups() {
        val i = idea()
        assertEquals("edited", runEdit(i, rolledBackCompletely = true, fail = false).getOrNull())
        assertTrue(i.hold.heldKeys(parts).isEmpty())
        assertEquals("guitar before the edit", i.guitarBackup.readText()) // the ordinary Undo backup
    }

    // ---- protection against the destructive operations ----

    @Test
    fun noBackupOfAHeldTrackOrOfTheGuitarCanBeReplaced() {
        val i = idea()
        runEdit(i, rolledBackCompletely = false)
        // Each operation that would replace a backup asks first; this is the copy it would then make.
        val guitarErr = runCatching {
            i.hold.requireFree(RecoveryHold.GUITAR)
            SafeFiles.copyReplacing(i.guitar, i.guitarBackup)
        }.exceptionOrNull()
        val partErr = runCatching {
            i.hold.requireFree(3)
            SafeFiles.copyIntoDir(listOf(i.guitar), i.hold.backupDir(3))
        }.exceptionOrNull()
        assertTrue(guitarErr is IOException && partErr is IOException)
        assertEquals("guitar before the edit", i.guitarBackup.readText())
        assertEquals("part 3 before", File(i.hold.backupDir(3), "track.wav").readText())
    }

    // ---- normal operations after a successful recovery ----

    @Test
    fun afterASuccessfulRecoveryEveryOperationIsAllowedAgain() {
        val i = idea()
        runEdit(i, rolledBackCompletely = false)
        val keys = listOf(RecoveryHold.GUITAR) + parts
        i.hold.finishRecovery(keys) {
            i.guitarBackup.delete()
            for (p in parts) i.hold.backupDir(p).deleteRecursively()
        }
        for (key in keys) i.hold.requireFree(key)
        assertNull(i.hold.heldKeys(parts).firstOrNull())
        // A later backup works as usual, and a later edit can start.
        SafeFiles.copyReplacing(i.guitar, i.guitarBackup)
        assertEquals("guitar after the edit", i.guitarBackup.readText())
        assertEquals("edited", runEdit(i, rolledBackCompletely = true, fail = false).getOrNull())
    }
}
